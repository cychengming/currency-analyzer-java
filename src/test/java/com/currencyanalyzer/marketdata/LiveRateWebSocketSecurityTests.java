package com.currencyanalyzer.marketdata;

import com.currencyanalyzer.CurrencyAnalyzerApplication;
import com.currencyanalyzer.auth.PersistentSessionService;
import com.currencyanalyzer.auth.SessionAuthPaths;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(
    classes = CurrencyAnalyzerApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "spring.datasource.url=jdbc:h2:mem:live-rate-ws;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;NON_KEYWORDS=KEY,VALUE",
        "app.market.incremental-sync-enabled=false"
    }
)
@AutoConfigureMockMvc
class LiveRateWebSocketSecurityTests {

    private static final LiveRate EUR = new LiveRate(1.0876, 0.0021, 0.19);
    private static final LiveRate GBP = new LiveRate(1.27, -0.01, -0.4);

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private LiveRateBroadcaster broadcaster;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @LocalServerPort
    private int port;

    @MockitoBean
    private MarketDataService marketDataService;

    @BeforeEach
    void stubQuotes() {
        when(marketDataService.fetchLiveRates()).thenReturn(Map.of("EUR/USD", EUR, "GBP/USD", GBP));
        when(marketDataService.configuredPairs()).thenReturn(List.of("EUR/USD", "GBP/USD"));
    }

    @Test
    void anonymousHandshakeMatchesTheLiveRateApi() throws Exception {
        mockMvc.perform(get("/api/live-rates"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.error").value("Not authenticated"));

        mockMvc.perform(get(SessionAuthPaths.LIVE_RATES_SOCKET))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.error").value("Not authenticated"));

        Exception failure = org.junit.jupiter.api.Assertions.assertThrows(Exception.class, () ->
            new StandardWebSocketClient()
                .execute(new TextWebSocketHandler() { }, socketUri().toString())
                .get(5, TimeUnit.SECONDS)
        );
        assertThat(failure.toString()).contains("401");
    }

    @Test
    void crossOriginHandshakeIsRejected() throws Exception {
        Cookie cookie = login("ws-origin-user");
        WebSocketHttpHeaders headers = authenticatedHeaders(cookie);
        headers.add(HttpHeaders.ORIGIN, "https://evil.example");

        Exception failure = org.junit.jupiter.api.Assertions.assertThrows(Exception.class, () ->
            new StandardWebSocketClient()
                .execute(new TextWebSocketHandler() { }, headers, socketUri())
                .get(5, TimeUnit.SECONDS)
        );
        assertThat(failure.toString()).contains("403");
    }

    @Test
    void authenticatedSocketReceivesUpdatesForTheSubscribedPair() throws Exception {
        Cookie cookie = login("ws-live-user");
        BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        WebSocketHttpHeaders headers = authenticatedHeaders(cookie);
        headers.add(HttpHeaders.ORIGIN, "http://127.0.0.1:" + port);

        WebSocketSession session = new StandardWebSocketClient()
            .execute(new TextWebSocketHandler() {
                @Override
                protected void handleTextMessage(WebSocketSession session, TextMessage message) {
                    messages.add(message.getPayload());
                }
            }, headers, socketUri())
            .get(5, TimeUnit.SECONDS);
        try {
            JsonNode snapshot = objectMapper.readTree(messages.poll(5, TimeUnit.SECONDS));
            assertThat(snapshot.get("type").asText()).isEqualTo("snapshot");
            assertThat(snapshot.get("rates").fieldNames()).toIterable().containsExactlyInAnyOrder("EUR/USD", "GBP/USD");
            assertThat(snapshot.toString()).doesNotContain("password").doesNotContain("api-key");

            session.sendMessage(new TextMessage("{\"action\":\"subscribe\",\"pairs\":[\"EUR/USD\"]}"));
            JsonNode filtered = objectMapper.readTree(messages.poll(5, TimeUnit.SECONDS));
            assertThat(filtered.get("type").asText()).isEqualTo("snapshot");
            assertThat(filtered.get("rates").fieldNames()).toIterable().containsExactly("EUR/USD");

            broadcaster.publishFresh(1, Map.of(
                "EUR/USD", new LiveRate(1.09, 0.0045, 0.41),
                "GBP/USD", new LiveRate(1.28, 0.01, 0.8)
            ));
            JsonNode update = objectMapper.readTree(messages.poll(5, TimeUnit.SECONDS));
            assertThat(update.get("type").asText()).isEqualTo("update");
            assertThat(update.get("rates").fieldNames()).toIterable().containsExactly("EUR/USD");
            assertThat(update.get("rates").get("EUR/USD").get("rate").asDouble()).isEqualTo(1.09);
            assertThat(update.get("rates").get("EUR/USD").fieldNames()).toIterable()
                .containsExactly("rate", "change", "changePercent");
        } finally {
            session.close();
        }
    }

    private Cookie login(String username) throws Exception {
        String credentials = """
            {"username":"%s","password":"secure-password"}
            """.formatted(username);
        mockMvc.perform(post("/api/auth/register")
                .contentType("application/json")
                .content(credentials))
            .andExpect(status().isOk());
        MvcResult login = mockMvc.perform(post("/api/auth/login")
                .contentType("application/json")
                .content(credentials))
            .andExpect(status().isOk())
            .andReturn();
        Cookie cookie = login.getResponse().getCookie(PersistentSessionService.COOKIE_NAME);
        assertThat(cookie).isNotNull();

        mockMvc.perform(get(SessionAuthPaths.LIVE_RATES_SOCKET).cookie(cookie))
            .andExpect(status().is4xxClientError())
            .andExpect(result -> assertThat(result.getResponse().getStatus()).isNotEqualTo(401));
        return cookie;
    }

    private static WebSocketHttpHeaders authenticatedHeaders(Cookie cookie) {
        WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
        headers.add(HttpHeaders.COOKIE, cookie.getName() + "=" + cookie.getValue());
        return headers;
    }

    private URI socketUri() {
        return URI.create("ws://127.0.0.1:" + port + SessionAuthPaths.LIVE_RATES_SOCKET);
    }
}
