package com.currencyanalyzer.marketdata;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.function.ToDoubleFunction;

/**
 * Micrometer metrics for outbound Tiingo WebSocket health and Yahoo Finance rate-limiting.
 */
@Component
public class MarketDataMetrics {

    private final MeterRegistry registry;

    @Autowired
    public MarketDataMetrics(ObjectProvider<MeterRegistry> registryProvider) {
        this(registryProvider.getIfAvailable(SimpleMeterRegistry::new));
    }

    public MarketDataMetrics(MeterRegistry registry) {
        this.registry = registry == null ? new SimpleMeterRegistry() : registry;
    }

    public static MarketDataMetrics noop() {
        return new MarketDataMetrics(new SimpleMeterRegistry());
    }

    public void registerTiingoStreamGauge(Object state, ToDoubleFunction<Object> valueFn) {
        Gauge.builder("currency_analyzer_market_tiingo_stream_active", state, valueFn)
            .description("1 when the Tiingo FX WebSocket stream is actively receiving quotes, 0 otherwise")
            .register(registry);
    }

    public void recordTiingoEvent(String event) {
        Counter.builder("currency_analyzer_market_tiingo_events_total")
            .tag("event", sanitizeTag(event))
            .register(registry)
            .increment();
    }

    public void recordYahooRateLimited(String endpoint) {
        Counter.builder("currency_analyzer_market_yahoo_rate_limited_total")
            .tag("endpoint", sanitizeTag(endpoint))
            .register(registry)
            .increment();
    }

    private static String sanitizeTag(String value) {
        if (value == null || value.isBlank()) {
            return "unknown";
        }
        return value.trim();
    }
}
