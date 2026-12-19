package model;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * Represents one 5-player team containing exactly one player per {@link Role}.
 */
public final class Team {
    public enum Side {
        BLUE,
        RED
    }

    private final Side side;
    private final Map<Role, Player> roster;

    public Team(Side side, Map<Role, Player> roster) {
        this.side = Objects.requireNonNull(side, "Team side must not be null");
        Objects.requireNonNull(roster, "Roster must not be null");
        if (roster.size() != Role.COUNT) {
            throw new IllegalArgumentException(
                    "Team must contain exactly " + Role.COUNT + " players, got " + roster.size());
        }
        EnumMap<Role, Player> copy = new EnumMap<>(Role.class);
        for (Role role : Role.values()) {
            Player player = roster.get(role);
            if (player == null) {
                throw new IllegalArgumentException("Team is missing role: " + role);
            }
            copy.put(role, player);
        }
        this.roster = Collections.unmodifiableMap(copy);
    }

    public Side getSide() {
        return side;
    }

    public Map<Role, Player> getRoster() {
        return roster;
    }

    public Player getPlayer(Role role) {
        return roster.get(Objects.requireNonNull(role, "Role must not be null"));
    }

    /** Sum of MMR across all 5 players using Stream reduction. */
    public int totalMmr() {
        return roster.values().stream()
                .mapToInt(Player::getMmr)
                .sum();
    }

    /** Average MMR across all 5 players. */
    public double averageMmr() {
        return roster.values().stream()
                .mapToInt(Player::getMmr)
                .average()
                .orElse(0.0);
    }

    @Override
    public String toString() {
        return String.format("Team{side=%s, totalMmr=%d, avgMmr=%.1f, roster=%s}",
                side, totalMmr(), averageMmr(), roster);
    }
}
