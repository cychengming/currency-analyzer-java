package com.currencyanalyzer.marketdata;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Parses a client subscribe frame. Pair text is a filter only: it is never used as a
 * file, bucket, or URL path, and rejected text is not copied into logs or replies.
 */
final class LiveRateSubscriptions {

    static final int MAX_PAIRS = 32;
    static final int MAX_MESSAGE_CHARS = 2048;

    private static final Pattern PAIR = Pattern.compile("[A-Z0-9]{2,16}/[A-Z]{3}");

    private LiveRateSubscriptions() {
    }

    static SubscriptionRequest parse(String payload, ObjectMapper objectMapper) {
        if (payload == null || payload.isBlank() || payload.length() > MAX_MESSAGE_CHARS || payload.indexOf('\0') >= 0) {
            return SubscriptionRequest.rejected();
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(payload);
        } catch (JsonProcessingException exception) {
            return SubscriptionRequest.rejected();
        }
        if (root == null || !root.isObject()) {
            return SubscriptionRequest.rejected();
        }
        JsonNode action = root.get("action");
        if (action == null || !action.isTextual() || !"subscribe".equals(action.asText())) {
            return SubscriptionRequest.rejected();
        }
        if (!root.has("pairs") || root.get("pairs").isNull()) {
            return SubscriptionRequest.all();
        }
        JsonNode pairs = root.get("pairs");
        if (!pairs.isArray()) {
            return SubscriptionRequest.rejected();
        }
        if (pairs.isEmpty()) {
            return SubscriptionRequest.all();
        }
        if (pairs.size() > MAX_PAIRS) {
            return SubscriptionRequest.rejected();
        }
        LinkedHashSet<String> accepted = new LinkedHashSet<>();
        for (JsonNode node : pairs) {
            if (node == null || !node.isTextual()) {
                return SubscriptionRequest.rejected();
            }
            String normalized = normalizePair(node.asText());
            if (normalized == null) {
                return SubscriptionRequest.rejected();
            }
            accepted.add(normalized);
        }
        return SubscriptionRequest.selected(Set.copyOf(accepted));
    }

    static String normalizePair(String raw) {
        if (raw == null || raw.indexOf('\0') >= 0) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > 32 || containsTraversal(trimmed)) {
            return null;
        }
        String upper = trimmed.toUpperCase(Locale.ROOT);
        if (!PAIR.matcher(upper).matches()) {
            return null;
        }
        return upper;
    }

    private static boolean containsTraversal(String value) {
        String lower = value.toLowerCase(Locale.ROOT);
        return lower.contains("..")
            || lower.contains("\\")
            || lower.contains("%")
            || lower.contains("//");
    }

    record SubscriptionRequest(boolean accepted, boolean allPairs, Set<String> pairs) {

        static SubscriptionRequest rejected() {
            return new SubscriptionRequest(false, false, Set.of());
        }

        static SubscriptionRequest all() {
            return new SubscriptionRequest(true, true, Set.of());
        }

        static SubscriptionRequest selected(Set<String> pairs) {
            return new SubscriptionRequest(true, false, Set.copyOf(pairs));
        }
    }
}
