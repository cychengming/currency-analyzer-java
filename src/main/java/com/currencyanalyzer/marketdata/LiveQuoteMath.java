package com.currencyanalyzer.marketdata;

/**
 * Day-move math for a streamed mid. The change columns stay relative to the previous close,
 * not the previous tick. A missing close leaves change at zero until a baseline arrives.
 */
final class LiveQuoteMath {

    private LiveQuoteMath() {
    }

    static LiveRate fromClose(double rate, Double previousClose) {
        double rounded = round4(rate);
        if (!Double.isFinite(rounded)) {
            return new LiveRate(0, 0, 0);
        }
        if (previousClose == null || !Double.isFinite(previousClose) || previousClose <= 0) {
            return new LiveRate(rounded, 0, 0);
        }
        double change = round4(rounded - previousClose);
        double percent = round2(change / previousClose * 100.0);
        return new LiveRate(rounded, change, percent);
    }

    static double previousCloseOf(LiveRate rate) {
        if (rate == null || !Double.isFinite(rate.rate()) || !Double.isFinite(rate.change())) {
            return Double.NaN;
        }
        return rate.rate() - rate.change();
    }

    private static double round4(double value) {
        return Math.round(value * 10_000.0) / 10_000.0;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
