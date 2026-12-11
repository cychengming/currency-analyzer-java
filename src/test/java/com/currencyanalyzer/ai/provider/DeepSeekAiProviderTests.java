package com.currencyanalyzer.ai.provider;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeepSeekAiProviderTests {

    @Test
    void streamsOpenAiCompatibleTextDeltasFromDeepSeek() throws Exception {
        AtomicReference<String> authorization = new AtomicReference<>();
        AtomicReference<String> requestBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", exchange -> {
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = """
                data: {"choices":[{"delta":{"reasoning_content":"First "}}]}

                data: {"choices":[{"delta":{"reasoning_content":"think."}}]}

                data: {"choices":[{"delta":{"content":"Hello "}}]}

                data: {"choices":[{"delta":{"content":"there."}}]}

                data: {"choices":[],"usage":{"prompt_tokens":11,"completion_tokens":4}}

                data: [DONE]

                """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();

        try {
            DeepSeekAiProvider provider = new DeepSeekAiProvider(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                "test-secret",
                "deepseek-flash",
                5,
                500
            );
            List<String> deltas = new ArrayList<>();
            List<String> reasoning = new ArrayList<>();

            AiProvider.ModelUsage usage = provider.consume(
                List.of(new AiProvider.Message("user", "Say hello")),
                deltas::add,
                reasoning::add,
                () -> false,
                true
            );

            assertEquals("Bearer test-secret", authorization.get());
            assertTrue(requestBody.get().contains("\"model\":\"deepseek-flash\""));
            assertTrue(requestBody.get().contains("\"stream\":true"));
            assertTrue(requestBody.get().contains("include_usage"));
            assertTrue(requestBody.get().contains("\"temperature\":0.2"));
            assertTrue(requestBody.get().contains("\"thinking\":{\"type\":\"enabled\"}"));
            assertEquals(List.of("First ", "think."), reasoning);
            assertEquals(List.of("Hello ", "there."), deltas);
            assertEquals(11, usage.inputTokens());
            assertEquals(4, usage.outputTokens());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void failsClearlyWhenApiKeyIsMissing() {
        DeepSeekAiProvider provider = new DeepSeekAiProvider(
            "https://api.deepseek.com",
            "",
            "deepseek-flash",
            5,
            500
        );

        AiProviderException exception = assertThrows(
            AiProviderException.class,
            () -> provider.stream(List.of(), ignored -> { }, ignored -> { }, () -> false)
        );

        assertEquals(AiProviderException.DEEPSEEK_KEY_MISSING, exception.getMessage());
        assertThrows(
            AiProviderException.class,
            () -> provider.stream(List.of(), ignored -> { }, ignored -> { }, () -> false, false, 0.0)
        );
    }

    @Test
    void temperatureOverloadsDelegateWhenTheProviderDoesNotSendTemperature() {
        AtomicBoolean streamed = new AtomicBoolean();
        AiProvider provider = new AiProvider() {
            @Override
            public void stream(
                List<AiProvider.Message> messages,
                Consumer<String> onText,
                Consumer<String> onReasoning,
                BooleanSupplier isCancelled
            ) {
                streamed.set(true);
            }
        };

        provider.stream(List.of(), ignored -> { }, ignored -> { }, () -> false, false, 0.0);
        assertTrue(streamed.get());
        assertEquals(AiProvider.Completion.NONE, provider.complete(List.of(), List.of(), () -> false, 0.2));
        assertEquals(
            AiProvider.ModelUsage.NONE,
            provider.consume(List.of(), ignored -> { }, ignored -> { }, () -> false, true, 0.0)
        );
    }

    @Test
    void readsToolCallsFromANonStreamingCompletion() throws Exception {
        AtomicReference<String> requestBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = """
                {"id":"cmpl-99","choices":[{"message":{"role":"assistant","content":null,"tool_calls":[
                  {"id":"call-1","type":"function","function":{"name":"get_live_rates","arguments":"{}"}}
                ]}}],"usage":{"prompt_tokens":20,"completion_tokens":6}}
                """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();

        try {
            DeepSeekAiProvider provider = new DeepSeekAiProvider(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                "test-secret",
                "deepseek-flash",
                5,
                500
            );
            AiProvider.Completion completion = provider.complete(
                List.of(AiProvider.Turn.text("user", "What is EUR/USD?")),
                List.of(new AiProvider.ToolDefinition(
                    "get_live_rates",
                    "Read quotes",
                    Map.of("type", "object")
                )),
                () -> false,
                0.0
            );

            assertTrue(requestBody.get().contains("\"tool_choice\":\"auto\""));
            assertTrue(requestBody.get().contains("\"temperature\":0.0"));
            assertEquals("call-1", completion.toolCalls().getFirst().id());
            assertEquals("get_live_rates", completion.toolCalls().getFirst().name());
            assertEquals("{}", completion.toolCalls().getFirst().argumentsJson());
            assertEquals("cmpl-99", completion.responseId());
            assertEquals(20, completion.usage().inputTokens());
            assertEquals(6, completion.usage().outputTokens());
        } finally {
            server.stop(0);
        }
    }
}
