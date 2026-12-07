package com.currencyanalyzer.ai.chat;

import com.currencyanalyzer.ai.provider.AiProviderException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AssistantModelCatalogTests {

    @Test
    void listsTheThreeChoicesAndResolvesConfiguredApiModels() {
        AiAssistantProperties properties = new AiAssistantProperties();
        properties.getDeepseek().setFlashModel("deepseek-chat");
        properties.getDeepseek().setProModel("deepseek-reasoner");
        properties.getGemini().setModel("gemini-2.5-flash");
        properties.setModel("deepseek-chat");
        AssistantModelCatalog catalog = new AssistantModelCatalog(properties);

        assertEquals(3, catalog.options().size());
        assertEquals("DeepSeek Flash", catalog.options().getFirst().label());
        assertEquals("deepseek-chat", catalog.defaultChoice().apiModel());
        assertEquals("deepseek-reasoner", catalog.requireChoice("DeepSeek-Pro").apiModel());
        assertEquals("gemini-2.5-flash", catalog.requireChoice("gemini").apiModel());
        assertEquals("gemini-2.0-flash", catalog.resolveStored("gemini", "gemini-2.0-flash").apiModel());
        assertEquals("custom-deepseek", catalog.resolveStored("deepseek", "custom-deepseek").apiModel());
        assertEquals(
            AiProviderException.GEMINI_KEY_MISSING,
            catalog.requireChoice("gemini").missingKeyMessage()
        );
        assertTrue(catalog.resolveRequestModel("gemini-2.5-flash").gemini());
    }

    @Test
    void rejectsUnknownChoicesAndFallsBackToFlash() {
        AiAssistantProperties properties = new AiAssistantProperties();
        properties.setProvider(" ");
        properties.setModel(null);
        properties.setDeepseek(null);
        properties.setGemini(null);
        properties.getDeepseek().setApiKey(null);
        properties.getDeepseek().setFlashModel(" ");
        properties.getDeepseek().setProModel(null);
        properties.getGemini().setApiKey(" ");
        properties.getGemini().setModel(null);
        AssistantModelCatalog catalog = new AssistantModelCatalog(properties);

        assertEquals(AssistantModelCatalog.DEEPSEEK_FLASH, catalog.resolveChoiceOrDefault(" ").choiceId());
        assertEquals("deepseek-flash", catalog.defaultChoice().apiModel());
        assertEquals("deepseek-v4-pro", catalog.requireChoice("deepseek-pro").apiModel());
        assertEquals("gemini-2.5-flash", catalog.requireChoice("gemini").apiModel());
        IllegalArgumentException unknown = assertThrows(
            IllegalArgumentException.class,
            () -> catalog.requireChoice("claude")
        );
        assertTrue(unknown.getMessage().contains("DeepSeek Flash"));
    }

    @Test
    void resolvesLegacyStoredModelsAndANullPropertiesCatalog() {
        AssistantModelCatalog catalog = new AssistantModelCatalog(null);
        assertThrows(IllegalArgumentException.class, () -> catalog.requireChoice(null));
        assertEquals(AssistantModelCatalog.DEEPSEEK_FLASH, catalog.resolveChoiceOrDefault(null).choiceId());
        assertEquals(AssistantModelCatalog.DEEPSEEK_FLASH, catalog.resolveStored(null, null).choiceId());
        assertEquals(AssistantModelCatalog.DEEPSEEK_FLASH, catalog.resolveStored("deepseek", " ").choiceId());
        assertEquals("deepseek-v4-pro", catalog.resolveStored("deepseek", "deepseek-pro").apiModel());
        assertEquals("deepseek-v4-pro", catalog.resolveStored("deepseek", "deepseek-v4-pro").apiModel());
        assertEquals(AssistantModelCatalog.DEEPSEEK_PRO, catalog.resolveStored("deepseek", "deepseek-v4-pro").choiceId());
        assertEquals("gemini-2.5-flash", catalog.resolveStored("gemini", "gemini").apiModel());
        assertEquals(AssistantModelCatalog.DEEPSEEK_FLASH, catalog.resolveRequestModel(null).choiceId());
        assertEquals(AssistantModelCatalog.DEEPSEEK_FLASH, catalog.resolveRequestModel(" deepseek-flash ").choiceId());
        assertEquals("deepseek-v4-pro", catalog.resolveRequestModel("deepseek-pro").apiModel());
        assertEquals("deepseek-v4-pro", catalog.resolveRequestModel("deepseek-v4-pro").apiModel());
        assertEquals("gemini-2.5-flash", catalog.resolveRequestModel("gemini-2.5-flash").apiModel());
        assertEquals("custom-model", catalog.resolveRequestModel("custom-model").apiModel());

        AiAssistantProperties geminiDefault = new AiAssistantProperties();
        geminiDefault.setProvider("gemini");
        geminiDefault.setModel(null);
        assertEquals(AssistantModelCatalog.GEMINI, new AssistantModelCatalog(geminiDefault).defaultChoice().choiceId());
    }

    @Test
    void selectsProWhenThatIsTheConfiguredDefaultModel() {
        AiAssistantProperties properties = new AiAssistantProperties();
        properties.setModel("deepseek-pro");
        AssistantModelCatalog catalog = new AssistantModelCatalog(properties);

        assertEquals(AssistantModelCatalog.DEEPSEEK_PRO, catalog.defaultChoice().choiceId());
        assertEquals("deepseek-v4-pro", catalog.defaultChoice().apiModel());
    }
}
