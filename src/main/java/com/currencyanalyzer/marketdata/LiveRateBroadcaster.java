package com.currencyanalyzer.marketdata;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

import java.io.IOException;
import java.security.Principal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Pushes quote JSON to open live-rate sockets. Payloads contain only pair, rate,
 * change, and changePercent. Client text is never forwarded.
 */
@Component
public class LiveRateBroadcaster implements LiveRatePublisher, UserAlertPush, DisposableBean {

    static final String ERROR_SUBSCRIPTION = "Invalid subscription";
    static final String ERROR_UNAVAILABLE = "Live rates unavailable";

    private static final Logger log = LoggerFactory.getLogger(LiveRateBroadcaster.class);
    private static final int DEFAULT_MAX_CLIENTS = 200;
    private static final int DEFAULT_SEND_TIME_LIMIT_MS = 5_000;
    private static final int DEFAULT_SEND_BUFFER_LIMIT_BYTES = 65_536;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final int maxClients;
    private final Executor dispatchExecutor;
    private final ExecutorService ownedExecutor;
    private final int sendTimeLimitMs;
    private final int sendBufferSizeLimit;
    private final ConcurrentHashMap<String, Client> clients = new ConcurrentHashMap<>();
    private final Object clientsLock = new Object();
    private final Object publishLock = new Object();
    private final AtomicBoolean dispatchScheduled = new AtomicBoolean();
    private long lastGeneration = Long.MIN_VALUE;
    private Map<String, LiveRate> latestSnapshot = Map.of();
    private Map<String, LiveRate> lastBroadcastSnapshot = Map.of();
    private volatile String streamSource = "poll";

    @Autowired
    public LiveRateBroadcaster() {
        this(
            DEFAULT_MAX_CLIENTS,
            Executors.newSingleThreadExecutor(task -> {
                Thread thread = new Thread(task, "live-rate-push");
                thread.setDaemon(true);
                return thread;
            }),
            true,
            DEFAULT_SEND_TIME_LIMIT_MS,
            DEFAULT_SEND_BUFFER_LIMIT_BYTES
        );
    }

    LiveRateBroadcaster(int maxClients) {
        this(maxClients, Runnable::run, false, 0, 0);
    }

    LiveRateBroadcaster(
        int maxClients,
        Executor dispatchExecutor,
        int sendTimeLimitMs,
        int sendBufferSizeLimit
    ) {
        this(maxClients, dispatchExecutor, false, sendTimeLimitMs, sendBufferSizeLimit);
    }

    private LiveRateBroadcaster(
        int maxClients,
        Executor dispatchExecutor,
        boolean ownsExecutor,
        int sendTimeLimitMs,
        int sendBufferSizeLimit
    ) {
        if (maxClients < 1) {
            throw new IllegalArgumentException("maxClients must be positive");
        }
        this.maxClients = maxClients;
        this.dispatchExecutor = dispatchExecutor == null ? Runnable::run : dispatchExecutor;
        this.ownedExecutor = ownsExecutor && dispatchExecutor instanceof ExecutorService exec ? exec : null;
        this.sendTimeLimitMs = Math.max(0, sendTimeLimitMs);
        this.sendBufferSizeLimit = Math.max(0, sendBufferSizeLimit);
    }

    @Override
    public void destroy() {
        if (ownedExecutor != null) {
            ownedExecutor.shutdownNow();
        }
    }

    boolean register(WebSocketSession session) {
        if (session == null || session.getId() == null || session.getId().isBlank()) {
            return false;
        }
        synchronized (clientsLock) {
            if (!clients.containsKey(session.getId()) && clients.size() >= maxClients) {
                return false;
            }
            WebSocketSession transport = wrapSession(session);
            clients.put(session.getId(), new Client(session.getId(), transport, principalName(session)));
            return true;
        }
    }

    private WebSocketSession wrapSession(WebSocketSession session) {
        if (sendTimeLimitMs <= 0 || sendBufferSizeLimit <= 0) {
            return session;
        }
        return new ConcurrentWebSocketSessionDecorator(
            session,
            sendTimeLimitMs,
            sendBufferSizeLimit,
            ConcurrentWebSocketSessionDecorator.OverflowStrategy.TERMINATE
        );
    }

    void unregister(WebSocketSession session) {
        if (session == null || session.getId() == null) {
            return;
        }
        synchronized (clientsLock) {
            clients.remove(session.getId());
        }
    }

    void updateSubscription(WebSocketSession session, boolean allPairs, Set<String> pairs) {
        Client client = clients.get(session.getId());
        if (client == null) {
            return;
        }
        client.selection = allPairs ? Selection.all() : Selection.only(pairs);
    }

