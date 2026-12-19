package model;

/**
 * Playable roles in the 5v5 MOBA matchmaking format.
 */
public enum Role {
    TOP,
    JUNGLE,
    MID,
    ADC,
    SUPPORT;

    /** Total number of distinct roles required per team. */
    public static final int COUNT = values().length;
}
