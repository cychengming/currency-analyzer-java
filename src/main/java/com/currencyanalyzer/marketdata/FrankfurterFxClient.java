package com.currencyanalyzer.marketdata;

import com.currencyanalyzer.util.LogSanitizer;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * Fallback FX rate and history client backed by the ECB-based Frankfurter REST API.
 */
final class FrankfurterFxClient {

    private static final Logger log = LoggerFactory.getLogger(FrankfurterFxClient.class);

    private final MarketHttpClient httpClient;
    private final Clock clock;

    FrankfurterFxClient(MarketHttpClient httpClient, Clock clock) {
        this.httpClient = httpClient;
        this.clock = clock;
    }

    Map<String, LiveRate> fetchLiveRates(List<String> fxPairs) {
        Set<String> currencies = new LinkedHashSet<>();
        for (String pair : fxPairs) {
            String[] parts = pair.split("/");
            if (parts.length == 2) {
                if (!"USD".equals(parts[0])) {
                    currencies.add(parts[0]);
                }
                if (!"USD".equals(parts[1])) {
                    currencies.add(parts[1]);
                }
            }
        }
        if (currencies.isEmpty()) {
            currencies.add("EUR");
        }

        try {
            String to = String.join(",", currencies);
            JsonNode latest = httpClient.getJson(
                "https://api.frankfurter.app/latest?from=USD&to={currencies}",
                to
            );
            Map<String, Double> currentRates = readRates(latest);
            LocalDate latestDate = LocalDate.parse(latest.path("date").asText());
            Map<String, Double> priorRates = fetchPriorRates(latestDate, to);

            Map<String, LiveRate> rates = new LinkedHashMap<>();
            for (String pair : fxPairs) {
                calculateFxRate(pair, currentRates, priorRates).ifPresent(rate -> rates.put(pair, rate));
            }
            return rates;
        } catch (RuntimeException exception) {
            log.warn(
                "Unable to fetch FX rates from Frankfurter: {}",
                LogSanitizer.sanitize(MarketHttpClient.rootMessage(exception))
            );
            return Map.of();
        }
    }

    List<HistoricalPoint> fetchHistory(String base, String quote, int days) {
        LocalDate end = LocalDate.now(clock);
        LocalDate start = end.minusDays(days);
        try {
            JsonNode payload = httpClient.getJson(
                "https://api.frankfurter.app/{start}..{end}?from={base}&to={quote}",
                start,
                end,
                base,
                quote
            );
            Map<String, HistoricalPoint> byDate = new TreeMap<>();
            payload.path("rates").fields().forEachRemaining(entry -> {
                JsonNode rate = entry.getValue().path(quote);
                if (rate.isNumber()) {
                    byDate.put(entry.getKey(), new HistoricalPoint(entry.getKey(), rate.asDouble()));
                }
            });
            return new ArrayList<>(byDate.values());
        } catch (RuntimeException exception) {
            log.warn(
                "Unable to fetch Frankfurter history for {}/{}: {}",
                LogSanitizer.sanitize(base),
                LogSanitizer.sanitize(quote),
                LogSanitizer.sanitize(MarketHttpClient.rootMessage(exception))
            );
            return List.of();
        }
    }

    private Map<String, Double> fetchPriorRates(LocalDate latestDate, String to) {
        for (int daysBack = 1; daysBack <= 10; daysBack++) {
            LocalDate date = latestDate.minusDays(daysBack);
            try {
                JsonNode payload = httpClient.getJson(
                    "https://api.frankfurter.app/{date}?from=USD&to={currencies}",
                    date,
                    to
                );
                Map<String, Double> rates = readRates(payload);
                if (!rates.isEmpty()) {
                    return rates;
                }
            } catch (RuntimeException exception) {
                log.debug(
                    "No prior Frankfurter rates for {}: {}",
                    date,
                    LogSanitizer.sanitize(MarketHttpClient.rootMessage(exception))
                );
            }
        }
        return Map.of();
    }

    private static Optional<LiveRate> calculateFxRate(
        String pair,
        Map<String, Double> current,
        Map<String, Double> previous
    ) {
        String[] parts = pair.split("/");
        if (parts.length != 2) {
            return Optional.empty();
        }

        Double currentRate;
        Double previousRate;
        if ("USD".equals(parts[0])) {
            currentRate = current.get(parts[1]);
            previousRate = previous.getOrDefault(parts[1], currentRate);
        } else if ("USD".equals(parts[1])) {
            Double inverseCurrent = current.get(parts[0]);
            Double inversePrevious = previous.getOrDefault(parts[0], inverseCurrent);
            currentRate = inverseCurrent == null || inverseCurrent == 0 ? null : 1.0 / inverseCurrent;
            previousRate = inversePrevious == null || inversePrevious == 0 ? null : 1.0 / inversePrevious;
        } else {
            Double usdToQuote = current.get(parts[1]);
            Double usdToBase = current.get(parts[0]);
            Double usdToQuotePrevious = previous.getOrDefault(parts[1], usdToQuote);
            Double usdToBasePrevious = previous.getOrDefault(parts[0], usdToBase);
            currentRate = usdToQuote == null || usdToBase == null || usdToBase == 0
                ? null
                : usdToQuote / usdToBase;
            previousRate = usdToQuotePrevious == null || usdToBasePrevious == null || usdToBasePrevious == 0
                ? null
                : usdToQuotePrevious / usdToBasePrevious;
        }

        if (currentRate == null) {
            return Optional.empty();
        }
        if (previousRate == null) {
            previousRate = currentRate;
        }
        double change = currentRate - previousRate;
        double percent = previousRate == 0 ? 0 : change / previousRate * 100;
        return Optional.of(new LiveRate(
            MarketHttpClient.round4(currentRate),
            MarketHttpClient.round4(change),
            MarketHttpClient.round2(percent)
        ));
    }

    private static Map<String, Double> readRates(JsonNode payload) {
        Map<String, Double> rates = new LinkedHashMap<>();
        JsonNode values = payload.path("rates");
        if (!values.isObject()) {
            return rates;
        }
        values.fields().forEachRemaining(entry -> {
            if (entry.getValue().isNumber()) {
                rates.put(entry.getKey(), entry.getValue().asDouble());
            }
        });
        return rates;
    }
}
