package cc.thonly.wikikernel.plugin.aiagent.service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Streamable HTTP with JSON or bounded SSE responses. Each lookup has its own MCP session. */
class McpClient {
    private static final String VERSION = "2025-06-18";
    private static final int MAX_BYTES = 256 * 1024;
    private final ObjectMapper json = new ObjectMapper();

    String query(McpRegistry.Tool tool, String term, String token) throws Exception {
        require(AiUrlPolicy.isPublicHttpUrl(tool.endpoint().toString()));
        return exchange(tool, term, token);
    }

    String exchange(McpRegistry.Tool tool, String term, String token) throws Exception {
        try (HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4))
                .followRedirects(HttpClient.Redirect.NEVER).build()) {
            Exchange exchange = new Exchange(http, tool, token);
            JsonNode init = exchange.post(1, "initialize", Map.of("protocolVersion", VERSION,
                    "clientInfo", Map.of("name", "WikiKernel", "version", "1.9.0"), "capabilities", Map.of()));
            require(VERSION.equals(init.path("protocolVersion").asText(""))
                    && init.path("capabilities").path("tools").isObject());
            exchange.post(0, "notifications/initialized", Map.of());
            JsonNode tools = exchange.post(2, "tools/list", Map.of()).path("tools");
            require(tools.isArray());
            int matches = 0;
            for (JsonNode item : tools) {
                if (!tool.name().equals(item.path("name").asText(""))) continue;
                JsonNode schema = item.path("inputSchema");
                require(item.path("annotations").path("readOnlyHint").isBoolean()
                        && item.path("annotations").path("readOnlyHint").asBoolean()
                        && "object".equals(schema.path("type").asText(""))
                        && "string".equals(schema.path("properties").path(tool.argument()).path("type").asText("")));
                JsonNode required = schema.path("required");
                require(required.isArray() && required.size() == 1
                        && required.get(0).isTextual()
                        && tool.argument().equals(required.get(0).asText()));
                matches++;
            }
            require(matches == 1);
            JsonNode result = exchange.post(3, "tools/call", Map.of("name", tool.name(),
                    "arguments", Map.of(tool.argument(), term)));
            require(!result.path("isError").asBoolean(false) && result.path("content").isArray());
            StringBuilder text = new StringBuilder();
            for (JsonNode part : result.path("content")) {
                if ("text".equals(part.path("type").asText("")) && part.path("text").isString()) {
                    text.append(part.path("text").asText()).append('\n');
                }
            }
            require(!text.toString().isBlank());
            String value = text.substring(0, Math.min(8000, text.length()));
            return token.isEmpty() ? value : value.replace(token, "[redacted]");
        }
    }

    private static void require(boolean valid) throws IOException {
        if (!valid) throw new IOException("Invalid MCP response");
    }

    // A Streamable HTTP server may keep the socket open after the response.
    // Ignore progress notifications, never answer server-initiated requests.
    private byte[] readEvent(java.io.InputStream stream) throws IOException {
        var input = new java.io.BufferedInputStream(stream);
        var line = new java.io.ByteArrayOutputStream();
        var event = new StringBuilder();
        for (int i = 0; i < MAX_BYTES; i++) {
            int b = input.read();
            if (b < 0) break;
            if (b != '\n') {
                line.write(b);
                continue;
            }
            String field = line.toString(java.nio.charset.StandardCharsets.UTF_8).replaceFirst("\\r$", "");
            line.reset();
            if (field.startsWith("data:")) {
                event.append(field.substring(5).stripLeading()).append('\n');
            } else if (field.isEmpty() && !event.isEmpty()) {
                var rpc = json.readTree(event.toString());
                require(rpc.isObject() && "2.0".equals(rpc.path("jsonrpc").asText("")));
                if (rpc.has("id")) return event.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                require(rpc.path("method").asText("").startsWith("notifications/"));
                event.setLength(0);
            }
        }
        throw new IOException("Missing or oversized MCP event");
    }

    private final class Exchange {
        private final HttpClient http;
        private final McpRegistry.Tool tool;
        private final String token;
        private String session = "";

        Exchange(HttpClient http, McpRegistry.Tool tool, String token) {
            this.http = http;
            this.tool = tool;
            this.token = token;
        }

        JsonNode post(int id, String method, Map<String, Object> params) throws Exception {
            var request = HttpRequest.newBuilder(tool.endpoint()).timeout(Duration.ofSeconds(8))
                    .header("Accept", "application/json, text/event-stream")
                    .header("Content-Type", "application/json");
            if (id != 1) request.header("MCP-Protocol-Version", VERSION);
            if (!token.isEmpty()) request.header("Authorization", "Bearer " + token);
            if (!session.isEmpty()) request.header("Mcp-Session-Id", session);
            var body = new java.util.LinkedHashMap<String, Object>();
            body.put("jsonrpc", "2.0");
            if (id != 0) body.put("id", id);
            body.put("method", method);
            body.put("params", params);
            var response = http.send(request.POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body)))
                    .build(), HttpResponse.BodyHandlers.ofInputStream());
            try (var stream = response.body()) {
                if (id == 0) {
                    require(response.statusCode() == 202);
                    return null;
                }
                String media = response.headers().firstValue("Content-Type").orElse("").split(";", 2)[0].trim();
                boolean events = media.equalsIgnoreCase("text/event-stream");
                require(response.statusCode() == 200 && (events || media.equalsIgnoreCase("application/json")));
                if (id == 1) {
                    session = response.headers().firstValue("Mcp-Session-Id").orElse("");
                    require(session.matches("[!-~]{0,256}"));
                }
                // HttpRequest.timeout covers headers only with ofInputStream.
                FutureTask<byte[]> read = new FutureTask<>(() -> events ? readEvent(stream) : stream.readNBytes(MAX_BYTES + 1));
                Thread.startVirtualThread(read);
                byte[] bytes;
                try {
                    bytes = read.get(5, TimeUnit.SECONDS);
                } finally {
                    read.cancel(true);
                }
                require(bytes.length <= MAX_BYTES);
                JsonNode rpc = json.readTree(bytes);
                require("2.0".equals(rpc.path("jsonrpc").asText("")) && rpc.path("id").isIntegralNumber()
                        && rpc.path("id").asLong() == id && !rpc.has("error") && rpc.path("result").isObject());
                return rpc.path("result");
            }
        }
    }
}
