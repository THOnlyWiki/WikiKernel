package cc.thonly.wikikernel.ai;

import cc.thonly.wikikernel.common.ai.AiConfig;
import cc.thonly.wikikernel.common.data.WikiUser;
import cc.thonly.wikikernel.db.mapper.WikiUserMapper;
import cc.thonly.wikikernel.common.service.PluginDatabase;
import cc.thonly.wikikernel.service.PermissionService;
import cc.thonly.wikikernel.user.UserSession;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"wikikernel.database.file=:memory:", "wikikernel.run-path=./ai-test-run"})
@AutoConfigureMockMvc
class AiManagementTest {
    @Autowired MockMvc mvc;
    @Autowired WikiUserMapper users;
    @Autowired PermissionService permissions;
    @Autowired AiConfig config;
    @Autowired PluginDatabase db;
    @Autowired cc.thonly.wikikernel.common.service.SiteConfig settings;
    @Autowired cc.thonly.wikikernel.common.ai.AiProviderFactory factory;
    @Autowired AiCoreBootstrap bootstrap;
    @Autowired cc.thonly.wikikernel.common.ai.AiTasks aiTasks;

    private MockHttpSession session(boolean admin) {
        WikiUser user = new WikiUser(); user.setUsername("AI" + System.nanoTime()); user.setPassword("unused"); user.setEmail(""); users.insert(user);
        permissions.replaceFor(user.getId(), List.of(admin ? PermissionService.GROUP_ADMIN : PermissionService.GROUP_USER));
        var session = new MockHttpSession(); session.setAttribute(UserSession.ATTRIBUTE, user.toTransferCopy()); return session;
    }

