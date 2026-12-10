package com.currencyanalyzer.ai.springai;

import com.currencyanalyzer.ai.chat.AssistantModelCatalog;
import com.currencyanalyzer.ai.chat.AssistantModelCatalog.Resolved;
import com.currencyanalyzer.ai.provider.AiProviderException;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.deepseek.DeepSeekChatOptions;
import org.springframework.ai.google.genai.GoogleGenAiChatOptions;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.beans.factory.DisposableBean;
import reactor.core.publisher.Flux;

/**
 * Single {@link ChatModel} bean that sends each request to DeepSeek or Gemini.
 * A missing key fails that request only.
 */
final class AssistantChatModelRouter implements ChatModel, DisposableBean {

    private final ChatModel deepSeek;
    private final ChatModel gemini;
    private final AssistantModelCatalog catalog;

    AssistantChatModelRouter(ChatModel deepSeek, ChatModel gemini, AssistantModelCatalog catalog) {
        this.deepSeek = deepSeek;
        this.gemini = gemini;
        this.catalog = catalog;
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        Routed routed = route(prompt);
        return routed.delegate().call(routed.prompt());
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        try {
            Routed routed = route(prompt);
            return routed.delegate().stream(routed.prompt());
        } catch (AiProviderException exception) {
            return Flux.error(exception);
        }
    }

    @Override
    public void destroy() throws Exception {
        close(deepSeek);
        close(gemini);
    }

    private static void close(ChatModel delegate) throws Exception {
        if (delegate instanceof DisposableBean disposable) {
            disposable.destroy();
        }
    }

    @Override
    public ChatOptions getOptions() {
        ChatOptions deepSeekOptions = namedOptions(deepSeek);
        if (deepSeekOptions != null) {
            return deepSeekOptions;
        }
        ChatOptions geminiOptions = namedOptions(gemini);
        if (geminiOptions != null) {
            return geminiOptions;
        }
        return DeepSeekChatOptions.builder().model(AssistantModelCatalog.DEEPSEEK_FLASH).build();
    }

    private static ChatOptions namedOptions(ChatModel delegate) {
        if (delegate == null) {
            return null;
        }
        ChatOptions options = delegate.getOptions();
        if (options == null || options.getModel() == null || options.getModel().isBlank()) {
            return null;
        }
        return options;
    }

    private Routed route(Prompt prompt) {
        String requested = prompt.getOptions() == null ? null : prompt.getOptions().getModel();
        Resolved resolved = catalog.resolveRequestModel(requested);
        ChatModel delegate = resolved.gemini() ? gemini : deepSeek;
        if (delegate == null) {
            throw new AiProviderException(resolved.missingKeyMessage());
        }
        Prompt routedPrompt = resolved.gemini() ? geminiPrompt(prompt, resolved.apiModel()) : prompt;
        return new Routed(delegate, routedPrompt);
    }

    private static Prompt geminiPrompt(Prompt prompt, String apiModel) {
        GoogleGenAiChatOptions.Builder builder = GoogleGenAiChatOptions.builder().model(apiModel);
        ChatOptions incoming = prompt.getOptions();
        if (incoming instanceof ToolCallingChatOptions tools) {
            if (tools.getToolCallbacks() != null && !tools.getToolCallbacks().isEmpty()) {
                builder.toolCallbacks(tools.getToolCallbacks());
            }
            if (tools.getMaxTokens() != null) {
                builder.maxOutputTokens(tools.getMaxTokens());
            }
        }
        if (incoming instanceof DeepSeekChatOptions deepSeekOptions) {
            Object toolChoice = deepSeekOptions.getToolChoice();
            if (toolChoice != null && "none".equalsIgnoreCase(toolChoice.toString())) {
                builder.toolChoice(GoogleGenAiChatOptions.ToolChoice.builder()
                    .mode(GoogleGenAiChatOptions.ToolChoice.Mode.NONE)
                    .build());
            }
        }
        if (incoming != null && incoming.getTemperature() != null) {
            builder.temperature(incoming.getTemperature());
        }
        return new Prompt(prompt.getInstructions(), builder.build());
    }

    private record Routed(ChatModel delegate, Prompt prompt) {
    }
}
