package com.currencyanalyzer.marketdata;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.scheduling.annotation.Scheduled;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class YahooQuotePollerTests {

    @Mock
    private MarketDataService marketDataService;
    @Mock
    private TiingoFxClient tiingoFxClient;

    @Test
    void pollStaysOnTheWhileAwakeSchedule() throws Exception {
        Scheduled scheduled = YahooQuotePoller.class.getDeclaredMethod("poll").getAnnotation(Scheduled.class);
        assertNotNull(scheduled, "YahooQuotePoller#poll is the while-awake refresh clock");
        assertEquals("${app.market.yahoo-poll-ms:60000}", scheduled.fixedDelayString());
        assertEquals("${app.market.yahoo-poll-initial-ms:60000}", scheduled.initialDelayString());
        assertEquals("", scheduled.cron());
    }

    @Test
    void pollsFxOnlyWhileTiingoIsDownAndKeepsGoingAfterAFailure() {
        YahooQuotePoller poller = new YahooQuotePoller(marketDataService, tiingoFxClient);
        when(tiingoFxClient.isStreaming()).thenReturn(true);
        poller.poll();
        verify(marketDataService).refreshPolledQuotes(false);

        when(tiingoFxClient.isStreaming()).thenReturn(false);
        doThrow(new IllegalStateException("yahoo down")).when(marketDataService).refreshPolledQuotes(true);
        poller.poll();
        verify(marketDataService).refreshPolledQuotes(true);
    }
}