    void sendSnapshot(WebSocketSession session, Map<String, LiveRate> snapshot) {
        Client client = clients.get(session.getId());
        if (client == null) {
            return;
        }
        Map<String, LiveRate> rates = filterRates(snapshot == null ? Map.of() : snapshot, client.selection);
        if (!client.send(writeMessage("snapshot", rates, List.of()))) {
            clients.remove(session.getId(), client);
        }
    }

    void sendError(WebSocketSession session, String error) {
        Client client = clients.get(session.getId());
        if (client == null) {
            return;
        }
        String code = ERROR_SUBSCRIPTION.equals(error) ? ERROR_SUBSCRIPTION : ERROR_UNAVAILABLE;
        if (!client.send(writeMessage("error", Map.of(), List.of(), code))) {
            clients.remove(session.getId(), client);
        }
    }

    @Override
    public void updateStreamSource(boolean tiingoActive) {
        String next = tiingoActive ? "tiingo" : "poll";
        boolean changed;
        synchronized (publishLock) {
            changed = !next.equals(streamSource);
            if (changed) {
                streamSource = next;
            }
        }
        if (!changed || clients.isEmpty()) {
            return;
        }
        String json = writeJson(Map.of("type", "status", "source", next));
        try {
            dispatchExecutor.execute(() -> broadcastFrame(json));
        } catch (RuntimeException exception) {
            log.debug("Failed to schedule live-rate status push");
        }
    }

    private void broadcastFrame(String json) {
        for (Client client : List.copyOf(clients.values())) {
            if (!client.send(json)) {
                clients.remove(client.id, client);
            }
        }
    }

    @Override
    public void publishFresh(long generation, Map<String, LiveRate> snapshot) {
        if (snapshot == null) {
            return;
        }
        Map<String, LiveRate> next = Map.copyOf(snapshot);
        boolean shouldSchedule;
        synchronized (publishLock) {
            if (generation <= lastGeneration) {
                return;
            }
            lastGeneration = generation;
            latestSnapshot = next;
            shouldSchedule = dispatchScheduled.compareAndSet(false, true);
        }
        if (shouldSchedule) {
            scheduleBroadcast();
        }
    }

    private void scheduleBroadcast() {
        try {
            dispatchExecutor.execute(this::drainBroadcast);
        } catch (RuntimeException exception) {
            dispatchScheduled.set(false);
        }
    }

    private void drainBroadcast() {
        RateUpdate update;
        synchronized (publishLock) {
            dispatchScheduled.set(false);
            Map<String, LiveRate> next = latestSnapshot;
            Map<String, LiveRate> changed = changedRates(lastBroadcastSnapshot, next);
            List<String> removed = removedPairs(lastBroadcastSnapshot, next);
            lastBroadcastSnapshot = next;
            if (!changed.isEmpty() || !removed.isEmpty()) {
                update = new RateUpdate(changed, removed);
            } else {
                update = null;
            }
        }
        if (update != null) {
            for (Client client : List.copyOf(clients.values())) {
                Selection selection = client.selection;
                Map<String, LiveRate> rates = filterRates(update.changed(), selection);
                List<String> removed = filterRemoved(update.removed(), selection);
                if (rates.isEmpty() && removed.isEmpty()) {
                    continue;
                }
                if (!client.send(writeMessage("update", rates, removed))) {
                    clients.remove(client.id, client);
                }
            }
        }
        boolean morePending;
        synchronized (publishLock) {
            morePending = lastBroadcastSnapshot != latestSnapshot && dispatchScheduled.compareAndSet(false, true);
        }
        if (morePending) {
            scheduleBroadcast();
        }
    }

    private String writeMessage(String type, Map<String, LiveRate> rates, List<String> removed) {
        return writeMessage(type, rates, removed, null);
    }

