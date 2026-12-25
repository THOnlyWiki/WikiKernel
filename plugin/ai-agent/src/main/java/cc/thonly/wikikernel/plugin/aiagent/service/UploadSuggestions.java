package cc.thonly.wikikernel.plugin.aiagent.service;

import tools.jackson.databind.JsonNode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Metadata only. A model cannot select a local path, send bytes, or grant publication permission. */
final class UploadSuggestions {
    private final List<String> names;
    private final Map<Integer, Map<String,Object>> suggestions = new LinkedHashMap<>();

    UploadSuggestions(JsonNode manifest, int count) {
        names = manifest.isArray() && manifest.size() == count && count <= 8
                ? manifest.valueStream().map(v -> clean(v, 180)).toList() : List.of();
    }

    List<String> names() { return names; }
    List<Map<String,Object>> items() { return List.copyOf(suggestions.values()); }

    private static String clean(JsonNode value, int limit) {
        String text = value.asText("").strip();
        return text.length() > limit || text.matches("(?s).*[\\p{Cc}\\p{Cf}].*") ? "" : text;
    }

    boolean prepare(JsonNode action) {
        int index = action.path("index").asInt(0);
        if (index < 1 || index > names.size()) return false;
        String original = names.get(index - 1);
        int dot = original.lastIndexOf('.');
        if (dot < 1) return false;
        String name = clean(action.path("name"), 150);
        if (name.isBlank()) name = original;
        if (!name.toLowerCase(java.util.Locale.ROOT).endsWith(original.substring(dot).toLowerCase(java.util.Locale.ROOT))
                || name.matches(".*[\\\\/:*?\"<>|{}\\[\\]].*")) return false;
        suggestions.put(index, Map.of("index", index, "name", name,
                "description", clean(action.path("description"), 1000), "source", clean(action.path("source"), 300),
                "page", clean(action.path("page"), 255)));
        return true;
    }
}
