package com.currencyanalyzer.alerts;

import com.currencyanalyzer.marketdata.LiveQuotesUpdated;
import com.currencyanalyzer.marketdata.LiveRate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Evaluates alerts after a real quote change. Ticks that arrive close together
 * collapse onto the latest snapshot while preserving all changed pairs in the window
 * so a busy FX stream does not query once per tick or drop earlier pairs.
 * The rate socket is updated immediately by the publisher; this delay is only for rules.
 */
@Component
public class LiveQuoteAlertListener implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(LiveQuoteAlertListener.class);

    private final AlertEvaluationService evaluationService;
    private final long delayMs;
    private final ScheduledExecutorService scheduler;
    private final Object pendingLock = new Object();
    private final Set<String> pendingPairs = new LinkedHashSet<>();
    private final AtomicBoolean scheduled = new AtomicBoolean();
    private Map<String, LiveRate> latestRates = Map.of();
    private long latestGeneration = Long.MIN_VALUE;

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
        synchronized (pendingLock) {
            pendingPairs.addAll(event.changedPairs());
            if (event.rates() != null && !event.rates().isEmpty() && event.generation() >= latestGeneration) {
                latestGeneration = event.generation();
                latestRates = Map.copyOf(event.rates());
            }
            if (!scheduled.compareAndSet(false, true)) {
                return;
            }
        }
        scheduleDrain();
    }

    void drain() {
        Set<String> pairsToEvaluate;
        Map<String, LiveRate> ratesSnapshot;
        synchronized (pendingLock) {
            scheduled.set(false);
            if (pendingPairs.isEmpty()) {
                return;
            }
            pairsToEvaluate = Set.copyOf(pendingPairs);
            pendingPairs.clear();
            ratesSnapshot = latestRates;
        }
        try {
            evaluationService.evaluateChanged(ratesSnapshot, pairsToEvaluate);
        } catch (RuntimeException exception) {
            log.warn("Alert evaluation after a quote change failed ({})", exception.getClass().getSimpleName());
        }
        boolean shouldReschedule;
        synchronized (pendingLock) {
            shouldReschedule = !pendingPairs.isEmpty() && scheduled.compareAndSet(false, true);
        }
        if (shouldReschedule) {
            scheduleDrain();
        }
    }

    private void scheduleDrain() {
        try {
            scheduler.schedule(this::drain, delayMs, TimeUnit.MILLISECONDS);
        } catch (RuntimeException exception) {
            scheduled.set(false);
        }
    }

    @Override
    public void destroy() {
        scheduler.shutdownNow();
    }
}
