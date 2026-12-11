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
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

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

    private final MarketDataService marketDataService;
    private final String apiKey;
    private final URI endpoint;
    private final SessionConnector connector;
    private final long configuredRetryDelayMs;
    private final long sessionPollMs;
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicBoolean streaming = new AtomicBoolean();
    private final AtomicInteger failures = new AtomicInteger();
    private volatile ExecutorService loop;
    private volatile WebSocket socket;

    @Autowired
    public TiingoFxClient(
        MarketDataService marketDataService,
        @Value("${app.market.tiingo-api-key:}") String apiKey
    ) {
        this(marketDataService, apiKey, URI.create(TiingoFxMessages.ENDPOINT), TiingoFxClient::openSocket, -1L, 1_000L);
    }

    TiingoFxClient(MarketDataService marketDataService, String apiKey, URI endpoint) {
        this(marketDataService, apiKey, endpoint, TiingoFxClient::openSocket, -1L, 1_000L);
    }

    TiingoFxClient(
        MarketDataService marketDataService,
        String apiKey,
        URI endpoint,
        SessionConnector connector,
        long configuredRetryDelayMs,
        long sessionPollMs
    ) {
        this.marketDataService = marketDataService;
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.endpoint = endpoint;
        this.connector = connector;
        this.configuredRetryDelayMs = configuredRetryDelayMs;
        this.sessionPollMs = Math.max(1L, sessionPollMs);
    }

    static long retryDelayMs(int previousFailures) {
        int shift = Math.min(Math.max(previousFailures, 0), 4);
        return Math.min(30_000L, 2_000L << shift);
    }

    boolean isStreaming() {
        return streaming.get();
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
        streaming.set(false);
        marketDataService.setFxStreamActive(false);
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
        while (running.get()) {
            try {
                openSession(tickers);
            } catch (CompletionException | InterruptedException exception) {
                if (exception instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                    return;
                }
                log.warn("Tiingo FX connection failed ({})", exception.getClass().getSimpleName());
            }
            marketDataService.setFxStreamActive(false);
            streaming.set(false);
            if (!running.get() || !sleepBeforeRetry()) {
                return;
            }
        }
    }

    private void openSession(List<String> tickers) throws InterruptedException {
        CompletableFuture<Void> closed = new CompletableFuture<>();
        WebSocket webSocket = connector.open(endpoint, new QuoteListener(closed, tickers));
        this.socket = webSocket;
        try {
            while (running.get() && !closed.isDone()) {
                try {
                    closed.get(sessionPollMs, TimeUnit.MILLISECONDS);
                } catch (TimeoutException ignored) {
                    // The session is still open. Keep waiting until it closes or the process stops.
                }
            }
        } catch (ExecutionException exception) {
            log.warn("Tiingo FX session ended ({})", exception.getClass().getSimpleName());
        } finally {
            streaming.set(false);
            marketDataService.setFxStreamActive(false);
            if (running.get() && !closed.isDone()) {
                webSocket.abort();
            }
        }
    }

    static WebSocket openSocket(URI endpoint, WebSocket.Listener listener) {
        HttpClient.Builder builder = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10));
        InetSocketAddress proxy = MarketDataService.resolveProxyAddress();
        if (proxy != null) {
            builder.proxy(ProxySelector.of(proxy));
        }
        return builder.build()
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
        return new QuoteListener(closed, tickers);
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
        private final StringBuilder text = new StringBuilder();
        private boolean dropping;

        private QuoteListener(CompletableFuture<Void> closed, List<String> tickers) {
            this.closed = closed;
            this.tickers = tickers;
        }

        @Override
        public void onOpen(WebSocket webSocket) {
            WebSocket.Listener.super.onOpen(webSocket);
            streaming.set(true);
            marketDataService.setFxStreamActive(true);
            try {
                String body = TiingoFxMessages.subscribeJson(apiKey, tickers);
                webSocket.sendText(body, true).exceptionally(error -> {
                    log.warn("Tiingo FX subscribe failed");
                    return null;
                });
            } catch (java.io.IOException exception) {
                log.warn("Tiingo FX subscribe could not be built");
            }
        }

        @Override
        public java.util.concurrent.CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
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
                    TiingoFxMessages.parseQuote(message).ifPresent(quote -> {
                        failures.set(0);
                        marketDataService.ingestStreamedMid(quote.pair(), quote.mid());
                    });
                }
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public java.util.concurrent.CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            log.info("Tiingo FX socket closed ({})", statusCode);
            streaming.set(false);
            marketDataService.setFxStreamActive(false);
            closed.complete(null);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            Throwable cause = error == null ? new IllegalStateException("tiingo") : error;
            log.warn("Tiingo FX socket error ({})", cause.getClass().getSimpleName());
            streaming.set(false);
            marketDataService.setFxStreamActive(false);
            closed.completeExceptionally(cause);
        }
    }

    @FunctionalInterface
    interface SessionConnector {
        WebSocket open(URI endpoint, WebSocket.Listener listener);
    }
}
