package com.currencyanalyzer.pubsub;

import com.currencyanalyzer.CurrencyAnalyzerApplication;
import com.currencyanalyzer.marketdata.MarketDataService;
import com.currencyanalyzer.marketdata.OhlcBar;
import com.currencyanalyzer.quant.pipeline.AlignedMarketDataRepository;
import com.currencyanalyzer.quant.pipeline.IncrementalOhlcSyncService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(
    classes = CurrencyAnalyzerApplication.class,
    properties = {
        "spring.datasource.url=jdbc:h2:mem:ohlc-post-close-push-tests;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;NON_KEYWORDS=KEY,VALUE",
        "app.rag.admin-users=",
        "app.market.incremental-sync-enabled=true"
    }
)
@AutoConfigureMockMvc
class PostCloseOhlcSyncPushTests {

    private static final String VALID_BEARER = "Bearer valid-oidc-token";
    private static final String PUSH_PATH = "/internal/pubsub/ohlc-post-close-sync";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AlignedMarketDataRepository alignedMarketDataRepository;

    @Autowired
    private Clock clock;

    @MockitoBean
    private PubSubOidcVerifier oidcVerifier;

    @MockitoBean
    private MarketDataService marketDataService;

    @Test
    void oidcPushRunsPostCloseSyncAndRejectsAnonymousSessionAndInvalidTokens() throws Exception {
        when(oidcVerifier.verifyAuthorizationHeader(VALID_BEARER))
            .thenReturn(Optional.of("pubsub-invoker@project-3806d7a4-0bd7-416f-8c4.iam.gserviceaccount.com"));

        LocalDate closedDate = IncrementalOhlcSyncService.lastCompletedNyTradingDate(clock);
        String closedDateText = closedDate.toString();
        when(marketDataService.configuredPairs()).thenReturn(List.of("USD/JPY"));
        when(marketDataService.fetchHistoricalOhlc(eq("USD/JPY"), anyInt())).thenReturn(List.of(
            new OhlcBar(closedDateText, 153.0, 153.8, 152.9, 153.5, 100.0)
        ));

        mockMvc.perform(post(PUSH_PATH))
            .andExpect(status().isForbidden());
        mockMvc.perform(post(PUSH_PATH)
                .header(HttpHeaders.AUTHORIZATION, "Bearer invalid"))
            .andExpect(status().isForbidden());

        MockHttpSession adminSession = registerAndLogin("ohlc-owner");
        mockMvc.perform(post(PUSH_PATH).session(adminSession).with(csrf()))
            .andExpect(status().isForbidden());

        String tickBody = """
            {
              "message": {
                "data": "eyJzb3VyY2UiOiJjbG91ZC1zY2hlZHVsZXIiLCJ0eXBlIjoib2hsYy1wb3N0LWNsb3NlLXN5bmMifQ==",
                "messageId": "ohlc-sync-1"
              },
              "subscription": "projects/demo/subscriptions/ohlc-post-close-sync-push"
            }
            """;
        mockMvc.perform(post(PUSH_PATH)
                .header(HttpHeaders.AUTHORIZATION, VALID_BEARER)
                .contentType(MediaType.APPLICATION_JSON)
                .content(tickBody))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("ok"))
            .andExpect(jsonPath("$.pairs").value(1))
            .andExpect(jsonPath("$.barsWritten").value(1));

        assertThat(alignedMarketDataRepository.findLatestOhlcDate("USD/JPY"))
            .contains(closedDate);
        verify(marketDataService).fetchHistoricalOhlc(eq("USD/JPY"), anyInt());

        mockMvc.perform(post(PUSH_PATH)
                .header(HttpHeaders.AUTHORIZATION, VALID_BEARER))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("ok"))
            .andExpect(jsonPath("$.barsWritten").value(0));
    }

    private MockHttpSession registerAndLogin(String username) throws Exception {
        String body = "{\"username\":\"" + username + "\",\"password\":\"secure-password\"}";
        mockMvc.perform(post("/api/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isOk());
        MvcResult login = mockMvc.perform(post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isOk())
            .andReturn();
        return (MockHttpSession) login.getRequest().getSession(false);
    }
}
