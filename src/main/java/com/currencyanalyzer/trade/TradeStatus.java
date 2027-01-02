package com.currencyanalyzer.trade;

import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Locale;

/**
 * Lifecycle state of a trade journal entry.
 */
public enum TradeStatus {
    OPEN("open"),
    CLOSED("closed");

    private final String wireValue;

    TradeStatus(String wireValue) {
        this.wireValue = wireValue;
    }

    @JsonValue
    public String wireValue() {
        return wireValue;
    }

    public static TradeStatus fromValue(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("status must be 'open' or 'closed'");
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "open" -> OPEN;
            case "closed" -> CLOSED;
            default -> throw new IllegalArgumentException("status must be 'open' or 'closed'");
        };
    }
}
