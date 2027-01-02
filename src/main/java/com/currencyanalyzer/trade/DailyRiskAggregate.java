package com.currencyanalyzer.trade;

/**
 * Aggregated USD risk and count for a user's open or daily trades.
 */
public record DailyRiskAggregate(double totalRiskUsd, int tradeCount) {
}
