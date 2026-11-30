package com.currencyanalyzer.ai.springai;

import com.currencyanalyzer.ai.chat.AssistantModelCatalog;
import com.google.genai.Client;
import com.google.genai.types.HttpOptions;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.deepseek.DeepSeekChatModel;
import org.springframework.ai.deepseek.DeepSeekChatOptions;
import org.springframework.ai.deepseek.api.DeepSeekApi;
import org.springframework.ai.google.genai.GoogleGenAiChatModel;
import org.springframework.ai.google.genai.GoogleGenAiChatOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;

import java.time.Duration;

@Configuration
@ConditionalOnProperty(name = "app.ai.enabled", havingValue = "true")
public class AssistantSpringAiConfiguration {

    @Bean
    @Conditional(AssistantChatProvidersPresent.class)
    ChatModel assistantChatModel(
        @Value("${app.ai.deepseek.base-url:https://api.deepseek.com}") String baseUrl,
        @Value("${app.ai.deepseek.api-key:}") String deepSeekKey,
        @Value("${app.ai.deepseek.flash-model:${app.ai.model:deepseek-flash}}") String flashModel,
        @Value("${app.ai.max-output-tokens:8192}") int maxOutputTokens,
        @Value("${app.ai.request-timeout-seconds:60}") int timeoutSeconds,
        @Value("${app.ai.gemini.api-key:}") String geminiKey,
        @Value("${app.ai.gemini.model:gemini-2.5-flash}") String geminiModel,
        AssistantModelCatalog catalog
    ) {
        ChatModel deepSeek = deepSeekKey == null || deepSeekKey.isBlank()
            ? null
            : deepSeekChatModel(baseUrl, deepSeekKey, flashModel, maxOutputTokens, timeoutSeconds);
        ChatModel gemini = geminiChatModel(geminiKey, geminiModel, maxOutputTokens, timeoutSeconds);
        return new AssistantChatModelRouter(deepSeek, gemini, catalog);
    }

    static ChatModel deepSeekChatModel(
        String baseUrl,
        String apiKey,
        String model,
        int maxOutputTokens,
        int timeoutSeconds
    ) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(10));
        requestFactory.setReadTimeout(Duration.ofSeconds(timeoutSeconds));
        HttpClient httpClient = HttpClient.create().responseTimeout(Duration.ofSeconds(timeoutSeconds));
        DeepSeekApi api = DeepSeekApi.builder()
            .baseUrl(withoutTrailingSlashes(baseUrl))
            .apiKey(apiKey)
            .restClientBuilder(RestClient.builder().requestFactory(requestFactory))
            .webClientBuilder(WebClient.builder().clientConnector(new ReactorClientHttpConnector(httpClient)))
            .build();
        DeepSeekChatOptions options = DeepSeekChatOptions.builder()
            .model(model)
            .maxTokens(maxOutputTokens)
            .enableThinking()
            .build();
        return DeepSeekChatModel.builder().deepSeekApi(api).options(options).build();
    }

    static ChatModel geminiChatModel(String apiKey, String model, int maxOutputTokens, int timeoutSeconds) {
        if (apiKey == null || apiKey.isBlank()) {
            return null;
        }
        Client client = Client.builder()
            .apiKey(apiKey.trim())
            .httpOptions(HttpOptions.builder().timeout(Math.max(1, timeoutSeconds) * 1000).build())
            .build();
        GoogleGenAiChatOptions options = GoogleGenAiChatOptions.builder()
            .model(model == null || model.isBlank() ? "gemini-2.5-flash" : model.trim())
            .maxOutputTokens(maxOutputTokens)
            .build();
        return GoogleGenAiChatModel.builder().genAiClient(client).options(options).build();
    }

    private static String withoutTrailingSlashes(String value) {
        int end = value.length();
        while (end > 0 && value.charAt(end - 1) == '/') {
            end--;
        }
        return value.substring(0, end);
    }
}
