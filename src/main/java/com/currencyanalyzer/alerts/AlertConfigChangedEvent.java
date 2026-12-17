package com.currencyanalyzer.alerts;

/**
 * Signals that monitoring settings, preferences, or user alert rules changed so
 * hot-path alert evaluation caches invalidate immediately.
 */
public record AlertConfigChangedEvent(String source) {
}
