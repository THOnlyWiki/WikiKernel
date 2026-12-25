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

@SpringBootTest(properties = {"wikikernel.database.file=:memory:", "wikikernel.run-path=./agent-test-run", "wikikernel.plugins.dir=${wk.plugins.dir:../plugins}"})
@AutoConfigureMockMvc
class AiAgentRuntimeTest {
    @Autowired MockMvc mvc;
    @Autowired WikiUserMapper users;
    @Autowired PermissionService permissions;
    @Autowired cc.thonly.wikikernel.common.service.SiteConfig settings;
    @Autowired tools.jackson.databind.ObjectMapper json;

    private MockHttpSession session(boolean admin) {
        WikiUser user = new WikiUser(); user.setUsername("AI" + System.nanoTime()); user.setPassword("unused"); user.setEmail(""); users.insert(user);
        permissions.replaceFor(user.getId(), List.of(admin ? PermissionService.GROUP_ADMIN : PermissionService.GROUP_USER));
        var session = new MockHttpSession(); session.setAttribute(UserSession.ATTRIBUTE, user.toTransferCopy()); return session;
    }

    @Test
    void installedPluginStreamsAndPersistsOnlyForItsOwner() throws Exception {
        var dir = java.nio.file.Path.of(System.getProperty("wk.plugins.dir", "../plugins"));
        org.junit.jupiter.api.Assumptions.assumeTrue(java.nio.file.Files.isDirectory(dir));
        try (var files = java.nio.file.Files.list(dir)) {
            org.junit.jupiter.api.Assumptions.assumeTrue(files.anyMatch(f -> f.getFileName().toString().startsWith("ai-agent-")));
        }
        settings.set("features.ai-agent", "true");
        var owner = session(true);
        var response = mvc.perform(post("/api/ai-agent/stream").session(owner)
                .header("X-Requested-With", "XMLHttpRequest").header("Origin", "http://localhost")
                .header("Host", "localhost").contentType("application/json").content("""
                {"requestId":"12345678901234567890123456789012","provider":"mock","message":"demo","images":[]}
                """)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        var result = json.readTree(response.lines().toList().getLast()).path("result");
        assertEquals(200, result.path("code").asInt(), response);
        String id = result.at("/data/session").asText();
        assertFalse(id.isBlank());
        var other = mvc.perform(get("/api/ai-agent/session").session(session(true)).param("session", id))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertEquals("", json.readTree(other.getContentAsByteArray()).at("/data/session").asText());
        var mine = mvc.perform(get("/api/ai-agent/sessions").session(owner)).andExpect(status().isOk())
                .andReturn().getResponse();
        assertEquals(id, json.readTree(mine.getContentAsByteArray()).at("/data/sessions/0/id").asText());
    }
}
