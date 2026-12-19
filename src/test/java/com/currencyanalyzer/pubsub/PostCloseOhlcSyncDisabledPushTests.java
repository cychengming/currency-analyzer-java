package com.currencyanalyzer.pubsub;

import com.currencyanalyzer.CurrencyAnalyzerApplication;
import com.currencyanalyzer.marketdata.MarketDataService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Optional;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(
    classes = CurrencyAnalyzerApplication.class,
    properties = {
        "spring.datasource.url=jdbc:h2:mem:ohlc-post-close-disabled-push-tests;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;NON_KEYWORDS=KEY,VALUE",
        "app.rag.admin-users=",
        "app.market.incremental-sync-enabled=false"
    }
)
@AutoConfigureMockMvc
class PostCloseOhlcSyncDisabledPushTests {

    private static final String VALID_BEARER = "Bearer valid-oidc-token";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private PubSubOidcVerifier oidcVerifier;

    @MockitoBean
    private MarketDataService marketDataService;

    @Test
    void authenticatedPushSkipsSyncWhenIncrementalFlagIsDisabled() throws Exception {
        when(oidcVerifier.verifyAuthorizationHeader(VALID_BEARER))
            .thenReturn(Optional.of("pubsub-invoker@project-3806d7a4-0bd7-416f-8c4.iam.gserviceaccount.com"));

        mockMvc.perform(post("/internal/pubsub/ohlc-post-close-sync")
                .header(HttpHeaders.AUTHORIZATION, VALID_BEARER)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("skipped"))
            .andExpect(jsonPath("$.reason").value("incremental_sync_disabled"))
            .andExpect(jsonPath("$.barsWritten").value(0));

        verify(marketDataService, never()).configuredPairs();
        verify(marketDataService, never()).fetchHistoricalOhlc(anyString(), anyInt());
    }
}
