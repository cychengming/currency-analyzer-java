package com.currencyanalyzer.trade;

import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Locale;

/**
 * Directional exposure of a trade journal entry.
 */
public enum TradeSide {
    LONG("long"),
    SHORT("short");

    private final String wireValue;

    TradeSide(String wireValue) {
        this.wireValue = wireValue;
    }

    @JsonValue
    public String wireValue() {
        return wireValue;
    }

    public static TradeSide fromValue(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("side must be 'long' or 'short'");
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "long" -> LONG;
            case "short" -> SHORT;
            default -> throw new IllegalArgumentException("side must be 'long' or 'short'");
        };
    }
}
