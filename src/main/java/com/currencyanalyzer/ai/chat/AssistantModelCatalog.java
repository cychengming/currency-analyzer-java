package com.currencyanalyzer.ai.chat;

import com.currencyanalyzer.ai.provider.AiProviderException;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;

/**
 * User-facing assistant models. Choice ids are stored on each conversation.
 * API model ids come from environment-backed configuration.
 */
@Component
public class AssistantModelCatalog {

    public static final String DEEPSEEK_FLASH = "deepseek-flash";
    public static final String DEEPSEEK_PRO = "deepseek-pro";
    public static final String DEFAULT_DEEPSEEK_PRO_API_MODEL = "deepseek-v4-pro";
    public static final String GEMINI = "gemini";
    public static final String DEEPSEEK_KEY_MISSING = AiProviderException.DEEPSEEK_KEY_MISSING;
    public static final String GEMINI_KEY_MISSING = AiProviderException.GEMINI_KEY_MISSING;

    private final String flashApiModel;
    private final String proApiModel;
    private final String geminiApiModel;
    private final String defaultChoiceId;

    public AssistantModelCatalog(AiAssistantProperties properties) {
        AiAssistantProperties.DeepSeek deepSeek = properties == null || properties.getDeepseek() == null
            ? new AiAssistantProperties.DeepSeek()
            : properties.getDeepseek();
        AiAssistantProperties.Gemini gemini = properties == null || properties.getGemini() == null
            ? new AiAssistantProperties.Gemini()
            : properties.getGemini();
        this.flashApiModel = blankTo(deepSeek.getFlashModel(), DEEPSEEK_FLASH);
        this.proApiModel = blankTo(deepSeek.getProModel(), DEFAULT_DEEPSEEK_PRO_API_MODEL);
        this.geminiApiModel = blankTo(gemini.getModel(), "gemini-2.5-flash");
        this.defaultChoiceId = defaultChoice(properties);
    }

    public List<ModelOption> options() {
        return List.of(
            new ModelOption(DEEPSEEK_FLASH, "DeepSeek Flash", "deepseek"),
            new ModelOption(DEEPSEEK_PRO, "DeepSeek Pro", "deepseek"),
            new ModelOption(GEMINI, "Gemini", "gemini")
        );
    }

    public Resolved defaultChoice() {
        return requireChoice(defaultChoiceId);
    }

    public Resolved requireChoice(String choiceId) {
        String normalized = choiceId == null ? "" : choiceId.trim().toLowerCase(Locale.ROOT);
        Resolved resolved = choiceOrNull(normalized);
        if (resolved == null) {
            throw new IllegalArgumentException(
                "Unknown model. Choose DeepSeek Flash, DeepSeek Pro, or Gemini."
            );
        }
        return resolved;
    }

    public Resolved resolveChoiceOrDefault(String choiceId) {
        if (choiceId == null || choiceId.isBlank()) {
            return defaultChoice();
        }
        return requireChoice(choiceId);
    }

    public Resolved resolveStored(String provider, String model) {
        String stored = model == null ? "" : model.trim();
        String storedProvider = provider == null ? "" : provider.trim().toLowerCase(Locale.ROOT);
        Resolved asChoice = choiceOrNull(stored.toLowerCase(Locale.ROOT));
        if (asChoice != null) {
            return asChoice;
        }
        if ("gemini".equals(storedProvider) || looksLikeGemini(stored)) {
            String apiModel = looksLikeGemini(stored) ? stored : geminiApiModel;
            return new Resolved(GEMINI, "gemini", apiModel, "Gemini");
        }
        if (stored.equals(proApiModel)) {
            return new Resolved(DEEPSEEK_PRO, "deepseek", proApiModel, "DeepSeek Pro");
        }
        if (stored.isEmpty() || stored.equals(flashApiModel)) {
            return new Resolved(DEEPSEEK_FLASH, "deepseek", flashApiModel, "DeepSeek Flash");
        }
        return new Resolved(stored, "deepseek", stored, "DeepSeek");
    }

    public Resolved resolveRequestModel(String requested) {
        if (requested == null || requested.isBlank()) {
            return defaultChoice();
        }
        String trimmed = requested.trim();
        Resolved asChoice = choiceOrNull(trimmed.toLowerCase(Locale.ROOT));
        if (asChoice != null) {
            return asChoice;
        }
        if (trimmed.equals(geminiApiModel) || looksLikeGemini(trimmed)) {
            return new Resolved(GEMINI, "gemini", trimmed, "Gemini");
        }
        if (trimmed.equals(proApiModel)) {
            return new Resolved(DEEPSEEK_PRO, "deepseek", proApiModel, "DeepSeek Pro");
        }
        if (trimmed.equals(flashApiModel)) {
            return new Resolved(DEEPSEEK_FLASH, "deepseek", flashApiModel, "DeepSeek Flash");
        }
        return new Resolved(trimmed, "deepseek", trimmed, "DeepSeek");
    }

    private Resolved choiceOrNull(String normalizedChoiceId) {
        if (DEEPSEEK_FLASH.equals(normalizedChoiceId)) {
            return new Resolved(DEEPSEEK_FLASH, "deepseek", flashApiModel, "DeepSeek Flash");
        }
        if (DEEPSEEK_PRO.equals(normalizedChoiceId)) {
            return new Resolved(DEEPSEEK_PRO, "deepseek", proApiModel, "DeepSeek Pro");
        }
        if (GEMINI.equals(normalizedChoiceId)) {
            return new Resolved(GEMINI, "gemini", geminiApiModel, "Gemini");
        }
        return null;
    }

    private String defaultChoice(AiAssistantProperties properties) {
        if (properties == null) {
            return DEEPSEEK_FLASH;
        }
        String configured = properties.getModel() == null ? "" : properties.getModel().trim();
        if (configured.equals(proApiModel) || DEEPSEEK_PRO.equalsIgnoreCase(configured)) {
            return DEEPSEEK_PRO;
        }
        if (configured.equals(geminiApiModel) || "gemini".equalsIgnoreCase(properties.getProvider())) {
            return GEMINI;
        }
        return DEEPSEEK_FLASH;
    }

    private static boolean looksLikeGemini(String model) {
        return model != null && model.toLowerCase(Locale.ROOT).startsWith("gemini");
    }

    private static String blankTo(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    public record ModelOption(String id, String label, String provider) {
    }

    public record Resolved(String choiceId, String provider, String apiModel, String label) {
        public boolean gemini() {
            return "gemini".equals(provider);
        }

        public String missingKeyMessage() {
            return gemini() ? GEMINI_KEY_MISSING : DEEPSEEK_KEY_MISSING;
        }
    }
}
