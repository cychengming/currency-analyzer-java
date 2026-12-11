package com.currencyanalyzer.marketdata;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Latest quote for each pair, plus the previous close used for the day-move columns.
 */
final class LiveQuoteBook {

    private final Object lock = new Object();
    private final Map<String, LiveRate> rates = new LinkedHashMap<>();
    private final Map<String, Double> previousClose = new LinkedHashMap<>();

    Map<String, LiveRate> snapshot() {
        synchronized (lock) {
            return Map.copyOf(rates);
        }
    }

    Set<String> applyMid(String pair, double mid) {
        synchronized (lock) {
            if (pair == null || pair.isBlank() || !Double.isFinite(mid) || mid <= 0) {
                return Set.of();
            }
            LiveRate next = LiveQuoteMath.fromClose(mid, previousClose.get(pair));
            if (next.equals(rates.get(pair))) {
                return Set.of();
            }
            rates.put(pair, next);
            return Set.of(pair);
        }
    }

    /**
     * @param overwriteFx when false, a pair that already has a streamed mid keeps that mid
     *                    and only adopts the polled previous close
     */
    Set<String> applyPolled(Map<String, LiveRate> incoming, boolean overwriteFx) {
        if (incoming == null || incoming.isEmpty()) {
            return Set.of();
        }
        synchronized (lock) {
            Set<String> changed = new LinkedHashSet<>();
            for (Map.Entry<String, LiveRate> entry : incoming.entrySet()) {
                String pair = entry.getKey();
                LiveRate polled = entry.getValue();
                if (!isFinite(polled)) {
                    continue;
                }
                double close = LiveQuoteMath.previousCloseOf(polled);
                if (Double.isFinite(close) && close > 0) {
                    previousClose.put(pair, close);
                }
                LiveRate current = rates.get(pair);
                boolean keepStreamedMid = !overwriteFx
                    && TiingoFxMessages.isFxPair(pair)
                    && current != null;
                LiveRate next = keepStreamedMid
                    ? LiveQuoteMath.fromClose(current.rate(), previousClose.get(pair))
                    : polled;
                if (!next.equals(current)) {
                    rates.put(pair, next);
                    changed.add(pair);
                }
            }
            return Set.copyOf(changed);
        }
    }

    private static boolean isFinite(LiveRate rate) {
        return rate != null
            && Double.isFinite(rate.rate())
            && Double.isFinite(rate.change())
            && Double.isFinite(rate.changePercent());
    }
}
