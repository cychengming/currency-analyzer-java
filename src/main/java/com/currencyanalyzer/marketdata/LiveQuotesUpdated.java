package com.currencyanalyzer.marketdata;

import java.util.Map;
import java.util.Set;

/**
 * A live quote board changed. The socket push happens separately; this event
 * is only the in-process signal for alert evaluation.
 */
public record LiveQuotesUpdated(long generation, Map<String, LiveRate> rates, Set<String> changedPairs) {
}
