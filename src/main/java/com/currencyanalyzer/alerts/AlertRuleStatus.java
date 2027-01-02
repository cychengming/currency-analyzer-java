package com.currencyanalyzer.alerts;

import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Locale;

/**
 * Lifecycle state of a user alert rule.
 */
public enum AlertRuleStatus {
    ARMED("ARMED"),
    TRIGGERED("TRIGGERED"),
    PAUSED("PAUSED");

    private final String wireValue;

    AlertRuleStatus(String wireValue) {
        this.wireValue = wireValue;
    }

    @JsonValue
    public String wireValue() {
        return wireValue;
    }

    public boolean isEditable() {
        return this == ARMED || this == PAUSED;
    }

    public static AlertRuleStatus fromValue(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Unsupported status: ");
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "ARMED" -> ARMED;
            case "TRIGGERED" -> TRIGGERED;
            case "PAUSED" -> PAUSED;
            default -> throw new IllegalArgumentException("Unsupported status: " + normalized);
        };
    }

    public static AlertRuleStatus fromEditableValue(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("status must be ARMED or PAUSED");
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "ARMED" -> ARMED;
            case "PAUSED" -> PAUSED;
            default -> throw new IllegalArgumentException("status must be ARMED or PAUSED");
        };
    }
}
