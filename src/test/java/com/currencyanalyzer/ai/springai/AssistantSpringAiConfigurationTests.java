package com.currencyanalyzer.ai.springai;

import com.currencyanalyzer.ai.chat.AssistantModelCatalog;
import com.currencyanalyzer.ai.rag.RagEmbeddingConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.DisposableBean;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class AssistantSpringAiConfigurationTests {

    @Test
    void buildsTheChatClientAndLazyEmbeddingModel() throws Exception {
        AssistantSpringAiConfiguration configuration = new AssistantSpringAiConfiguration();
        RagEmbeddingConfiguration embeddingConfiguration = new RagEmbeddingConfiguration();

        ChatModel plain = AssistantSpringAiConfiguration.deepSeekChatModel(
            "https://api.deepseek.com",
            "test-key",
            "deepseek-flash",
            200,
            15
        );
        ChatModel slashed = AssistantSpringAiConfiguration.deepSeekChatModel(
            "https://api.deepseek.com///",
            "test-key",
            "deepseek-flash",
            200,
            15
        );
        ChatModel gemini = AssistantSpringAiConfiguration.geminiChatModel(
            "test-key",
            "gemini-2.5-flash",
            200,
            15
        );
        assertNull(AssistantSpringAiConfiguration.geminiChatModel(" ", "gemini-2.5-flash", 200, 15));
        EmbeddingModel embeddingModel = embeddingConfiguration.ragEmbeddingModel(
            "https://example.invalid/model.onnx",
            "https://example.invalid/tokenizer.json",
            System.getProperty("java.io.tmpdir")
        );

        assertNotNull(plain);
        assertNotNull(slashed);
        assertNotNull(gemini);
        assertNotNull(embeddingModel);
        if (gemini instanceof DisposableBean disposable) {
            disposable.destroy();
        }

        AssistantModelCatalog catalog = new AssistantModelCatalog(new com.currencyanalyzer.ai.chat.AiAssistantProperties());
        ChatModel routed = configuration.assistantChatModel(
            "https://api.deepseek.com",
            "test-key",
            "deepseek-flash",
            32,
            5,
            " ",
            " ",
            catalog
        );
        assertNotNull(routed);
        if (routed instanceof DisposableBean disposable) {
            disposable.destroy();
        }
        ChatModel blankModel = AssistantSpringAiConfiguration.geminiChatModel("test-key", " ", 32, 5);
        assertNotNull(blankModel);
        if (blankModel instanceof DisposableBean disposable) {
            disposable.destroy();
        }
    }
}
