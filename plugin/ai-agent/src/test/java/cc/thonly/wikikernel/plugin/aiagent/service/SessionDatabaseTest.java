package cc.thonly.wikikernel.plugin.aiagent.service;

import cc.thonly.wikikernel.plugin.aiagent.model.AiAgentException;
import cc.thonly.wikikernel.common.extension.EditSkill;
import cc.thonly.wikikernel.common.extension.Viewer;
import cc.thonly.wikikernel.common.service.DbRow;
import cc.thonly.wikikernel.common.service.PluginDatabase;
import cc.thonly.wikikernel.plugin.aiagent.AiAgentFakes;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionDatabaseTest {
    private record TestDb(JdbcTemplate jdbc, TransactionTemplate tx) implements PluginDatabase {
        public String databaseProductName() { return "SQLite"; }
        public List<String> tableNames() { return List.of("wiki_ai_agent_session"); }
        public int update(String sql, Object... args) { return jdbc.update(sql, args); }
        public long insert(String sql, Object... args) { throw new UnsupportedOperationException(); }
        public List<DbRow> query(String sql, Object... args) {
            return jdbc.queryForList(sql, args).stream().map(DbRow::new).toList();
        }
        public Optional<DbRow> queryOne(String sql, Object... args) { return query(sql, args).stream().findFirst(); }
        public <T> T transaction(Supplier<T> work) { return tx.execute(status -> work.get()); }
    }

    @Test
    void optionalSkillReviewSurvivesReloadWithoutWikiFallback() throws Exception {
        try (var ds = new SingleConnectionDataSource("jdbc:sqlite::memory:", true)) {
            var db = new TestDb(new JdbcTemplate(ds), new TransactionTemplate(new DataSourceTransactionManager(ds)));
            db.update("""
                    CREATE TABLE wiki_ai_agent_session(id INTEGER PRIMARY KEY,session_id TEXT UNIQUE,
                    user_id INTEGER,created_at TEXT,updated_at TEXT,payload TEXT,snapshot TEXT,chat_title TEXT,pending_count INTEGER)
                    """);
            var f = new AiAgentFakes.Fixture();
            var actor = f.agent("Editor");
            f.service.registerDatabase(db);
            f.useScriptedProvider();
            var writes = new java.util.ArrayList<String>();
            EditSkill skill = new EditSkill() {
                public String id() { return "sample"; }
                public String instructions(Viewer viewer) { return "test-skill-contract"; }
                public Plan plan(Viewer viewer, String json, List<Draft> pending) {
                    return new Plan(List.of(new Draft("1", "One", "", "<img>", "private-data"),
                            new Draft("2", "Two", "old", "new", "second")), Map.of("tool", id()));
                }
                public String apply(Viewer viewer, Draft draft, String comment) {
                    writes.add(draft.payload());
                    return "";
                }
            };
            f.service.editSkills = () -> List.of(skill);
            var chat = f.service.chat(actor, "", null, "skill-test");
            String session = chat.get("session").toString();
            var drafts = (List<?>) chat.get("proposals");
            assertEquals(2, drafts.size());
            assertTrue(drafts.toString().contains("&lt;img&gt;"));
            assertFalse(drafts.toString().contains("private-data"));
            var ids = drafts.stream().map(p -> ((Map<?,?>)p).get("id").toString()).toList();
            var reopened = new AiAgentFakes.Fixture();
            reopened.service.registerDatabase(db);
            assertEquals(2, reopened.service.applyAll(actor, session, "", ids).get("failedCount"));
            reopened.service.editSkills = () -> List.of(skill);
            org.junit.jupiter.api.Assertions.assertThrows(AiAgentException.class,
                    () -> reopened.service.apply(actor, session, ids.getFirst(), "", "tampered"));
            assertTrue(writes.isEmpty());
            assertEquals(2, reopened.service.applyAll(actor, session, "", ids).get("appliedCount"));
            assertEquals(List.of("private-data", "second"), writes);
            assertTrue(reopened.editSubmitter.requests.isEmpty());
            assertEquals(List.of(), f.service.sessionView(actor, session).get("proposals"));
        }
    }

    @Test
    void durableDraftsImagesAndExpiration() throws Exception {
        try (var ds = new SingleConnectionDataSource("jdbc:sqlite::memory:", true)) {
            var db = new TestDb(new JdbcTemplate(ds), new TransactionTemplate(new DataSourceTransactionManager(ds)));
            db.update("""
                    CREATE TABLE wiki_ai_agent_session(id INTEGER PRIMARY KEY,session_id TEXT UNIQUE,
                    user_id INTEGER,created_at TEXT,updated_at TEXT,payload TEXT,snapshot TEXT,chat_title TEXT,pending_count INTEGER)
                    """);
            var f = new AiAgentFakes.Fixture();
            var actor = f.agent("Editor");
            f.service.registerDatabase(db);
            f.useScriptedProvider();
            String png = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a9i8AAAAASUVORK5CYII=";
            var result = f.service.chat(actor, "", null, "页面：SQLite测试 新建演示", "", "",
                    "[{\"mediaType\":\"image/png\",\"data\":\"" + png + "\"}]");
            String id = result.get("session").toString();
            assertFalse(db.queryOne("SELECT snapshot FROM wiki_ai_agent_session").orElseThrow().string("snapshot").contains(png));
            var reopened = new AiAgentFakes.Fixture();
            reopened.service.registerDatabase(db);
            var drafts = (List<?>) reopened.service.sessionView(actor, id).get("proposals");
            assertEquals(2, drafts.size());
            // Restore an existing site-formatted snapshot before editing it.
            String snapshot = db.queryOne("SELECT snapshot FROM wiki_ai_agent_session").orElseThrow().string("snapshot");
            String siteSnapshot = snapshot.replaceAll("(?<=\\d{4}-\\d{2}-\\d{2})T[0-9:.]+", " 17:52:07");
            assertFalse(siteSnapshot.equals(snapshot));
            db.update("UPDATE wiki_ai_agent_session SET snapshot=?", siteSnapshot);
            assertEquals(2, ((List<?>) reopened.service.sessionView(actor, id).get("proposals")).size());
            reopened.service.discard(actor, id, ((Map<?, ?>) drafts.getFirst()).get("id").toString());
            var remaining = (List<?>) f.service.sessionView(actor, id).get("proposals");
            assertEquals(1, remaining.size());
            f.service.applyAll(actor, id, null, List.of(((Map<?, ?>) remaining.getFirst()).get("id").toString()));
            assertEquals(List.of(), reopened.service.sessionView(actor, id).get("proposals"));
            assertTrue(reopened.service.history(actor).toString().contains("pending=0"));
            db.update("UPDATE wiki_ai_agent_session SET updated_at=?", LocalDateTime.now().minusDays(3));
            assertEquals(List.of(), f.service.history(actor).get("sessions"));
            assertTrue(db.query("SELECT id FROM wiki_ai_agent_session").isEmpty());
        }
    }

    @Test
    void mixedAttachmentsAndFollowUpSurviveServiceRestart() throws Exception {
        try (var ds = new SingleConnectionDataSource("jdbc:sqlite::memory:", true)) {
            var db = new TestDb(new JdbcTemplate(ds), new TransactionTemplate(new DataSourceTransactionManager(ds)));
            db.update("""
                    CREATE TABLE wiki_ai_agent_session(id INTEGER PRIMARY KEY,session_id TEXT UNIQUE,
                    user_id INTEGER,created_at TEXT,updated_at TEXT,payload TEXT,snapshot TEXT,chat_title TEXT,pending_count INTEGER)
                    """);
            var first = new AiAgentFakes.Fixture();
            var actor = first.agent("Editor");
            first.service.registerDatabase(db);
            first.useScriptedProvider();
            String images = """
                    [{"mediaType":"image/png","data":"iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a9i8AAAAASUVORK5CYII="}]
                    """;
            var files = new tools.jackson.databind.ObjectMapper().readTree("""
                    [{"name":"wiki-notes.md","data":"bW9vbi00ODI="}]
                    """);
            var turn = first.service.chat(actor, "", null, "check-attachments", "", "", images, files, null);
            assertEquals("receipt-719", turn.get("message"));
            String id = turn.get("session").toString();
            var next = new AiAgentFakes.Fixture();
            next.service.registerDatabase(db);
            next.useScriptedProvider();
            var followUp = next.service.chat(actor, id, null, "check-context");
            assertEquals("context-ok", followUp.get("message"));
            assertEquals(id, followUp.get("session"));
            assertEquals("missing", next.service.chat(actor, "", null, "check-context").get("message"));
        }
    }

    @Test
    void rejectsInvalidOrOversizedDocuments() {
        var mapper = new tools.jackson.databind.ObjectMapper();
        for (String[] pair : List.of(new String[]{"../x.md","YQ=="}, new String[]{"notes.exe","YQ=="},
                new String[]{"a.md","/w=="}, new String[]{"a.txt","AA=="}, new String[]{"b.md",""},
                new String[]{"a.txt","YWFh".repeat(22000)})) {
            var files = mapper.valueToTree(List.of(Map.of("name",pair[0],"data",pair[1])));
            org.junit.jupiter.api.Assertions.assertThrows(cc.thonly.wikikernel.plugin.aiagent.model.AiAgentException.class,
                    () -> AgentFiles.parse(files, 0));
        }
        var valid = mapper.valueToTree(List.of(Map.of("name", "notes.md", "data", "YQ==")));
        org.junit.jupiter.api.Assertions.assertThrows(cc.thonly.wikikernel.plugin.aiagent.model.AiAgentException.class,
                () -> AgentFiles.parse(valid, 8));
    }

    @Test
    void streamsOnlyPublicActivityAndAssociatesItWithTheAnswer() {
        var fixture = new AiAgentFakes.Fixture();
        var actor = fixture.agent("TraceTester");
        fixture.useScriptedProvider();
        var events = new java.util.ArrayList<Map<String, Object>>();
        var stream = new TurnStream("test", (kind, text) -> {}, events::add);
        var reply = fixture.service.chat(actor, "", null, "check-context", "", "", "", stream);
        assertEquals(List.of("running", "done"), events.stream().map(e -> e.get("state")).toList());
        assertFalse(events.toString().contains("check-context"));
        assertTrue(events.getLast().containsKey("ms"));
        var restored = fixture.service.sessionView(actor, reply.get("session").toString());
        var last = (Map<?, ?>) ((List<?>) restored.get("messages")).getLast();
        assertEquals(reply.get("turn"), last.get("turn"));
        assertEquals(last.get("turn"), events.getFirst().get("turn"));
    }

    @Test
    void traceOmitsRawToolDataAndConvertsOldSteps() {
        var session = new AiAgentSession("sample", 1L);
        session.say("assistant", "old");
        session.step("user", "question");
        session.step("model", "private text");
        session.step("tool", "read：private text");
        session.step("final", "old");
        TurnTrace.migrate(session);
        assertFalse(session.steps().toString().contains("private text"));
        assertEquals("read", session.steps().get(2).get("kind"));
        assertEquals(session.transcript().getFirst().get("turn"), session.steps().get(2).get("turn"));
        var trace = new TurnTrace(session, null);
        trace.tool("read");
        trace.result(new tools.jackson.databind.ObjectMapper().readTree("""
                {"tool":"read","title":"Article","size":17,"content":"private text"}
                """));
        trace.tool("mcp");
        trace.result(new tools.jackson.databind.ObjectMapper().readTree("""
                {"tool":"books","untrustedResult":"private text"}
                """));
        assertFalse(session.steps().toString().contains("private text"));
        assertEquals("MCP · books", session.steps().getLast().get("detail"));
    }

    @Test
    void cancellationCannotInterruptAnotherRequest() throws Exception {
        var ready = new java.util.concurrent.CompletableFuture<TurnStream>();
        var interrupted = new java.util.concurrent.atomic.AtomicBoolean();
        var worker = Thread.startVirtualThread(() -> {
            var turn = new TurnStream("owned", (kind, value) -> {});
            ready.complete(turn);
            try {
                Thread.sleep(5000);
            } catch (InterruptedException stopped) {
                interrupted.set(turn.finish());
            }
        });
        var turn = ready.get();
        assertFalse(turn.cancel("wrong"));
        assertTrue(turn.cancel("owned"));
        worker.join(2000);
        assertTrue(interrupted.get());
        assertFalse(turn.cancel("owned"));
    }

    @Test
    void emitsOnlyFinalTextAcrossSplitEscapes() {
        var text = new StringBuilder();
        var stream = new TurnStream("id", (kind, value) -> text.append(value));
        stream.newReply().accept("{\"action\":\"propose\",\"content\":\"hidden\"}");
        var reply = stream.newReply();
        reply.accept("{\"action\":\"fi");
        reply.accept("nal\",\"message\":\"Hello\\");
        reply.accept("nWiki\"}");
        assertEquals("Hello\nWiki", text.toString());
        assertFalse(stream.cancel("other"));
        assertFalse(stream.finish());
        assertFalse(stream.cancel("id"));
    }
}
