package com.currencyanalyzer.alerts;

/**
 * Legacy global per-pair monitoring preference configuration.
 */
public record AlertPreference(
    String pair,
    boolean enabled,
    String alertType,
    Double customThreshold,
    Integer customPeriod,
    boolean enableTrendConsistency,
    int lookbackYears,
    Double priceHigh,
    Double priceLow,
    String triggerType,
    String volatilityType,
    int maShortPeriod,
    int maLongPeriod,
    String signalType
) {
}
