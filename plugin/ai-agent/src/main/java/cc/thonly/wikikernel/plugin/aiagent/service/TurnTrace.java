package cc.thonly.wikikernel.plugin.aiagent.service;

import tools.jackson.databind.JsonNode;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Public execution metadata only. Never copy prompts, raw responses or external tool payloads. */
final class TurnTrace {
    private static final Set<String> TOOLS = Set.of("read", "search", "list", "info", "history", "propose", "mcp", "calculate", "websearch", "webread");
    private final AiAgentSession session;
    private final TurnStream stream;
    private final String turn = UUID.randomUUID().toString();
    private int index;
    private long started;
    private Map<String, Object> row;

    TurnTrace(AiAgentSession session, TurnStream stream) {
        this.session = session;
        this.stream = stream;
    }

    void start(String action, String detail) {
        row = new LinkedHashMap<>();
        row.put("turn", turn);
        row.put("index", ++index);
        row.put("kind", action);
        row.put("state", "running");
        row.put("detail", detail);
        started = System.nanoTime();
        if (stream != null) stream.activity(Map.copyOf(row));
    }

    void tool(String type) {
        String kind = TOOLS.contains(type) ? type : "tool";
        start(kind, "");
    }

    void result(JsonNode result) {
        boolean missing = "missing".equals(result.path("reason").asText(""));
        boolean ok = result.path("ok").asBoolean(true) && !"error".equals(result.path("tool").asText(""));
        if (ok || missing) {
            if ("mcp".equals(row.get("kind"))) {
                row.put("detail", "MCP · " + result.path("tool").asText(""));
            } else {
                String title = result.path("title").asText("");
                row.put("detail", title.substring(0, Math.min(140, title.length())));
                for (String key : new String[]{"results", "pages", "revisions"}) {
                    if (result.path(key).isArray()) row.put("count", result.path(key).size());
                }
                for (String key : new String[]{"revisionId", "bytes", "size"}) {
                    if (result.path(key).isNumber()) row.put(key, result.path(key).asLong());
                }
                if (result.path("replaced").asBoolean(false)) row.put("replaced", true);
            }
        }
        finish(missing ? "missing" : ok ? "done" : "failed");
    }

    void finish(String state) {
        row.put("state", state);
        row.put("ms", (System.nanoTime() - started) / 1_000_000);
        session.steps().add(row);
        if (session.steps().size() > 200) session.steps().removeFirst();
        if (stream != null) stream.activity(Map.copyOf(row));
    }

    // Historical rows included model JSON and tool excerpts. Retain only the action category.
    static void migrate(AiAgentSession session) {
        var answers = session.transcript().reversed().stream()
                .filter(m -> "assistant".equals(m.get("role")) && !m.containsKey("turn")).iterator();
        if (!answers.hasNext()) return;
        String id = null;
        for (var step : session.steps().reversed()) {
            if (step.containsKey("turn")) continue;
            String kind = String.valueOf(step.get("kind"));
            if ("final".equals(kind) && answers.hasNext()) {
                id = UUID.randomUUID().toString();
                answers.next().put("turn", id);
            }
            if ("user".equals(kind)) id = null;
            if ("model".equals(kind) || "tool".equals(kind)) {
                String action = String.valueOf(step.get("detail")).split("：", 2)[0];
                step.put("detail", "");
                step.put("kind", "tool".equals(kind) && TOOLS.contains(action) ? action : kind);
                step.put("state", "legacy");
                if (id != null) step.put("turn", id);
            }
        }
    }

    void answer(String text, Map<String, Object> response) {
        session.say("assistant", text);
        session.transcript().getLast().put("turn", turn);
        response.put("turn", turn);
    }
}
