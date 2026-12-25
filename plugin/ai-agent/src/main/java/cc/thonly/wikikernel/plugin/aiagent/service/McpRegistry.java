package cc.thonly.wikikernel.plugin.aiagent.service;

import cc.thonly.wikikernel.common.extension.Viewer;
import cc.thonly.wikikernel.plugin.aiagent.model.AiAgentException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.function.Function;

/** Only deployment configuration defines destinations, credentials, tool names and principals. */
@Component
public final class McpRegistry {
    private static final Logger LOG = LoggerFactory.getLogger(McpRegistry.class);
    private final Map<String, Tool> tools = new LinkedHashMap<>();
    private final Semaphore slots = new Semaphore(4);
    private final McpClient client;
    private final Function<String, String> env;

    record Tool(String id, URI endpoint, String name, String argument, Set<Long> users, String tokenEnv) {}

    public McpRegistry() {
        this(System.getenv("WIKIKERNEL_MCP_TOOLS"), System::getenv, new McpClient());
    }

    McpRegistry(String config, Function<String, String> env, McpClient client) {
        this.client = client;
        this.env = env;
        if (config == null || config.isBlank()) return;
        try {
            JsonNode entries = new ObjectMapper().readTree(config);
            check(entries.isArray() && entries.size() <= 32);
            for (JsonNode entry : entries) {
                String id = identifier(entry, "id");
                URI url = URI.create(entry.path("endpoint").asText(""));
                check("https".equals(url.getScheme()) && url.getHost() != null && url.getUserInfo() == null
                        && url.getQuery() == null && url.getFragment() == null);
                check(!entry.has("tokenEnv") || entry.path("tokenEnv").isString());
                String token = entry.path("tokenEnv").asText("");
                check(token.isEmpty() || token.matches("WK_MCP_TOKEN_[A-Z0-9_]+"));
                Set<Long> users = new java.util.HashSet<>();
                check(entry.path("users").isArray());
                for (JsonNode user : entry.path("users")) {
                    check(user.isIntegralNumber() && user.canConvertToLong() && user.asLong() > 0);
                    users.add(user.asLong());
                }
                check(!users.isEmpty() && !tools.containsKey(id));
                tools.put(id, new Tool(id, url, identifier(entry, "name"), identifier(entry, "argument"),
                        Set.copyOf(users), token));
            }
        } catch (RuntimeException invalid) {
            tools.clear();
            LOG.error("Invalid WIKIKERNEL_MCP_TOOLS configuration. All MCP tools disabled.");
        }
    }

    private static String identifier(JsonNode entry, String key) {
        String value = entry.path(key).asText("");
        check(entry.path(key).isString() && value.matches("[a-zA-Z][a-zA-Z0-9_.-]{0,63}"));
        return value;
    }

    private static void check(boolean valid) {
        if (!valid) throw new IllegalArgumentException();
    }

    public List<String> available(Viewer viewer) {
        if (viewer == null || !viewer.loggedIn()) return List.of();
        return tools.values().stream().filter(tool -> tool.users.contains(viewer.id())).map(Tool::id).toList();
    }

    static boolean validTerm(String term) {
        return term != null && !term.isBlank() && term.matches("[\\p{L}\\p{M}\\p{N} ._·（）()，、-]{1,120}");
    }

    // One explicit, bounded input per turn. No model-supplied arguments or forwarded request headers.
    String query(Viewer viewer, String id, String term) {
        if (!available(viewer).contains(id) || !validTerm(term) || !slots.tryAcquire()) {
            throw new AiAgentException("aiAgent.mcpDenied");
        }
        boolean success = false;
        try {
            Tool tool = tools.get(id);
            String token = tool.tokenEnv.isEmpty() ? "" : env.apply(tool.tokenEnv);
            check(tool.tokenEnv.isEmpty() || (token != null && token.matches("[!-~]{1,4096}")));
            String result = client.query(tool, term, token);
            success = true;
            return result;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AiAgentException("aiAgent.mcpFailed");
        } catch (Exception failure) {
            throw new AiAgentException("aiAgent.mcpFailed");
        } finally {
            slots.release();
            LOG.info("MCP user={} tool={} success={}", viewer.id(), id, success);
        }
    }
}
