package com.currencyanalyzer.marketdata;

import java.util.Map;

/**
 * Called only when a live-rate fetch stores a new snapshot. Cache hits do not publish.
 */
public interface LiveRatePublisher {

    void publishFresh(long generation, Map<String, LiveRate> snapshot);

    default void updateStreamSource(boolean tiingoActive) {
    }
}
