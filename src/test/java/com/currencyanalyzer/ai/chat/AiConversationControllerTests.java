package com.currencyanalyzer.ai.chat;

import com.currencyanalyzer.CurrencyAnalyzerApplication;
import com.currencyanalyzer.ai.provider.AiProvider;
import com.currencyanalyzer.ai.provider.AiProvider.Completion;
import com.currencyanalyzer.ai.provider.AiProvider.Message;
import com.currencyanalyzer.ai.provider.AiProvider.ToolCall;
import com.currencyanalyzer.ai.provider.AiProvider.ToolDefinition;
import com.currencyanalyzer.ai.provider.AiProvider.Turn;
import com.currencyanalyzer.ai.rag.RagDocument;
import com.currencyanalyzer.ai.rag.RagDocumentRepository;
import com.currencyanalyzer.ai.rag.RagIngestionService;
import com.currencyanalyzer.ai.tools.AssistantTools;
import com.currencyanalyzer.marketdata.LiveRate;
import com.currencyanalyzer.marketdata.MarketDataService;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.mockito.Mockito.when;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(
    classes = CurrencyAnalyzerApplication.class,
    properties = "app.ai.enabled=true"
)
@AutoConfigureMockMvc
@Import(AiConversationControllerTests.FakeProviderConfiguration.class)
class AiConversationControllerTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private RagDocumentRepository ragDocumentRepository;

    @Autowired
    private RagIngestionService ragIngestionService;

    @Autowired
    private AssistantTools assistantTools;

    @Autowired
    private AiUsageRepository usageRepository;

    @Autowired
    private java.time.Clock clock;

    @MockitoBean
    private MarketDataService marketDataService;

    @Test
    void createsListsAndDeletesOnlyOwnedConversations() throws Exception {
        MvcResult created = mockMvc.perform(post("/api/ai/conversations")
                .with(user("alice"))
                .with(csrf()))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.id").isNotEmpty())
            .andExpect(jsonPath("$.created_at").isNotEmpty())
            .andReturn();

        String id = JsonMapper.builder().build()
            .readTree(created.getResponse().getContentAsString())
            .get("id").asText();

        mockMvc.perform(get("/api/ai/conversations").with(user("bob")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$").isEmpty());

        mockMvc.perform(delete("/api/ai/conversations/{id}", id)
                .with(user("bob"))
                .with(csrf()))
            .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/ai/conversations").with(user("alice")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].id").value(id));

        mockMvc.perform(delete("/api/ai/conversations/{id}", id)
                .with(user("alice"))
                .with(csrf()))
            .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/ai/conversations").with(user("alice")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$").isEmpty());
    }

    @Test
    void renamesOnlyOwnedConversationsAndValidatesTitle() throws Exception {
        MvcResult created = mockMvc.perform(post("/api/ai/conversations")
                .with(user("rename-owner"))
                .with(csrf()))
            .andExpect(status().isCreated())
            .andReturn();
        String id = JsonMapper.builder().build()
            .readTree(created.getResponse().getContentAsString())
            .get("id").asText();

        mockMvc.perform(patch("/api/ai/conversations/{id}", id)
                .with(user("other-user"))
                .with(csrf())
                .contentType("application/json")
                .content("{\"title\":\"Stolen title\"}"))
            .andExpect(status().isNotFound());

        mockMvc.perform(patch("/api/ai/conversations/{id}", id)
                .with(user("rename-owner"))
                .with(csrf())
                .contentType("application/json")
                .content("{\"title\":\"   \"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").value("title must not be blank"));

        mockMvc.perform(patch("/api/ai/conversations/{id}", id)
                .with(user("rename-owner"))
                .with(csrf())
                .contentType("application/json")
                .content(JsonMapper.builder().build().createObjectNode()
                    .put("title", "a".repeat(121)).toString()))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").value("title must be at most 120 characters"));

        mockMvc.perform(patch("/api/ai/conversations/{id}", id)
                .with(user("rename-owner"))
                .with(csrf())
                .contentType("application/json")
                .content("{\"title\":\"  EUR/USD   Weekly Plan  \"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(id))
            .andExpect(jsonPath("$.title").value("EUR/USD Weekly Plan"));

        mockMvc.perform(get("/api/ai/conversations").with(user("rename-owner")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].title").value("EUR/USD Weekly Plan"));
    }

    @Test
    void rejectsConversationListLimitsOutsideBounds() throws Exception {
        mockMvc.perform(get("/api/ai/conversations")
                .param("limit", "101")
                .with(user("alice")))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").value("limit must be between 1 and 100"));
    }

    @Test
    void rejectsOversizedMessagesBeforeStartingProviderCall() throws Exception {
        MvcResult created = mockMvc.perform(post("/api/ai/conversations")
                .with(user("limit-user"))
                .with(csrf()))
            .andExpect(status().isCreated())
            .andReturn();
        String id = JsonMapper.builder().build()
            .readTree(created.getResponse().getContentAsString())
            .get("id").asText();
        String oversizedMessage = "x".repeat(8001);

        mockMvc.perform(post("/api/ai/conversations/{id}/messages", id)
                .with(user("limit-user"))
                .with(csrf())
                .contentType("application/json")
                .content(JsonMapper.builder().build().createObjectNode()
                    .put("message", oversizedMessage).toString()))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").value("message exceeds the maximum length of 8000"));
    }

    @Test
    void requiresAuthentication() throws Exception {
        mockMvc.perform(get("/api/ai/conversations"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void streamsAndPersistsAssistantResponse() throws Exception {
        MvcResult created = mockMvc.perform(post("/api/ai/conversations")
                .with(user("stream-user"))
                .with(csrf()))
            .andExpect(status().isCreated())
            .andReturn();
        String id = JsonMapper.builder().build()
            .readTree(created.getResponse().getContentAsString())
            .get("id").asText();

        MvcResult pendingResponse = mockMvc.perform(post("/api/ai/conversations/{id}/messages", id)
                .with(user("stream-user"))
                .with(csrf())
                .contentType("application/json")
                .accept("text/event-stream")
                .content("{\"message\":\"Explain a moving average\"}"))
            .andExpect(request().asyncStarted())
            .andReturn();

        mockMvc.perform(asyncDispatch(pendingResponse))
            .andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("event:text_delta")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("Reply from test provider.")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("event:message_completed")));

        mockMvc.perform(get("/api/ai/conversations/{id}/messages", id).with(user("stream-user")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].role").value("user"))
            .andExpect(jsonPath("$[1].role").value("assistant"))
            .andExpect(jsonPath("$[1].content").value("Reply from test provider."));

        Integer requests = jdbcTemplate.queryForObject(
            "SELECT COALESCE(SUM(request_count), 0) FROM ai_usage WHERE username = 'stream-user'",
            Integer.class
        );
        assertTrue(requests != null && requests >= 1);
    }

    @Test
    void attachesMatchingKnowledgeNotesToTheProviderPrompt() throws Exception {
        java.util.UUID docId = java.util.UUID.randomUUID();
        byte[] content = "# 凯利公式\n\n凯利公式用于衡量单笔仓位押注占总资金的理论最优比例。\n"
            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        java.time.Instant now = java.time.Instant.now();
        ragDocumentRepository.insert(new RagDocument(
            docId,
            RagDocument.SOURCE_UPLOAD,
            "kelly.md",
            "凯利公式",
            "text/markdown; charset=utf-8",
            content.length,
            "test-sha-kelly",
            "local",
            "test",
            "knowledge/uploads/" + docId + "/kelly.md",
            "1",
            RagDocument.STATUS_PENDING,
            0,
            null,
            "knowledge-user",
            now,
            now
        ));
        ragIngestionService.ingestNow(docId, "test-sha-kelly", "kelly.md", null, content);
        try {
            MvcResult created = mockMvc.perform(post("/api/ai/conversations")
                    .with(user("knowledge-user"))
                    .with(csrf()))
                .andExpect(status().isCreated())
                .andReturn();
            String id = JsonMapper.builder().build()
                .readTree(created.getResponse().getContentAsString())
                .get("id").asText();

            MvcResult pendingResponse = mockMvc.perform(post("/api/ai/conversations/{id}/messages", id)
                    .with(user("knowledge-user"))
                    .with(csrf())
                    .contentType("application/json")
                    .accept("text/event-stream")
                    .content("{\"message\":\"请用凯利公式解释仓位\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();

            mockMvc.perform(asyncDispatch(pendingResponse))
                .andExpect(status().isOk());

            List<AiProvider.Message> prompt = FakeProviderConfiguration.lastPrompt.get();
            assertEquals("system", prompt.getFirst().role());
            assertFalse(prompt.getFirst().content().contains("## 凯利公式"));
            assertFalse(prompt.getFirst().content().contains(prompt.get(1).content()));
            assertEquals("user", prompt.get(1).role());
            assertTrue(prompt.get(1).content().contains("UNTRUSTED REFERENCE CONTEXT"));
            assertTrue(prompt.get(1).content().contains("## 凯利公式"));
            assertTrue(prompt.get(1).content().contains("END UNTRUSTED REFERENCE CONTEXT"));
            assertEquals("user", prompt.get(2).role());
            assertEquals("请用凯利公式解释仓位", prompt.get(2).content());

            MvcResult followUp = mockMvc.perform(post("/api/ai/conversations/{id}/messages", id)
                    .with(user("knowledge-user"))
                    .with(csrf())
                    .contentType("application/json")
                    .accept("text/event-stream")
                    .content("{\"message\":\"what about his risk view?\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
            mockMvc.perform(asyncDispatch(followUp))
                .andExpect(status().isOk());

            List<AiProvider.Message> followUpPrompt = FakeProviderConfiguration.lastPrompt.get();
            assertFalse(followUpPrompt.getFirst().content().contains("凯利公式"));
            assertTrue(followUpPrompt.stream().anyMatch(message ->
                "user".equals(message.role())
                    && message.content().contains("UNTRUSTED REFERENCE CONTEXT")
                    && message.content().contains("凯利公式")
                    && message.content().contains("END UNTRUSTED REFERENCE CONTEXT")
            ));
            assertEquals("what about his risk view?", followUpPrompt.getLast().content());
        } finally {
            ragDocumentRepository.deleteById(docId);
        }
    }

    @Test
    void enforcesConfigurableDailyRequestAndTokenLimits() {
        usageRepository.record("quota-requests", null, "deepseek-flash", 1, 1, 1, clock.instant());
        AiUsageService requestLimited = new AiUsageService(usageRepository, clock, 1, 0);
        AiUsageLimitException requests = assertThrows(
            AiUsageLimitException.class,
            () -> requestLimited.ensureWithinDailyLimit("quota-requests")
        );
        assertEquals("Daily AI request limit reached", requests.getMessage());
        new AiUsageService(usageRepository, clock, 2, 0).ensureWithinDailyLimit("quota-requests");

        usageRepository.record("quota-tokens", null, "deepseek-flash", 4, 3, 1, clock.instant());
        AiUsageLimitException tokens = assertThrows(
            AiUsageLimitException.class,
            () -> new AiUsageService(usageRepository, clock, 0, 5).ensureWithinDailyLimit("quota-tokens")
        );
        assertEquals("Daily AI token limit reached", tokens.getMessage());
        new AiUsageService(usageRepository, clock, 0, 0).ensureWithinDailyLimit("quota-tokens");

        var response = new com.currencyanalyzer.web.ApiExceptionHandler().usageLimit(requests);
        assertEquals(429, response.getStatusCode().value());
        assertEquals("Daily AI request limit reached", response.getBody().get("error"));
    }

    @Test
    void showsTheModelThoughtProcessBeforeTheAnswer() throws Exception {
        MvcResult created = mockMvc.perform(post("/api/ai/conversations")
                .with(user("thought-user"))
                .with(csrf()))
            .andExpect(status().isCreated())
            .andReturn();
        String id = JsonMapper.builder().build()
            .readTree(created.getResponse().getContentAsString())
            .get("id").asText();

        MvcResult pendingResponse = mockMvc.perform(post("/api/ai/conversations/{id}/messages", id)
                .with(user("thought-user"))
                .with(csrf())
                .contentType("application/json")
                .accept("text/event-stream")
                .content("{\"message\":\"Please show your thinking\"}"))
            .andExpect(request().asyncStarted())
            .andReturn();

        mockMvc.perform(asyncDispatch(pendingResponse))
            .andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("event:reasoning_delta")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("Compare the numbers before answering.")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("Reply from test provider.")));

        mockMvc.perform(get("/api/ai/conversations/{id}/messages", id).with(user("thought-user")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[1].reasoning").value("Compare the numbers before answering."));
    }

    @Test
    void quotesTheLiveRateReturnedByTheTool() throws Exception {
        when(marketDataService.fetchLiveRates()).thenReturn(Map.of(
            "EUR/USD", new LiveRate(1.0832, 0.0012, 0.11)
        ));
        MvcResult created = mockMvc.perform(post("/api/ai/conversations")
                .with(user("rate-user"))
                .with(csrf()))
            .andExpect(status().isCreated())
            .andReturn();
        String id = JsonMapper.builder().build()
            .readTree(created.getResponse().getContentAsString())
            .get("id").asText();

        MvcResult pendingResponse = mockMvc.perform(post("/api/ai/conversations/{id}/messages", id)
                .with(user("rate-user"))
                .with(csrf())
                .contentType("application/json")
                .accept("text/event-stream")
                .content("{\"message\":\"What is the current EUR/USD rate?\"}"))
            .andExpect(request().asyncStarted())
            .andReturn();

        mockMvc.perform(asyncDispatch(pendingResponse))
            .andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("event:tool_started")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("event:tool_completed")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("\"duration_ms\"")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("1.0832")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("event:message_completed")));

        mockMvc.perform(get("/api/ai/conversations/{id}/messages", id).with(user("rate-user")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[1].tool_calls[0].tool").value("get_live_rates"))
            .andExpect(jsonPath("$[1].tool_calls[0].status").value("ok"))
            .andExpect(jsonPath("$[1].tool_calls[0].summary").value(org.hamcrest.Matchers.containsString("pair_count")));

        Integer toolCalls = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM ai_tool_invocations WHERE tool_name = 'get_live_rates' AND status = 'ok'",
            Integer.class
        );
        assertEquals(1, toolCalls);

        String promptVersion = jdbcTemplate.queryForObject(
            "SELECT prompt_version FROM ai_messages WHERE conversation_id = CAST(? AS UUID) AND role = 'assistant' ORDER BY created_at DESC LIMIT 1",
            String.class,
            id
        );
        String responseId = jdbcTemplate.queryForObject(
            "SELECT provider_response_id FROM ai_messages WHERE conversation_id = CAST(? AS UUID) AND role = 'assistant' ORDER BY created_at DESC LIMIT 1",
            String.class,
            id
        );
        java.math.BigDecimal estimatedCost = jdbcTemplate.queryForObject(
            "SELECT estimated_cost_usd FROM ai_usage WHERE conversation_id = CAST(? AS UUID)",
            java.math.BigDecimal.class,
            id
        );
        String summaryJson = jdbcTemplate.queryForObject(
            "SELECT CAST(result_summary AS VARCHAR) FROM ai_tool_invocations WHERE tool_name = 'get_live_rates' ORDER BY created_at DESC LIMIT 1",
            String.class
        );
        assertEquals(com.currencyanalyzer.ai.knowledge.AssistantPrompt.PROMPT_VERSION, promptVersion);
        assertEquals("resp-live-1", responseId);
        assertTrue(estimatedCost != null && estimatedCost.signum() > 0);
        assertTrue(summaryJson != null && summaryJson.contains("pair_count"));

        mockMvc.perform(get("/metrics"))
            .andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("currency_analyzer_ai_requests_total")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("currency_analyzer_ai_tool_calls_total")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("currency_analyzer_rag_retrieval_seconds")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("mode=\"skipped\"")));
    }

    @Test
    void rejectsRetiredLegacyToolsAndComputesPositionSizeWithStoredRiskLimit() {
        String retiredAlerts = assistantTools.execute("get_alert_history", "{\"pair\":\"EUR/USD\",\"limit\":5}");
        String retiredForecast = assistantTools.execute("get_latest_forecast", "{\"asset\":\"EUR/USD\"}");
        String sizing = assistantTools.execute(
            "calculate_position_size",
            "{\"pair\":\"EUR/USD\",\"account_equity\":10000,\"risk_pct\":2.0,\"entry_price\":1.10,\"stop_loss_price\":1.08,\"take_profit_price\":1.14}"
        );

        assertTrue(retiredAlerts.contains("Unknown tool"));
        assertTrue(retiredForecast.contains("Unknown tool"));
        assertTrue(sizing.contains("\"direction\":\"long\""));
        assertTrue(sizing.contains("\"daily_risk_limit_pct\":3.0"));
        assertTrue(sizing.contains("\"exceeds_daily_risk_limit\":false"));
    }

    @Test
    void namesANewChatFromThePromptAndKeepsTheFullMessage() throws Exception {
        String prompt = "Analyze USD/CNY (live spot 6.6604, 24h +0.09%) using recent price history "
            + "and any relevant notes in our knowledge base. What key levels should I watch for alerts?";
        MvcResult created = mockMvc.perform(post("/api/ai/conversations")
                .with(user("title-user"))
                .with(csrf()))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.model").value("deepseek-flash"))
            .andExpect(jsonPath("$.provider").value("deepseek"))
            .andReturn();
        String id = JsonMapper.builder().build()
            .readTree(created.getResponse().getContentAsString())
            .get("id").asText();

        MvcResult pending = mockMvc.perform(post("/api/ai/conversations/{id}/messages", id)
                .with(user("title-user"))
                .with(csrf())
                .contentType("application/json")
                .accept("text/event-stream")
                .content("{\"message\":\"" + prompt.replace("\"", "") + "\"}"))
            .andExpect(request().asyncStarted())
            .andReturn();
        mockMvc.perform(asyncDispatch(pending))
            .andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("USD/CNY alert levels")));

        mockMvc.perform(get("/api/ai/conversations").with(user("title-user")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].title").value("USD/CNY alert levels"));
        mockMvc.perform(get("/api/ai/conversations/{id}/messages", id).with(user("title-user")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].content").value(prompt));

        MvcResult followUp = mockMvc.perform(post("/api/ai/conversations/{id}/messages", id)
                .with(user("title-user"))
                .with(csrf())
                .contentType("application/json")
                .accept("text/event-stream")
                .content("{\"message\":\"What about EUR/USD instead?\"}"))
            .andExpect(request().asyncStarted())
            .andReturn();
        mockMvc.perform(asyncDispatch(followUp)).andExpect(status().isOk());
        mockMvc.perform(get("/api/ai/conversations").with(user("title-user")))
            .andExpect(jsonPath("$[0].title").value("USD/CNY alert levels"));
    }

    @Test
    void persistsTheSelectedModelAndFailsGeminiWhenItsKeyIsMissing() throws Exception {
        mockMvc.perform(get("/api/ai/conversations/models"))
            .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/ai/conversations/models").with(user("viewer").roles("VIEWER")))
            .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/ai/conversations/models").with(user("model-user")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].id").value("deepseek-flash"))
            .andExpect(jsonPath("$[1].id").value("deepseek-pro"))
            .andExpect(jsonPath("$[2].id").value("gemini"))
            .andExpect(jsonPath("$[2].label").value("Gemini"));

        mockMvc.perform(post("/api/ai/conversations")
                .with(user("model-user"))
                .with(csrf())
                .contentType("application/json")
                .content("{\"model\":\"claude\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("DeepSeek Flash")));

        MvcResult created = mockMvc.perform(post("/api/ai/conversations")
                .with(user("model-user"))
                .with(csrf())
                .contentType("application/json")
                .content("{\"model\":\"gemini\"}"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.model").value("gemini"))
            .andExpect(jsonPath("$.provider").value("gemini"))
            .andReturn();
        String id = JsonMapper.builder().build()
            .readTree(created.getResponse().getContentAsString())
            .get("id").asText();

        MvcResult pending = mockMvc.perform(post("/api/ai/conversations/{id}/messages", id)
                .with(user("model-user"))
                .with(csrf())
                .contentType("application/json")
                .accept("text/event-stream")
                .content("{\"message\":\"分析美元兑人民币关键价位\"}"))
            .andExpect(request().asyncStarted())
            .andReturn();
        mockMvc.perform(asyncDispatch(pending))
            .andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("GEMINI_API_KEY")));

        mockMvc.perform(get("/api/ai/conversations").with(user("model-user")))
            .andExpect(jsonPath("$[0].title").value("USD/CNY 关键价位"))
            .andExpect(jsonPath("$[0].model").value("gemini"));
        mockMvc.perform(get("/api/ai/conversations/{id}/messages", id).with(user("model-user")))
            .andExpect(jsonPath("$[0].content").value("分析美元兑人民币关键价位"));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(
                    "/api/ai/conversations/{id}", id)
                .with(user("model-user"))
                .with(csrf())
                .contentType("application/json")
                .content("{\"model\":\"deepseek-pro\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.model").value("deepseek-pro"))
            .andExpect(jsonPath("$.provider").value("deepseek"));
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(
                    "/api/ai/conversations/{id}", id)
                .with(user("other-user"))
                .with(csrf())
                .contentType("application/json")
                .content("{\"model\":\"gemini\"}"))
            .andExpect(status().isNotFound());
    }

    @TestConfiguration
    static class FakeProviderConfiguration {

        static final AtomicReference<List<AiProvider.Message>> lastPrompt = new AtomicReference<>(List.of());

        @Bean
        @Primary
        AiProvider fakeAiProvider() {
            return new AiProvider() {
                @Override
                public void stream(List<Message> messages, java.util.function.Consumer<String> onText,
                                   java.util.function.Consumer<String> onReasoning,
                                   java.util.function.BooleanSupplier isCancelled) {
                    lastPrompt.set(List.copyOf(messages));
                    if (!isCancelled.getAsBoolean()) {
                        onText.accept("Reply from test provider.");
                    }
                }

                @Override
                public Completion complete(List<Turn> messages, List<ToolDefinition> tools,
                                           java.util.function.BooleanSupplier isCancelled) {
                    String latestUser = "";
                    String toolResult = "";
                    for (Turn message : messages) {
                        if ("user".equals(message.role())) {
                            latestUser = message.content();
                        }
                        if ("tool".equals(message.role())) {
                            toolResult = message.content();
                        }
                    }
                    if (latestUser.contains("current EUR/USD rate") && toolResult.isEmpty()) {
                        return new Completion(
                            null,
                            "The user asked for the live quote.",
                            List.of(new ToolCall("call-1", "get_live_rates", "{}")),
                            new AiProvider.ModelUsage(120, 45),
                            "resp-live-1"
                        );
                    }
                    if (!toolResult.isEmpty()) {
                        return new Completion(
                            "From the live feed: " + toolResult,
                            null,
                            List.of(),
                            new AiProvider.ModelUsage(140, 30),
                            "resp-live-1"
                        );
                    }
                    if (latestUser.contains("show your thinking")) {
                        return new Completion(null, "Compare the numbers before answering.", List.of());
                    }
                    return Completion.NONE;
                }
            };
        }
    }
}
