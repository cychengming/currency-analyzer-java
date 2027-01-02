package com.currencyanalyzer.alerts;

import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Locale;

/**
 * Evaluation trigger condition for a user-configured alert rule.
 */
public enum AlertConditionType {
    CROSS_ABOVE("cross_above"),
    CROSS_BELOW("cross_below"),
    PCT_MOVE("pct_move"),
    MA_CROSSOVER("ma_crossover");

    private final String wireValue;

    AlertConditionType(String wireValue) {
        this.wireValue = wireValue;
    }

    @JsonValue
    public String wireValue() {
        return wireValue;
    }

    public boolean isPriceCrossing() {
        return this == CROSS_ABOVE || this == CROSS_BELOW;
    }

    public static AlertConditionType fromValue(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("condition_type is required");
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "cross_above" -> CROSS_ABOVE;
            case "cross_below" -> CROSS_BELOW;
            case "pct_move" -> PCT_MOVE;
            case "ma_crossover" -> MA_CROSSOVER;
            default -> throw new IllegalArgumentException("Unsupported condition_type: " + normalized);
        };
    }
}
