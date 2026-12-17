package com.currencyanalyzer.marketdata;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.security.Principal;
import java.util.Map;

/**
 * Authenticated socket at {@code /ws/live-rates}. A client may send
 * {@code {"action":"subscribe","pairs":["EUR/USD"]}}. An omitted or empty
 * {@code pairs} array receives the same set as {@code GET /api/live-rates}.
 */
@Component
public class LiveRateWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(LiveRateWebSocketHandler.class);

    private final LiveRateBroadcaster broadcaster;
    private final MarketDataService marketDataService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public LiveRateWebSocketHandler(
        LiveRateBroadcaster broadcaster,
        MarketDataService marketDataService
    ) {
        this.broadcaster = broadcaster;
        this.marketDataService = marketDataService;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        session.setTextMessageSizeLimit(LiveRateSubscriptions.MAX_MESSAGE_CHARS);
        session.setBinaryMessageSizeLimit(1);
        if (!hasAuthenticatedPrincipal(session)) {
            session.close(CloseStatus.POLICY_VIOLATION);
            return;
        }
        if (!broadcaster.register(session)) {
            session.close(CloseStatus.SERVICE_OVERLOAD);
            return;
        }
        pushSnapshot(session);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        if (!message.isLast() || message.getPayloadLength() > LiveRateSubscriptions.MAX_MESSAGE_CHARS) {
            broadcaster.sendError(session, LiveRateBroadcaster.ERROR_SUBSCRIPTION);
            return;
        }
        LiveRateSubscriptions.SubscriptionRequest request =
            LiveRateSubscriptions.parse(message.getPayload(), objectMapper);
        if (!request.accepted()) {
            broadcaster.sendError(session, LiveRateBroadcaster.ERROR_SUBSCRIPTION);
            return;
        }
        broadcaster.updateSubscription(session, request.allPairs(), request.pairs());
        pushSnapshot(session);
    }

    @Override
    protected void handleBinaryMessage(WebSocketSession session, BinaryMessage message) {
        broadcaster.unregister(session);
        closeQuietly(session, CloseStatus.NOT_ACCEPTABLE);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        broadcaster.unregister(session);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        broadcaster.unregister(session);
        log.debug("Live-rate socket transport error for session {}", session.getId());
    }

    private void pushSnapshot(WebSocketSession session) {
        try {
            Map<String, LiveRate> rates = marketDataService.fetchLiveRates();
            broadcaster.sendSnapshot(session, rates == null ? Map.of() : rates);
        } catch (RuntimeException exception) {
            log.warn("Live rate snapshot unavailable for session {}", session.getId());
            broadcaster.sendError(session, LiveRateBroadcaster.ERROR_UNAVAILABLE);
        }
    }

    private static boolean hasAuthenticatedPrincipal(WebSocketSession session) {
        Principal principal = session.getPrincipal();
        if (principal == null || principal.getName() == null || principal.getName().isBlank()) {
            return false;
        }
        return !"anonymousUser".equals(principal.getName());
    }

    private static void closeQuietly(WebSocketSession session, CloseStatus status) {
        try {
            session.close(status);
        } catch (IOException exception) {
            log.debug("Failed to close live-rate session {}", session.getId());
        }
    }
}
