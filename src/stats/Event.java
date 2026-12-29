package stats;

import java.time.Instant;
import java.util.Objects;

public final class Event {

    private final Instant timestamp;
    private final EventType type;
    private final String playerId;
    private final String matchId;
    private final String message;

    public Event(Instant timestamp, EventType type,
                 String playerId, String matchId,
                 String message) {

        this.timestamp = Objects.requireNonNull(timestamp);
        this.type = Objects.requireNonNull(type);
        this.playerId = playerId;
        this.matchId = matchId;
        this.message = message;
    }

    public Instant getTimestamp() {
        return timestamp;
    }

    public EventType getType() {
        return type;
    }

    public String getPlayerId() {
        return playerId;
    }

    public String getMatchId() {
        return matchId;
    }

    public String getMessage() {
        return message;
    }

    @Override
    public String toString() {
        return timestamp + " | " + type
                + " | Player: " + playerId
                + " | Match: " + matchId
                + " | " + message;
    }
}