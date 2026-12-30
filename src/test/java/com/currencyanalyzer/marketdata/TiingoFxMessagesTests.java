package com.currencyanalyzer.marketdata;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TiingoFxMessagesTests {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void parsesALevelFourQuoteAndIgnoresOtherFrames() throws Exception {
        assertThat(TiingoFxMessages.parseQuote("""
            {"service":"fx","messageType":"A","data":["Q","eurusd","2026-12-11T00:00:00Z",1000,1.1,1.105,1000,1.11]}
            """)).contains(new TiingoFxMessages.Quote("EUR/USD", 1.105));
        assertThat(TiingoFxMessages.parseQuote("""
            {"messageType":"A","data":["Q","USD/CNY","2026-12-11",1,7.1,7.2,1,7.3]}
            """)).contains(new TiingoFxMessages.Quote("USD/CNY", 7.2));
        assertThat(TiingoFxMessages.parseQuote("""
            {"service":"fx","messageType":"A","data":["Q","xauusd","2026-12-11T00:00:00Z",10,2650.10,2650.25,10,2650.40]}
            """)).contains(new TiingoFxMessages.Quote("GOLD/USD", 2650.25));
        assertThat(TiingoFxMessages.parseQuote("""
            {"service":"fx","messageType":"A","data":["Q","xagusd","2026-12-11T00:00:00Z",10,30.10,30.125,10,30.15]}
            """)).contains(new TiingoFxMessages.Quote("SILVER/USD", 30.125));

        assertThat(TiingoFxMessages.parseQuote("{\"messageType\":\"H\"}")).isEmpty();
        assertThat(TiingoFxMessages.parseQuote("{\"messageType\":\"I\",\"data\":{\"subscriptionId\":1}}")).isEmpty();
        assertThat(TiingoFxMessages.parseQuote("{\"messageType\":\"E\",\"response\":{\"message\":\"bad token secret-token\"}}")).isEmpty();
        assertThat(TiingoFxMessages.parseQuote("{\"messageType\":\"A\",\"data\":[\"T\",\"eurusd\",\"2026-12-11\",1,1.1,1.2]}")).isEmpty();
        assertThat(TiingoFxMessages.parseQuote("{\"messageType\":\"A\",\"data\":[\"Q\",\"eurusd\",\"2026-12-11\",1,1.1,0]}")).isEmpty();
        assertThat(TiingoFxMessages.parseQuote("{\"messageType\":\"A\",\"data\":[\"Q\",\"btcusd\",\"2026-12-11\",1,1,2,1,3]}")).isEmpty();
        assertThat(TiingoFxMessages.parseQuote("not-json")).isEmpty();
        assertThat(TiingoFxMessages.pairFromTicker("eurusd")).isEqualTo("EUR/USD");
        assertThat(TiingoFxMessages.pairFromTicker("XAU/USD")).isEqualTo("GOLD/USD");
        assertThat(TiingoFxMessages.pairFromTicker("XAG/USD")).isEqualTo("SILVER/USD");
        assertThat(TiingoFxMessages.toTicker("GBP/USD")).isEqualTo("gbpusd");
        assertThat(TiingoFxMessages.toTicker("GOLD/USD")).isEqualTo("xauusd");
        assertThat(TiingoFxMessages.toTicker("SILVER/USD")).isEqualTo("xagusd");
        assertThat(TiingoFxMessages.toTicker("WTI/USD")).isNull();
        assertThat(TiingoFxMessages.toTicker(null)).isNull();
        assertThat(TiingoFxMessages.pairFromTicker(null)).isNull();
        assertThat(TiingoFxMessages.pairFromTicker("eur usd!")).isNull();
        assertThat(TiingoFxMessages.pairFromTicker("EUR")).isNull();
        assertThat(TiingoFxMessages.parseQuote(null)).isEmpty();
        assertThat(TiingoFxMessages.parseQuote(" ")).isEmpty();
        assertThat(TiingoFxMessages.parseQuote("x".repeat(70_000))).isEmpty();
        assertThat(TiingoFxMessages.parseQuote("{\"messageType\":\"A\"}")).isEmpty();
        assertThat(TiingoFxMessages.parseQuote("{\"messageType\":\"A\",\"data\":[\"Q\",null,\"d\",1,1,\"nope\"]}")).isEmpty();
        assertThat(TiingoFxMessages.subscribeJson(null, null)).contains("\"authorization\":\"\"");
        assertThat(TiingoFxMessages.subscribeJson("token", List.of(" ", "eurusd"))).contains("eurusd");
    }

    @Test
    void classifiesHeartbeatsInfoQuotesAndErrorFrames() {
        assertThat(TiingoFxMessages.parseFrame("{\"messageType\":\"H\"}").kind())
            .isEqualTo(TiingoFxMessages.FrameKind.HEARTBEAT);
        assertThat(TiingoFxMessages.parseFrame("{\"messageType\":\"I\",\"data\":{\"subscriptionId\":1}}").kind())
            .isEqualTo(TiingoFxMessages.FrameKind.INFO);
        assertThat(TiingoFxMessages.parseFrame(
            "{\"messageType\":\"E\",\"response\":{\"code\":401,\"message\":\"Invalid token secret-token\"}}"
        )).isEqualTo(new TiingoFxMessages.ParsedFrame(TiingoFxMessages.FrameKind.AUTH_ERROR, null, 401));
        assertThat(TiingoFxMessages.parseFrame(
            "{\"messageType\":\"E\",\"response\":{\"code\":403,\"message\":\"Forbidden\"}}"
        )).isEqualTo(new TiingoFxMessages.ParsedFrame(TiingoFxMessages.FrameKind.AUTH_ERROR, null, 403));
        assertThat(TiingoFxMessages.parseFrame(
            "{\"messageType\":\"E\",\"response\":{\"message\":\"Unauthorized api key\"}}"
        )).isEqualTo(new TiingoFxMessages.ParsedFrame(TiingoFxMessages.FrameKind.AUTH_ERROR, null, 0));
        assertThat(TiingoFxMessages.parseFrame(
            "{\"messageType\":\"E\",\"response\":{\"code\":500,\"message\":\"Upstream busy\"}}"
        )).isEqualTo(new TiingoFxMessages.ParsedFrame(TiingoFxMessages.FrameKind.ERROR, null, 500));
        assertThat(TiingoFxMessages.parseFrame("{\"messageType\":\"X\"}").kind())
            .isEqualTo(TiingoFxMessages.FrameKind.IGNORED);
    }

    @Test
    void subscribeBodyUsesThresholdLevelFourAndCarriesTheTokenOnlyInTheBody() throws Exception {
        String json = TiingoFxMessages.subscribeJson("secret-token", List.of("eurusd", "usdcny"));
        JsonNode root = objectMapper.readTree(json);

        assertThat(root.get("eventName").asText()).isEqualTo("subscribe");
        assertThat(root.get("authorization").asText()).isEqualTo("secret-token");
        assertThat(root.get("eventData").get("thresholdLevel").asInt()).isEqualTo(4);
        assertThat(root.get("eventData").get("tickers")).extracting(JsonNode::asText)
            .containsExactly("eurusd", "usdcny");
        assertThat(json).doesNotContain("wss://");
    }
}
