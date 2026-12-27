package com.currencyanalyzer.marketdata;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.github.benmanes.caffeine.cache.Ticker;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TiingoFxClientTests {

    @Test
    void blankKeyStaysOnTheYahooPoll() {
        MarketDataService service = service(new ArrayList<>());
        TiingoFxClient client = new TiingoFxClient(service, "  ");

        client.start();
        client.start();

        assertThat(client.isRunning()).isTrue();
        assertThat(client.isStreaming()).isFalse();
        assertThat(client.configuredTickers()).containsExactly("eurusd", "usdcny", "xauusd");
        assertThat(TiingoFxClient.retryDelayMs(0)).isEqualTo(2_000);
        assertThat(TiingoFxClient.retryDelayMs(-1)).isEqualTo(2_000);
        assertThat(TiingoFxClient.retryDelayMs(3)).isEqualTo(16_000);
        assertThat(TiingoFxClient.retryDelayMs(9)).isEqualTo(30_000);

        TiingoFxClient noFx = new TiingoFxClient(oilOnlyService(), "secret-token");
        noFx.start();
        assertThat(noFx.configuredTickers()).isEmpty();
        assertThat(noFx.isStreaming()).isFalse();
        noFx.stop();

        TiingoFxClient nullKey = new TiingoFxClient(service, null);
        nullKey.start();
        assertThat(nullKey.isStreaming()).isFalse();
        nullKey.stop();

        client.stop();
        assertThat(client.isRunning()).isFalse();
    }

    @Test
    void listenerFeedsMidsToTheBookAndDropsTheSocketOnClose() throws Exception {
        List<Map<String, LiveRate>> published = new ArrayList<>();
        MarketDataService service = service(published);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        TiingoFxClient client = new TiingoFxClient(service, "secret-token", URI.create("ws://127.0.0.1:1/fx"));
        client.bindMetrics(new MarketDataMetrics(registry));
        WebSocket socket = mock(WebSocket.class);
        when(socket.sendText(anyString(), eq(true))).thenReturn(CompletableFuture.completedFuture(socket));
        CompletableFuture<Void> closed = new CompletableFuture<>();
        WebSocket.Listener listener = client.quoteListener(closed, List.of("eurusd"));

        listener.onOpen(socket);
        // Connecting alone must not mark FX as streaming until a real quote arrives.
        assertThat(client.isStreaming()).isFalse();
        assertThat(registry.get("currency_analyzer_market_tiingo_stream_active").gauge().value()).isEqualTo(0.0);
        verify(socket).sendText(org.mockito.ArgumentMatchers.contains("\"authorization\":\"secret-token\""), eq(true));
        verify(socket).sendText(org.mockito.ArgumentMatchers.contains("\"thresholdLevel\":4"), eq(true));

        listener.onText(socket, "{\"messageType\":\"H\"}", true);
        listener.onText(socket, "{\"messageType\":\"I\",\"data\":{\"subscriptionId\":1}}", true);
        listener.onPing(socket, ByteBuffer.wrap(new byte[] {1}));
        listener.onPong(socket, ByteBuffer.wrap(new byte[] {2}));
        assertThat(client.isStreaming()).isFalse();

        listener.onText(socket, "{\"messageType\":\"A\",\"data\":[\"Q\",\"eurusd\",\"2026-12-11\",1,1.08,", false);
        listener.onText(socket, "1.09,1,1.10]}", true);
        assertThat(client.isStreaming()).isTrue();
        assertThat(registry.get("currency_analyzer_market_tiingo_stream_active").gauge().value()).isEqualTo(1.0);
        listener.onText(socket, "x".repeat(70_000), false);
        listener.onText(socket, "trailing", true);
        when(socket.sendText(anyString(), eq(true))).thenReturn(CompletableFuture.failedFuture(new IOException("subscribe")));
        CompletableFuture<Void> failedSubscribe = new CompletableFuture<>();
        client.quoteListener(failedSubscribe, List.of("eurusd")).onOpen(socket);
        assertThat(failedSubscribe).isCompletedExceptionally();
        assertThat(client.isStreaming()).isFalse();
        assertThat(registry.get("currency_analyzer_market_tiingo_stream_active").gauge().value()).isEqualTo(0.0);
        verify(socket).abort();

        assertThat(published).hasSize(1);
        assertThat(published.getFirst().get("EUR/USD").rate()).isEqualTo(1.09);
        listener.onError(socket, new IOException("reset"));
        assertThat(closed).isCompletedExceptionally();
        assertThat(client.isStreaming()).isFalse();
        listener.onError(socket, null);
    }

    @Test
    void refusedEndpointDoesNotKeepTheReconnectThread() throws Exception {
        TiingoFxClient client = new TiingoFxClient(
            service(new ArrayList<>()),
            "secret-token",
            URI.create("ws://127.0.0.1:1/fx")
        );

        client.start();
        client.stop();

        assertThat(client.isRunning()).isFalse();
        assertThat(client.isStreaming()).isFalse();
        try (HttpClient httpClient = TiingoFxClient.newHttpClient()) {
            assertThatThrownBy(() -> TiingoFxClient.openSocket(
                httpClient,
                URI.create("ws://127.0.0.1:1/fx"),
                mock(WebSocket.Listener.class)
            )).isInstanceOf(CompletionException.class);
        }
    }

    @Test
    void sessionLoopPublishesAQuoteThenStopsWhenTheThreadIsInterrupted() throws Exception {
        List<Map<String, LiveRate>> published = new ArrayList<>();
        AtomicInteger attempts = new AtomicInteger();
        CountDownLatch failed = new CountDownLatch(1);
        TiingoFxClient client = new TiingoFxClient(
            service(published),
            "secret-token",
            URI.create("ws://127.0.0.1:9/fx"),
            (endpoint, listener) -> {
                int attempt = attempts.incrementAndGet();
                WebSocket socket = mock(WebSocket.class);
                when(socket.sendText(anyString(), anyBoolean())).thenReturn(CompletableFuture.completedFuture(socket));
                if (attempt == 1) {
                    listener.onOpen(socket);
                    listener.onText(socket, """
                        {"messageType":"A","data":["Q","eurusd","2026-12-11",1,1.08,1.2,1,1.21]}
                        """, true);
                    Thread closer = new Thread(() -> {
                        try {
                            Thread.sleep(30);
                        } catch (InterruptedException exception) {
                            Thread.currentThread().interrupt();
                        }
                        listener.onClose(socket, 1000, "done");
                    });
                    closer.setDaemon(true);
                    closer.start();
                    return socket;
                }
                failed.countDown();
                throw new CompletionException(new IOException("refused"));
            },
            0L,
            5L
        );

        client.start();
        try {
            assertThat(failed.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(published).isNotEmpty();
            assertThat(published.getFirst().get("EUR/USD").rate()).isEqualTo(1.2);
        } finally {
            client.stop();
        }
        assertThat(client.isStreaming()).isFalse();
    }

    @Test
    void interruptedRetryStopsTheLoop() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        TiingoFxClient client = new TiingoFxClient(
            service(new ArrayList<>()),
            "secret-token",
            URI.create("ws://127.0.0.1:9/fx"),
            (endpoint, listener) -> {
                attempts.incrementAndGet();
                entered.countDown();
                throw new CompletionException(new IOException("refused"));
            },
            30_000L,
            5L
        );

        client.start();
        assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
        Thread.sleep(40);
        client.stop();
        int afterStop = attempts.get();
        Thread.sleep(80);
        assertThat(attempts.get()).isEqualTo(afterStop);
        assertThat(client.isRunning()).isFalse();
    }

    @Test
    void silentSocketAndQuietQuoteStreamFallBackToYahoo() throws Exception {
        MutableClock clock = new MutableClock(1_000L);
        AtomicInteger attempts = new AtomicInteger();
        CountDownLatch reconnected = new CountDownLatch(1);
        TiingoFxClient silentClient = new TiingoFxClient(
            service(new ArrayList<>()),
            "secret-token",
            URI.create("ws://127.0.0.1:9/fx"),
            (endpoint, listener) -> {
                int attempt = attempts.incrementAndGet();
                WebSocket socket = mock(WebSocket.class);
                when(socket.sendText(anyString(), anyBoolean())).thenReturn(CompletableFuture.completedFuture(socket));
                if (attempt == 1) {
                    listener.onOpen(socket);
                    clock.advanceMillis(150L);
                    return socket;
                }
                reconnected.countDown();
                throw new CompletionException(new IOException("refused"));
            },
            0L,
            5L,
            100L,
            clock
        );

        silentClient.start();
        try {
            assertThat(reconnected.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(silentClient.isStreaming()).isFalse();
        } finally {
            silentClient.stop();
        }

        // Now test a session that receives a quote, then receives only heartbeats beyond staleTimeoutMs:
        // streaming drops back to false until a fresh quote arrives.
        MutableClock quoteClock = new MutableClock(10_000L);
        CountDownLatch fellBack = new CountDownLatch(1);
        CountDownLatch recovered = new CountDownLatch(1);
        MarketDataService quoteService = service(new ArrayList<>());
        TiingoFxClient quietClient = new TiingoFxClient(
            quoteService,
            "secret-token",
            URI.create("ws://127.0.0.1:9/fx"),
            (endpoint, listener) -> {
                WebSocket socket = mock(WebSocket.class);
                when(socket.sendText(anyString(), anyBoolean())).thenReturn(CompletableFuture.completedFuture(socket));
                listener.onOpen(socket);
                listener.onText(socket, "{\"messageType\":\"A\",\"data\":[\"Q\",\"eurusd\",\"2026-12-11\",1,1.08,1.15,1,1.16]}", true);
                Thread driver = new Thread(() -> {
                    try {
                        quoteClock.advanceMillis(120L);
                        listener.onText(socket, "{\"messageType\":\"H\"}", true);
                        for (int i = 0; i < 40 && quoteService.isFxStreamActive(); i++) {
                            Thread.sleep(10);
                        }
                        if (!quoteService.isFxStreamActive()) {
                            fellBack.countDown();
                        }
                        listener.onText(socket, "{\"messageType\":\"A\",\"data\":[\"Q\",\"eurusd\",\"2026-12-11\",1,1.08,1.17,1,1.18]}", true);
                        if (quoteService.isFxStreamActive()) {
                            recovered.countDown();
                        }
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                    } finally {
                        listener.onClose(socket, 1000, "done");
                    }
                });
                driver.setDaemon(true);
                driver.start();
                return socket;
            },
            0L,
            5L,
            100L,
            quoteClock
        );

        quietClient.start();
        try {
            assertThat(fellBack.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(recovered.await(2, TimeUnit.SECONDS)).isTrue();
        } finally {
            quietClient.stop();
        }
    }

    @Test
    void runtimeExceptionRetriesAndAuthErrorStopsWithoutLoggingToken() throws Exception {
        Logger tiingoLogger = (Logger) LoggerFactory.getLogger(TiingoFxClient.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        tiingoLogger.addAppender(appender);
        try {
            AtomicInteger attempts = new AtomicInteger();
            CountDownLatch stoppedAfterAuth = new CountDownLatch(1);
            SimpleMeterRegistry registry = new SimpleMeterRegistry();
            TiingoFxClient client = new TiingoFxClient(
                service(new ArrayList<>()),
                "secret-token",
                URI.create("ws://127.0.0.1:9/fx"),
                (endpoint, listener) -> {
                    int attempt = attempts.incrementAndGet();
                    if (attempt == 1) {
                        throw new IllegalStateException("proxy lookup failed for secret-token");
                    }
                    WebSocket socket = mock(WebSocket.class);
                    when(socket.sendText(anyString(), anyBoolean())).thenReturn(CompletableFuture.completedFuture(socket));
                    listener.onOpen(socket);
                    listener.onText(
                        socket,
                        "{\"messageType\":\"E\",\"response\":{\"code\":401,\"message\":\"Invalid token secret-token\"}}",
                        true
                    );
                    stoppedAfterAuth.countDown();
                    return socket;
                },
                0L,
                5L,
                1_000L,
                Clock.systemUTC()
            );
            client.bindMetrics(new MarketDataMetrics(registry));

            client.start();
            assertThat(stoppedAfterAuth.await(2, TimeUnit.SECONDS)).isTrue();
            for (int i = 0; i < 40 && client.isRunning(); i++) {
                Thread.sleep(10);
            }
            assertThat(client.isRunning()).isFalse();
            assertThat(client.isStreaming()).isFalse();
            assertThat(attempts.get()).isEqualTo(2);
            assertThat(registry.get("currency_analyzer_market_tiingo_stream_active").gauge().value()).isEqualTo(0.0);
            assertThat(registry.get("currency_analyzer_market_tiingo_events_total").tag("event", "connected").counter().count())
                .isEqualTo(1.0);
            assertThat(registry.get("currency_analyzer_market_tiingo_events_total").tag("event", "auth_error").counter().count())
                .isEqualTo(1.0);
            assertThat(appender.list)
                .extracting(ILoggingEvent::getFormattedMessage)
                .isNotEmpty()
                .noneMatch(message -> message.contains("secret-token"));
        } finally {
            tiingoLogger.detachAppender(appender);
            appender.stop();
        }
    }

    private static final class MutableClock extends Clock {
        private final AtomicLong millis;

        private MutableClock(long initialMillis) {
            this.millis = new AtomicLong(initialMillis);
        }

        private void advanceMillis(long delta) {
            millis.addAndGet(delta);
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis.get());
        }
    }

    private static MarketDataService oilOnlyService() {
        return new MarketDataService(
            RestClient.builder().build(),
            Clock.systemUTC(),
            List.of("WTI/USD"),
            new LiveRateCache(Duration.ofSeconds(60), Ticker.systemTicker())
        );
    }

    private static MarketDataService service(List<Map<String, LiveRate>> published) {
        return new MarketDataService(
            RestClient.builder().build(),
            Clock.systemUTC(),
            List.of("EUR/USD", "USD/CNY", "GOLD/USD"),
            new LiveRateCache(Duration.ofSeconds(60), Ticker.systemTicker()),
            (generation, snapshot) -> published.add(Map.copyOf(snapshot))
        );
    }
}
