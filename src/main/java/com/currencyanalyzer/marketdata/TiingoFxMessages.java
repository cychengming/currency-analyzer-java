package com.currencyanalyzer.marketdata;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Tiingo FX websocket frames. Quote arrays use the level-4 layout:
 * 0 type, 1 ticker, 2 date, 3 bidSize, 4 bidPrice, 5 mid, 6 askSize, 7 askPrice.
 * The token is placed in the subscribe body and is never written to a log here.
 */
final class TiingoFxMessages {

    static final String ENDPOINT = "wss://api.tiingo.com/fx";
    static final int THRESHOLD_LEVEL = 4;

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int MID_INDEX = 5;
    private static final int MAX_TEXT_CHARS = 65_536;
    private static final Set<String> FX_PAIRS = Set.of(
        "EUR/USD",
        "GBP/USD",
        "USD/JPY",
        "USD/CHF",
        "AUD/USD",
        "USD/CAD",
        "NZD/USD",
        "USD/CNY"
    );

    private TiingoFxMessages() {
    }

    static boolean isFxPair(String pair) {
        return pair != null && FX_PAIRS.contains(pair);
    }

    static String toTicker(String pair) {
        if (pair == null || !isFxPair(pair)) {
            return null;
        }
        return pair.replace("/", "").toLowerCase(Locale.ROOT);
    }

    static String subscribeJson(String token, List<String> tickers) throws java.io.IOException {
        ObjectNode root = MAPPER.createObjectNode();
        root.put("eventName", "subscribe");
        root.put("authorization", token == null ? "" : token);
        ObjectNode eventData = root.putObject("eventData");
        eventData.put("thresholdLevel", THRESHOLD_LEVEL);
        ArrayNode tickerNode = eventData.putArray("tickers");
        if (tickers != null) {
            for (String ticker : tickers) {
                if (ticker != null && !ticker.isBlank()) {
                    tickerNode.add(ticker);
                }
            }
        }
        return MAPPER.writeValueAsString(root);
    }

    static Optional<Quote> parseQuote(String text) {
        if (text == null || text.isBlank() || text.length() > MAX_TEXT_CHARS) {
            return Optional.empty();
        }
        try {
            JsonNode root = MAPPER.readTree(text);
            if (!"A".equals(textOf(root.get("messageType")))) {
                return Optional.empty();
            }
            JsonNode data = root.get("data");
            if (data == null || !data.isArray() || data.size() <= MID_INDEX) {
                return Optional.empty();
            }
            if (!"Q".equals(textOf(data.get(0)))) {
                return Optional.empty();
            }
            String pair = pairFromTicker(textOf(data.get(1)));
            JsonNode midNode = data.get(MID_INDEX);
            if (pair == null || midNode == null || !midNode.isNumber()) {
                return Optional.empty();
            }
            double mid = midNode.asDouble();
            if (!Double.isFinite(mid) || mid <= 0) {
                return Optional.empty();
            }
            return Optional.of(new Quote(pair, mid));
        } catch (JsonProcessingException | RuntimeException exception) {
            return Optional.empty();
        }
    }

    static String pairFromTicker(String ticker) {
        if (ticker == null) {
            return null;
        }
        StringBuilder compact = new StringBuilder(6);
        for (int index = 0; index < ticker.length(); index++) {
            char character = ticker.charAt(index);
            if (character == '/' || character == ' ' || character == '-') {
                continue;
            }
            if (character >= 'a' && character <= 'z') {
                compact.append((char) (character - 32));
            } else if (character >= 'A' && character <= 'Z') {
                compact.append(character);
            } else {
                return null;
            }
        }
        if (compact.length() != 6) {
            return null;
        }
        String pair = compact.substring(0, 3) + "/" + compact.substring(3);
        return isFxPair(pair) ? pair : null;
    }

    private static String textOf(JsonNode node) {
        if (node == null || node.isNull()) {
            return "";
        }
        return node.asText("");
    }

    record Quote(String pair, double mid) {
    }
}
