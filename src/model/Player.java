package model;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Represents a canonical simulated player participating in matchmaking.
 * <p>
 * Per README v2.0 (Sections 2.2 and 7.1), all reads and mutations of
 * {@code status}, {@code activeRequestId}, and {@code reservationOwner}
 * are guarded by this canonical {@code Player} instance's monitor so that
 * concurrent workers across role queues share one source of truth.
 */
public class Player {
    private final String id;
    private final Role primaryRole;
    private final Role secondaryRole;
    private final int mmr;

    private PlayerStatus status;
    private String activeRequestId;
    private String reservationOwner;

    /** Creates a single-role player with no secondary role. */
    public Player(String id, Role primaryRole, int mmr) {
        this(id, primaryRole, null, mmr);
    }

    /**
     * Creates a player with a required {@code primaryRole} and an optional
     * distinct {@code secondaryRole}.
     */
    public Player(String id, Role primaryRole, Role secondaryRole, int mmr) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Player id must not be blank");
        }
        if (primaryRole == null) {
            throw new IllegalArgumentException("Primary role must not be null");
        }
        if (secondaryRole != null && secondaryRole == primaryRole) {
            throw new IllegalArgumentException("Secondary role must be distinct from primary role: " + primaryRole);
        }
        if (mmr < 0) {
            throw new IllegalArgumentException("MMR must be non-negative: " + mmr);
        }
        this.id = id;
        this.primaryRole = primaryRole;
        this.secondaryRole = secondaryRole;
        this.mmr = mmr;
        this.status = PlayerStatus.IDLE;
        this.activeRequestId = null;
        this.reservationOwner = null;
    }

    public String getId() {
        return id;
    }

    public Role getPrimaryRole() {
        return primaryRole;
    }

    /** Returns the optional distinct secondary role, if configured. */
    public Optional<Role> getSecondaryRole() {
        return Optional.ofNullable(secondaryRole);
    }

    /** Returns the player's primary role (compatibility alias). */
    public Role getPreferredRole() {
        return primaryRole;
    }

    /** Returns an immutable list of the player's distinct eligible roles (primary first). */
    public List<Role> getEligibleRoles() {
        return secondaryRole == null ? List.of(primaryRole) : List.of(primaryRole, secondaryRole);
    }

    /** Returns {@code true} if {@code role} matches the primary or secondary preference. */
    public boolean supportsRole(Role role) {
        return role != null && (role == primaryRole || role == secondaryRole);
    }

    /** Actual numerical skill rating; never modified during matchmaking. */
    public int getMmr() {
        return mmr;
    }

    public synchronized PlayerStatus getStatus() {
        return status;
    }

    public synchronized String getActiveRequestId() {
        return activeRequestId;
    }

    public synchronized String getReservationOwner() {
        return reservationOwner;
    }

    /**
     * Direct status setter retained for compatibility during incremental migration.
     * Prefer the request- and owner-checked transition methods below.
     */
    public synchronized void setStatus(PlayerStatus status) {
        this.status = Objects.requireNonNull(status, "Player status must not be null");
        if (!status.isActive()) {
            this.activeRequestId = null;
            this.reservationOwner = null;
        } else if (status == PlayerStatus.QUEUED) {
            this.reservationOwner = null;
        }
    }

    /**
     * Transitions {@code IDLE} or {@code CANCELLED} to {@code QUEUED} for a new {@code requestId}.
     *
     * @return {@code true} if the player had no active request and was transitioned to {@code QUEUED}
     */
    public synchronized boolean markQueued(String requestId) {
        validateToken(requestId, "requestId");
        if (status != PlayerStatus.IDLE && status != PlayerStatus.CANCELLED) {
            return false;
        }
        this.status = PlayerStatus.QUEUED;
        this.activeRequestId = requestId;
        this.reservationOwner = null;
        return true;
    }

    /**
     * Atomically reserves this player for {@code attemptId} if and only if the player
     * is currently {@code QUEUED} with the exact expected {@code requestId}.
     */
    public synchronized boolean tryReserve(String requestId, String attemptId) {
        validateToken(requestId, "requestId");
        validateToken(attemptId, "attemptId");
        if (status != PlayerStatus.QUEUED || !requestId.equals(activeRequestId)) {
            return false;
        }
        this.status = PlayerStatus.RESERVED;
        this.reservationOwner = attemptId;
        return true;
    }

    /**
     * Checks whether this player can be reserved for {@code requestId} without mutating state.
     * Intended to be called while holding this player's monitor during two-phase group reservation.
     */
    public synchronized boolean isReservable(String requestId) {
        return requestId != null
                && status == PlayerStatus.QUEUED
                && requestId.equals(activeRequestId)
                && reservationOwner == null;
    }

    /**
     * Checks whether this player is currently in {@code expectedStatus} for {@code requestId}
     * and owned by {@code attemptId}.
     */
    public synchronized boolean isOwnedBy(String requestId, String attemptId, PlayerStatus expectedStatus) {
        return requestId != null
                && attemptId != null
                && expectedStatus != null
                && status == expectedStatus
                && requestId.equals(activeRequestId)
                && attemptId.equals(reservationOwner);
    }

    /**
     * Releases a {@code RESERVED} reservation owned by {@code attemptId} for {@code requestId},
     * restoring {@code QUEUED} status (preserving the active request and original priority).
     */
    public synchronized boolean releaseReservation(String requestId, String attemptId) {
        if (!isOwnedBy(requestId, attemptId, PlayerStatus.RESERVED)) {
            return false;
        }
        this.status = PlayerStatus.QUEUED;
        this.reservationOwner = null;
        return true;
    }

    /**
     * Transitions {@code RESERVED} to {@code INVITED} if owned by {@code attemptId} for {@code requestId}.
     */
    public synchronized boolean markInvited(String requestId, String attemptId) {
        if (!isOwnedBy(requestId, attemptId, PlayerStatus.RESERVED)) {
            return false;
        }
        this.status = PlayerStatus.INVITED;
        return true;
    }

    /**
     * Transitions {@code INVITED} back to {@code QUEUED} after replacement failure,
     * keeping {@code activeRequestId} intact so original arrival priority is preserved.
     */
    public synchronized boolean requeueFromInvited(String requestId, String attemptId) {
        if (!isOwnedBy(requestId, attemptId, PlayerStatus.INVITED)) {
            return false;
        }
        this.status = PlayerStatus.QUEUED;
        this.reservationOwner = null;
        return true;
    }

    /**
     * Transitions {@code INVITED} (or {@code RESERVED} when acceptance is disabled) to {@code MATCHED}
     * if owned by {@code attemptId} for {@code requestId}.
     */
    public synchronized boolean markMatched(String requestId, String attemptId) {
        if (!isOwnedBy(requestId, attemptId, PlayerStatus.INVITED)
                && !isOwnedBy(requestId, attemptId, PlayerStatus.RESERVED)) {
            return false;
        }
        this.status = PlayerStatus.MATCHED;
        this.activeRequestId = null;
        this.reservationOwner = null;
        return true;
    }

    /**
     * Transitions an {@code INVITED} player to {@code CANCELLED} on decline or invitation timeout.
     */
    public synchronized boolean markDeclined(String requestId, String attemptId) {
        if (!isOwnedBy(requestId, attemptId, PlayerStatus.INVITED)) {
            return false;
        }
        this.status = PlayerStatus.CANCELLED;
        this.activeRequestId = null;
        this.reservationOwner = null;
        return true;
    }

    /**
     * Cancels an active request while {@code QUEUED} or {@code RESERVED} (before invitation).
     * {@code INVITED} players cannot be cancelled via queue cancellation.
     *
     * @return {@code true} if the player was {@code QUEUED} or {@code RESERVED} with {@code expectedRequestId}
     *         and transitioned to {@code CANCELLED}
     */
    public synchronized boolean cancelBeforeInvite(String expectedRequestId) {
        if (expectedRequestId == null || !expectedRequestId.equals(activeRequestId)) {
            return false;
        }
        if (status != PlayerStatus.QUEUED && status != PlayerStatus.RESERVED) {
            return false;
        }
        this.status = PlayerStatus.CANCELLED;
        this.activeRequestId = null;
        this.reservationOwner = null;
        return true;
    }

    private static void validateToken(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Player other)) return false;
        return id.equals(other.id);
    }

    @Override
    public int hashCode() {
        return id.hashCode();
    }

    @Override
    public String toString() {
        synchronized (this) {
            return String.format(
                    "Player{id='%s', primary=%s, secondary=%s, mmr=%d, status=%s}",
                    id, primaryRole, secondaryRole, mmr, status);
        }
    }
}
