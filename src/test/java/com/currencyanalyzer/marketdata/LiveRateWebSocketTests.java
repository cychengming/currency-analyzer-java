package com.currencyanalyzer.marketdata;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LiveRateWebSocketTests {

    private static final LiveRate EUR = new LiveRate(1.1, 0.01, 0.5);
    private static final LiveRate GBP = new LiveRate(1.27, -0.02, -1.0);
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void rejectsTraversalAndDoesNotEchoThePayload() {
        assertThat(LiveRateSubscriptions.parse(
            "{\"action\":\"subscribe\",\"pairs\":[\"../etc/passwd\"]}",
            objectMapper
        ).accepted()).isFalse();
        assertThat(LiveRateSubscriptions.parse(
            "{\"action\":\"subscribe\",\"pairs\":[\"EUR/USD/../../../secret\"]}",
            objectMapper
        ).accepted()).isFalse();
        assertThat(LiveRateSubscriptions.parse(
            "{\"action\":\"subscribe\",\"pairs\":[\"%2e%2e/%2e%2e/secret\"]}",
            objectMapper
        ).accepted()).isFalse();
        assertThat(LiveRateSubscriptions.parse(
            "{\"action\":\"subscribe\",\"pairs\":[\"..\\\\..\\\\windows\"]}",
            objectMapper
        ).accepted()).isFalse();

        LiveRateSubscriptions.SubscriptionRequest selected = LiveRateSubscriptions.parse(
            "{\"action\":\"subscribe\",\"pairs\":[\" eur/usd \",\"GOLD/USD\"]}",
            objectMapper
        );
        assertThat(selected.accepted()).isTrue();
        assertThat(selected.allPairs()).isFalse();
        assertThat(selected.pairs()).containsExactlyInAnyOrder("EUR/USD", "GOLD/USD");

        LiveRateSubscriptions.SubscriptionRequest all = LiveRateSubscriptions.parse(
            "{\"action\":\"subscribe\",\"pairs\":[]}",
            objectMapper
        );
        assertThat(all.accepted()).isTrue();
        assertThat(all.allPairs()).isTrue();
        assertThat(LiveRateSubscriptions.parse("{\"action\":\"subscribe\"}", objectMapper).allPairs()).isTrue();
        assertThat(LiveRateSubscriptions.parse(null, objectMapper).accepted()).isFalse();
        assertThat(LiveRateSubscriptions.parse("{\"action\":\"unsubscribe\"}", objectMapper).accepted()).isFalse();
        assertThat(LiveRateSubscriptions.parse("{\"action\":\"subscribe\",\"pairs\":\"EUR/USD\"}", objectMapper).accepted()).isFalse();
        assertThat(LiveRateSubscriptions.parse("{\"action\":\"subscribe\",\"pairs\":[\"EUR/USD\", 1]}", objectMapper).accepted()).isFalse();

        StringBuilder tooMany = new StringBuilder("{\"action\":\"subscribe\",\"pairs\":[");
        for (int index = 0; index < 33; index++) {
            if (index > 0) {
                tooMany.append(',');
            }
            tooMany.append("\"AA").append((char) ('A' + (index % 26))).append("/USD\"");
        }
        tooMany.append("]}");
        assertThat(LiveRateSubscriptions.parse(tooMany.toString(), objectMapper).accepted()).isFalse();
    }

    @Test
    void pushesOnlyChangedPairsAndKeepsSecretsOutOfTheFrame() throws Exception {
        LiveRateBroadcaster broadcaster = new LiveRateBroadcaster(4);
        List<String> messages = new ArrayList<>();
        WebSocketSession session = openSession("desk", messages);
        assertThat(broadcaster.register(session)).isTrue();

        broadcaster.publishFresh(1, Map.of("EUR/USD", EUR, "GBP/USD", GBP));
        broadcaster.publishFresh(2, Map.of("EUR/USD", EUR, "GBP/USD", GBP));
        broadcaster.publishFresh(1, Map.of("EUR/USD", new LiveRate(9, 9, 9)));

        assertThat(messages).hasSize(1);
        JsonNode update = objectMapper.readTree(messages.getFirst());
        assertThat(update.get("type").asText()).isEqualTo("update");
        assertThat(update.get("source").asText()).isEqualTo("poll");
        assertThat(update.get("rates").fieldNames()).toIterable().containsExactlyInAnyOrder("EUR/USD", "GBP/USD");
        assertThat(update.get("rates").get("EUR/USD").fieldNames()).toIterable()
            .containsExactly("rate", "change", "changePercent");
        assertThat(messages.getFirst())
            .doesNotContain("password")
            .doesNotContain("api-key")
            .doesNotContain("authorization")
            .doesNotContain("CA_SESSION");

        broadcaster.publishFresh(3, Map.of("EUR/USD", new LiveRate(1.2, 0.1, 1.0)));
        JsonNode removed = objectMapper.readTree(messages.get(1));
        assertThat(removed.get("rates").fieldNames()).toIterable().containsExactly("EUR/USD");
        assertThat(removed.get("removed")).hasSize(1);
        assertThat(removed.get("removed").get(0).asText()).isEqualTo("GBP/USD");

        broadcaster.updateSubscription(session, false, Set.of("EUR/USD"));
        broadcaster.publishFresh(4, Map.of(
            "EUR/USD", new LiveRate(1.3, 0.2, 2.0),
            "GBP/USD", new LiveRate(1.4, 0.1, 1.0)
        ));
        JsonNode filtered = objectMapper.readTree(messages.get(2));
        assertThat(filtered.get("rates").fieldNames()).toIterable().containsExactly("EUR/USD");
        assertThat(filtered.has("removed")).isFalse();

        broadcaster.updateSubscription(session, true, Set.of());
        broadcaster.publishFresh(5, Map.of(
            "EUR/USD", new LiveRate(Double.NaN, 1, 1),
            "GBP/USD", new LiveRate(1.5, 0.2, 2.0)
        ));
        JsonNode finiteOnly = objectMapper.readTree(messages.get(3));
        assertThat(finiteOnly.get("rates").fieldNames()).toIterable().containsExactly("GBP/USD");
        assertThat(finiteOnly.toString()).doesNotContain("NaN");
    }

    @Test
    void socketSendsASnapshotThenFiltersAndRejectsTraversalWithoutEcho() throws Exception {
        MarketDataService marketData = mock(MarketDataService.class);
        when(marketData.fetchLiveRates()).thenReturn(Map.of("EUR/USD", EUR, "GBP/USD", GBP));
        LiveRateBroadcaster broadcaster = new LiveRateBroadcaster(1);
        LiveRateWebSocketHandler handler = new LiveRateWebSocketHandler(broadcaster, marketData);

        List<String> messages = new ArrayList<>();
        WebSocketSession session = openSession("alice", messages);
        handler.afterConnectionEstablished(session);

        JsonNode snapshot = objectMapper.readTree(messages.getFirst());
        assertThat(snapshot.get("type").asText()).isEqualTo("snapshot");
        assertThat(snapshot.get("rates").size()).isEqualTo(2);

        handler.handleTextMessage(session, new TextMessage("{\"action\":\"subscribe\"}", false));
        assertThat(objectMapper.readTree(messages.get(1)).get("error").asText()).isEqualTo("Invalid subscription");

        handler.handleTextMessage(session, new TextMessage(
            "{\"action\":\"subscribe\",\"pairs\":[\"../etc/passwd\"]}"
        ));
        JsonNode error = objectMapper.readTree(messages.get(2));
        assertThat(error.get("type").asText()).isEqualTo("error");
        assertThat(error.get("error").asText()).isEqualTo("Invalid subscription");
        assertThat(messages.get(2)).doesNotContain("passwd").doesNotContain("..");

        broadcaster.publishFresh(1, Map.of(
            "EUR/USD", new LiveRate(1.2, 0.11, 1.1),
            "GBP/USD", new LiveRate(1.4, 0.1, 1.0)
        ));
        JsonNode stillAll = objectMapper.readTree(messages.get(3));
        assertThat(stillAll.get("rates").fieldNames()).toIterable().containsExactlyInAnyOrder("EUR/USD", "GBP/USD");

        handler.handleTextMessage(session, new TextMessage(
            "{\"action\":\"subscribe\",\"pairs\":[\"EUR/USD\"]}"
        ));
        JsonNode filteredSnapshot = objectMapper.readTree(messages.get(4));
        assertThat(filteredSnapshot.get("type").asText()).isEqualTo("snapshot");
        assertThat(filteredSnapshot.get("rates").fieldNames()).toIterable().containsExactly("EUR/USD");

        WebSocketSession overflow = openSession("bob", new ArrayList<>());
        handler.afterConnectionEstablished(overflow);
        verify(overflow).close(CloseStatus.SERVICE_OVERLOAD);
    }

    @Test
    void missingPrincipalAndBinaryFramesAreClosed() throws Exception {
        MarketDataService marketData = mock(MarketDataService.class);
        LiveRateBroadcaster broadcaster = new LiveRateBroadcaster(2);
        LiveRateWebSocketHandler handler = new LiveRateWebSocketHandler(broadcaster, marketData);

        WebSocketSession anonymous = openSession("anon", new ArrayList<>());
        when(anonymous.getPrincipal()).thenReturn(null);
        handler.afterConnectionEstablished(anonymous);
        verify(anonymous).close(CloseStatus.POLICY_VIOLATION);

        List<String> messages = new ArrayList<>();
        WebSocketSession session = openSession("carol", messages);
        when(marketData.fetchLiveRates()).thenThrow(new IllegalStateException("provider down"));
        handler.afterConnectionEstablished(session);
        assertThat(objectMapper.readTree(messages.getFirst()).get("error").asText())
            .isEqualTo("Live rates unavailable");

        handler.handleBinaryMessage(session, new BinaryMessage(ByteBuffer.wrap("nope".getBytes(StandardCharsets.UTF_8))));
        verify(session).close(CloseStatus.NOT_ACCEPTABLE);
        broadcaster.publishFresh(1, Map.of("EUR/USD", EUR));
        assertThat(messages).hasSize(1);
    }

    @Test
    void emptySubscriptionReceivesTheFullSnapshot() throws Exception {
        MarketDataService marketData = mock(MarketDataService.class);
        when(marketData.fetchLiveRates()).thenReturn(Map.of("EUR/USD", EUR, "NDX/USD", new LiveRate(18000, 10, 0.1)));
        LiveRateBroadcaster broadcaster = new LiveRateBroadcaster(2);
        LiveRateWebSocketHandler handler = new LiveRateWebSocketHandler(broadcaster, marketData);
        List<String> messages = new ArrayList<>();
        WebSocketSession session = openSession("dana", messages);
        handler.afterConnectionEstablished(session);
        handler.handleTextMessage(session, new TextMessage("{\"action\":\"subscribe\",\"pairs\":[]}"));

        JsonNode snapshot = objectMapper.readTree(messages.get(1));
        assertThat(snapshot.get("type").asText()).isEqualTo("snapshot");
        assertThat(snapshot.get("rates").fieldNames()).toIterable().containsExactlyInAnyOrder("EUR/USD", "NDX/USD");
    }

    @Test
    void dropsClosedSessionsInvalidFramesAndUnsafePairText() throws Exception {
        assertThatThrownBy(() -> new LiveRateBroadcaster(0)).isInstanceOf(IllegalArgumentException.class);
        assertThat(LiveRateSubscriptions.normalizePair(null)).isNull();
        assertThat(LiveRateSubscriptions.normalizePair(" ")).isNull();
        assertThat(LiveRateSubscriptions.normalizePair("EUR/US")).isNull();
        assertThat(LiveRateSubscriptions.normalizePair("EUR/USD\u0000")).isNull();
        assertThat(LiveRateSubscriptions.normalizePair("http://evil.example/EUR")).isNull();
        assertThat(LiveRateSubscriptions.normalizePair("A".repeat(40))).isNull();
        assertThat(LiveRateSubscriptions.parse("", objectMapper).accepted()).isFalse();
        assertThat(LiveRateSubscriptions.parse("not-json", objectMapper).accepted()).isFalse();
        assertThat(LiveRateSubscriptions.parse("[]", objectMapper).accepted()).isFalse();
        assertThat(LiveRateSubscriptions.parse("{\"action\":\"subscribe\",\"pairs\":null}", objectMapper).allPairs()).isTrue();
        assertThat(LiveRateSubscriptions.parse("x".repeat(LiveRateSubscriptions.MAX_MESSAGE_CHARS + 1), objectMapper).accepted())
            .isFalse();

        LiveRateBroadcaster broadcaster = new LiveRateBroadcaster(1);
        assertThat(broadcaster.register(null)).isFalse();
        broadcaster.unregister(null);
        WebSocketSession blankId = openSession("blank-id", new ArrayList<>());
        when(blankId.getId()).thenReturn(" ");
        assertThat(broadcaster.register(blankId)).isFalse();
        WebSocketSession missingId = mock(WebSocketSession.class);
        when(missingId.getId()).thenReturn(null);
        broadcaster.unregister(missingId);

        List<String> messages = new ArrayList<>();
        WebSocketSession session = openSession("erin", messages);
        assertThat(broadcaster.register(session)).isTrue();
        assertThat(broadcaster.register(session)).isTrue();
        WebSocketSession stranger = openSession("frank", new ArrayList<>());
        assertThat(broadcaster.register(stranger)).isFalse();
        broadcaster.updateSubscription(stranger, false, Set.of("GBP/USD"));
        broadcaster.sendSnapshot(stranger, null);
        broadcaster.sendError(stranger, "not-a-public-error");

        broadcaster.updateSubscription(session, false, Set.of("GBP/USD"));
        broadcaster.publishFresh(1, Map.of("EUR/USD", EUR, "GBP/USD", GBP, "../secret", EUR));
        JsonNode first = objectMapper.readTree(messages.getFirst());
        assertThat(first.get("rates").fieldNames()).toIterable().containsExactly("GBP/USD");
        assertThat(first.toString()).doesNotContain("secret").doesNotContain("..");

        broadcaster.publishFresh(2, Map.of("EUR/USD", new LiveRate(1.2, 0.1, 1.0)));
        JsonNode removed = objectMapper.readTree(messages.get(1));
        assertThat(removed.get("removed").get(0).asText()).isEqualTo("GBP/USD");

        when(session.isOpen()).thenReturn(true, false);
        broadcaster.publishFresh(3, Map.of("EUR/USD", new LiveRate(1.3, 0.2, 2.0)));
        assertThat(messages).hasSize(2);
        broadcaster.publishFresh(4, Map.of("EUR/USD", new LiveRate(1.0, Double.POSITIVE_INFINITY, Double.NaN)));

        WebSocketSession noisy = openSession("gina", new ArrayList<>());
        LiveRateBroadcaster second = new LiveRateBroadcaster(2);
        assertThat(second.register(noisy)).isTrue();
        doThrow(new IOException("closed")).when(noisy).sendMessage(any());
        second.publishFresh(1, Map.of("EUR/USD", EUR));
        second.publishFresh(2, Map.of("EUR/USD", new LiveRate(1.4, 0.3, 3.0)));
        second.publishFresh(3, null);

        MarketDataService marketData = mock(MarketDataService.class);
        when(marketData.fetchLiveRates()).thenReturn(null);
        LiveRateWebSocketHandler handler = new LiveRateWebSocketHandler(second, marketData);
        List<String> handlerMessages = new ArrayList<>();
        WebSocketSession handlerSession = openSession("hank", handlerMessages);
        handler.afterConnectionEstablished(handlerSession);
        assertThat(objectMapper.readTree(handlerMessages.getFirst()).get("rates").size()).isZero();

        handler.handleTextMessage(handlerSession, new TextMessage("x".repeat(LiveRateSubscriptions.MAX_MESSAGE_CHARS + 1)));
        assertThat(objectMapper.readTree(handlerMessages.get(1)).get("error").asText())
            .isEqualTo("Invalid subscription");

        WebSocketSession anonymousName = openSession("anon-name", new ArrayList<>());
        when(anonymousName.getPrincipal()).thenReturn(() -> "anonymousUser");
        handler.afterConnectionEstablished(anonymousName);
        verify(anonymousName).close(CloseStatus.POLICY_VIOLATION);

        WebSocketSession blankName = openSession("blank-name", new ArrayList<>());
        when(blankName.getPrincipal()).thenReturn(() -> " ");
        handler.afterConnectionEstablished(blankName);
        verify(blankName).close(CloseStatus.POLICY_VIOLATION);

        doThrow(new IOException("close failed")).when(handlerSession).close(any());
        handler.handleBinaryMessage(handlerSession, new BinaryMessage(ByteBuffer.wrap(new byte[] {1})));
        handler.handleTransportError(handlerSession, new IOException("reset"));
        second.publishFresh(4, Map.of("EUR/USD", new LiveRate(9, 9, 9)));
        assertThat(handlerMessages).hasSize(2);
    }

    @Test
    void alertFrameGoesOnlyToThatUsersOpenSockets() throws Exception {
        LiveRateBroadcaster broadcaster = new LiveRateBroadcaster(4);
        List<String> aliceTab = new ArrayList<>();
        List<String> aliceOtherTab = new ArrayList<>();
        List<String> bobTab = new ArrayList<>();
        WebSocketSession alice = openSession("alice-1", aliceTab);
        WebSocketSession aliceAgain = openSession("alice-2", aliceOtherTab);
        WebSocketSession bob = openSession("bob-1", bobTab);
        when(bob.getPrincipal()).thenReturn(() -> "bob");
        assertThat(broadcaster.register(alice)).isTrue();
        assertThat(broadcaster.register(aliceAgain)).isTrue();
        assertThat(broadcaster.register(bob)).isTrue();

        broadcaster.pushToUsername("alice", new UserAlertNotice(
            7, "EUR/USD", "cross_above", 0.4, 1.08, 1.10, "2026-12-11T00:00:00Z"
        ));
        broadcaster.pushToUsername("anonymousUser", new UserAlertNotice(
            8, "EUR/USD", "cross_above", 0.4, 1.08, 1.10, "2026-12-11T00:00:00Z"
        ));
        broadcaster.pushToUsername("alice", new UserAlertNotice(
            9, "../secret", "cross_above", 0.4, 1.08, 1.10, "2026-12-11T00:00:00Z"
        ));

        assertThat(bobTab).isEmpty();
        assertThat(aliceTab).hasSize(1);
        assertThat(aliceOtherTab).hasSize(1);
        JsonNode alert = objectMapper.readTree(aliceTab.getFirst());
        assertThat(alert.get("type").asText()).isEqualTo("alert");
        assertThat(alert.get("alert").get("id").asLong()).isEqualTo(7);
        assertThat(alert.get("alert").get("pair").asText()).isEqualTo("EUR/USD");
        assertThat(alert.toString()).doesNotContain("password").doesNotContain("@").doesNotContain("secret");
    }

    @Test
    void alertPushIgnoresBlankTargetsAndDropsASocketThatCannotSend() throws Exception {
        LiveRateBroadcaster broadcaster = new LiveRateBroadcaster(4);
        List<String> messages = new ArrayList<>();
        WebSocketSession session = openSession("alice-closed", messages);
        doThrow(new IOException("reset")).when(session).sendMessage(any());
        WebSocketSession nameless = openSession("nameless", new ArrayList<>());
        when(nameless.getPrincipal()).thenReturn(null);
        assertThat(broadcaster.register(session)).isTrue();
        assertThat(broadcaster.register(nameless)).isTrue();

        broadcaster.pushToUsername(" ", new UserAlertNotice(1, "EUR/USD", "cross_above", 0.1, 1, 1.1, null));
        broadcaster.pushToUsername("alice", null);
        broadcaster.pushToUsername("alice", new UserAlertNotice(1, "nope", "cross_above", Double.NaN, 1, 1, null));
        broadcaster.pushToUsername("alice", new UserAlertNotice(1, "EUR/USD", null, 0.1, 1, 1.1, null));

        assertThat(messages).isEmpty();
        broadcaster.publishFresh(1, Map.of("EUR/USD", EUR));
        assertThat(messages).isEmpty();
    }

    @Test
    void publishFreshDoesNotBlockCallerOnSlowClientAndCoalescesPendingTicks() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        LiveRateBroadcaster broadcaster = new LiveRateBroadcaster(4, executor, 5_000, 65_536);
        try {
            CountDownLatch firstSendEntered = new CountDownLatch(1);
            CountDownLatch releaseFirstSend = new CountDownLatch(1);
            List<String> slowMessages = new CopyOnWriteArrayList<>();
            WebSocketSession slowSession = mock(WebSocketSession.class);
            when(slowSession.getId()).thenReturn("slow-1");
            when(slowSession.isOpen()).thenReturn(true);
            when(slowSession.getPrincipal()).thenReturn(() -> "alice");
            doAnswer(invocation -> {
                TextMessage message = invocation.getArgument(0);
                slowMessages.add(message.getPayload());
                if (slowMessages.size() == 1) {
                    firstSendEntered.countDown();
                    releaseFirstSend.await(2, TimeUnit.SECONDS);
                }
                return null;
            }).when(slowSession).sendMessage(any());

            assertThat(broadcaster.register(slowSession)).isTrue();

            broadcaster.publishFresh(1, Map.of("EUR/USD", new LiveRate(1.10, 0, 0)));
            assertThat(firstSendEntered.await(2, TimeUnit.SECONDS)).isTrue();

            // Must return immediately while the first send is still blocked, and coalesce ticks 2 and 3.
            broadcaster.publishFresh(2, Map.of("EUR/USD", new LiveRate(1.11, 0, 0)));
            broadcaster.publishFresh(3, Map.of("EUR/USD", new LiveRate(1.12, 0, 0)));
            assertThat(slowMessages).hasSize(1);

            releaseFirstSend.countDown();
            for (int i = 0; i < 40 && slowMessages.size() < 2; i++) {
                Thread.sleep(15);
            }
            assertThat(slowMessages).hasSize(2);
            JsonNode latest = objectMapper.readTree(slowMessages.get(1));
            assertThat(latest.get("rates").get("EUR/USD").get("rate").asDouble()).isEqualTo(1.12);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void broadcastsStreamSourceTransitionsAndTagsSnapshots() throws Exception {
        LiveRateBroadcaster preClient = new LiveRateBroadcaster(4);
        preClient.updateStreamSource(true);
        List<String> lateMessages = new ArrayList<>();
        WebSocketSession lateSession = openSession("late-user", lateMessages);
        assertThat(preClient.register(lateSession)).isTrue();
        preClient.sendSnapshot(lateSession, Map.of("EUR/USD", EUR));
        assertThat(objectMapper.readTree(lateMessages.getFirst()).get("source").asText()).isEqualTo("tiingo");

        LiveRateBroadcaster broadcaster = new LiveRateBroadcaster(4);
        List<String> messages = new ArrayList<>();
        WebSocketSession session = openSession("source-user", messages);
        WebSocketSession broken = openSession("broken-source-user", new ArrayList<>());
        doThrow(new IOException("closed")).when(broken).sendMessage(any());
        assertThat(broadcaster.register(session)).isTrue();
        assertThat(broadcaster.register(broken)).isTrue();

        broadcaster.sendSnapshot(session, Map.of("EUR/USD", EUR));
        JsonNode initialSnapshot = objectMapper.readTree(messages.get(0));
        assertThat(initialSnapshot.get("type").asText()).isEqualTo("snapshot");
        assertThat(initialSnapshot.get("source").asText()).isEqualTo("poll");

        // Transition false -> true emits one status frame and drops the failed client; repeated true is a no-op.
        broadcaster.updateStreamSource(true);
        broadcaster.updateStreamSource(true);
        assertThat(messages).hasSize(2);
        JsonNode status = objectMapper.readTree(messages.get(1));
        assertThat(status.get("type").asText()).isEqualTo("status");
        assertThat(status.get("source").asText()).isEqualTo("tiingo");

        broadcaster.publishFresh(1, Map.of("EUR/USD", new LiveRate(1.10005, 0.01, 0.5)));
        assertThat(messages).hasSize(3);
        JsonNode tiingoUpdate = objectMapper.readTree(messages.get(2));
        assertThat(tiingoUpdate.get("type").asText()).isEqualTo("update");
        assertThat(tiingoUpdate.get("source").asText()).isEqualTo("tiingo");

        // Transition true -> false emits poll status frame.
        broadcaster.updateStreamSource(false);
        assertThat(messages).hasSize(4);
        JsonNode pollStatus = objectMapper.readTree(messages.get(3));
        assertThat(pollStatus.get("type").asText()).isEqualTo("status");
        assertThat(pollStatus.get("source").asText()).isEqualTo("poll");
    }

    private WebSocketSession openSession(String id, List<String> messages) throws Exception {
        WebSocketSession session = mock(WebSocketSession.class);
        Principal principal = () -> "alice";
        when(session.getId()).thenReturn(id);
        when(session.isOpen()).thenReturn(true);
        when(session.getPrincipal()).thenReturn(principal);
        doAnswer(invocation -> {
            TextMessage message = invocation.getArgument(0);
            messages.add(message.getPayload());
            return null;
        }).when(session).sendMessage(any());
        return session;
    }
}
