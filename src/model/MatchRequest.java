package model;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Represents a single matchmaking request submitted by a player.
 * Carries a monotonic {@code arrivalSeq} for deterministic FIFO tie-breaking.
 */
public final class MatchRequest {
    private final String requestId;
    private final Player player;
    private final long arrivalSeq;
    private final Instant enqueuedAt;

    public MatchRequest(String requestId, Player player, long arrivalSeq, Instant enqueuedAt) {
        if (requestId == null || requestId.isBlank()) {
            throw new IllegalArgumentException("Request id must not be blank");
        }
        if (arrivalSeq < 0) {
            throw new IllegalArgumentException("Arrival sequence must be non-negative: " + arrivalSeq);
        }
        this.requestId = requestId;
        this.player = Objects.requireNonNull(player, "Player must not be null");
        this.arrivalSeq = arrivalSeq;
        this.enqueuedAt = Objects.requireNonNull(enqueuedAt, "enqueuedAt must not be null");
    }

    public String getRequestId() {
        return requestId;
    }

    public Player getPlayer() {
        return player;
    }

    public String getPlayerId() {
        return player.getId();
    }

    public Role getRole() {
        return player.getPreferredRole();
    }

    public int getMmr() {
        return player.getMmr();
    }

    public long getArrivalSeq() {
        return arrivalSeq;
    }

    public Instant getEnqueuedAt() {
        return enqueuedAt;
    }

    /**
     * Computes how long this request has been waiting relative to {@code now}.
     */
    public Duration waitingDuration(Instant now) {
        Objects.requireNonNull(now, "now must not be null");
        Duration duration = Duration.between(enqueuedAt, now);
        return duration.isNegative() ? Duration.ZERO : duration;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof MatchRequest other)) return false;
        return requestId.equals(other.requestId);
    }

    @Override
    public int hashCode() {
        return requestId.hashCode();
    }

    @Override
    public String toString() {
        return String.format("MatchRequest{id='%s', player='%s', role=%s, mmr=%d, seq=%d}",
                requestId, player.getId(), getRole(), getMmr(), arrivalSeq);
    }
}
