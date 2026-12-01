package com.currencyanalyzer.ai.springai;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AssistantChatProvidersPresentTests {

    @Test
    void matchesWhenEitherProviderKeyIsConfigured() {
        AssistantChatProvidersPresent condition = new AssistantChatProvidersPresent();
        assertFalse(condition.matches(context("", ""), null));
        assertTrue(condition.matches(context("key", ""), null));
        assertTrue(condition.matches(context("", "key"), null));
    }

    private static ConditionContext context(String deepSeek, String gemini) {
        Environment environment = mock(Environment.class);
        when(environment.getProperty("app.ai.deepseek.api-key", "")).thenReturn(deepSeek);
        when(environment.getProperty("app.ai.gemini.api-key", "")).thenReturn(gemini);
        ConditionContext context = mock(ConditionContext.class);
        when(context.getEnvironment()).thenReturn(environment);
        return context;
    }
}
