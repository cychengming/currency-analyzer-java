package com.currencyanalyzer.marketdata;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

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
