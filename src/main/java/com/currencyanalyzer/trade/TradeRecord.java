package com.currencyanalyzer.trade;

import java.time.Instant;
import java.util.Objects;

/**
 * Persisted paper trade journal entry owned by a user.
 */
public record TradeRecord(
    long id,
    String username,
    String pair,
    TradeSide side,
    TradeStatus status,
    Double entryPrice,
    Double stopPrice,
    Double closePrice,
    Double quantity,
    Double riskAmountUsd,
    Double riskPctOfEquity,
    Double atr,
    Double sigma,
    String entryReason,
    String closeReason,
    String notes,
    Instant openedAt,
    Instant closedAt,
    Instant createdAt,
    Instant updatedAt
) {
    public TradeRecord {
        Objects.requireNonNull(side, "side must not be null");
        Objects.requireNonNull(status, "status must not be null");
    }

    public boolean isOpen() {
        return status == TradeStatus.OPEN;
    }

    public boolean isClosed() {
        return status == TradeStatus.CLOSED;
    }

    public boolean isShort() {
        return side == TradeSide.SHORT;
    }
}
