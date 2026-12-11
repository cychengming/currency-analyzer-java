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

        assertThat(TiingoFxMessages.parseQuote("{\"messageType\":\"H\"}")).isEmpty();
        assertThat(TiingoFxMessages.parseQuote("{\"messageType\":\"I\",\"data\":{\"subscriptionId\":1}}")).isEmpty();
        assertThat(TiingoFxMessages.parseQuote("{\"messageType\":\"E\",\"response\":{\"message\":\"bad token secret-token\"}}")).isEmpty();
        assertThat(TiingoFxMessages.parseQuote("{\"messageType\":\"A\",\"data\":[\"T\",\"eurusd\",\"2026-12-11\",1,1.1,1.2]}")).isEmpty();
        assertThat(TiingoFxMessages.parseQuote("{\"messageType\":\"A\",\"data\":[\"Q\",\"eurusd\",\"2026-12-11\",1,1.1,0]}")).isEmpty();
        assertThat(TiingoFxMessages.parseQuote("{\"messageType\":\"A\",\"data\":[\"Q\",\"btcusd\",\"2026-12-11\",1,1,2,1,3]}")).isEmpty();
        assertThat(TiingoFxMessages.parseQuote("not-json")).isEmpty();
        assertThat(TiingoFxMessages.pairFromTicker("eurusd")).isEqualTo("EUR/USD");
        assertThat(TiingoFxMessages.toTicker("GBP/USD")).isEqualTo("gbpusd");
        assertThat(TiingoFxMessages.toTicker("GOLD/USD")).isNull();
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
