package model;

import java.util.Objects;

/**
 * Represents a simulated player participating in matchmaking.
 * <p>
 * Note on concurrency: state transitions for {@code status} should be performed
 * under the {@code MatchmakingQueue} lock to guarantee atomicity.
 */
public class Player {
    private final String id;
    private final Role preferredRole;
    private final int mmr;
    private PlayerStatus status;

    public Player(String id, Role preferredRole, int mmr) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Player id must not be blank");
        }
        if (preferredRole == null) {
            throw new IllegalArgumentException("Preferred role must not be null");
        }
        if (mmr < 0) {
            throw new IllegalArgumentException("MMR must be non-negative: " + mmr);
        }
        this.id = id;
        this.preferredRole = preferredRole;
        this.mmr = mmr;
        this.status = PlayerStatus.IDLE;
    }

    public String getId() {
        return id;
    }

    public Role getPreferredRole() {
        return preferredRole;
    }

    public int getMmr() {
        return mmr;
    }

    public PlayerStatus getStatus() {
        return status;
    }

    public void setStatus(PlayerStatus status) {
        this.status = Objects.requireNonNull(status, "Player status must not be null");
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
        return String.format("Player{id='%s', role=%s, mmr=%d, status=%s}",
                id, preferredRole, mmr, status);
    }
}
