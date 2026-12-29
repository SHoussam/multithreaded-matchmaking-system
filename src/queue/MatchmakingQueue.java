package queue;

import model.MatchRequest;
import model.Player;
import model.PlayerStatus;
import model.Role;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;

/**
 * Thread-safe matchmaking queue aligned with README v2.0 (Sections 4.3, 7.1, Ticket #6).
 * <p>
 * Architecture and lock-ordering invariants:
 * <ul>
 *   <li>Five independently locked role queues ({@code roleQueues} / {@code roleLocks}),
 *       one {@link ReentrantLock} per {@link Role}. Role locks are never nested.</li>
 *   <li>One canonical {@link MatchRequest} per active player stored in {@code activeByPlayerId}
 *       and referenced by both its primary and optional secondary role queues.</li>
 *   <li>Per-player status, active request ID, and reservation ownership are guarded by the
 *       canonical {@link Player} monitor. Multi-player operations acquire player monitors in
 *       strict ascending {@code playerId} order to prevent circular wait.</li>
 *   <li>No code acquires a player monitor while holding a role lock. Enqueue and cleanup
 *       acquire the player monitor first and then acquire one role lock at a time.</li>
 *   <li>A separate change-notification lock/condition ({@code changeLock} / {@code stateChanged})
 *       tracks {@code changeVersion} and wakes waiting workers without busy-spinning and
 *       without holding resource locks.</li>
 * </ul>
 */
public class MatchmakingQueue {
    /** Number of distinct players required to form a complete 5v5 match. */
    public static final int MATCH_SIZE = Role.COUNT * 2;

    /**
     * Deterministic arrival ordering for queued requests.
     */
    private static final Comparator<MatchRequest> ARRIVAL_ORDER = Comparator
            .comparingLong(MatchRequest::getArrivalSeq)
            .thenComparing(MatchRequest::getPlayerId)
            .thenComparing(MatchRequest::getRequestId);

    /**
     * Immutable arrival-ordered snapshot of currently {@code QUEUED} unique requests
     * paired with the {@code changeVersion} captured before scanning.
     */
    public record QueueSnapshot(List<MatchRequest> requests, long version) {
        public QueueSnapshot {
            requests = List.copyOf(Objects.requireNonNull(requests, "requests must not be null"));
        }
    }

    /**
     * Immutable per-role snapshot of currently {@code QUEUED} eligible requests
     * paired with the {@code changeVersion} captured before scanning.
     * Dual-role players appear in both eligible role lists with the same canonical request.
     */
    public record RoleQueueSnapshot(Map<Role, List<MatchRequest>> byRole, long version) {
        public RoleQueueSnapshot {
            Objects.requireNonNull(byRole, "byRole must not be null");
            EnumMap<Role, List<MatchRequest>> copy = new EnumMap<>(Role.class);
            for (Role role : Role.values()) {
                List<MatchRequest> list = byRole.get(role);
                copy.put(role, list == null ? List.of() : List.copyOf(list));
            }
            byRole = Collections.unmodifiableMap(copy);
        }
    }

    /** Active-request index covering QUEUED, RESERVED, and INVITED players. */
    private final ConcurrentHashMap<String, MatchRequest> activeByPlayerId = new ConcurrentHashMap<>();

    /** Five independently locked arrival-ordered role queues. */
    private final EnumMap<Role, NavigableSet<MatchRequest>> roleQueues = new EnumMap<>(Role.class);
    private final EnumMap<Role, ReentrantLock> roleLocks = new EnumMap<>(Role.class);

    /** Separate change-notification monitor and version counter (never held with resource locks). */
    private final ReentrantLock changeLock = new ReentrantLock();
    private final Condition stateChanged = changeLock.newCondition();
    private long changeVersion = 0L;
    private volatile boolean shutdown = false;

    private final Clock clock;
    private final AtomicLong nextArrivalSeq = new AtomicLong(1L);

    public MatchmakingQueue() {
        this(Clock.systemUTC());
    }

    public MatchmakingQueue(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        for (Role role : Role.values()) {
            roleQueues.put(role, new TreeSet<>(ARRIVAL_ORDER));
            roleLocks.put(role, new ReentrantLock());
        }
    }

    /**
     * Enqueues a player using the queue's clock timestamp.
     */
    public Optional<MatchRequest> enqueue(Player player) {
        Objects.requireNonNull(player, "player must not be null");
        return enqueue(player, clock.instant());
    }

