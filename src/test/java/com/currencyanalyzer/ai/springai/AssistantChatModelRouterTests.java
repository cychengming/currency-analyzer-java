package com.currencyanalyzer.ai.springai;

import com.currencyanalyzer.ai.chat.AiAssistantProperties;
import com.currencyanalyzer.ai.chat.AssistantModelCatalog;
import com.currencyanalyzer.ai.provider.AiProviderException;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.deepseek.DeepSeekChatOptions;
import org.springframework.ai.google.genai.GoogleGenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.DisposableBean;
import reactor.core.publisher.Flux;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AssistantChatModelRouterTests {

    @Test
    void routesDeepSeekAndGeminiAndFailsOnlyTheMissingProvider() throws Exception {
        RecordingChatModel deepSeek = new RecordingChatModel();
        RecordingChatModel gemini = new RecordingChatModel();
        AssistantModelCatalog catalog = new AssistantModelCatalog(new AiAssistantProperties());
        AssistantChatModelRouter router = new AssistantChatModelRouter(deepSeek, gemini, catalog);

        DeepSeekChatOptions deepSeekOptions = DeepSeekChatOptions.builder().model("deepseek-pro").build();
        router.stream(new Prompt(List.of(new UserMessage("Hi")), deepSeekOptions)).blockLast();
        assertSame(deepSeekOptions, deepSeek.prompt.getOptions());

        DeepSeekChatOptions geminiRequest = DeepSeekChatOptions.builder()
            .model("gemini-2.5-flash")
            .maxTokens(128)
            .temperature(0.0)
            .toolChoice("none")
            .build();
        router.call(new Prompt(List.of(new UserMessage("Hi")), geminiRequest));
        GoogleGenAiChatOptions routed = assertInstanceOf(GoogleGenAiChatOptions.class, gemini.prompt.getOptions());
        assertEquals("gemini-2.5-flash", routed.getModel());
        assertEquals(128, routed.getMaxTokens());
        assertEquals(0.0, routed.getTemperature(), 0.0);
        assertEquals(GoogleGenAiChatOptions.ToolChoice.Mode.NONE, routed.getToolChoice().mode());

        AssistantChatModelRouter geminiMissing = new AssistantChatModelRouter(deepSeek, null, catalog);
        AiProviderException geminiError = assertThrows(AiProviderException.class, () ->
            geminiMissing.stream(new Prompt(List.of(new UserMessage("Hi")), geminiRequest)).blockLast()
        );
        assertEquals(AiProviderException.GEMINI_KEY_MISSING, geminiError.getMessage());

        AssistantChatModelRouter deepSeekMissing = new AssistantChatModelRouter(null, gemini, catalog);
        AiProviderException deepSeekError = assertThrows(AiProviderException.class, () ->
            deepSeekMissing.call(new Prompt(List.of(new UserMessage("Hi")), deepSeekOptions))
        );
        assertEquals(AiProviderException.DEEPSEEK_KEY_MISSING, deepSeekError.getMessage());
        assertEquals("deepseek-flash", deepSeekMissing.getOptions().getModel());

        ClosingChatModel closing = new ClosingChatModel();
        AssistantChatModelRouter named = new AssistantChatModelRouter(closing, gemini, catalog);
        assertEquals("deepseek-flash", named.getOptions().getModel());
        named.stream(new Prompt(List.of(new UserMessage("Hi")))).blockLast();
        DeepSeekChatOptions withTool = DeepSeekChatOptions.builder()
            .model("gemini")
            .toolCallbacks(List.of(mock(ToolCallback.class)))
            .build();
        named.call(new Prompt(List.of(new UserMessage("Hi")), withTool));
        ToolCallingChatOptions routedTools = assertInstanceOf(
            ToolCallingChatOptions.class,
            gemini.prompt.getOptions()
        );
        assertFalse(routedTools.getToolCallbacks().isEmpty());
        named.destroy();
        assertTrue(closing.closed);
    }

    private static final class ClosingChatModel implements ChatModel, DisposableBean {
        private boolean closed;

        @Override
        public ChatResponse call(Prompt prompt) {
            return new ChatResponse(List.of());
        }

        @Override
        public Flux<ChatResponse> stream(Prompt prompt) {
            return Flux.just(new ChatResponse(List.of()));
        }

        @Override
        public ChatOptions getOptions() {
            return DeepSeekChatOptions.builder().model("deepseek-flash").build();
        }

        @Override
        public void destroy() {
            closed = true;
        }
    }

    private static final class RecordingChatModel implements ChatModel {
        private Prompt prompt;

        @Override
        public ChatResponse call(Prompt prompt) {
            this.prompt = prompt;
            return new ChatResponse(List.of());
        }

        @Override
        public Flux<ChatResponse> stream(Prompt prompt) {
            this.prompt = prompt;
            return Flux.just(new ChatResponse(List.of()));
        }
    }
}
