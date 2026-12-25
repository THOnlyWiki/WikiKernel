package cc.thonly.wikikernel.ai;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

class AiModelListTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void filtersInvalidDuplicateAndSecretValues() {
        var rows = json.readTree("""
                {"data":[{"id":"a/b:free"},{"id":"a/b:free"},{"id":"<html>"},{"id":"echo-secret"},
                         {"id":"../x"},{"id":42},{"id":"deepseek-flash"}]}
                """);
        assertEquals(List.of("a/b:free","deepseek-flash"), AiModelList.ids(rows,"openai","secret"));
    }

    @Test
    void readsReportedLevelsAndRejectsUnknownValues() {
        var rows = json.readTree("""
                {"data":[{"id":"alpha","supported_reasoning_efforts":["high","unknown","low","low"]},{"id":"beta"}]}
                """);
        var list = AiModelList.catalog(rows, "openai", "");
        assertEquals(java.util.Map.of("alpha", List.of("low","high")), list.efforts());
    }

    @Test
    void distinguishesUnknownVisionCapabilitiesFromTextOnly() {
        var rows = json.readTree("""
                {"data":[{"id":"photo","architecture":{"input_modalities":["text","image"]}},
                         {"id":"chat","capabilities":{"vision":false}},{"id":"unknown"}]}
                """);
        assertEquals(java.util.Map.of("photo", true, "chat", false), AiModelList.catalog(rows, "openai", "").vision());
    }

    @Test
    void normalizesGeminiGenerationModels() {
        var rows = json.readTree("""
                {"models":[{"name":"models/chat","supportedGenerationMethods":["generateContent"]},
                           {"name":"models/embed","supportedGenerationMethods":["embedContent"]}]}
                """);
        assertEquals(List.of("chat"), AiModelList.ids(rows,"gemini","secret"));
    }
}