    /**
     * Enqueues a player with an explicit {@code enqueuedAt} timestamp.
     * Registers one canonical {@link MatchRequest} in the player's primary and optional
     * secondary role queues, rejecting duplicate active requests ({@code QUEUED},
     * {@code RESERVED}, or {@code INVITED}), {@code MATCHED} players, and arrivals after shutdown.
     */
    public Optional<MatchRequest> enqueue(Player player, Instant enqueuedAt) {
        Objects.requireNonNull(player, "player must not be null");
        Objects.requireNonNull(enqueuedAt, "enqueuedAt must not be null");
        if (shutdown) {
            return Optional.empty();
        }

        MatchRequest created;
        synchronized (player) {
            if (shutdown) {
                return Optional.empty();
            }
            String playerId = player.getId();
            if (activeByPlayerId.containsKey(playerId)) {
                return Optional.empty();
            }
            PlayerStatus currentStatus = player.getStatus();
            if (currentStatus != PlayerStatus.IDLE && currentStatus != PlayerStatus.CANCELLED) {
                return Optional.empty();
            }

            long seq = nextArrivalSeq.getAndIncrement();
            String requestId = "REQ-" + seq;
            MatchRequest request = new MatchRequest(requestId, player, seq, enqueuedAt);

            // Atomically claim the playerId in activeByPlayerId before mutating player status
            // so two distinct Player instances with the same ID cannot both enqueue.
            if (activeByPlayerId.putIfAbsent(playerId, request) != null) {
                return Optional.empty();
            }
            if (!player.markQueued(requestId)) {
                activeByPlayerId.remove(playerId, request);
                return Optional.empty();
            }
            addToRoleQueues(request);
            created = request;
        }

        notifyStateChange();
        return Optional.of(created);
    }

    /**
     * Atomically cancels a {@code QUEUED} or pre-invite {@code RESERVED} player,
     * marking them {@code CANCELLED} and removing their exact request references
     * from both role queues ({@code FR-05}).
     * {@code INVITED} players are left untouched.
     */
    public boolean cancel(String playerId) {
        if (playerId == null || playerId.isBlank()) {
            return false;
        }
        MatchRequest current = activeByPlayerId.get(playerId);
        if (current == null) {
            return false;
        }

        Player player = current.getPlayer();
        boolean cancelled;
        synchronized (player) {
            MatchRequest active = activeByPlayerId.get(playerId);
            if (active == null || !active.equals(current)) {
                return false;
            }
            if (!player.cancelBeforeInvite(active.getRequestId())) {
                return false;
            }
            activeByPlayerId.remove(playerId, active);
            removeFromRoleQueues(active);
            cancelled = true;
        }

        if (cancelled) {
            notifyStateChange();
        }
        return cancelled;
    }

    /**
     * Returns an immutable, arrival-ordered snapshot of unique currently {@code QUEUED}
     * requests so Stream selection can run outside all locks ({@code NFR-02}, {@code NFR-04}).
     */
    public List<MatchRequest> snapshot() {
        return snapshotWithVersion().requests();
    }

    /**
     * Captures {@code changeVersion} before scanning each role queue individually under
     * its own role lock, then filters eligible {@code QUEUED} requests outside role locks.
     */
    public QueueSnapshot snapshotWithVersion() {
        RoleQueueSnapshot byRoleSnap = snapshotByRoleWithVersion();
        NavigableSet<MatchRequest> unique = new TreeSet<>(ARRIVAL_ORDER);
        Set<String> seenPlayerIds = new HashSet<>();
        for (Role role : Role.values()) {
            for (MatchRequest req : byRoleSnap.byRole().get(role)) {
                if (seenPlayerIds.add(req.getPlayerId())) {
                    unique.add(req);
                }
            }
        }
        return new QueueSnapshot(new ArrayList<>(unique), byRoleSnap.version());
    }

    /**
     * Returns an immutable per-role snapshot of currently {@code QUEUED} requests.
     * Dual-role players appear in both eligible role lists with the same canonical request.
     */
    public Map<Role, List<MatchRequest>> snapshotByRole() {
        return snapshotByRoleWithVersion().byRole();
    }

