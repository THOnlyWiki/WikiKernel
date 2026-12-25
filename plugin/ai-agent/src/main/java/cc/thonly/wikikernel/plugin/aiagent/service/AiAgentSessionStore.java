package cc.thonly.wikikernel.plugin.aiagent.service;

import cc.thonly.wikikernel.common.ai.AiMessage;
import cc.thonly.wikikernel.common.service.DbRow;
import cc.thonly.wikikernel.common.service.PluginDatabase;
import cc.thonly.wikikernel.plugin.aiagent.model.AiProposal;
import cc.thonly.wikikernel.plugin.aiagent.model.AiAgentException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Persists complete session state in the plugin-owned table. */
final class AiAgentSessionStore {
    private final PluginDatabase db;
    private final ObjectMapper json;

    AiAgentSessionStore(PluginDatabase db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    private static final String TABLE = "wiki_ai_agent_session";

    <T> T transaction(java.util.function.Supplier<T> work) {
        return db.transaction(work);
    }

    // The site's Jackson mapper writes a space, while standalone mappers use ISO 'T'.
    private static LocalDateTime parseProposalTime(String value) {
        return LocalDateTime.parse(value.replace(' ', 'T'));
    }

    static String title(AiAgentSession s) {
        String text = s.transcript().isEmpty() ? "" : s.transcript().getFirst().get("text");
        return text.substring(0, text.offsetByCodePoints(0, Math.min(80, text.codePointCount(0, text.length()))));
    }

    void save(AiAgentSession session, int limit, LocalDateTime deadline) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("provider", session.providerId());
        root.put("model", session.model());
        root.put("demo", session.demo());
        root.put("messages", session.messages());
        root.put("readRevisions", session.readRevisions());
        root.put("readContents", session.readContents());
        root.put("proposals", session.proposals());
        root.put("steps", session.steps());
        root.put("transcript", session.transcript());
        String payload = json.writeValueAsString(root);
        if (payload.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 8 * 1024 * 1024) {
            throw new AiAgentException("aiAgent.tooLong");
        }
        String id = session.id();
        long owner = session.userId();
        int pending = session.proposals().size();
        db.transaction(() -> {
            expire(deadline);
            if (db.queryOne("SELECT id FROM " + TABLE + " WHERE session_id=? AND user_id=?", id, owner).isPresent()) {
                db.update("UPDATE " + TABLE + " SET updated_at=?, snapshot=?, payload=NULL, chat_title=?, pending_count=? WHERE session_id=? AND user_id=?",
                        session.lastUsedAt(), payload, title(session), pending, id, owner);
            } else {
                db.update("INSERT INTO " + TABLE + " (session_id,user_id,created_at,updated_at,snapshot,chat_title,pending_count) VALUES (?,?,?,?,?,?,?)",
                        id, owner, session.createdAt(), session.lastUsedAt(), payload, title(session), pending);
            }
            List<DbRow> rows = db.query("SELECT id FROM " + TABLE + " WHERE user_id=? ORDER BY updated_at DESC,id DESC", owner);
            for (int i = limit; i < rows.size(); i++) {
                db.update("DELETE FROM " + TABLE + " WHERE id=? AND user_id=?", rows.get(i).longOrNull("id"), owner);
            }
            return null;
        });
    }

    void expire(LocalDateTime deadline) {
        db.update("DELETE FROM " + TABLE + " WHERE updated_at < ?", deadline);
    }

    AiAgentSession load(String id, long userId) {
        return db.queryOne("SELECT created_at,updated_at,COALESCE(snapshot,payload) AS body FROM " + TABLE
                        + " WHERE session_id=? AND user_id=?", id, userId)
                .map(row -> decode(id, userId, row)).orElse(null);
    }

    List<Map<String, Object>> recent(long userId, int limit) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (DbRow row : db.query("SELECT session_id,chat_title,pending_count FROM " + TABLE
                + " WHERE user_id=? ORDER BY updated_at DESC,id DESC LIMIT ?", userId, limit)) {
            String id = row.string("session_id");
            String label = row.textOrNull("chat_title");
            int count = row.intValue("pending_count", 0);
            if (label == null) {
                // Pre-upgrade snapshots have no sidebar metadata. Backfill once.
                AiAgentSession old = load(id, userId);
                if (old == null) continue;
                label = title(old);
                count = old.proposals().size();
                db.update("UPDATE " + TABLE + " SET chat_title=?, pending_count=? WHERE session_id=? AND user_id=?",
                        label, count, id, userId);
            }
            if (!label.isBlank()) result.add(Map.of("id", id, "title", label, "pending", count));
        }
        return result;
    }

    void delete(String id, long userId) {
        db.update("DELETE FROM wiki_ai_agent_session WHERE session_id = ? AND user_id = ?", id, userId);
    }

    private AiAgentSession decode(String id, long userId, DbRow row) {
        try {
            JsonNode root = json.readTree(row.string("body"));
            AiAgentSession session = new AiAgentSession(id, userId, row.dateTime("created_at"), row.dateTime("updated_at"));
            session.provider(root.path("provider").asText(""), root.path("model").asText(""));
            session.demo(root.path("demo").asBoolean(false));
            for (JsonNode item : root.path("messages")) {
                session.messages().add(new AiMessage(item.path("role").asText("user"), item.path("content").asText("")));
            }
            root.path("readRevisions").properties().forEach(e -> session.readRevisions().put(e.getKey(), e.getValue().asLong()));
            root.path("readContents").properties().forEach(e -> session.readContents().put(e.getKey(), e.getValue().asText("")));
            root.path("steps").forEach(item -> session.steps().add(json.convertValue(item, new TypeReference<>() {})));
            root.path("transcript").forEach(item -> session.transcript().add(json.convertValue(item, new TypeReference<>() {})));
            TurnTrace.migrate(session);
            root.path("proposals").properties().forEach(e -> {
                JsonNode p = e.getValue();
                session.proposals().put(e.getKey(), new AiProposal(p.path("id").asText(e.getKey()), p.path("title").asText(""),
                        p.path("content").asText(""), p.path("comment").asText(""), p.path("baseRevisionId").isNull() ? null : p.path("baseRevisionId").asLong(),
                        p.path("creating").asBoolean(false), p.path("baseSize").asLong(), p.path("previewHtml").asText(""),
                        p.path("diffHtml").asText(""), parseProposalTime(p.path("createdAt").asText()), p.path("demo").asBoolean(false),
                        p.path("skill").asText(""), p.hasNonNull("draft") ? json.treeToValue(p.get("draft"),
                                cc.thonly.wikikernel.common.extension.EditSkill.Draft.class) : null));
            });
            return session;
        } catch (RuntimeException invalid) {
            throw new IllegalStateException("Invalid AI session snapshot", invalid);
        }
    }
}
