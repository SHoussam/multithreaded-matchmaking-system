package queue;

import model.MatchRequest;
import model.Player;
import model.PlayerStatus;
import model.Role;

import java.time.Clock;
import java.time.Instant;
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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Single thread-safe owner of mutable matchmaking queue state.
 * <p>
 * All reads and mutations of {@code activeByPlayerId}, {@code queuedRequests},
 * {@link Player#setStatus(PlayerStatus)}, {@code stateVersion}, and {@code shutdown}
 * are guarded by one {@link ReentrantLock} ({@code NFR-02}).
 * <p>
 * Heavy Stream selection runs outside the lock on immutable snapshots returned by
 * {@link #snapshot()} or {@link #snapshotWithVersion()} ({@code NFR-04}), and
 * candidate selection is committed via two-phase atomic reservation ({@code BR-08},
 * {@code NFR-03}). Matcher threads wait without busy-spinning using {@link Condition}
 * signals and wake cleanly on shutdown ({@code NFR-06}).
 */
public class MatchmakingQueue {
    /** Number of distinct players required to form a complete 5v5 match. */
    public static final int MATCH_SIZE = Role.COUNT * 2;

    /**
     * Deterministic arrival ordering for queued requests.
     * Ensures O(log n) insertion/removal and exact position restoration when
     * invited accepters are returned to the queue with their original {@code arrivalSeq}.
     */
    private static final Comparator<MatchRequest> ARRIVAL_ORDER = Comparator
            .comparingLong(MatchRequest::getArrivalSeq)
            .thenComparing(MatchRequest::getPlayerId)
            .thenComparing(MatchRequest::getRequestId);

    /**
     * Immutable snapshot of currently {@code QUEUED} requests paired with the
     * queue {@code version} observed under the same lock acquisition.
     * Passing {@code version()} into {@link #awaitStateChange(long)} eliminates
     * lost-wakeup races and avoids busy-spinning when queued players are incompatible.
     */
    public record QueueSnapshot(List<MatchRequest> requests, long version) {
        public QueueSnapshot {
            requests = List.copyOf(Objects.requireNonNull(requests, "requests must not be null"));
        }
    }

    private final ReentrantLock lock = new ReentrantLock();
    private final Condition stateChanged = lock.newCondition();

    /** Tracks all players holding an active request (QUEUED or INVITED). */
    private final Map<String, MatchRequest> activeByPlayerId = new HashMap<>();

    /** Tracks only currently QUEUED requests in deterministic arrival order. */
    private final NavigableSet<MatchRequest> queuedRequests = new TreeSet<>(ARRIVAL_ORDER);

    private final Clock clock;
    private long nextArrivalSeq = 1L;
    private long stateVersion = 0L;
    private boolean shutdown = false;

    public MatchmakingQueue() {
        this(Clock.systemUTC());
    }

    public MatchmakingQueue(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /**
     * Enqueues a player using the queue's clock timestamp.
     *
     * @param player player requesting a match
     * @return the created {@link MatchRequest}, or {@link Optional#empty()} if rejected
     *         (duplicate active request, non-eligible status, or queue shut down)
     */
    public Optional<MatchRequest> enqueue(Player player) {
        Objects.requireNonNull(player, "player must not be null");
        return enqueue(player, clock.instant());
    }

    /**
     * Enqueues a player with an explicit {@code enqueuedAt} timestamp (useful for
     * deterministic waiting-time and dynamic-spread tests).
     * Rejects duplicate active requests ({@code QUEUED} or {@code INVITED}),
     * already-{@code MATCHED} players, and arrivals after shutdown ({@code BR-01}, {@code FR-04}).
     */
    public Optional<MatchRequest> enqueue(Player player, Instant enqueuedAt) {
        Objects.requireNonNull(player, "player must not be null");
        Objects.requireNonNull(enqueuedAt, "enqueuedAt must not be null");

        lock.lock();
        try {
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

            long seq = nextArrivalSeq++;
            MatchRequest request = new MatchRequest("REQ-" + seq, player, seq, enqueuedAt);
            player.setStatus(PlayerStatus.QUEUED);
            activeByPlayerId.put(playerId, request);
            queuedRequests.add(request);
            notifyStateChangeLocked();
            return Optional.of(request);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Safely cancels a currently {@code QUEUED} player, removing them from the queue
     * and marking their status {@code CANCELLED} ({@code FR-05}).
     * Players who are not queued (including {@code INVITED} players) are left untouched.
     *
     * @param playerId ID of the player to cancel
     * @return {@code true} if the player was {@code QUEUED} and has been cancelled
     */
    public boolean cancel(String playerId) {
        if (playerId == null || playerId.isBlank()) {
            return false;
        }

        lock.lock();
        try {
            MatchRequest current = activeByPlayerId.get(playerId);
            if (current == null || current.getPlayer().getStatus() != PlayerStatus.QUEUED) {
                return false;
            }
            queuedRequests.remove(current);
            activeByPlayerId.remove(playerId);
            current.getPlayer().setStatus(PlayerStatus.CANCELLED);
            notifyStateChangeLocked();
            return true;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Returns an immutable, arrival-ordered snapshot of currently {@code QUEUED}
     * requests so Stream selection can run outside the lock ({@code NFR-02}, {@code NFR-04}).
     */
    public List<MatchRequest> snapshot() {
        lock.lock();
        try {
            return List.copyOf(queuedRequests);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Atomically captures both an immutable arrival-ordered snapshot of {@code QUEUED}
     * requests and the current {@code stateVersion} under one lock acquisition.
     */
    public QueueSnapshot snapshotWithVersion() {
        lock.lock();
        try {
            return new QueueSnapshot(List.copyOf(queuedRequests), stateVersion);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Atomically validates and reserves all 10 selected players as {@code INVITED}
     * ({@code BR-08}, {@code NFR-03}).
     * <p>
     * All 10 players must be distinct, currently active with the exact same
     * {@link MatchRequest}, and in {@code QUEUED} state. If even one candidate fails
     * validation, the reservation aborts completely with zero state changes.
     *
     * @param selected10 list of 10 candidate requests chosen outside the lock
     * @return {@code true} if all 10 were reserved atomically; {@code false} otherwise
     */
    public boolean reserveAtomically(List<MatchRequest> selected10) {
        Objects.requireNonNull(selected10, "selected10 must not be null");
        return reserveInternal(selected10, MATCH_SIZE, MATCH_SIZE, PlayerStatus.INVITED);
    }

    /**
     * Atomically validates and transitions 10 selected {@code QUEUED} players directly
     * to {@code MATCHED} (for baseline runs with match acceptance disabled).
     */
    public boolean reserveAndMatchAtomically(List<MatchRequest> selected10) {
        Objects.requireNonNull(selected10, "selected10 must not be null");
        return reserveInternal(selected10, MATCH_SIZE, MATCH_SIZE, PlayerStatus.MATCHED);
    }

    /**
     * Atomically validates and reserves 1 to 9 replacement players as {@code INVITED}
     * when replacing decliners during match acceptance ({@code T-13}).
     */
    public boolean reserveReplacementsAtomically(List<MatchRequest> replacements) {
        Objects.requireNonNull(replacements, "replacements must not be null");
        return reserveInternal(replacements, 1, MATCH_SIZE - 1, PlayerStatus.INVITED);
    }

    private boolean reserveInternal(
            List<MatchRequest> selected,
            int minSize,
            int maxSize,
            PlayerStatus targetStatus) {
        lock.lock();
        try {
            if (shutdown) {
                return false;
            }
            int count = selected.size();
            if (count < minSize || count > maxSize) {
                return false;
            }

            // Phase 1: Revalidate every candidate without mutating any state.
            Set<String> seenPlayerIds = new HashSet<>(count * 2);
            for (MatchRequest req : selected) {
                if (req == null) {
                    return false;
                }
                String playerId = req.getPlayerId();
                if (!seenPlayerIds.add(playerId)) {
                    return false;
                }
                MatchRequest active = activeByPlayerId.get(playerId);
                if (active == null || !active.equals(req)) {
                    return false;
                }
                if (active.getPlayer().getStatus() != PlayerStatus.QUEUED) {
                    return false;
                }
                if (!queuedRequests.contains(active)) {
                    return false;
                }
            }

            // Phase 2: Commit all reservations atomically.
            for (MatchRequest req : selected) {
                MatchRequest active = activeByPlayerId.get(req.getPlayerId());
                queuedRequests.remove(active);
                active.getPlayer().setStatus(targetStatus);
                if (targetStatus == PlayerStatus.MATCHED) {
                    activeByPlayerId.remove(active.getPlayerId());
                }
            }
            notifyStateChangeLocked();
            return true;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Atomically finalizes a match after all 10 {@code INVITED} players accept,
     * transitioning all 10 to {@code MATCHED} and releasing them from {@code activeByPlayerId}.
     *
     * @return {@code true} if all 10 were valid {@code INVITED} requests and transitioned
     */
    public boolean confirmMatch(List<MatchRequest> invited10) {
        Objects.requireNonNull(invited10, "invited10 must not be null");

        lock.lock();
        try {
            if (invited10.size() != MATCH_SIZE) {
                return false;
            }

            Set<String> seenPlayerIds = new HashSet<>(MATCH_SIZE * 2);
            for (MatchRequest req : invited10) {
                if (req == null) {
                    return false;
                }
                String playerId = req.getPlayerId();
                if (!seenPlayerIds.add(playerId)) {
                    return false;
                }
                MatchRequest active = activeByPlayerId.get(playerId);
                if (active == null || !active.equals(req)) {
                    return false;
                }
                if (active.getPlayer().getStatus() != PlayerStatus.INVITED) {
                    return false;
                }
            }

            for (MatchRequest req : invited10) {
                MatchRequest active = activeByPlayerId.remove(req.getPlayerId());
                active.getPlayer().setStatus(PlayerStatus.MATCHED);
            }
            notifyStateChangeLocked();
            return true;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Marks declined or timed-out {@code INVITED} players as {@code CANCELLED} and removes
     * them from {@code activeByPlayerId}.
     *
     * @return number of players transitioned from {@code INVITED} to {@code CANCELLED}
     */
    public int markDeclined(Collection<MatchRequest> decliners) {
        Objects.requireNonNull(decliners, "decliners must not be null");

        lock.lock();
        try {
            int transitioned = 0;
            for (MatchRequest req : decliners) {
                if (req == null) {
                    continue;
                }
                String playerId = req.getPlayerId();
                MatchRequest active = activeByPlayerId.get(playerId);
                if (active != null
                        && active.equals(req)
                        && active.getPlayer().getStatus() == PlayerStatus.INVITED) {
                    active.getPlayer().setStatus(PlayerStatus.CANCELLED);
                    activeByPlayerId.remove(playerId);
                    transitioned++;
                }
            }
            if (transitioned > 0) {
                notifyStateChangeLocked();
            }
            return transitioned;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Returns {@code INVITED} accepters back to {@code QUEUED} while preserving their
     * exact original {@link MatchRequest} ({@code arrivalSeq} and {@code enqueuedAt})
     * so they keep wait priority ({@code NFR-07}, {@code T-13}).
     *
     * @return number of players transitioned from {@code INVITED} back to {@code QUEUED}
     */
    public int requeueInvited(Collection<MatchRequest> accepters) {
        Objects.requireNonNull(accepters, "accepters must not be null");

        lock.lock();
        try {
            int requeued = 0;
            for (MatchRequest req : accepters) {
                if (req == null) {
                    continue;
                }
                MatchRequest active = activeByPlayerId.get(req.getPlayerId());
                if (active != null
                        && active.equals(req)
                        && active.getPlayer().getStatus() == PlayerStatus.INVITED) {
                    active.getPlayer().setStatus(PlayerStatus.QUEUED);
                    queuedRequests.add(active);
                    requeued++;
                }
            }
            if (requeued > 0) {
                notifyStateChangeLocked();
            }
            return requeued;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Blocks without busy-waiting until queue state changes beyond {@code lastSeenVersion}
     * or {@link #shutdown()} is called ({@code NFR-06}).
     *
     * @return {@code true} if the queue is still active; {@code false} if shut down
     */
    public boolean awaitStateChange(long lastSeenVersion) throws InterruptedException {
        lock.lock();
        try {
            while (!shutdown && stateVersion == lastSeenVersion) {
                stateChanged.await();
            }
            return !shutdown;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Blocks without busy-waiting until queue state changes beyond {@code lastSeenVersion},
     * {@link #shutdown()} is called, or {@code timeoutMillis} elapses (e.g., for dynamic
     * MMR spread widening ticks).
     *
     * @return {@code true} if the queue is still active; {@code false} if shut down
     */
    public boolean awaitStateChange(long lastSeenVersion, long timeoutMillis) throws InterruptedException {
        if (timeoutMillis < 0) {
            throw new IllegalArgumentException("timeoutMillis must be >= 0: " + timeoutMillis);
        }

        lock.lock();
        try {
            if (timeoutMillis == 0L) {
                return !shutdown;
            }
            long remainingNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
            while (!shutdown && stateVersion == lastSeenVersion && remainingNanos > 0L) {
                remainingNanos = stateChanged.awaitNanos(remainingNanos);
            }
            return !shutdown;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Blocks without busy-waiting until at least {@code minQueuedPlayers} are {@code QUEUED}
     * or {@link #shutdown()} is called.
     * <p>
     * Note: Matcher loops should prefer {@link #snapshotWithVersion()} paired with
     * {@link #awaitStateChange(long, long)} so they do not spin when {@code size() >= 10}
     * but queued players are role- or MMR-incompatible.
     *
     * @return {@code true} if the queue is still active; {@code false} if shut down
     */
    public boolean awaitAtLeast(int minQueuedPlayers) throws InterruptedException {
        if (minQueuedPlayers < 0) {
            throw new IllegalArgumentException("minQueuedPlayers must be >= 0: " + minQueuedPlayers);
        }

        lock.lock();
        try {
            while (!shutdown && queuedRequests.size() < minQueuedPlayers) {
                stateChanged.await();
            }
            return !shutdown;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Explicitly wakes all waiting matcher threads (for example, on an external timer tick).
     */
    public void signalWakeup() {
        lock.lock();
        try {
            notifyStateChangeLocked();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Marks the queue as shut down and wakes all waiting threads cleanly ({@code NFR-06}).
     * Idempotent when called multiple times.
     */
    public void shutdown() {
        lock.lock();
        try {
            if (!shutdown) {
                shutdown = true;
                notifyStateChangeLocked();
            }
        } finally {
            lock.unlock();
        }
    }

    /** Returns the number of currently {@code QUEUED} requests. */
    public int size() {
        lock.lock();
        try {
            return queuedRequests.size();
        } finally {
            lock.unlock();
        }
    }

    /** Returns the number of active requests ({@code QUEUED} + {@code INVITED}). */
    public int activeCount() {
        lock.lock();
        try {
            return activeByPlayerId.size();
        } finally {
            lock.unlock();
        }
    }

    /** Returns {@code true} if no players are currently {@code QUEUED}. */
    public boolean isEmpty() {
        return size() == 0;
    }

    /** Returns {@code true} if {@link #shutdown()} has been invoked. */
    public boolean isShutdown() {
        lock.lock();
        try {
            return shutdown;
        } finally {
            lock.unlock();
        }
    }

    /** Returns the current monotonic state version counter. */
    public long getStateVersion() {
        lock.lock();
        try {
            return stateVersion;
        } finally {
            lock.unlock();
        }
    }

    /** Returns {@code true} if {@code playerId} currently has an active ({@code QUEUED} or {@code INVITED}) request. */
    public boolean hasActiveRequest(String playerId) {
        if (playerId == null) {
            return false;
        }
        lock.lock();
        try {
            return activeByPlayerId.containsKey(playerId);
        } finally {
            lock.unlock();
        }
    }

    /** Returns the active ({@code QUEUED} or {@code INVITED}) request for {@code playerId}, if any. */
    public Optional<MatchRequest> getActiveRequest(String playerId) {
        if (playerId == null) {
            return Optional.empty();
        }
        lock.lock();
        try {
            return Optional.ofNullable(activeByPlayerId.get(playerId));
        } finally {
            lock.unlock();
        }
    }

    /** Returns an unmodifiable count of currently {@code QUEUED} players for each {@link Role}. */
    public Map<Role, Long> roleCounts() {
        lock.lock();
        try {
            EnumMap<Role, Long> counts = new EnumMap<>(Role.class);
            for (Role role : Role.values()) {
                counts.put(role, 0L);
            }
            for (MatchRequest req : queuedRequests) {
                counts.merge(req.getRole(), 1L, Long::sum);
            }
            return Collections.unmodifiableMap(counts);
        } finally {
            lock.unlock();
        }
    }

    private void notifyStateChangeLocked() {
        stateVersion++;
        stateChanged.signalAll();
    }
}
