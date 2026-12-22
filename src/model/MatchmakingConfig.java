package model;

/**
 * Immutable configuration parameters for the matchmaking simulation.
 */
public final class MatchmakingConfig {
    private final int initialMmrSpread;
    private final int spreadStep;
    private final int spreadStepIntervalSec;
    private final int maxMmrSpread;
    private final boolean dynamicToleranceEnabled;
    private final boolean scarcityBonusEnabled;
    private final int workerCount;
    private final long randomSeed;
    private final double acceptProbability;
    private final long acceptTimeoutMs;
    private final int maxReplacementRetries;

    public MatchmakingConfig(
            int initialMmrSpread,
            int spreadStep,
            int spreadStepIntervalSec,
            int maxMmrSpread,
            boolean dynamicToleranceEnabled,
            boolean scarcityBonusEnabled,
            int workerCount,
            long randomSeed,
            double acceptProbability,
            long acceptTimeoutMs,
            int maxReplacementRetries) {
        if (initialMmrSpread < 0) {
            throw new IllegalArgumentException("initialMmrSpread must be >= 0");
        }
        if (spreadStep < 0) {
            throw new IllegalArgumentException("spreadStep must be >= 0");
        }
        if (spreadStepIntervalSec <= 0) {
            throw new IllegalArgumentException("spreadStepIntervalSec must be > 0");
        }
        if (maxMmrSpread < initialMmrSpread) {
            throw new IllegalArgumentException("maxMmrSpread must be >= initialMmrSpread");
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
        if (maxReplacementRetries < 0) {
            throw new IllegalArgumentException("maxReplacementRetries must be >= 0");
        }
        this.initialMmrSpread = initialMmrSpread;
        this.spreadStep = spreadStep;
        this.spreadStepIntervalSec = spreadStepIntervalSec;
        this.maxMmrSpread = maxMmrSpread;
        this.dynamicToleranceEnabled = dynamicToleranceEnabled;
        this.scarcityBonusEnabled = scarcityBonusEnabled;
        this.workerCount = workerCount;
        this.randomSeed = randomSeed;
        this.acceptProbability = acceptProbability;
        this.acceptTimeoutMs = acceptTimeoutMs;
        this.maxReplacementRetries = maxReplacementRetries;
    }

    /** Proposed default configuration from README Section 3.2. */
    public static MatchmakingConfig defaults() {
        return new MatchmakingConfig(
                200,
                50,
                15,
                400,
                true,
                false,
                2,
                42L,
                0.85,
                3000L,
                2);
    }

    /** Returns a copy with dynamic tolerance toggled (handy for T-12 policy comparisons). */
    public MatchmakingConfig withDynamicTolerance(boolean enabled) {
        return new MatchmakingConfig(
                initialMmrSpread,
                spreadStep,
                spreadStepIntervalSec,
                maxMmrSpread,
                enabled,
                scarcityBonusEnabled,
                workerCount,
                randomSeed,
                acceptProbability,
                acceptTimeoutMs,
                maxReplacementRetries);
    }

    /**
     * Computes the permitted MMR spread for a candidate that has waited {@code waitSeconds}.
     */
    public int allowedSpreadForWaitSeconds(long waitSeconds) {
        if (!dynamicToleranceEnabled || waitSeconds <= 0) {
            return initialMmrSpread;
        }
        long steps = waitSeconds / spreadStepIntervalSec;
        long widened = initialMmrSpread + (steps * spreadStep);
        return (int) Math.min(maxMmrSpread, widened);
    }

    public int getInitialMmrSpread() {
        return initialMmrSpread;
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

    public int getMaxReplacementRetries() {
        return maxReplacementRetries;
    }
}