    /**
     * Captures {@code changeVersion} before scanning each role queue under its own lock
     * one at a time, then validates eligibility against each canonical player outside role locks.
     */
    public RoleQueueSnapshot snapshotByRoleWithVersion() {
        long version = getStateVersion();
        EnumMap<Role, List<MatchRequest>> rawCopy = new EnumMap<>(Role.class);
        for (Role role : Role.values()) {
            ReentrantLock roleLock = roleLocks.get(role);
            roleLock.lock();
            try {
                rawCopy.put(role, List.copyOf(roleQueues.get(role)));
            } finally {
                roleLock.unlock();
            }
        }

        // Validate eligibility outside all role locks (never acquire a player monitor under a role lock).
        EnumMap<Role, List<MatchRequest>> eligibleByRole = new EnumMap<>(Role.class);
        for (Role role : Role.values()) {
            List<MatchRequest> eligible = new ArrayList<>();
            for (MatchRequest req : rawCopy.get(role)) {
                if (isCurrentlyQueued(req)) {
                    eligible.add(req);
                }
            }
            eligibleByRole.put(role, Collections.unmodifiableList(eligible));
        }
        return new RoleQueueSnapshot(eligibleByRole, version);
    }

    /**
     * Atomically validates and reserves all 10 selected players as {@code RESERVED}
     * owned by {@code attemptId}, acquiring player monitors in ascending {@code playerId}
     * order ({@code BR-08}, {@code NFR-03}, Section 7.1).
     */
    public boolean reserveAtomically(List<MatchRequest> selected10, String attemptId) {
        Objects.requireNonNull(selected10, "selected10 must not be null");
        validateAttemptId(attemptId);
        return reserveInternal(selected10, MATCH_SIZE, MATCH_SIZE, attemptId, false);
    }

    /**
     * Atomically validates and reserves 1 to 9 replacement players as {@code RESERVED}
     * owned by {@code attemptId} ({@code T-13}).
     */
    public boolean reserveReplacementsAtomically(List<MatchRequest> replacements, String attemptId) {
        Objects.requireNonNull(replacements, "replacements must not be null");
        validateAttemptId(attemptId);
        return reserveInternal(replacements, 1, MATCH_SIZE - 1, attemptId, false);
    }

    /**
     * Atomically validates and transitions 10 selected {@code QUEUED} players directly
     * to {@code MATCHED} (baseline mode with match acceptance disabled).
     */
    public boolean reserveAndMatchAtomically(List<MatchRequest> selected10, String attemptId) {
        Objects.requireNonNull(selected10, "selected10 must not be null");
        validateAttemptId(attemptId);
        return reserveInternal(selected10, MATCH_SIZE, MATCH_SIZE, attemptId, true);
    }

    private boolean reserveInternal(
            List<MatchRequest> selected,
            int minSize,
            int maxSize,
            String attemptId,
            boolean directMatch) {
        if (shutdown) {
            return false;
        }
        int count = selected.size();
        if (count < minSize || count > maxSize) {
            return false;
        }

        List<MatchRequest> ordered = validateAndSortDistinct(selected);
        if (ordered == null) {
            return false;
        }

        boolean committed = withOrderedPlayerLocks(ordered, () -> {
            if (shutdown) {
                return false;
            }
            // Phase 1: Validate every candidate without mutating any state.
            for (MatchRequest req : ordered) {
                MatchRequest active = activeByPlayerId.get(req.getPlayerId());
                if (active == null || !active.equals(req)) {
                    return false;
                }
                if (!req.getPlayer().isReservable(req.getRequestId())) {
                    return false;
                }
            }
            // Phase 2: Commit all reservations atomically.
            for (MatchRequest req : ordered) {
                if (!req.getPlayer().tryReserve(req.getRequestId(), attemptId)) {
                    throw new IllegalStateException("Validated player failed tryReserve: " + req.getPlayerId());
                }
                if (directMatch) {
                    req.getPlayer().markMatched(req.getRequestId(), attemptId);
                    activeByPlayerId.remove(req.getPlayerId(), req);
                    removeFromRoleQueues(req);
                }
            }
            return true;
        });

        if (committed) {
            notifyStateChange();
        }
        return committed;
    }

