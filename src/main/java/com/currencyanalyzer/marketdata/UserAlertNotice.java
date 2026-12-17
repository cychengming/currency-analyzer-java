package com.currencyanalyzer.marketdata;

/**
 * Alert fields that may be pushed to the owning user's open sockets.
 * Email addresses and other account fields stay off this payload.
 */
public record UserAlertNotice(
    long id,
    String pair,
    String alertType,
    double percentChange,
    double oldRate,
    double newRate,
    String timestamp
) {
}
