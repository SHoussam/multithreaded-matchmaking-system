package model;

import java.time.Instant;
import java.util.Objects;

/**
 * Represents a finalized 5v5 match formed by the matchmaking engine.
 */
public final class Match {
    private final String matchId;
    private final Team teamBlue;
    private final Team teamRed;
    private final Instant createdAt;
    private final int mmrSpread;
    private final int teamMmrDiff;
    private final double avgWaitTimeMillis;

    public Match(
            String matchId,
            Team teamBlue,
            Team teamRed,
            Instant createdAt,
            int mmrSpread,
            int teamMmrDiff,
            double avgWaitTimeMillis) {
        if (matchId == null || matchId.isBlank()) {
            throw new IllegalArgumentException("Match id must not be blank");
        }
        this.matchId = matchId;
        this.teamBlue = Objects.requireNonNull(teamBlue, "Blue team must not be null");
        this.teamRed = Objects.requireNonNull(teamRed, "Red team must not be null");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
        this.mmrSpread = mmrSpread;
        this.teamMmrDiff = teamMmrDiff;
        this.avgWaitTimeMillis = avgWaitTimeMillis;
    }

    public String getMatchId() {
        return matchId;
    }

    public Team getTeamBlue() {
        return teamBlue;
    }

    public Team getTeamRed() {
        return teamRed;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public int getMmrSpread() {
        return mmrSpread;
    }

    public int getTeamMmrDiff() {
        return teamMmrDiff;
    }

    public double getAvgWaitTimeMillis() {
        return avgWaitTimeMillis;
    }

    @Override
    public String toString() {
        return String.format(
                "Match{id='%s', blueMmr=%d, redMmr=%d, diff=%d, spread=%d, avgWaitMs=%.1f}",
                matchId, teamBlue.totalMmr(), teamRed.totalMmr(), teamMmrDiff, mmrSpread, avgWaitTimeMillis);
    }
}
