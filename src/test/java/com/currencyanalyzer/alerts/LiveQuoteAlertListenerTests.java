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
        LiveQuotesUpdated first = new LiveQuotesUpdated(Map.of("EUR/USD", new LiveRate(1.1, 0, 0)), Set.of("EUR/USD"));
        LiveQuotesUpdated latest = new LiveQuotesUpdated(Map.of("EUR/USD", new LiveRate(1.2, 0, 0)), Set.of("EUR/USD"));

        listener.onQuotes(first);
        listener.onQuotes(latest);
        listener.onQuotes(new LiveQuotesUpdated(Map.of(), Set.of()));
        task.get().run();
        listener.destroy();

        verify(evaluationService).evaluateChanged(latest.rates(), latest.changedPairs());
        verify(scheduler).shutdownNow();
    }

    @Test
    void evaluationAndSchedulingFailuresStayInsideTheListener() {
        when(scheduler.schedule(any(Runnable.class), anyLong(), any(TimeUnit.class)))
            .thenThrow(new java.util.concurrent.RejectedExecutionException("stopped"))
            .thenReturn(mock(ScheduledFuture.class));
        LiveQuoteAlertListener listener = new LiveQuoteAlertListener(evaluationService, -5, scheduler);
        LiveQuotesUpdated event = new LiveQuotesUpdated(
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
