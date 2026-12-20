package com.currencyanalyzer.marketdata;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Refreshes quotes that Tiingo does not cover, and FX when the Tiingo socket is down.
 * This clock runs only while the process is awake. The dashboard does not poll for it.
 * Post-close OHLC sync stays on the OIDC Pub/Sub push path, not on this schedule.
 */
@Component
@ConditionalOnProperty(name = "app.market.yahoo-poll-enabled", havingValue = "true", matchIfMissing = true)
public class YahooQuotePoller {

    private static final Logger log = LoggerFactory.getLogger(YahooQuotePoller.class);

    private final MarketDataService marketDataService;
    private final TiingoFxClient tiingoFxClient;

    public YahooQuotePoller(MarketDataService marketDataService, TiingoFxClient tiingoFxClient) {
        this.marketDataService = marketDataService;
        this.tiingoFxClient = tiingoFxClient;
    }

    @Scheduled(
        fixedDelayString = "${app.market.yahoo-poll-ms:60000}",
        initialDelayString = "${app.market.yahoo-poll-initial-ms:60000}"
    )
    public void poll() {
        try {
            marketDataService.refreshPolledQuotes(!tiingoFxClient.isStreaming());
        } catch (RuntimeException exception) {
            log.warn("Yahoo quote poll failed ({})", exception.getClass().getSimpleName());
        }
    }
}
