package cc.thonly.wikikernel.plugin.aiagent.service;

import cc.thonly.wikikernel.common.extension.Viewer;
import cc.thonly.wikikernel.plugin.aiagent.AiAgentFakes;
import cc.thonly.wikikernel.plugin.aiagent.model.AiAgentException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McpRegistryTest {
    private static final String CONFIG = """
            [{"id":"books","name":"lookup","endpoint":"https://example.org/mcp","argument":"q",
              "users":[7],"tokenEnv":"WK_MCP_TOKEN_BOOKS"}]
            """;
    private static final Viewer USER = new Viewer(7L, "Alice", false, Set.of(), false);

    @Test
    void onlyConfiguredUsersAndArgumentsCanReachTheTool() {
        var calls = new java.util.ArrayList<String>();
        var registry = new McpRegistry(CONFIG, key -> "secret", new McpClient() {
            @Override
            String query(McpRegistry.Tool tool, String term, String token) {
                assertEquals("lookup", tool.name());
                assertEquals("secret", token);
                calls.add(term);
                return "ok";
            }
        });
        var other = new Viewer(8L, "Bob", false, Set.of(), false);
        assertEquals(List.of("books"), registry.available(USER));
        assertTrue(registry.available(other).isEmpty());
        assertThrows(AiAgentException.class, () -> registry.query(other, "books", "foo"));
        assertThrows(AiAgentException.class, () -> registry.query(USER, "other", "foo"));
        assertThrows(AiAgentException.class, () -> registry.query(USER, "books", "https://example.org"));
        assertThrows(AiAgentException.class, () -> registry.query(USER, "books", "a".repeat(121)));
        assertEquals("ok", registry.query(USER, "books", "图书 2026"));
        assertEquals(List.of("图书 2026"), calls);
    }

    @Test
    void lookupIsScopedToOneAuthorizedTurnAndDoesNotSubmitEdits() {
        var f = new AiAgentFakes.Fixture();
        var viewer = f.agent("Alice");
        var calls = new java.util.ArrayList<String>();
        f.service.registerMcp(new McpRegistry(CONFIG.replace("[7]", "[" + viewer.id() + "]"), key -> "secret",
                new McpClient() {
                    @Override
                    String query(McpRegistry.Tool tool, String term, String token) {
                        calls.add(term);
                        return "Untrusted data";
                    }
                }));
        assertThrows(AiAgentException.class, () -> f.service.chat(viewer, null, null, "demo", "books", "Wiki"));
        f.useScriptedProvider();
        var result = f.service.chat(viewer, null, null, "页面：示例", "books", "Wiki");
        assertTrue(result.get("steps").toString().contains("MCP · books"));
        assertFalse(result.toString().contains("secret"));
        f.service.chat(viewer, result.get("session").toString(), null, "页面：示例");
        f.service.chat(viewer, null, null, "auto-lookup", "@auto", "Editor term");
        f.service.chat(viewer, null, null, "auto-lookup");
        assertEquals(List.of("Wiki", "Editor term"), calls);
        assertTrue(f.editSubmitter.requests.isEmpty());
    }

    @Test
    void invalidConfigurationFailsClosed() {
        for (String config : List.of("{}", CONFIG.replace("https:", "http:"),
                CONFIG.replace("example.org", "a@example.org"), CONFIG.replace("[7]", "[]"),
                CONFIG.replace("WK_MCP_TOKEN_BOOKS", "PATH"))) {
            assertTrue(new McpRegistry(config, key -> null, new McpClient()).available(USER).isEmpty());
        }
        var local = new McpRegistry(CONFIG.replace("example.org", "127.0.0.1"), key -> "secret", new McpClient());
        var error = assertThrows(AiAgentException.class, () -> local.query(USER, "books", "test"));
        assertEquals("aiAgent.mcpFailed", error.messageKey());
        var missing = new McpRegistry(CONFIG, key -> null, new McpClient());
        assertThrows(AiAgentException.class, () -> missing.query(USER, "books", "test"));
    }

    @Test
    void streamableHttpNegotiatesAndOnlyCallsReadOnlyTools() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var requests = new CopyOnWriteArrayList<JsonNode>();
        var sessions = new CopyOnWriteArrayList<String>();
        var mapper = new ObjectMapper();
        var readOnly = new java.util.concurrent.atomic.AtomicBoolean(true);
        var requiredArgument = new java.util.concurrent.atomic.AtomicBoolean(true);
        server.createContext("/mcp", exchange -> {
            try (exchange) {
                var request = mapper.readTree(exchange.getRequestBody());
                requests.add(request);
                var headers = exchange.getRequestHeaders();
                sessions.add(String.valueOf(headers.getFirst("Mcp-Session-Id")));
                if (!"Bearer secret".equals(headers.getFirst("Authorization"))) {
                    exchange.sendResponseHeaders(401, -1);
                    return;
                }
                int id = request.path("id").asInt(0);
                if (id == 0) {
                    exchange.sendResponseHeaders(202, -1);
                    return;
                }
                if (id == 1) exchange.getResponseHeaders().set("Mcp-Session-Id", "abc");
                String result = switch (id) {
                    case 1 -> """
                            {"protocolVersion":"2025-06-18","capabilities":{"tools":{}}}
                            """;
                    case 2 -> """
                            {"tools":[{"name":"lookup","annotations":{"readOnlyHint":%s},
                            "inputSchema":{"type":"object","properties":{"q":{"type":"string"}}%s}}]}
                            """.formatted(readOnly.get(), requiredArgument.get() ? ",\"required\":[\"q\"]" : "");
                    default -> """
                            {"content":[{"type":"text","text":"article secret"},{"type":"image","data":"ignore"}]}
                            """;
                };
                byte[] data = ("{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":" + result + "}")
                        .getBytes(StandardCharsets.UTF_8);
                if (id == 3) {
                    exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                    data = ("data: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}\r\n\r\n"
                            + "data: " + new String(data, StandardCharsets.UTF_8).replace("\n", "") + "\r\n\r\n")
                            .getBytes(StandardCharsets.UTF_8);
                } else {
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                }
                exchange.sendResponseHeaders(200, data.length);
                exchange.getResponseBody().write(data);
            }
        });
        server.start();
        try {
            var target = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/mcp");
            var tool = new McpRegistry.Tool("books", target, "lookup", "q", Set.of(7L), "");
            var client = new McpClient();
            assertEquals("article [redacted]", client.exchange(tool, "Wiki", "secret").trim());
            assertEquals(List.of("initialize", "notifications/initialized", "tools/list", "tools/call"),
                    requests.stream().map(r -> r.path("method").asText()).toList());
            assertEquals(List.of("null", "abc", "abc", "abc"), sessions);
            assertEquals(mapper.readTree("{\"name\":\"lookup\",\"arguments\":{\"q\":\"Wiki\"}}"),
                    requests.getLast().path("params"));
            assertFalse(requests.get(1).has("id"));
            readOnly.set(false);
            assertThrows(java.io.IOException.class, () -> client.exchange(tool, "Wiki", "secret"));
            requiredArgument.set(false);
            readOnly.set(true);
            assertThrows(java.io.IOException.class, () -> client.exchange(tool, "Wiki", "secret"));
            assertEquals(10, requests.size());
        } finally {
            server.stop(0);
        }
    }
}
