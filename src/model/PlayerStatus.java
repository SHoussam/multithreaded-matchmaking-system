package model;

/**
 * Lifecycle states of a player in the matchmaking simulation.
 */
public enum PlayerStatus {
    IDLE,
    QUEUED,
    INVITED,
    MATCHED,
    CANCELLED;

    /**
     * Returns true if the player currently holds an active matchmaking slot
     * and must not be allowed to enqueue a second request.
     */
    public boolean isActive() {
        return this == QUEUED || this == INVITED;
    }
}
