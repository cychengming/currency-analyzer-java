package com.currencyanalyzer.marketdata;

import com.github.benmanes.caffeine.cache.Ticker;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.URI;
import java.net.http.WebSocket;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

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
        assertThat(client.configuredTickers()).containsExactly("eurusd", "usdcny");
        assertThat(TiingoFxClient.retryDelayMs(0)).isEqualTo(2_000);
        assertThat(TiingoFxClient.retryDelayMs(-1)).isEqualTo(2_000);
        assertThat(TiingoFxClient.retryDelayMs(3)).isEqualTo(16_000);
        assertThat(TiingoFxClient.retryDelayMs(9)).isEqualTo(30_000);

        TiingoFxClient noFx = new TiingoFxClient(goldOnlyService(), "secret-token");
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
        TiingoFxClient client = new TiingoFxClient(service, "secret-token", URI.create("ws://127.0.0.1:1/fx"));
        WebSocket socket = mock(WebSocket.class);
        when(socket.sendText(anyString(), eq(true))).thenReturn(CompletableFuture.completedFuture(socket));
        CompletableFuture<Void> closed = new CompletableFuture<>();
        WebSocket.Listener listener = client.quoteListener(closed, List.of("eurusd"));

        listener.onOpen(socket);
        assertThat(client.isStreaming()).isTrue();
        verify(socket).sendText(org.mockito.ArgumentMatchers.contains("\"authorization\":\"secret-token\""), eq(true));
        verify(socket).sendText(org.mockito.ArgumentMatchers.contains("\"thresholdLevel\":4"), eq(true));

        listener.onText(socket, "{\"messageType\":\"A\",\"data\":[\"Q\",\"eurusd\",\"2026-12-11\",1,1.08,", false);
        listener.onText(socket, "1.09,1,1.10]}", true);
        listener.onText(socket, "{\"messageType\":\"H\"}", true);
        listener.onText(socket, "x".repeat(70_000), false);
        listener.onText(socket, "trailing", true);
        when(socket.sendText(anyString(), eq(true))).thenReturn(CompletableFuture.failedFuture(new IOException("subscribe")));
        listener.onOpen(socket);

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
        assertThatThrownBy(() -> TiingoFxClient.openSocket(
            URI.create("ws://127.0.0.1:1/fx"),
            mock(WebSocket.Listener.class)
        )).isInstanceOf(CompletionException.class);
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

    private static MarketDataService goldOnlyService() {
        return new MarketDataService(
            RestClient.builder().build(),
            Clock.systemUTC(),
            List.of("GOLD/USD"),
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
