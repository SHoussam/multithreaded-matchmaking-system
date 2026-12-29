package model;

/**
 * Immutable configuration parameters for the matchmaking simulation (README v2.0 Sections 2.1 & 3.2).
 */
public final class MatchmakingConfig {
    private final int initialMmrSpread;
    private final int initialToleranceWaitSec;
    private final int spreadStep;
    private final int spreadStepIntervalSec;
    private final int maxMmrSpread;
    private final double matchmakingTimeScale;
    private final boolean dynamicToleranceEnabled;
    private final boolean scarcityBonusEnabled;
    private final int workerCount;
    private final long randomSeed;
    private final double acceptProbability;
    private final long acceptTimeoutMs;
    private final long replacementTimeoutMs;

    public MatchmakingConfig(
            int initialMmrSpread,
            int initialToleranceWaitSec,
            int spreadStep,
            int spreadStepIntervalSec,
            int maxMmrSpread,
            double matchmakingTimeScale,
            boolean dynamicToleranceEnabled,
            boolean scarcityBonusEnabled,
            int workerCount,
            long randomSeed,
            double acceptProbability,
            long acceptTimeoutMs,
            long replacementTimeoutMs) {
        if (initialMmrSpread < 0) {
            throw new IllegalArgumentException("initialMmrSpread must be >= 0");
        }
        if (initialToleranceWaitSec < 0) {
            throw new IllegalArgumentException("initialToleranceWaitSec must be >= 0");
        }
        if (spreadStep <= 0) {
            throw new IllegalArgumentException("spreadStep must be > 0");
        }
        if (spreadStepIntervalSec <= 0) {
            throw new IllegalArgumentException("spreadStepIntervalSec must be > 0");
        }
        if (maxMmrSpread < initialMmrSpread) {
            throw new IllegalArgumentException("maxMmrSpread must be >= initialMmrSpread");
        }
        if (!(matchmakingTimeScale > 0.0) || Double.isInfinite(matchmakingTimeScale)) {
            throw new IllegalArgumentException("matchmakingTimeScale must be finite and > 0");
        }
        if (workerCount <= 0) {
            throw new IllegalArgumentException("workerCount must be > 0");
        }
        if (acceptProbability < 0.0 || acceptProbability > 1.0) {
            throw new IllegalArgumentException("acceptProbability must be in [0.0, 1.0]");
        }
        if (acceptTimeoutMs < 0) {
            throw new IllegalArgumentException("acceptTimeoutMs must be >= 0");
        }
        if (replacementTimeoutMs < 0) {
            throw new IllegalArgumentException("replacementTimeoutMs must be >= 0");
        }
        this.initialMmrSpread = initialMmrSpread;
        this.initialToleranceWaitSec = initialToleranceWaitSec;
        this.spreadStep = spreadStep;
        this.spreadStepIntervalSec = spreadStepIntervalSec;
        this.maxMmrSpread = maxMmrSpread;
        this.matchmakingTimeScale = matchmakingTimeScale;
        this.dynamicToleranceEnabled = dynamicToleranceEnabled;
        this.scarcityBonusEnabled = scarcityBonusEnabled;
        this.workerCount = workerCount;
        this.randomSeed = randomSeed;
        this.acceptProbability = acceptProbability;
        this.acceptTimeoutMs = acceptTimeoutMs;
        this.replacementTimeoutMs = replacementTimeoutMs;
    }

    /** Default configuration from README v2.0 Section 3.2. */
    public static MatchmakingConfig defaults() {
        return new MatchmakingConfig(
                200,
                900,
                50,
                300,
                400,
                60.0,
                true,
                false,
                2,
                42L,
                0.85,
                3000L,
                10000L);
    }

    /** Returns a copy with dynamic tolerance toggled (handy for T-12 policy comparisons). */
    public MatchmakingConfig withDynamicTolerance(boolean enabled) {
        return new MatchmakingConfig(
                initialMmrSpread,
                initialToleranceWaitSec,
                spreadStep,
                spreadStepIntervalSec,
                maxMmrSpread,
                matchmakingTimeScale,
                enabled,
                scarcityBonusEnabled,
                workerCount,
                randomSeed,
                acceptProbability,
                acceptTimeoutMs,
                replacementTimeoutMs);
    }

    /** Returns a copy with a different simulated matchmaking clock scale. */
    public MatchmakingConfig withMatchmakingTimeScale(double timeScale) {
        return new MatchmakingConfig(
                initialMmrSpread,
                initialToleranceWaitSec,
                spreadStep,
                spreadStepIntervalSec,
                maxMmrSpread,
                timeScale,
                dynamicToleranceEnabled,
                scarcityBonusEnabled,
                workerCount,
                randomSeed,
                acceptProbability,
                acceptTimeoutMs,
                replacementTimeoutMs);
    }

    /**
     * Computes the permitted downward tolerance / group MMR spread for an anchor that
     * has waited {@code waitSeconds} simulated seconds (README v2.0 Section 3.2):
     * <pre>
     * if (!dynamicToleranceEnabled || waitSeconds < initialToleranceWaitSec) expansions = 0
     * else expansions = 1 + floor((waitSeconds - initialToleranceWaitSec) / spreadStepIntervalSec)
     * allowedSpread = min(maxMmrSpread, initialMmrSpread + expansions * spreadStep)
     * </pre>
     */
    public int allowedSpreadForWaitSeconds(long waitSeconds) {
        if (!dynamicToleranceEnabled || waitSeconds < initialToleranceWaitSec) {
            return initialMmrSpread;
        }
        long expansions = 1L + ((waitSeconds - initialToleranceWaitSec) / spreadStepIntervalSec);
        long widened = initialMmrSpread + (expansions * spreadStep);
        return (int) Math.min(maxMmrSpread, widened);
    }

    /** Lower candidate MMR bound for an anchor after {@code waitSeconds} simulated seconds. */
    public int candidateMinMmr(int anchorActualMmr, long waitSeconds) {
        return anchorActualMmr - allowedSpreadForWaitSeconds(waitSeconds);
    }

    /** Upper candidate MMR bound for an anchor (remains fixed at {@code +initialMmrSpread}). */
    public int candidateMaxMmr(int anchorActualMmr) {
        return anchorActualMmr + initialMmrSpread;
    }

    public int getInitialMmrSpread() {
        return initialMmrSpread;
    }

    public int getInitialToleranceWaitSec() {
        return initialToleranceWaitSec;
    }

    public int getSpreadStep() {
        return spreadStep;
    }

    public int getSpreadStepIntervalSec() {
        return spreadStepIntervalSec;
    }

    public int getMaxMmrSpread() {
        return maxMmrSpread;
    }

    public double getMatchmakingTimeScale() {
        return matchmakingTimeScale;
    }

    public boolean isDynamicToleranceEnabled() {
        return dynamicToleranceEnabled;
    }

    public boolean isScarcityBonusEnabled() {
        return scarcityBonusEnabled;
    }

    public int getWorkerCount() {
        return workerCount;
    }

    public long getRandomSeed() {
        return randomSeed;
    }

    public double getAcceptProbability() {
        return acceptProbability;
    }

    public long getAcceptTimeoutMs() {
        return acceptTimeoutMs;
    }

    public long getReplacementTimeoutMs() {
        return replacementTimeoutMs;
    }
}