    private String writeMessage(String type, Map<String, LiveRate> rates, List<String> removed, String error) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", type);
        if (error != null) {
            body.put("error", error);
            return writeJson(body);
        }
        body.put("source", streamSource);
        body.put("rates", toQuotes(rates));
        if (!removed.isEmpty()) {
            body.put("removed", List.copyOf(removed));
        }
        return writeJson(body);
    }

    private String writeJson(Map<String, Object> body) {
        try {
            return objectMapper.writeValueAsString(body);
        } catch (JsonProcessingException exception) {
            log.warn("Failed to encode live rate push");
            return "{\"type\":\"error\",\"error\":\"" + ERROR_UNAVAILABLE + "\"}";
        }
    }

    private static Map<String, Map<String, Double>> toQuotes(Map<String, LiveRate> rates) {
        Map<String, Map<String, Double>> quotes = new LinkedHashMap<>();
        for (Map.Entry<String, LiveRate> entry : rates.entrySet()) {
            LiveRate rate = entry.getValue();
            if (!isFinite(rate) || LiveRateSubscriptions.normalizePair(entry.getKey()) == null) {
                continue;
            }
            Map<String, Double> quote = new LinkedHashMap<>();
            quote.put("rate", rate.rate());
            quote.put("change", rate.change());
            quote.put("changePercent", rate.changePercent());
            quotes.put(entry.getKey(), quote);
        }
        return quotes;
    }

    @Override
    public void pushToUsername(String username, UserAlertNotice notice) {
        if (username == null || username.isBlank() || "anonymousUser".equals(username) || notice == null) {
            return;
        }
        String pair = LiveRateSubscriptions.normalizePair(notice.pair());
        if (pair == null
            || !Double.isFinite(notice.percentChange())
            || !Double.isFinite(notice.oldRate())
            || !Double.isFinite(notice.newRate())) {
            return;
        }
        Map<String, Object> alert = new LinkedHashMap<>();
        alert.put("id", notice.id());
        alert.put("pair", pair);
        alert.put("alertType", notice.alertType() == null ? "" : notice.alertType());
        alert.put("percentChange", notice.percentChange());
        alert.put("oldRate", notice.oldRate());
        alert.put("newRate", notice.newRate());
        alert.put("timestamp", notice.timestamp() == null ? "" : notice.timestamp());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "alert");
        payload.put("alert", alert);
        String json;
        try {
            json = objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException exception) {
            return;
        }
        List<Client> failed = new ArrayList<>();
        for (Client client : clients.values()) {
            if (username.equals(client.username) && !client.send(json)) {
                failed.add(client);
            }
        }
        for (Client client : failed) {
            unregister(client.session);
        }
    }

    private static String principalName(WebSocketSession session) {
        Principal principal = session.getPrincipal();
        if (principal == null || principal.getName() == null) {
            return "";
        }
        return principal.getName();
    }

    private static Map<String, LiveRate> changedRates(Map<String, LiveRate> previous, Map<String, LiveRate> next) {
        Map<String, LiveRate> changed = new LinkedHashMap<>();
        for (Map.Entry<String, LiveRate> entry : next.entrySet()) {
            LiveRate rate = entry.getValue();
            if (!isFinite(rate)) {
                continue;
            }
            if (!rate.equals(previous.get(entry.getKey()))) {
                changed.put(entry.getKey(), rate);
            }
        }
        return Map.copyOf(changed);
    }

    private static List<String> removedPairs(Map<String, LiveRate> previous, Map<String, LiveRate> next) {
        List<String> removed = new ArrayList<>();
        for (String pair : previous.keySet()) {
            if (!next.containsKey(pair) && LiveRateSubscriptions.normalizePair(pair) != null) {
                removed.add(pair);
            }
        }
        return List.copyOf(removed);
    }

    private static Map<String, LiveRate> filterRates(Map<String, LiveRate> rates, Selection selection) {
        if (selection.allPairs()) {
            return rates;
        }
        Map<String, LiveRate> filtered = new LinkedHashMap<>();
        for (String pair : selection.pairs()) {
            LiveRate rate = rates.get(pair);
            if (rate != null) {
                filtered.put(pair, rate);
            }
        }
        return filtered;
    }

    private static List<String> filterRemoved(List<String> removed, Selection selection) {
        if (selection.allPairs()) {
            return removed;
        }
        List<String> filtered = new ArrayList<>();
        for (String pair : removed) {
            if (selection.pairs().contains(pair)) {
                filtered.add(pair);
            }
        }
        return filtered;
    }

    private static boolean isFinite(LiveRate rate) {
        return rate != null
            && Double.isFinite(rate.rate())
            && Double.isFinite(rate.change())
            && Double.isFinite(rate.changePercent());
    }

    private record RateUpdate(Map<String, LiveRate> changed, List<String> removed) {
    }

    private record Selection(boolean allPairs, Set<String> pairs) {
        private static final Selection ALL = new Selection(true, Set.of());

        static Selection all() {
            return ALL;
        }

        static Selection only(Set<String> pairs) {
            return new Selection(false, Set.copyOf(pairs));
        }
    }

    private static final class Client {
        private final String id;
        private final WebSocketSession session;
        private final String username;
        private final Object sendLock = new Object();
        private volatile Selection selection = Selection.all();

        private Client(String id, WebSocketSession session, String username) {
            this.id = id;
            this.session = session;
            this.username = username == null ? "" : username;
        }

        private boolean send(String json) {
            if (!session.isOpen()) {
                return false;
            }
            synchronized (sendLock) {
                if (!session.isOpen()) {
                    return false;
                }
                try {
                    session.sendMessage(new TextMessage(json));
                    return true;
                } catch (IOException | RuntimeException exception) {
                    log.debug("Dropping live-rate session {}", id);
                    return false;
                }
            }
        }
    }
}