    /**
     * Atomically revalidates ownership of a {@code RESERVED} group and transitions all
     * members to {@code INVITED} before sending invitations (Section 7.1 step 4).
     * If any member was cancelled or is no longer owned by {@code attemptId}, zero
     * players are transitioned to {@code INVITED}.
     */
    public boolean markInvited(List<MatchRequest> reservedGroup, String attemptId) {
        Objects.requireNonNull(reservedGroup, "reservedGroup must not be null");
        validateAttemptId(attemptId);
        if (reservedGroup.isEmpty()) {
            return false;
        }

        List<MatchRequest> ordered = validateAndSortDistinct(reservedGroup);
        if (ordered == null) {
            return false;
        }

        boolean committed = withOrderedPlayerLocks(ordered, () -> {
            for (MatchRequest req : ordered) {
                MatchRequest active = activeByPlayerId.get(req.getPlayerId());
                if (active == null || !active.equals(req)) {
                    return false;
                }
                if (!req.getPlayer().isOwnedBy(req.getRequestId(), attemptId, PlayerStatus.RESERVED)) {
                    return false;
                }
            }
            for (MatchRequest req : ordered) {
                req.getPlayer().markInvited(req.getRequestId(), attemptId);
            }
            return true;
        });

        if (committed) {
            notifyStateChange();
        }
        return committed;
    }

    /**
     * Owner-checked rollback of {@code RESERVED} players back to {@code QUEUED},
     * preserving their original {@code arrivalSeq} and {@code enqueuedAt}.
     *
     * @return number of players released back to {@code QUEUED}
     */
    public int releaseReservations(Collection<MatchRequest> candidates, String attemptId) {
        Objects.requireNonNull(candidates, "candidates must not be null");
        validateAttemptId(attemptId);
        List<MatchRequest> ordered = deduplicateAndSort(candidates);
        if (ordered.isEmpty()) {
            return 0;
        }

        int released = withOrderedPlayerLocksInt(ordered, () -> {
            int count = 0;
            for (MatchRequest req : ordered) {
                MatchRequest active = activeByPlayerId.get(req.getPlayerId());
                if (active != null
                        && active.equals(req)
                        && req.getPlayer().releaseReservation(req.getRequestId(), attemptId)) {
                    count++;
                }
            }
            return count;
        });

        if (released > 0) {
            notifyStateChange();
        }
        return released;
    }

    /**
     * Atomically finalizes a match after all 10 {@code INVITED} players accept,
     * transitioning all 10 to {@code MATCHED} and cleaning up their exact references
     * from {@code activeByPlayerId} and both role queues.
     */
    public boolean confirmMatch(List<MatchRequest> invited10, String attemptId) {
        Objects.requireNonNull(invited10, "invited10 must not be null");
        validateAttemptId(attemptId);
        if (invited10.size() != MATCH_SIZE) {
            return false;
        }

        List<MatchRequest> ordered = validateAndSortDistinct(invited10);
        if (ordered == null) {
            return false;
        }

        boolean committed = withOrderedPlayerLocks(ordered, () -> {
            for (MatchRequest req : ordered) {
                MatchRequest active = activeByPlayerId.get(req.getPlayerId());
                if (active == null || !active.equals(req)) {
                    return false;
                }
                if (!req.getPlayer().isOwnedBy(req.getRequestId(), attemptId, PlayerStatus.INVITED)) {
                    return false;
                }
            }
            for (MatchRequest req : ordered) {
                req.getPlayer().markMatched(req.getRequestId(), attemptId);
                activeByPlayerId.remove(req.getPlayerId(), req);
                removeFromRoleQueues(req);
            }
            return true;
        });

        if (committed) {
            notifyStateChange();
        }
        return committed;
    }

    /**
     * Marks declined or timed-out {@code INVITED} players owned by {@code attemptId}
     * as {@code CANCELLED} and removes their exact references from the active index
     * and role queues.
     */
    public int markDeclined(Collection<MatchRequest> decliners, String attemptId) {
        Objects.requireNonNull(decliners, "decliners must not be null");
        validateAttemptId(attemptId);
        List<MatchRequest> ordered = deduplicateAndSort(decliners);
        if (ordered.isEmpty()) {
            return 0;
        }

        int transitioned = withOrderedPlayerLocksInt(ordered, () -> {
            int count = 0;
            for (MatchRequest req : ordered) {
                MatchRequest active = activeByPlayerId.get(req.getPlayerId());
                if (active != null
                        && active.equals(req)
                        && req.getPlayer().markDeclined(req.getRequestId(), attemptId)) {
                    activeByPlayerId.remove(req.getPlayerId(), req);
                    removeFromRoleQueues(req);
                    count++;
                }
            }
            return count;
        });

        if (transitioned > 0) {
            notifyStateChange();
        }
        return transitioned;
    }

