package com.currencyanalyzer.ai.springai;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Registers the assistant chat router when at least one provider key is configured.
 * The other provider still fails per request with a clear error.
 */
final class AssistantChatProvidersPresent implements Condition {

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        String deepSeek = context.getEnvironment().getProperty("app.ai.deepseek.api-key", "");
        String gemini = context.getEnvironment().getProperty("app.ai.gemini.api-key", "");
        return !deepSeek.isBlank() || !gemini.isBlank();
    }
}