    @Test
    void coreOwnsManagementAndCredentialsWithoutPlugins() throws Exception {
        mvc.perform(get("/api/ai-management")).andExpect(status().isForbidden());
        var reader = session(false);
        mvc.perform(post("/api/ai-management/provider").session(reader).header("Origin", "http://localhost").header("Host", "localhost")
                .param("id", "attempt").param("model", "model")).andExpect(status().isForbidden());
        var admin = session(true);
        mvc.perform(get("/wiki/特殊:AI管理").session(admin)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("data-ai-management")));
        mvc.perform(post("/api/ai-management/provider").session(admin).header("Origin", "http://localhost").header("Host", "localhost")
                .param("id", "news-test").param("label", "News test").param("type", "openai")
                .param("baseUrl", "http://127.0.0.1:12345/v1").param("allowPrivate", "true")
                .param("model", "test-model").param("apiKey", "site-secret-1234")).andExpect(status().isOk());
        assertEquals("site-secret-1234", config.site("news-test").apiKey());
        String stored = db.queryOne("SELECT setting_value FROM wiki_setting WHERE setting_key = ?", "ai.provider.news-test.key")
                .orElseThrow().string("setting_value");
        assertTrue(stored.startsWith("encrypted:v1:")); assertFalse(stored.contains("site-secret"));
        mvc.perform(get("/api/ai-management").session(admin)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("site-secret-1234"))))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("news-test")));
        mvc.perform(post("/api/ai-management/scene").session(admin).header("Origin", "http://localhost").header("Host", "localhost")
                .param("id", "news").param("provider", "news-test").param("enabled", "true"))
                .andExpect(status().isOk());
    }

    @Test
    void personalKeysRemainSeparateAndCannotChangeSiteCredentials() throws Exception {
        var reader = session(false);
        mvc.perform(post("/api/ai-keys").session(reader).header("Origin", "http://localhost").header("Host", "localhost")
                .param("scope", "site").param("provider", "deepseek").param("apiKey", "forbidden"))
                .andExpect(jsonPath("$.code").value(403));
        mvc.perform(post("/api/ai-keys").session(reader).header("Origin", "http://localhost").header("Host", "localhost")
                .param("scope", "user").param("provider", "deepseek").param("apiKey", "personal-secret-5678"))
                .andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data.mask").value("••••5678"));
        var rows = db.query("SELECT api_key FROM wiki_user_ai_key");
        assertTrue(rows.stream().anyMatch(row -> row.string("api_key").startsWith("encrypted:v1:")));
        assertTrue(rows.stream().noneMatch(row -> row.string("api_key").contains("personal-secret")));
    }

    @Test
    void oldActivitySettingsMigrateWithoutOverwritingAnotherProfile() {
        config.saveSite("thonly-legacy", "existing-key", "https://example.com/v1", "existing-model", "", false);
        settings.set("thonly-ai.base-url", "http://127.0.0.1:12345/v1");
        settings.set("thonly-ai.model", "activity-model");
        settings.set("thonly-ai.api-key", "activity-key");
        settings.set("thonly-ai.allow-private", "true");
        settings.set("thonly-ai.enabled", "true");
        settings.set("ai.migration.v1", "false");
        bootstrap.run(new org.springframework.boot.DefaultApplicationArguments(new String[0]));
        String migrated = settings.get("ai.scene.activity.provider", "");
        assertNotEquals("thonly-legacy", migrated);
        assertEquals("existing-key", config.site("thonly-legacy").apiKey());
        assertEquals("activity-key", config.site(migrated).apiKey());
        assertEquals("activity-model", config.site(migrated).model());
        assertEquals("", settings.get("thonly-ai.api-key", ""));
    }

    @Test
    void networkRequestsShareTheCoreDailyBudgetAndUsageLedger() throws Exception {
        org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes(); // Trusted internal call, outside HTTP.
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] response = "{\"choices\":[{\"message\":{\"content\":\"OK\"}}]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length); exchange.getResponseBody().write(response); exchange.close();
        });
        server.start();
        settings.set("ai.provider.quota-test.private", "true");
        long used = db.queryOne("SELECT COUNT(*) AS total FROM wiki_ai_call WHERE quota_scope = 'public'").orElseThrow().longValue("total", 0);
        settings.set("ai.daily-call-limit", String.valueOf(used + 1));
        try {
            var provider = factory.create("quota-test", new cc.thonly.wikikernel.common.ai.AiProviderConfig("openai",
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/v1", "test-key", "test-model", "Quota", 0.2, 100, ""));
            var input = List.of(cc.thonly.wikikernel.common.ai.AiMessage.user("private test input"));
            assertEquals("OK", provider.complete(input));
            assertThrows(cc.thonly.wikikernel.common.ai.AiException.class, () -> provider.complete(input));
            var row = db.queryOne("SELECT outcome, input_chars, output_chars FROM wiki_ai_call ORDER BY id DESC LIMIT 1").orElseThrow();
            assertEquals("SUCCESS", row.string("outcome"));
            assertEquals(2, row.longValue("output_chars", 0));
            assertEquals(18, row.longValue("input_chars", 0));
        } finally { settings.set("ai.daily-call-limit", "100"); server.stop(0); }
    }

    @Test
    void personalCallsRemainAvailableAfterPublicLimitsAndDoNotConsumeThem() throws Exception {
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] body = "{\"choices\":[{\"message\":{\"content\":\"OK\"}}]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        var login = session(true);
        long owner = ((WikiUser) login.getAttribute(UserSession.ATTRIBUTE)).getId();
        String id = "quota-personal";
        try {
            requestAs(login);
            String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            settings.set("ai.provider." + id + ".private", "true");
            config.saveUser(owner, id, "own-key", "", "", "", false);
            settings.set("ai.user-minute-limit", "1");
            settings.set("ai.user-daily-limit", "1");
            long existing = db.queryOne("SELECT COUNT(*) AS n FROM wiki_ai_call WHERE quota_scope = 'public'").orElseThrow().longValue("n", 0);
            settings.set("ai.daily-call-limit", Long.toString(existing + 1));
            var own = factory.create(id, new cc.thonly.wikikernel.common.ai.AiProviderConfig(
                    "openai", base, "own-key", "model", "Test", null, null, ""));
            var shared = factory.create(id, new cc.thonly.wikikernel.common.ai.AiProviderConfig(
                    "openai", base, "site-key", "model", "Test", null, null, ""));
            var input = List.of(cc.thonly.wikikernel.common.ai.AiMessage.user("test"));
            assertEquals("OK", own.complete(input));
            assertEquals("OK", shared.complete(input));
            assertThrows(cc.thonly.wikikernel.common.ai.AiException.class, () -> shared.complete(input));
            assertEquals("OK", own.complete(input));
            requestAs(session(true));
            assertThrows(cc.thonly.wikikernel.common.ai.AiException.class, () -> own.complete(input));
            assertEquals(2, db.query("SELECT id FROM wiki_ai_call WHERE provider = ? AND quota_scope = 'personal'", id).size());
            assertEquals(1, db.query("SELECT id FROM wiki_ai_call WHERE provider = ? AND quota_scope = 'public'", id).size());
        } finally {
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
            settings.set("ai.user-minute-limit", "60");
            settings.set("ai.user-daily-limit", "500");
            settings.set("ai.daily-call-limit", "5000");
            server.stop(0);
        }
    }

    @Test
    void accountQuotasCannotBeBypassedBySwitchingProvidersAndAnonymousRequestsNeverReachUpstream() throws Exception {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            calls.incrementAndGet(); exchange.getRequestBody().readAllBytes();
            byte[] bytes = "{\"choices\":[{\"message\":{\"content\":\"OK\"}}]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length); exchange.getResponseBody().write(bytes); exchange.close();
        });
        server.start(); settings.set("ai.user-minute-limit", "1"); settings.set("ai.user-daily-limit", "100");
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            var options = new cc.thonly.wikikernel.common.ai.AiProviderConfig("openai", url, "key", "model", "Test", 0.2, 100, "");
            settings.set("ai.provider.account-a.private", "true"); settings.set("ai.provider.account-b.private", "true");
            var provider = factory.create("account-a", options); var other = factory.create("account-b", options);
            var input = List.of(cc.thonly.wikikernel.common.ai.AiMessage.user("test"));
            var first = session(true); var second = session(true);
            for (var login : List.of(first, second)) {
                requestAs(login); assertEquals("OK", provider.complete(input));
                assertThrows(cc.thonly.wikikernel.common.ai.AiException.class, () -> other.complete(input));
            }
            settings.set("ai.user-minute-limit", "60"); settings.set("ai.user-daily-limit", "1"); requestAs(first);
            assertThrows(cc.thonly.wikikernel.common.ai.AiException.class, () -> other.complete(input));
            requestAs(new MockHttpSession());
            assertThrows(cc.thonly.wikikernel.common.ai.AiException.class, () -> provider.complete(input));
            assertEquals(2, calls.get());
            assertEquals(2, db.query("SELECT DISTINCT actor_user_id FROM wiki_ai_call WHERE provider = 'account-a'").size());
        } finally {
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
            settings.set("ai.user-minute-limit", "6"); settings.set("ai.user-daily-limit", "30"); server.stop(0);
        }
    }

    private static void requestAs(MockHttpSession session) {
        var request = new org.springframework.mock.web.MockHttpServletRequest(); request.setSession(session);
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(new org.springframework.web.context.request.ServletRequestAttributes(request));
    }

    @Test
    void accountConcurrencySlotsAreReleasedAndFailedRequestsStillConsumeQuota() throws Exception {
        var entered = new java.util.concurrent.CountDownLatch(1); var release = new java.util.concurrent.CountDownLatch(1);
        var fail = new java.util.concurrent.atomic.AtomicBoolean();
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes(); entered.countDown();
            try { if (!release.await(10, java.util.concurrent.TimeUnit.SECONDS)) throw new java.io.IOException("test release timeout"); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            byte[] bytes = "{\"choices\":[{\"message\":{\"content\":\"OK\"}}]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(fail.get() ? 500 : 200, bytes.length); exchange.getResponseBody().write(bytes); exchange.close();
        }); server.start();
        settings.set("ai.max-concurrency", "2"); settings.set("ai.user-concurrency", "1");
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            settings.set("ai.provider.concurrency-test.private", "true");
            var provider = factory.create("concurrency-test", new cc.thonly.wikikernel.common.ai.AiProviderConfig("openai",
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/v1", "key", "model", "Test", 0.2, 100, ""));
            var input = List.of(cc.thonly.wikikernel.common.ai.AiMessage.user("test")); var login = session(true);
            var task = executor.submit(() -> { requestAs(login); try { return provider.complete(input); }
                finally { org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes(); } });
            assertTrue(entered.await(10, java.util.concurrent.TimeUnit.SECONDS));
            requestAs(login);
            assertThrows(cc.thonly.wikikernel.common.ai.AiBusyException.class, () -> provider.complete(input));
            release.countDown(); assertEquals("OK", task.get(10, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals("OK", provider.complete(input)); // Slot released after completion.
            requestAs(session(true)); fail.set(true); settings.set("ai.user-minute-limit", "1");
            assertThrows(cc.thonly.wikikernel.common.ai.AiException.class, () -> provider.complete(input));
            var row = db.queryOne("SELECT outcome FROM wiki_ai_call ORDER BY id DESC LIMIT 1").orElseThrow();
            assertEquals("FAILED", row.string("outcome"));
            fail.set(false);
            assertThrows(cc.thonly.wikikernel.common.ai.AiException.class, () -> provider.complete(input));
        } finally {
            release.countDown(); executor.shutdownNow(); server.stop(0);
            settings.set("ai.max-concurrency", "1"); settings.set("ai.user-minute-limit", "6");
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        }
    }

    @Test
    void imageInputRequiresBothModelAndSceneOptIn() throws Exception {
        var admin = session(true);
        mvc.perform(post("/api/ai-management/provider").session(admin).header("Origin", "http://localhost").header("Host", "localhost")
                .param("id", "image-test").param("type", "openai").param("model", "vision-model").param("apiKey", "test-only")
                .param("baseUrl", "http://127.0.0.1:12345/v1").param("allowPrivate", "true").param("images", "true"))
                .andExpect(status().isOk());
        for (boolean enabled : new boolean[]{false, true}) {
            mvc.perform(post("/api/ai-management/scene").session(admin).header("Origin", "http://localhost").header("Host", "localhost")
                    .param("id", "news").param("provider", "image-test").param("enabled", "true").param("images", String.valueOf(enabled)))
                    .andExpect(status().isOk());
            assertEquals(enabled, aiTasks.supportsImages("news"));
        }
        settings.set("ai.provider.image-test.images", "false"); assertFalse(aiTasks.supportsImages("news"));
    }
}
