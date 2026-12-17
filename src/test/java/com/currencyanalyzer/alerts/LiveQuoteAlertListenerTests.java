package com.currencyanalyzer.alerts;

import com.currencyanalyzer.marketdata.LiveQuotesUpdated;
import com.currencyanalyzer.marketdata.LiveRate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class LiveQuoteAlertListenerTests {

    @Mock
    private AlertEvaluationService evaluationService;
    @Mock
    private ScheduledExecutorService scheduler;

    @Test
    void collapsesQueuedQuotesOntoTheLatestSnapshot() {
        AtomicReference<Runnable> task = new AtomicReference<>();
        when(scheduler.schedule(any(Runnable.class), anyLong(), any(TimeUnit.class))).thenAnswer(invocation -> {
            task.set(invocation.getArgument(0));
            return mock(ScheduledFuture.class);
        });
        LiveQuoteAlertListener listener = new LiveQuoteAlertListener(evaluationService, 1000, scheduler);
        LiveQuotesUpdated first = new LiveQuotesUpdated(1L, Map.of("EUR/USD", new LiveRate(1.1, 0, 0)), Set.of("EUR/USD"));
        LiveQuotesUpdated latest = new LiveQuotesUpdated(2L, Map.of("EUR/USD", new LiveRate(1.2, 0, 0)), Set.of("EUR/USD"));

        listener.onQuotes(first);
        listener.onQuotes(latest);
        listener.onQuotes(new LiveQuotesUpdated(3L, Map.of(), Set.of()));
        task.get().run();
        listener.destroy();

        verify(evaluationService).evaluateChanged(latest.rates(), latest.changedPairs());
        verify(scheduler).shutdownNow();
    }

    @Test
    void coalescesDistinctChangedPairsAndKeepsHighestGenerationSnapshot() {
        AtomicReference<Runnable> task = new AtomicReference<>();
        when(scheduler.schedule(any(Runnable.class), anyLong(), any(TimeUnit.class))).thenAnswer(invocation -> {
            task.set(invocation.getArgument(0));
            return mock(ScheduledFuture.class);
        });
        LiveQuoteAlertListener listener = new LiveQuoteAlertListener(evaluationService, 1000, scheduler);
        Map<String, LiveRate> olderRates = Map.of(
            "EUR/USD", new LiveRate(1.10, 0, 0),
            "GBP/USD", new LiveRate(1.25, 0, 0),
            "USD/JPY", new LiveRate(150.0, 0, 0)
        );
        Map<String, LiveRate> newestRates = Map.of(
            "EUR/USD", new LiveRate(1.11, 0, 0),
            "GBP/USD", new LiveRate(1.27, 0, 0),
            "USD/JPY", new LiveRate(151.0, 0, 0)
        );

        listener.onQuotes(new LiveQuotesUpdated(1L, olderRates, Set.of("EUR/USD")));
        listener.onQuotes(new LiveQuotesUpdated(3L, newestRates, Set.of("GBP/USD")));
        // Out-of-order delayed event with lower generation must not overwrite newestRates,
        // while still retaining USD/JPY in changedPairs.
        listener.onQuotes(new LiveQuotesUpdated(2L, olderRates, Set.of("USD/JPY")));

        task.get().run();

        verify(evaluationService).evaluateChanged(newestRates, Set.of("EUR/USD", "GBP/USD", "USD/JPY"));
    }

    @Test
    void evaluationAndSchedulingFailuresStayInsideTheListener() {
        when(scheduler.schedule(any(Runnable.class), anyLong(), any(TimeUnit.class)))
            .thenThrow(new java.util.concurrent.RejectedExecutionException("stopped"))
            .thenReturn(mock(ScheduledFuture.class));
        LiveQuoteAlertListener listener = new LiveQuoteAlertListener(evaluationService, -5, scheduler);
        LiveQuotesUpdated event = new LiveQuotesUpdated(
            1L,
            Map.of("EUR/USD", new LiveRate(1.1, 0, 0)),
            Set.of("EUR/USD")
        );

        listener.onQuotes(null);
        listener.onQuotes(event);
        org.mockito.Mockito.doThrow(new IllegalStateException("db")).when(evaluationService)
            .evaluateChanged(event.rates(), event.changedPairs());
        listener.onQuotes(event);
        listener.drain();

        verify(evaluationService).evaluateChanged(event.rates(), event.changedPairs());
    }
}
