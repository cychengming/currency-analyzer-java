package com.currencyanalyzer.alerts;

import com.currencyanalyzer.marketdata.LiveQuotesUpdated;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Evaluates alerts after a real quote change. Ticks that arrive close together
 * collapse onto the latest snapshot so a busy FX stream does not query once per tick.
 * The rate socket is updated immediately by the publisher; this delay is only for rules.
 */
@Component
public class LiveQuoteAlertListener implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(LiveQuoteAlertListener.class);

    private final AlertEvaluationService evaluationService;
    private final long delayMs;
    private final ScheduledExecutorService scheduler;
    private final AtomicReference<LiveQuotesUpdated> pending = new AtomicReference<>();
    private final AtomicBoolean scheduled = new AtomicBoolean();

    @Autowired
    public LiveQuoteAlertListener(
        AlertEvaluationService evaluationService,
        @Value("${app.market.alert-eval-delay-ms:1000}") long delayMs
    ) {
        this(
            evaluationService,
            delayMs,
            Executors.newSingleThreadScheduledExecutor(task -> {
                Thread thread = new Thread(task, "quote-alerts");
                thread.setDaemon(true);
                return thread;
            })
        );
    }

    LiveQuoteAlertListener(
        AlertEvaluationService evaluationService,
        long delayMs,
        ScheduledExecutorService scheduler
    ) {
        this.evaluationService = evaluationService;
        this.delayMs = Math.max(0L, delayMs);
        this.scheduler = scheduler;
    }

    @EventListener
    public void onQuotes(LiveQuotesUpdated event) {
        if (event == null || event.changedPairs() == null || event.changedPairs().isEmpty()) {
            return;
        }
        pending.set(event);
        if (!scheduled.compareAndSet(false, true)) {
            return;
        }
        try {
            scheduler.schedule(this::drain, delayMs, TimeUnit.MILLISECONDS);
        } catch (RuntimeException exception) {
            scheduled.set(false);
        }
    }

    void drain() {
        scheduled.set(false);
        LiveQuotesUpdated event = pending.getAndSet(null);
        if (event != null) {
            try {
                evaluationService.evaluateChanged(event.rates(), event.changedPairs());
            } catch (RuntimeException exception) {
                log.warn("Alert evaluation after a quote change failed ({})", exception.getClass().getSimpleName());
            }
        }
        if (pending.get() != null && scheduled.compareAndSet(false, true)) {
            try {
                scheduler.schedule(this::drain, delayMs, TimeUnit.MILLISECONDS);
            } catch (RuntimeException exception) {
                scheduled.set(false);
            }
        }
    }

    @Override
    public void destroy() {
        scheduler.shutdownNow();
    }
}
