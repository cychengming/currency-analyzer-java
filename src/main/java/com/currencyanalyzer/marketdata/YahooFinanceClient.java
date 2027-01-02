package com.currencyanalyzer.marketdata;

import com.currencyanalyzer.util.LogSanitizer;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.HttpStatusCodeException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Fetches live spot quotes and historical daily OHLC bars from Yahoo Finance chart endpoints
 * with shared HTTP 429 cooldown tracking and daily-change resolution.
 */
final class YahooFinanceClient {

    private static final Logger log = LoggerFactory.getLogger(YahooFinanceClient.class);

    private final MarketHttpClient httpClient;
    private final Clock clock;
    private final long rateLimitCooldownMs;
    private final AtomicLong cooldownUntilMillis = new AtomicLong(0L);
    private volatile MarketDataMetrics metrics = MarketDataMetrics.noop();

    YahooFinanceClient(MarketHttpClient httpClient, Clock clock, long rateLimitCooldownMs) {
        this.httpClient = httpClient;
        this.clock = clock;
        this.rateLimitCooldownMs = Math.max(0L, rateLimitCooldownMs);
    }

    void bindMetrics(MarketDataMetrics metrics) {
        this.metrics = metrics == null ? MarketDataMetrics.noop() : metrics;
    }

    boolean isRateLimited() {
        return rateLimitCooldownMs > 0L && clock.millis() < cooldownUntilMillis.get();
    }

