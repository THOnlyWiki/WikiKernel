package cc.thonly.wikikernel.controller;

import cc.thonly.wikikernel.common.data.WikiUser;
import cc.thonly.wikikernel.db.mapper.WikiUserMapper;
import cc.thonly.wikikernel.service.PermissionService;
import cc.thonly.wikikernel.service.SiteSettingsService;
import cc.thonly.wikikernel.user.UserSession;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "wikikernel.database.file=:memory:")
@AutoConfigureMockMvc
class SiteManagementTest {
    @Autowired MockMvc mvc;
    @Autowired PermissionService permissions;
    @Autowired WikiUserMapper users;
    @Autowired SiteSettingsService settings;

    @Test
    void allAliasesAndOperationsRequireBureaucratEvenWhenReadRuleAllowsEveryone() throws Exception {
        var admin = session(PermissionService.GROUP_ADMIN);
        var manager = session(PermissionService.GROUP_BUREAUCRAT);
        for (String title : List.of("特殊:权限配置", "特殊:站点管理", "Special:AccessControl", "Special:AccessRules", "Special:SiteManagement")) {
            mvc.perform(get("/wiki/{title}", title)).andExpect(status().isForbidden());
            mvc.perform(get("/wiki/{title}", title).session(admin)).andExpect(status().isForbidden());
            mvc.perform(get("/wiki/{title}", title).session(manager)).andExpect(status().isOk());
        }
        String index = mvc.perform(get("/wiki/Special:SpecialPages").session(admin)).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertFalse(index.contains("特殊:权限配置"));
        for (String path : List.of("/api/site-settings", "/api/access-rules", "/api/access-rules/delete", "/api/site-settings/redis/test")) {
            mvc.perform(post(path).session(admin).param("target", "*").param("action", "read").param("id", "1").param("host", "localhost"))
                    .andExpect(jsonPath("$.code").value(403));
        }
    }

