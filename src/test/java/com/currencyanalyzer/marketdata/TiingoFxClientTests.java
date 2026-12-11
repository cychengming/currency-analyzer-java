package com.currencyanalyzer.marketdata;

import com.github.benmanes.caffeine.cache.Ticker;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.net.http.WebSocket;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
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

        assertThat(client.isRunning()).isTrue();
        assertThat(client.isStreaming()).isFalse();
        assertThat(client.configuredTickers()).containsExactly("eurusd", "usdcny");
        assertThat(TiingoFxClient.retryDelayMs(0)).isEqualTo(2_000);
        assertThat(TiingoFxClient.retryDelayMs(3)).isEqualTo(16_000);
        assertThat(TiingoFxClient.retryDelayMs(9)).isEqualTo(30_000);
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

        listener.onText(socket, """
            {"messageType":"A","data":["Q","eurusd","2026-12-11",1,1.08,1.09,1,1.10]}
            """, true);
        listener.onText(socket, "{\"messageType\":\"H\"}", true);
        listener.onText(socket, "x".repeat(70_000), true);

        assertThat(published).hasSize(1);
        assertThat(published.getFirst().get("EUR/USD").rate()).isEqualTo(1.09);
        listener.onClose(socket, 1000, "bye");
        assertThat(closed).isCompleted();
        assertThat(client.isStreaming()).isFalse();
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
