package cc.thonly.wikikernel.ai;
import cc.thonly.wikikernel.common.ai.AiProvider;


import cc.thonly.wikikernel.common.ai.AiException;
import cc.thonly.wikikernel.common.ai.AiMessage;
import cc.thonly.wikikernel.common.ai.AiProviderConfig;
import tools.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OpenAI 兼容协议（{@code type: openai}）：
 * {@code POST {base-url}/chat/completions}，{@code Authorization: Bearer …}。
 * <p>
 * 覆盖 OpenAI / DeepSeek / Groq / OpenRouter / Together / 硅基流动 / Ollama / LM Studio / vLLM 等
 * （本地服务把 api-key 留空即可）。
 */
public class OpenAiProvider implements AiProvider {

    private final String id;
    private final String label;
    private final String model;
    private final String baseUrl;
    private final String apiKey;
    private final Double temperature;
    private final Integer maxTokens;
    private final AiHttp http;
    private final String effort;

    public OpenAiProvider(String id, AiProviderConfig config, AiHttp http) {
        this(id, config, http, "");
    }

    OpenAiProvider(String id, AiProviderConfig config, AiHttp http, String effort) {
        this.effort = effort;
        this.id = id;
        this.label = config.label().isBlank() ? id : config.label();
        this.model = config.model();
        this.baseUrl = stripSlash(config.baseUrl().isBlank()
                ? "https://api.openai.com/v1" : config.baseUrl());
        this.apiKey = config.apiKey();
        this.temperature = config.temperature();
        this.maxTokens = config.maxTokens();
        this.http = http;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public String label() {
        return label;
    }

    @Override
    public String model() {
        return model;
    }

    @Override
    public String type() {
        return "openai";
    }

    @Override
    public boolean available() {
        return !model.isBlank();
    }

    @Override
    public String complete(List<AiMessage> messages) {
        return complete(messages, null);
    }

    @Override
    public String complete(List<AiMessage> messages, java.util.function.Consumer<String> delta) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        if (!effort.isBlank()) body.put("reasoning_effort", effort);
        body.put("messages", messages.stream()
                .map(message -> Map.of("role", message.role(), "content", content(message)))
                .toList());
        if (temperature != null) {
            body.put("temperature", temperature);
        }
        if (maxTokens != null && maxTokens > 0) {
            body.put("max_tokens", maxTokens);
        }
        Map<String, String> headers = new LinkedHashMap<>();
        if (!apiKey.isEmpty()) {
            headers.put("Authorization", "Bearer " + apiKey);
        }
        if (delta != null) {
            body.put("stream", true);
            return http.streamCompletion(baseUrl + "/chat/completions", headers, body, delta);
        }
        JsonNode root = http.postJson(baseUrl + "/chat/completions", headers, body);
        JsonNode content = root.path("choices").path(0).path("message").path("content");
        if (content.isMissingNode() || content.isNull() || content.asText().isBlank()) {
            throw new AiException("模型没有返回内容：" + root.path("error").path("message").asText("（无错误详情）"));
        }
        return content.asText();
    }

    private static String stripSlash(String value) {
        String trimmed = value.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static Object content(AiMessage message) {
        if (message.images().isEmpty()) return message.content();
        var parts = new java.util.ArrayList<Map<String, Object>>();
        parts.add(Map.of("type", "text", "text", message.content()));
        message.images().forEach(image -> parts.add(Map.of("type", "image_url", "image_url", Map.of("url", image.dataUrl()))));
        return parts;
    }
}
