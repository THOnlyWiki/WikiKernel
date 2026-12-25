package cc.thonly.wikikernel.ai;

import tools.jackson.databind.JsonNode;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

final class AiModelList {
    private AiModelList() {}

    static final List<String> LEVELS = List.of("none", "minimal", "low", "medium", "high", "xhigh", "max");

    record Catalog(List<String> models, Map<String, List<String>> efforts, Map<String, Boolean> vision) {}

    static Catalog fetch(AiHttp http, String type, String base, String key) {
        String url = base.replaceFirst("/+$", "");
        JsonNode response = switch (type) {
            case "openai" -> http.getJson(url + "/models",
                    key.isBlank() ? Map.of() : Map.of("Authorization", "Bearer " + key));
            case "gemini" -> http.getJson(url + "/v1beta/models", Map.of("x-goog-api-key", key));
            case "anthropic" -> http.getJson(url + "/v1/models",
                    Map.of("x-api-key", key, "anthropic-version", "2023-06-01"));
            default -> throw new IllegalArgumentException();
        };
        return catalog(response, type, key);
    }

    static Catalog catalog(JsonNode response, String type, String key) {
        var names = ids(response, type, key);
        Map<String, List<String>> efforts = new java.util.LinkedHashMap<>();
        Map<String, Boolean> vision = new java.util.LinkedHashMap<>();
        var known = new java.util.HashSet<>(names);
        boolean gemini = "gemini".equals(type);
        for (var row : response.path(gemini ? "models" : "data")) {
            String name = row.path(gemini ? "name" : "id").asText("").strip();
            if (gemini && name.startsWith("models/")) name = name.substring(7);
            if (!known.contains(name)) continue;
            for (String path : List.of("/input_modalities", "/architecture/input_modalities", "/capabilities/input_modalities",
                    "/inputModalities", "/capabilities/vision", "/supports_vision")) {
                JsonNode field = row.at(path);
                if (field.isBoolean()) { vision.put(name, field.asBoolean()); break; }
                if (field.isArray() && !field.isEmpty() && field.valueStream().allMatch(JsonNode::isString)) {
                    vision.put(name, field.valueStream().anyMatch(v -> "image".equalsIgnoreCase(v.asText())));
                    break;
                }
            }
        }
        if (type.equals("openai")) {
            var allowed = new java.util.HashSet<>(names);
            for (var row : response.path("data")) {
                String model = row.path("id").asText("");
                if (!allowed.contains(model)) continue;
                for (String path : List.of("/supported_reasoning_efforts", "/reasoning_efforts",
                        "/reasoning/efforts", "/capabilities/reasoning_efforts", "/reasoning_effort/enum")) {
                    var values = row.at(path);
                    if (!values.isArray()) continue;
                    var found = new java.util.HashSet<String>();
                    for (var value : values) found.add(value.asText(""));
                    var levels = LEVELS.stream().filter(found::contains).toList();
                    if (!levels.isEmpty()) { efforts.put(model, levels); break; }
                }
            }
        }
        return new Catalog(names, efforts, vision);
    }

    static List<String> ids(JsonNode response, String type, String key) {
        boolean gemini = type.equals("gemini");
        var names = new LinkedHashSet<String>();
        var rows = response.path(gemini ? "models" : "data");
        if (!rows.isArray()) return List.of();
        for (var row : rows) {
            if (gemini && row.has("supportedGenerationMethods")
                    && row.path("supportedGenerationMethods").valueStream().noneMatch(m -> "generateContent".equals(m.asText()))) continue;
            var field = row.path(gemini ? "name" : "id");
            if (!field.isString()) continue;
            String id = field.asText().trim();
            if (gemini) id = id.replaceFirst("^models/", "");
            if (id.matches("[A-Za-z0-9_][A-Za-z0-9_.:/@+-]{0,119}") && !id.contains("..")
                    && (key.isEmpty() || !id.contains(key))) names.add(id);
            if (names.size() == 1000) break;
        }
        return List.copyOf(names);
    }
}
