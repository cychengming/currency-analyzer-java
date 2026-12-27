package com.currencyanalyzer.marketdata;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Outbound Tiingo FX websocket. It runs only while this process is alive.
 * On Cloud Run with request-based CPU, that is the time an incoming request
 * (including the dashboard socket) keeps the instance awake. An empty API key
 * leaves FX on the Yahoo poll. The token is sent in the subscribe body and is not logged.
 */
@Component
public class TiingoFxClient implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(TiingoFxClient.class);
    private static final int TEXT_LIMIT = 65_536;
    private static final long DEFAULT_STALE_TIMEOUT_MS = 120_000L;

    private final MarketDataService marketDataService;
    private final String apiKey;
    private final URI endpoint;
    private final SessionConnector connector;
    private final long configuredRetryDelayMs;
    private final long sessionPollMs;
    private final long staleTimeoutMs;
    private final Clock clock;
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicInteger failures = new AtomicInteger();
    private volatile MarketDataMetrics metrics = MarketDataMetrics.noop();
    private volatile ExecutorService loop;
    private volatile WebSocket socket;

    @Autowired
    public TiingoFxClient(
        MarketDataService marketDataService,
        @Value("${app.market.tiingo-api-key:}") String apiKey,
        @Value("${app.market.tiingo-stale-timeout-ms:120000}") long staleTimeoutMs
    ) {
        this(
            marketDataService,
            apiKey,
            URI.create(TiingoFxMessages.ENDPOINT),
            null,
            -1L,
            1_000L,
            staleTimeoutMs,
            Clock.systemUTC()
        );
    }

    TiingoFxClient(MarketDataService marketDataService, String apiKey) {
        this(marketDataService, apiKey, DEFAULT_STALE_TIMEOUT_MS);
    }

    TiingoFxClient(MarketDataService marketDataService, String apiKey, URI endpoint) {
        this(marketDataService, apiKey, endpoint, null, -1L, 1_000L, DEFAULT_STALE_TIMEOUT_MS, Clock.systemUTC());
    }

    TiingoFxClient(
        MarketDataService marketDataService,
        String apiKey,
        URI endpoint,
        SessionConnector connector,
        long configuredRetryDelayMs,
        long sessionPollMs
    ) {
        this(
            marketDataService,
            apiKey,
            endpoint,
            connector,
            configuredRetryDelayMs,
            sessionPollMs,
            DEFAULT_STALE_TIMEOUT_MS,
            Clock.systemUTC()
        );
    }

    TiingoFxClient(
        MarketDataService marketDataService,
        String apiKey,
        URI endpoint,
        SessionConnector connector,
        long configuredRetryDelayMs,
        long sessionPollMs,
        long staleTimeoutMs,
        Clock clock
    ) {
        this.marketDataService = marketDataService;
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.endpoint = endpoint;
        this.connector = connector;
        this.configuredRetryDelayMs = configuredRetryDelayMs;
        this.sessionPollMs = Math.max(1L, sessionPollMs);
        this.staleTimeoutMs = Math.max(0L, staleTimeoutMs);
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    static long retryDelayMs(int previousFailures) {
        int shift = Math.min(Math.max(previousFailures, 0), 4);
        return Math.min(30_000L, 2_000L << shift);
    }

    @Autowired(required = false)
    public void bindMetrics(MarketDataMetrics metrics) {
        MarketDataMetrics resolved = metrics == null ? MarketDataMetrics.noop() : metrics;
        this.metrics = resolved;
        resolved.registerTiingoStreamGauge(this, ignored -> isStreaming() ? 1.0 : 0.0);
    }

    boolean isStreaming() {
        return marketDataService.isFxStreamActive();
    }

    private void setStreaming(boolean active) {
        boolean previous = marketDataService.isFxStreamActive();
        marketDataService.setFxStreamActive(active);
        if (!previous && active) {
            log.info("Tiingo FX stream active; receiving live quotes");
        }
    }

    @Override
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        if (apiKey.isEmpty()) {
            log.info("TIINGO_API_KEY is empty; FX quotes stay on the Yahoo poll");
            return;
        }
        List<String> tickers = tickers();
        if (tickers.isEmpty()) {
            log.info("No Tiingo FX pairs are configured; FX quotes stay on the Yahoo poll");
            return;
        }
        ExecutorService executor = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "tiingo-fx");
            thread.setDaemon(true);
            return thread;
        });
        this.loop = executor;
        executor.execute(() -> runLoop(tickers));
    }

    @Override
    public void stop() {
        running.set(false);
        setStreaming(false);
        WebSocket current = socket;
        if (current != null) {
            current.abort();
        }
        ExecutorService executor = loop;
        if (executor != null) {
            executor.shutdownNow();
        }
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    private void runLoop(List<String> tickers) {
        try (HttpClient sharedClient = connector == null ? newHttpClient() : null) {
            SessionConnector activeConnector = connector != null
                ? connector
                : (target, listener) -> openSocket(sharedClient, target, listener);
            while (running.get()) {
                try {
                    openSession(tickers, activeConnector);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (RuntimeException exception) {
                    log.warn("Tiingo FX connection failed ({})", exception.getClass().getSimpleName());
                }
                setStreaming(false);
                if (!running.get() || !sleepBeforeRetry()) {
                    return;
                }
            }
        } finally {
            running.set(false);
            setStreaming(false);
            ExecutorService executor = loop;
            if (executor != null) {
                executor.shutdown();
            }
        }
    }

    private void openSession(List<String> tickers, SessionConnector activeConnector) throws InterruptedException {
        CompletableFuture<Void> closed = new CompletableFuture<>();
        AtomicLong lastFrameMillis = new AtomicLong(clock.millis());
        AtomicLong lastQuoteMillis = new AtomicLong(0L);
        WebSocket webSocket = activeConnector.open(
            endpoint,
            new QuoteListener(closed, tickers, lastFrameMillis, lastQuoteMillis)
        );
        this.socket = webSocket;
        try {
            while (running.get() && !closed.isDone()) {
                try {
                    closed.get(sessionPollMs, TimeUnit.MILLISECONDS);
                } catch (TimeoutException ignored) {
                    if (staleTimeoutMs > 0) {
                        long now = clock.millis();
                        if (now - lastFrameMillis.get() >= staleTimeoutMs) {
                            log.warn("Tiingo FX session stalled with no frames; reconnecting");
                            metrics.recordTiingoEvent("stalled");
                            setStreaming(false);
                            webSocket.abort();
                            break;
                        }
                        if (isStreaming() && lastQuoteMillis.get() > 0 && now - lastQuoteMillis.get() >= staleTimeoutMs) {
                            log.warn("Tiingo FX quote stream went quiet; falling back to Yahoo until next quote");
                            metrics.recordTiingoEvent("quiet_fallback");
                            setStreaming(false);
                        }
                    }
                }
            }
        } catch (ExecutionException exception) {
            log.warn("Tiingo FX session ended ({})", exception.getClass().getSimpleName());
        } finally {
            setStreaming(false);
            if (running.get() && !closed.isDone()) {
                webSocket.abort();
            }
        }
    }

    static HttpClient newHttpClient() {
        HttpClient.Builder builder = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10));
        InetSocketAddress proxy = MarketDataService.resolveProxyAddress();
        if (proxy != null) {
            builder.proxy(ProxySelector.of(proxy));
        }
        return builder.build();
    }

    static WebSocket openSocket(HttpClient httpClient, URI endpoint, WebSocket.Listener listener) {
        return httpClient
            .newWebSocketBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .buildAsync(endpoint, listener)
            .join();
    }

    private boolean sleepBeforeRetry() {
        long delayMs = configuredRetryDelayMs < 0
            ? retryDelayMs(failures.get())
            : configuredRetryDelayMs;
        failures.incrementAndGet();
        metrics.recordTiingoEvent("reconnect_scheduled");
        try {
            Thread.sleep(delayMs);
            return true;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    List<String> configuredTickers() {
        return tickers();
    }

    WebSocket.Listener quoteListener(CompletableFuture<Void> closed, List<String> tickers) {
        return new QuoteListener(closed, tickers, new AtomicLong(clock.millis()), new AtomicLong(0L));
    }

    private List<String> tickers() {
        List<String> tickers = new ArrayList<>();
        for (String pair : marketDataService.configuredPairs()) {
            String ticker = TiingoFxMessages.toTicker(pair);
            if (ticker != null) {
                tickers.add(ticker);
            }
        }
        return List.copyOf(tickers);
    }

    private final class QuoteListener implements WebSocket.Listener {

        private final CompletableFuture<Void> closed;
        private final List<String> tickers;
        private final AtomicLong lastFrameMillis;
        private final AtomicLong lastQuoteMillis;
        private final StringBuilder text = new StringBuilder();
        private boolean dropping;

        private QuoteListener(
            CompletableFuture<Void> closed,
            List<String> tickers,
            AtomicLong lastFrameMillis,
            AtomicLong lastQuoteMillis
        ) {
            this.closed = closed;
            this.tickers = tickers;
            this.lastFrameMillis = lastFrameMillis;
            this.lastQuoteMillis = lastQuoteMillis;
        }

        @Override
        public void onOpen(WebSocket webSocket) {
            WebSocket.Listener.super.onOpen(webSocket);
            lastFrameMillis.set(clock.millis());
            log.info("Tiingo FX socket opened; subscribing to {} tickers", tickers.size());
            metrics.recordTiingoEvent("connected");
            try {
                String body = TiingoFxMessages.subscribeJson(apiKey, tickers);
                CompletableFuture<WebSocket> future = webSocket.sendText(body, true);
                if (future != null) {
                    future.exceptionally(error -> {
                        log.warn("Tiingo FX subscribe failed");
                        setStreaming(false);
                        webSocket.abort();
                        closed.completeExceptionally(error);
                        return null;
                    });
                }
            } catch (java.io.IOException exception) {
                log.warn("Tiingo FX subscribe could not be built");
                setStreaming(false);
                webSocket.abort();
                closed.completeExceptionally(exception);
            }
        }

        @Override
        public CompletionStage<?> onPing(WebSocket webSocket, ByteBuffer message) {
            lastFrameMillis.set(clock.millis());
            return WebSocket.Listener.super.onPing(webSocket, message);
        }

        @Override
        public CompletionStage<?> onPong(WebSocket webSocket, ByteBuffer message) {
            lastFrameMillis.set(clock.millis());
            return WebSocket.Listener.super.onPong(webSocket, message);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            if (dropping) {
                if (last) {
                    dropping = false;
                }
            } else if (text.length() + data.length() > TEXT_LIMIT) {
                text.setLength(0);
                dropping = !last;
            } else {
                text.append(data);
                if (last) {
                    String message = text.toString();
                    text.setLength(0);
                    TiingoFxMessages.ParsedFrame frame = TiingoFxMessages.parseFrame(message);
                    switch (frame.kind()) {
                        case QUOTE -> {
                            long now = clock.millis();
                            lastFrameMillis.set(now);
                            lastQuoteMillis.set(now);
                            failures.set(0);
                            setStreaming(true);
                            marketDataService.ingestStreamedMid(frame.quote().pair(), frame.quote().mid());
                        }
                        case HEARTBEAT, INFO -> lastFrameMillis.set(clock.millis());
                        case AUTH_ERROR -> {
                            log.warn(
                                "Tiingo FX authentication failed (code={}); stopping stream and staying on Yahoo",
                                frame.errorCode()
                            );
                            metrics.recordTiingoEvent("auth_error");
                            running.set(false);
                            setStreaming(false);
                            webSocket.abort();
                            closed.complete(null);
                            return null;
                        }
                        case ERROR -> {
                            log.warn("Tiingo FX server error (code={}); reconnecting", frame.errorCode());
                            metrics.recordTiingoEvent("server_error");
                            setStreaming(false);
                            webSocket.abort();
                            closed.complete(null);
                            return null;
                        }
                        case IGNORED -> {
                            // Ignore malformed or unrelated frames.
                        }
                    }
                }
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            log.info("Tiingo FX socket closed ({})", statusCode);
            setStreaming(false);
            closed.complete(null);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            Throwable cause = error == null ? new IllegalStateException("tiingo") : error;
            log.warn("Tiingo FX socket error ({})", cause.getClass().getSimpleName());
            setStreaming(false);
            closed.completeExceptionally(cause);
        }
    }

    @FunctionalInterface
    interface SessionConnector {
        WebSocket open(URI endpoint, WebSocket.Listener listener);
    }
}