    /**
     * Returns {@code INVITED} accepters owned by {@code attemptId} back to {@code QUEUED}
     * while preserving their exact original {@link MatchRequest} ({@code arrivalSeq} and
     * {@code enqueuedAt}) so they keep wait priority ({@code NFR-07}, {@code T-13}).
     */
    public int requeueInvited(Collection<MatchRequest> accepters, String attemptId) {
        Objects.requireNonNull(accepters, "accepters must not be null");
        validateAttemptId(attemptId);
        List<MatchRequest> ordered = deduplicateAndSort(accepters);
        if (ordered.isEmpty()) {
            return 0;
        }

        int requeued = withOrderedPlayerLocksInt(ordered, () -> {
            int count = 0;
            for (MatchRequest req : ordered) {
                MatchRequest active = activeByPlayerId.get(req.getPlayerId());
                if (active != null
                        && active.equals(req)
                        && req.getPlayer().requeueFromInvited(req.getRequestId(), attemptId)) {
                    count++;
                }
            }
            return count;
        });

        if (requeued > 0) {
            notifyStateChange();
        }
        return requeued;
    }

    /**
     * Blocks without busy-waiting until queue state changes beyond {@code lastSeenVersion}
     * or {@link #shutdown()} is called ({@code NFR-06}).
     */
    public boolean awaitStateChange(long lastSeenVersion) throws InterruptedException {
        changeLock.lock();
        try {
            while (!shutdown && changeVersion == lastSeenVersion) {
                stateChanged.await();
            }
            return !shutdown;
        } finally {
            changeLock.unlock();
        }
    }

    /**
     * Blocks without busy-waiting until queue state changes beyond {@code lastSeenVersion},
     * {@link #shutdown()} is called, or {@code timeoutMillis} elapses.
     */
    public boolean awaitStateChange(long lastSeenVersion, long timeoutMillis) throws InterruptedException {
        if (timeoutMillis < 0) {
            throw new IllegalArgumentException("timeoutMillis must be >= 0: " + timeoutMillis);
        }
        changeLock.lock();
        try {
            if (timeoutMillis == 0L) {
                return !shutdown;
            }
            long remainingNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
            while (!shutdown && changeVersion == lastSeenVersion && remainingNanos > 0L) {
                remainingNanos = stateChanged.awaitNanos(remainingNanos);
            }
            return !shutdown;
        } finally {
            changeLock.unlock();
        }
    }

    /**
     * Blocks without busy-waiting until at least {@code minQueuedPlayers} unique players
     * are {@code QUEUED} or {@link #shutdown()} is called.
     */
    public boolean awaitAtLeast(int minQueuedPlayers) throws InterruptedException {
        if (minQueuedPlayers < 0) {
            throw new IllegalArgumentException("minQueuedPlayers must be >= 0: " + minQueuedPlayers);
        }
        while (!shutdown) {
            long version = getStateVersion();
            if (size() >= minQueuedPlayers) {
                return !shutdown;
            }
            if (!awaitStateChange(version)) {
                return false;
            }
        }
        return false;
    }

    /** Explicitly wakes all waiting matcher threads (e.g., on a tolerance timer tick). */
    public void signalWakeup() {
        notifyStateChange();
    }

    /** Marks the queue as shut down and wakes all waiting threads cleanly ({@code NFR-06}). */
    public void shutdown() {
        changeLock.lock();
        try {
            if (!shutdown) {
                shutdown = true;
                changeVersion++;
                stateChanged.signalAll();
            }
        } finally {
            changeLock.unlock();
        }
    }

    /** Returns the number of unique currently {@code QUEUED} players (dual-role counted once). */
    public int size() {
        int count = 0;
        for (MatchRequest req : activeByPlayerId.values()) {
            if (isCurrentlyQueued(req)) {
                count++;
            }
        }
        return count;
    }

    /** Returns the number of unique active players ({@code QUEUED} + {@code RESERVED} + {@code INVITED}). */
    public int activeCount() {
        return activeByPlayerId.size();
    }

    /** Returns {@code true} if no players are currently {@code QUEUED}. */
    public boolean isEmpty() {
        return size() == 0;
    }

    /** Returns {@code true} if {@link #shutdown()} has been invoked. */
    public boolean isShutdown() {
        return shutdown;
    }

    /** Returns the current monotonic change version counter. */
    public long getStateVersion() {
        changeLock.lock();
        try {
            return changeVersion;
        } finally {
            changeLock.unlock();
        }
    }

