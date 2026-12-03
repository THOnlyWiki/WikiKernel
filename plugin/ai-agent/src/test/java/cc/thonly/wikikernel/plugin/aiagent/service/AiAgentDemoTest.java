package cc.thonly.wikikernel.plugin.aiagent.service;

import cc.thonly.wikikernel.common.extension.Viewer;
import cc.thonly.wikikernel.plugin.aiagent.AiAgentFakes;
import cc.thonly.wikikernel.plugin.aiagent.model.AiAgentException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AiAgentDemoTest {

    @SuppressWarnings("unchecked")
    private Map<String, Object> proposal(Map<String, Object> response) {
        return (Map<String, Object>) response.get("proposal");
    }

    @Test
    void acceptsInputAndReturnsTheSameSampleWithoutReadingTheRequestedPage() {
        var fixture = new AiAgentFakes.Fixture();
        Viewer user = fixture.agent("体验用户");
        fixture.page("真实页面", "真实正文");
        var first = fixture.service.chat(user, null, "mock", "修改 页面：真实页面");
        var second = fixture.service.chat(user, null, "mock", "完全不同的要求");

        assertEquals(true, first.get("demo"));
        assertEquals(true, proposal(first).get("demo"));
        assertEquals(proposal(first).get("content"), proposal(second).get("content"));
        assertNotEquals("真实页面", proposal(first).get("title"));
        assertFalse(String.valueOf(proposal(first).get("content")).contains("真实正文"));
        assertFalse(String.valueOf(proposal(first).get("previewHtml")).isBlank());
        assertFalse(String.valueOf(proposal(first).get("diffHtml")).isBlank());
        assertTrue(((List<?>) first.get("steps")).size() >= 3);
        assertEquals("真实正文", fixture.content("真实页面"));
        assertTrue(fixture.editSubmitter.requests.isEmpty());
    }

    @Test
    void confirmationWithEditedContentOnlyCompletesTheDemoEvenIfTheSampleTitleExists() {
        var fixture = new AiAgentFakes.Fixture();
        Viewer user = fixture.agent("确认用户");
        var chat = fixture.service.chat(user, null, "mock", "帮我起草");
        var draft = proposal(chat);
        String title = String.valueOf(draft.get("title"));
        fixture.page(title, "已有同名页面");
        Long revision = fixture.pageQuery.currentRevision(title);
        String session = String.valueOf(chat.get("session"));

        var result = fixture.service.apply(user, session, String.valueOf(draft.get("id")),
                "自定义摘要", "手动修改的演示正文");

        assertEquals(true, result.get("ok"));
        assertEquals(true, result.get("demo"));
        assertFalse(result.containsKey("revisionId"));
        assertTrue(String.valueOf(result.get("message")).contains("没有保存"));
        assertTrue(((List<?>) result.get("remaining")).isEmpty());
        assertEquals("已有同名页面", fixture.content(title));
        assertEquals(revision, fixture.pageQuery.currentRevision(title));
        assertTrue(fixture.editSubmitter.requests.isEmpty());
        assertThrows(AiAgentException.class, () -> fixture.service.apply(user, session,
                String.valueOf(draft.get("id")), null, null));
    }

    @Test
    void batchConfirmationAndSessionRestoreKeepTheDemoMarker() {
        var fixture = new AiAgentFakes.Fixture();
        Viewer user = fixture.agent("批量用户");
        var chat = fixture.service.chat(user, null, "mock", "试一试");
        String session = String.valueOf(chat.get("session"));
        var restored = fixture.service.sessionView(user, session);
        assertEquals(true, proposal(restored).get("demo"));
        assertTrue(String.valueOf(restored.get("messages")).contains("试一试"));

        var result = fixture.service.applyAll(user, session, "批量体验");
        assertEquals(true, result.get("ok"));
        assertEquals(0, result.get("failedCount"));
        assertTrue(String.valueOf(result.get("message")).contains("体验完成"));
        assertTrue(((List<?>) result.get("remaining")).isEmpty());
        assertFalse(fixture.pageQuery.detail(String.valueOf(proposal(chat).get("title"))).isPresent());
        assertTrue(fixture.editSubmitter.requests.isEmpty());
    }

    @Test
    void switchingModelsSeparatesRealAndDemoProposalsAndDoesNotUnlockOldSamples() {
        var fixture = new AiAgentFakes.Fixture();
        fixture.useScriptedProvider();
        fixture.page("真实页", "原文");
        Viewer user = fixture.agent("切换用户");
        var real = fixture.service.chat(user, null, "deepseek", "页面：真实页 修改");
        var demo = fixture.service.chat(user, String.valueOf(real.get("session")), "mock", "试一试");
        assertNotEquals(real.get("session"), demo.get("session"));
        assertEquals(1, ((List<?>) demo.get("proposals")).size());
        assertEquals(false, proposal(real).get("demo"));

        var realAgain = fixture.service.chat(user, String.valueOf(demo.get("session")), "deepseek",
                "页面：真实页 修改");
        assertNotEquals(demo.get("session"), realAgain.get("session"));
        var confirmation = fixture.service.applyAll(user, String.valueOf(demo.get("session")), null);
        assertTrue(String.valueOf(confirmation.get("message")).contains("体验完成"));
        assertTrue(fixture.editSubmitter.requests.isEmpty());
        assertEquals("原文", fixture.content("真实页"));
    }

    @Test
    void demoStillRequiresPermissionAndSessionOwnership() {
        var fixture = new AiAgentFakes.Fixture();
        Viewer user = fixture.agent("会话所有者");
        var chat = fixture.service.chat(user, null, "mock", "试一试");
        assertThrows(AiAgentException.class, () -> fixture.service.chat(Viewer.ANONYMOUS, null, "mock", "试一试"));
        assertThrows(AiAgentException.class, () -> fixture.service.chat(fixture.user("普通用户"), null, "mock", "试一试"));
        assertThrows(AiAgentException.class, () -> fixture.service.applyAll(fixture.agent("其他用户"),
                String.valueOf(chat.get("session")), null));
        assertTrue(fixture.editSubmitter.requests.isEmpty());
    }
}