    @Test
    void sectionsRenderOnlyTheirOwnFormsAndModelData() throws Exception {
        var manager = session(PermissionService.GROUP_BUREAUCRAT);
        for (String section : List.of("site", "login", "plugins", "cache", "access")) {
            var result = mvc.perform(get("/wiki/Special:AccessControl").param("section", section).session(manager))
                    .andExpect(status().isOk()).andReturn();
            var model = result.getModelAndView().getModel();
            assertEquals(section.equals("access"), model.containsKey("rules"));
            assertEquals(section.equals("login"), model.containsKey("externalProviders"));
            assertEquals(section.equals("plugins"), model.containsKey("pluginSettings"));
            var html = Jsoup.parse(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
            assertEquals(section.equals("cache"), html.selectFirst("#redis-test-form") != null);
            assertEquals(1, html.select(".management-nav a[aria-current=page]").size());
            assertEquals(0, html.select("form form").size());
        }
    }

    @Test
    void savingOneSectionDoesNotResetOtherSectionsAndUncheckedBoxesCanBeSaved() throws Exception {
        var manager = session(PermissionService.GROUP_BUREAUCRAT);
        List<String> keys = List.of("features.register", "features.typescript", "cache.page.enabled", SiteSettingsService.NO_REFERRER_KEY);
        List<String> originals = keys.stream().map(key -> settings.get(key, "")).toList();
        try {
            keys.forEach(key -> settings.set(key, "true"));
            mvc.perform(post("/api/site-settings").session(manager).param("settings-section", "site"))
                    .andExpect(jsonPath("$.code").value(200));
            assertFalse(settings.getBoolean(SiteSettingsService.NO_REFERRER_KEY, true));
            assertTrue(settings.getBoolean("features.register", false));
            assertTrue(settings.getBoolean("features.typescript", false));
            assertTrue(settings.getBoolean("cache.page.enabled", false));
            mvc.perform(post("/api/site-settings").session(manager).param("settings-section", "cache"))
                    .andExpect(jsonPath("$.code").value(200));
            assertFalse(settings.getBoolean("cache.page.enabled", true));
            assertTrue(settings.getBoolean("features.register", false));
        } finally { for (int i=0;i<keys.size();i++) settings.set(keys.get(i), originals.get(i)); }
    }

    @Test
    @Timeout(25)
    void redisTestAuthenticatesSelectsAndPingsWithoutSavingAndHandlesFailure() throws Exception {
        var manager = session(PermissionService.GROUP_BUREAUCRAT);
        String original = settings.get("cache.page.backend", "");
        try (var redis = new RedisFixture()) {
            mvc.perform(post("/api/site-settings/redis/test").session(manager)
                            .param("host", "127.0.0.1").param("port", ""+redis.port()).param("database", "2")
                            .param("username", "tester").param("password", "temporary-secret"))
                    .andExpect(jsonPath("$.code").value(200));
            assertTrue(redis.commands.stream().anyMatch(command -> command.equals(List.of("AUTH", "tester", "temporary-secret"))));
            assertTrue(redis.commands.stream().anyMatch(command -> command.equals(List.of("SELECT", "2"))));
            assertTrue(redis.commands.stream().anyMatch(command -> command.equals(List.of("PING"))));
            var result = mvc.perform(post("/api/site-settings/redis/test").session(manager)
                            .param("host", "127.0.0.1").param("port", ""+redis.port()).param("password", "wrong-secret"))
                    .andExpect(jsonPath("$.code").value(400)).andReturn();
            assertFalse(result.getResponse().getContentAsString().contains("wrong-secret"));
        }
        assertEquals(original, settings.get("cache.page.backend", ""));
        mvc.perform(post("/api/site-settings/redis/test").session(manager).param("host", "localhost").param("port", "0"))
                .andExpect(jsonPath("$.code").value(400));
        mvc.perform(post("/api/site-settings/redis/test").param("host", "localhost"))
                .andExpect(jsonPath("$.code").value(401));
    }

    private MockHttpSession session(String group) {
        WikiUser user = new WikiUser();
        user.setUsername("SiteManagement"+System.nanoTime()); user.setPassword("unused"); users.insert(user);
        permissions.replaceFor(user.getId(), List.of(group));
        var session = new MockHttpSession(); session.setAttribute(UserSession.ATTRIBUTE, user.toTransferCopy()); return session;
    }

    /** RESP2 fixture exercises the real Lettuce connection, AUTH, SELECT and PING. */
    private static class RedisFixture implements AutoCloseable {
        final ServerSocket server = new ServerSocket(0);
        final List<List<String>> commands = new CopyOnWriteArrayList<>();
        final Thread listener;
        RedisFixture() throws Exception {
            listener = Thread.startVirtualThread(() -> {
                while (!server.isClosed()) {
                    try {
                        var socket = server.accept(); socket.setSoTimeout(8000);
                        Thread.startVirtualThread(() -> {
                            try (socket) {
                                var input = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                                String line;
                                while ((line = input.readLine()) != null) {
                                    int count = Integer.parseInt(line.substring(1));
                                    List<String> command = new ArrayList<>();
                                    for (int i=0;i<count;i++) { input.readLine(); command.add(input.readLine()); }
                                    commands.add(command);
                                    String response = switch (command.getFirst().toUpperCase()) {
                                        case "HELLO" -> "-ERR unknown command 'HELLO'\r\n";
                                        case "AUTH" -> command.getLast().equals("temporary-secret") ? "+OK\r\n" : "-WRONGPASS invalid credentials\r\n";
                                        case "PING" -> "+PONG\r\n";
                                        default -> "+OK\r\n";
                                    };
                                    socket.getOutputStream().write(response.getBytes(StandardCharsets.UTF_8)); socket.getOutputStream().flush();
                                }
                            } catch (Exception ignored) { }
                        });
                    } catch (Exception ignored) { }
                }
            });
        }
        int port() { return server.getLocalPort(); }
        public void close() throws Exception { server.close(); listener.join(1000); }
    }
}
