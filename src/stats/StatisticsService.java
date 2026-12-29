package stats;

import java.util.*;
import java.util.stream.Collectors;

public final class StatisticsService {

    private final EventLog eventLog;

    public StatisticsService(EventLog eventLog) {
        this.eventLog = Objects.requireNonNull(eventLog);
    }

    public long countEvents(EventType type) {
        return eventLog.getEvents().stream()
                .filter(event -> event.getType() == type)
                .count();
    }

    public Map<EventType, Long> countByEventType() {
        return eventLog.getEvents().stream()
                .collect(Collectors.groupingBy(
                        Event::getType,
                        Collectors.counting()
                ));
    }

    public long countUniqueQueuedPlayers(
            List<QueuedPlayer> players) {

        return players.stream()
                .map(QueuedPlayer::playerId)
                .distinct()
                .count();
    }

    public Map<String, Long> countPlayersByRole(
            List<QueuedPlayer> players) {

        return players.stream()
                .flatMap(player -> player.eligibleRoles().stream()
                        .map(role -> Map.entry(role, player.playerId())))
                .distinct()
                .collect(Collectors.groupingBy(
                        Map.Entry::getKey,
                        Collectors.counting()
                ));
    }

    public LongSummaryStatistics waitingTimeStatistics(
            List<MatchMetrics> matches) {

        return matches.stream()
                .flatMap(match -> match.waitingTimesMs().stream())
                .mapToLong(Long::longValue)
                .summaryStatistics();
    }

    public IntSummaryStatistics mmrSpreadStatistics(
            List<MatchMetrics> matches) {

        return matches.stream()
                .mapToInt(MatchMetrics::mmrSpread)
                .summaryStatistics();
    }

    public DoubleSummaryStatistics teamBalanceStatistics(
            List<MatchMetrics> matches) {

        return matches.stream()
                .mapToDouble(MatchMetrics::teamBalanceDifference)
                .summaryStatistics();
    }

    public record QueuedPlayer(
            String playerId,
            Set<String> eligibleRoles) {

        public QueuedPlayer {
            eligibleRoles = Set.copyOf(eligibleRoles);
        }
    }

    public record MatchMetrics(
            String matchId,
            List<Long> waitingTimesMs,
            int mmrSpread,
            double teamBalanceDifference) {

        public MatchMetrics {
            waitingTimesMs = List.copyOf(waitingTimesMs);
        }
    }
}