    /** Returns {@code true} if {@code playerId} currently has an active request. */
    public boolean hasActiveRequest(String playerId) {
        return playerId != null && activeByPlayerId.containsKey(playerId);
    }

    /** Returns the active request for {@code playerId}, if any. */
    public Optional<MatchRequest> getActiveRequest(String playerId) {
        if (playerId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(activeByPlayerId.get(playerId));
    }

    /**
     * Returns an unmodifiable count of currently {@code QUEUED} eligible candidates per {@link Role}.
     * A dual-role player contributes 1 to each of its two eligible roles (at most once per role).
     */
    public Map<Role, Long> roleCounts() {
        Map<Role, List<MatchRequest>> byRole = snapshotByRole();
        EnumMap<Role, Long> counts = new EnumMap<>(Role.class);
        for (Role role : Role.values()) {
            counts.put(role, (long) byRole.get(role).size());
        }
        return Collections.unmodifiableMap(counts);
    }

    private void addToRoleQueues(MatchRequest request) {
        for (Role role : request.getEligibleRoles()) {
            ReentrantLock roleLock = roleLocks.get(role);
            roleLock.lock();
            try {
                roleQueues.get(role).add(request);
            } finally {
                roleLock.unlock();
            }
        }
    }

    private void removeFromRoleQueues(MatchRequest request) {
        for (Role role : request.getEligibleRoles()) {
            ReentrantLock roleLock = roleLocks.get(role);
            roleLock.lock();
            try {
                roleQueues.get(role).remove(request);
            } finally {
                roleLock.unlock();
            }
        }
    }

    private boolean isCurrentlyQueued(MatchRequest req) {
        MatchRequest active = activeByPlayerId.get(req.getPlayerId());
        return active != null
                && active.equals(req)
                && req.getPlayer().isReservable(req.getRequestId());
    }

    private void notifyStateChange() {
        changeLock.lock();
        try {
            changeVersion++;
            stateChanged.signalAll();
        } finally {
            changeLock.unlock();
        }
    }

    private static void validateAttemptId(String attemptId) {
        if (attemptId == null || attemptId.isBlank()) {
            throw new IllegalArgumentException("attemptId must not be blank");
        }
    }

    /**
     * Validates that all entries are non-null with distinct player IDs and returns a copy
     * sorted in ascending {@code playerId} order for deadlock-free monitor acquisition.
     */
    private static List<MatchRequest> validateAndSortDistinct(List<MatchRequest> requests) {
        Set<String> seenIds = new HashSet<>(requests.size() * 2);
        List<MatchRequest> sorted = new ArrayList<>(requests.size());
        for (MatchRequest req : requests) {
            if (req == null || !seenIds.add(req.getPlayerId())) {
                return null;
            }
            sorted.add(req);
        }
        sorted.sort(Comparator.comparing(MatchRequest::getPlayerId));
        return sorted;
    }

    /**
     * Deduplicates non-null entries by {@code playerId} and sorts them in ascending
     * {@code playerId} order for deadlock-free monitor acquisition.
     */
    private static List<MatchRequest> deduplicateAndSort(Collection<MatchRequest> requests) {
        Map<String, MatchRequest> uniqueById = new HashMap<>();
        for (MatchRequest req : requests) {
            if (req != null) {
                uniqueById.putIfAbsent(req.getPlayerId(), req);
            }
        }
        List<MatchRequest> sorted = new ArrayList<>(uniqueById.values());
        sorted.sort(Comparator.comparing(MatchRequest::getPlayerId));
        return sorted;
    }

    private static boolean withOrderedPlayerLocks(List<MatchRequest> ordered, BooleanSupplier action) {
        return lockRecursiveBoolean(ordered, 0, action);
    }

    private static boolean lockRecursiveBoolean(List<MatchRequest> ordered, int index, BooleanSupplier action) {
        if (index == ordered.size()) {
            return action.getAsBoolean();
        }
        synchronized (ordered.get(index).getPlayer()) {
            return lockRecursiveBoolean(ordered, index + 1, action);
        }
    }

    private static int withOrderedPlayerLocksInt(List<MatchRequest> ordered, IntSupplier action) {
        return lockRecursiveInt(ordered, 0, action);
    }

    private static int lockRecursiveInt(List<MatchRequest> ordered, int index, IntSupplier action) {
        if (index == ordered.size()) {
            return action.getAsInt();
        }
        synchronized (ordered.get(index).getPlayer()) {
            return lockRecursiveInt(ordered, index + 1, action);
        }
    }
}
