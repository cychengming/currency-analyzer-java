package com.currencyanalyzer.ai.provider;

public class AiProviderException extends RuntimeException {

    public static final String DEEPSEEK_KEY_MISSING =
        "DeepSeek API key is not configured. Set DEEPSEEK_API_KEY and retry.";
    public static final String GEMINI_KEY_MISSING =
        "Gemini API key is not configured. Set GEMINI_API_KEY and retry.";

    public AiProviderException(String message) {
        super(message);
    }

    public AiProviderException(String message, Throwable cause) {
        super(message, cause);
    }
}
