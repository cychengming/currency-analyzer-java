package com.currencyanalyzer.marketdata;

/**
 * Day-move math for a streamed mid. The change columns stay relative to the previous close,
 * not the previous tick. A missing close leaves change at zero until a baseline arrives.
 */
final class LiveQuoteMath {

    private LiveQuoteMath() {
    }

    static int decimalsForPair(String pair) {
        if (pair != null) {
            if (pair.endsWith("/JPY")) {
                return 3;
            }
            if ("GOLD/USD".equals(pair)) {
                return 2;
            }
            if ("SILVER/USD".equals(pair)) {
                return 3;
            }
        }
        return 5;
    }

    static LiveRate fromClose(double rate, Double previousClose) {
        return fromClose(null, rate, previousClose);
    }

    static LiveRate fromClose(String pair, double rate, Double previousClose) {
        int decimals = decimalsForPair(pair);
        double rounded = round(rate, decimals);
        if (!Double.isFinite(rounded)) {
            return new LiveRate(0, 0, 0);
        }
        if (previousClose == null || !Double.isFinite(previousClose) || previousClose <= 0) {
            return new LiveRate(rounded, 0, 0);
        }
        double change = round(rounded - previousClose, decimals);
        double percent = round2(change / previousClose * 100.0);
        return new LiveRate(rounded, change, percent);
    }

    static double previousCloseOf(LiveRate rate) {
        if (rate == null || !Double.isFinite(rate.rate()) || !Double.isFinite(rate.change())) {
            return Double.NaN;
        }
        return rate.rate() - rate.change();
    }

    private static double round(double value, int decimals) {
        double scale = Math.pow(10.0, decimals);
        return Math.round(value * scale) / scale;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