    Map<String, LiveRate> fetchLiveRatesBySymbol(Map<String, String> symbols) {
        if (symbols.isEmpty()) {
            return Map.of();
        }
        Map<String, LiveRate> rates = new LinkedHashMap<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Map<String, Future<Optional<LiveRate>>> tasks = new LinkedHashMap<>();
            symbols.forEach((pair, symbol) ->
                tasks.put(pair, executor.submit(() -> fetchLiveRate(symbol))));

            tasks.forEach((pair, task) -> {
                String safePair = LogSanitizer.sanitize(pair);
                try {
                    task.get(15, TimeUnit.SECONDS).ifPresent(rate -> rates.put(pair, rate));
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    log.warn("Interrupted while fetching {}", safePair);
                } catch (ExecutionException | TimeoutException exception) {
                    log.warn(
                        "Unable to fetch Yahoo quote for {}: {}",
                        safePair,
                        LogSanitizer.sanitize(MarketHttpClient.rootMessage(exception))
                    );
                }
            });
        }
        return rates;
    }

    Optional<LiveRate> fetchLiveRate(String symbol) {
        if (isRateLimited()) {
            return Optional.empty();
        }
        try {
            JsonNode payload = httpClient.getJson(
                "https://query1.finance.yahoo.com/v8/finance/chart/{symbol}?range=5d&interval=1d",
                symbol
            );
            JsonNode result = payload.path("chart").path("result").path(0);
            if (!result.isObject()) {
                return Optional.empty();
            }

            JsonNode meta = result.path("meta");
            List<Double> closes = extractValidCloses(result);

            Double current = positiveNumber(meta.path("regularMarketPrice"));
            if (current == null) {
                if (closes.isEmpty()) {
                    return Optional.empty();
                }
                current = closes.getLast();
            }

            return Optional.of(resolveLiveRate(meta, closes, current));
        } catch (RuntimeException exception) {
            handleFailure("live", symbol, exception);
            return Optional.empty();
        }
    }

    List<OhlcBar> fetchOhlcHistory(String symbol, int days) {
        if (isRateLimited()) {
            return List.of();
        }
        String range = yahooRange(days);
        try {
            JsonNode payload = httpClient.getJson(
                "https://query1.finance.yahoo.com/v8/finance/chart/{symbol}?range={range}&interval=1d",
                symbol,
                range
            );
            JsonNode results = payload.path("chart").path("result");
            if (!results.isArray() || results.isEmpty()) {
                return List.of();
            }

            JsonNode result = results.get(0);
            JsonNode timestamps = result.path("timestamp");
            JsonNode quote = result.path("indicators").path("quote").path(0);
            JsonNode opens = quote.path("open");
            JsonNode highs = quote.path("high");
            JsonNode lows = quote.path("low");
            JsonNode closes = quote.path("close");
            JsonNode volumes = quote.path("volume");
            if (!timestamps.isArray() || !closes.isArray()) {
                return List.of();
            }

            Map<String, OhlcBar> byDate = new TreeMap<>();
            int count = Math.min(timestamps.size(), closes.size());
            for (int index = 0; index < count; index++) {
                JsonNode closeNode = closes.get(index);
                JsonNode timestamp = timestamps.get(index);
                Double close = positiveNumber(closeNode);
                if (close == null || !timestamp.canConvertToLong()) {
                    continue;
                }
                double open = positiveOrDefault(opens.path(index), close);
                double rawHigh = positiveOrDefault(highs.path(index), Math.max(open, close));
                double rawLow = positiveOrDefault(lows.path(index), Math.min(open, close));
                double high = Math.max(rawHigh, Math.max(open, close));
                double low = Math.min(rawLow, Math.min(open, close));
                double volume = nonNegativeOrZero(volumes.path(index));
                String date = Instant.ofEpochSecond(timestamp.asLong())
                    .atZone(ZoneOffset.UTC)
                    .toLocalDate()
                    .toString();
                byDate.put(date, new OhlcBar(date, open, high, low, close, volume));
            }
            return new ArrayList<>(byDate.values());
        } catch (RuntimeException exception) {
            handleFailure("history", symbol, exception);
            return List.of();
        }
    }

    private void handleFailure(String endpoint, String symbol, RuntimeException exception) {
        String safeEndpoint = LogSanitizer.sanitize(endpoint);
        String safeSymbol = LogSanitizer.sanitize(symbol);
        if (isTooManyRequests(exception) && rateLimitCooldownMs > 0L) {
            long now = clock.millis();
            long until = now + rateLimitCooldownMs;
            long previous = cooldownUntilMillis.getAndAccumulate(until, Math::max);
            metrics.recordYahooRateLimited(safeEndpoint);
            if (previous <= now) {
                log.warn(
                    "Yahoo Finance rate-limited ({}) for {}; pausing Yahoo requests for {} ms",
                    safeEndpoint,
                    safeSymbol,
                    rateLimitCooldownMs
                );
            } else {
                log.debug("Yahoo Finance rate-limited ({}) for {} during active cooldown", safeEndpoint, safeSymbol);
            }
            return;
        }
        log.warn(
            "Unable to fetch Yahoo {} for {}: {}",
            safeEndpoint,
            safeSymbol,
            LogSanitizer.sanitize(MarketHttpClient.rootMessage(exception))
        );
    }

    private static boolean isTooManyRequests(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof HttpStatusCodeException statusEx && statusEx.getStatusCode().value() == 429) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static LiveRate resolveLiveRate(JsonNode meta, List<Double> closes, double current) {
        Double fulldayChange = finiteNumber(meta.path("fulldayChange"));
        if (fulldayChange != null) {
            double change = fulldayChange;
            Double percent = resolvePercent(meta, current, change);
            return new LiveRate(MarketHttpClient.round4(current), MarketHttpClient.round4(change), MarketHttpClient.round2(percent));
        }

        Double marketChangePercent = finiteNumber(meta.path("regularMarketChangePercent"));
        if (marketChangePercent != null) {
            double percent = marketChangePercent;
            double divisor = 1.0 + percent / 100.0;
            double change = divisor > 0 ? current - (current / divisor) : 0.0;
            return new LiveRate(MarketHttpClient.round4(current), MarketHttpClient.round4(change), MarketHttpClient.round2(percent));
        }

        double previous = resolvePreviousClose(meta, closes, current);
        double change = current - previous;
        double percent = previous == 0 ? 0.0 : change / previous * 100.0;
        return new LiveRate(MarketHttpClient.round4(current), MarketHttpClient.round4(change), MarketHttpClient.round2(percent));
    }

    private static double resolvePercent(JsonNode meta, double current, double change) {
        Double percent = finiteNumber(meta.path("fulldayChangePercent"));
        if (percent == null) {
            percent = finiteNumber(meta.path("regularMarketChangePercent"));
        }
        if (percent != null) {
            return percent;
        }
        double prior = current - change;
        return prior > 0 ? change / prior * 100.0 : 0.0;
    }

    private static double resolvePreviousClose(JsonNode meta, List<Double> closes, double current) {
        Double previous = positiveNumber(meta.path("previousClose"));
        if (previous != null) {
            return previous;
        }
        if (closes.size() >= 2) {
            return closes.get(closes.size() - 2);
        }
        previous = positiveNumber(meta.path("chartPreviousClose"));
        return previous != null ? previous : current;
    }

    private static List<Double> extractValidCloses(JsonNode result) {
        JsonNode closesNode = result.path("indicators").path("quote").path(0).path("close");
        if (!closesNode.isArray()) {
            return List.of();
        }
        List<Double> closes = new ArrayList<>();
        for (JsonNode close : closesNode) {
            if (close.isNumber() && Double.isFinite(close.asDouble())) {
                closes.add(close.asDouble());
            }
        }
        return closes;
    }

    private static double positiveOrDefault(JsonNode node, double fallback) {
        Double value = positiveNumber(node);
        return value != null ? value : fallback;
    }

    private static double nonNegativeOrZero(JsonNode node) {
        Double value = finiteNumber(node);
        return value != null && value >= 0 ? value : 0.0;
    }

    private static Double positiveNumber(JsonNode node) {
        Double value = finiteNumber(node);
        return value != null && value > 0 ? value : null;
    }

    private static Double finiteNumber(JsonNode node) {
        if (!node.isNumber()) {
            return null;
        }
        double value = node.asDouble();
        return Double.isFinite(value) ? value : null;
    }

    private static String yahooRange(int days) {
        if (days >= 3650) {
            return "10y";
        }
        if (days >= 1825) {
            return "5y";
        }
        if (days >= 700) {
            return "2y";
        }
        if (days >= 240) {
            return "1y";
        }
        if (days >= 180) {
            return "6mo";
        }
        if (days >= 90) {
            return "3mo";
        }
        if (days >= 30) {
            return "1mo";
        }
        return days + "d";
    }
}
