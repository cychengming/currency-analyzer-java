package com.currencyanalyzer.alerts;

import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Locale;

/**
 * Trigger recurrence policy for a user alert rule.
 */
public enum AlertFrequency {
    ONCE("ONCE"),
    RECURRING("RECURRING");

    private final String wireValue;

    AlertFrequency(String wireValue) {
        this.wireValue = wireValue;
    }

    @JsonValue
    public String wireValue() {
        return wireValue;
    }

    public static AlertFrequency fromValueOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return ONCE;
        }
        return fromValue(raw);
    }

    public static AlertFrequency fromValue(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Unsupported frequency: ");
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "ONCE" -> ONCE;
            case "RECURRING" -> RECURRING;
            default -> throw new IllegalArgumentException("Unsupported frequency: " + normalized);
        };
    }
}
