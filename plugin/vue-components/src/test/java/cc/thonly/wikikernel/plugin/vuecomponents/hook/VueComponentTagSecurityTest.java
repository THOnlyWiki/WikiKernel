package cc.thonly.wikikernel.plugin.vuecomponents.hook;

import cc.thonly.wikikernel.plugin.vuecomponents.service.ComponentRegistry;
import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class VueComponentTagSecurityTest {
    @Test
    void slotEscapesScriptsEventsAndUnclosedTagsWhileKeepingNestedComponents() throws Exception {
        ComponentRegistry registry = new ComponentRegistry(null) {
            @Override public Map<String, String> components() { return Map.of("test-component", "组件:test.vue"); }
        };
        VueComponentTag tag = new VueComponentTag(registry);
        var method = VueComponentTag.class.getDeclaredMethod("renderNested",
                cc.thonly.wikikernel.common.extension.ParserTagCall.class, String.class);
        method.setAccessible(true);
        for (String attack : java.util.List.of("<script>alert(1)</script>", "<img src=x onerror=alert(1)>", "<img src=x onerror=alert(1)")) {
            String html = (String) method.invoke(tag, null, attack);
            assertFalse(html.contains("<script"));
            assertFalse(html.contains("<img"));
        }
        String html = (String) method.invoke(tag, null, "<test-component>safe</test-component>");
        assertTrue(html.contains("data-vue-component=\"test-component\""));
        assertTrue(html.contains("safe"));
    }
    @Test
    void explicitHtmlModePreservesMarkupIncludingNestedSlots() throws Exception {
        ComponentRegistry registry = new ComponentRegistry(null) {
            @Override public Map<String, String> components() { return Map.of("test-component", "组件:test.vue"); }
        };
        VueComponentTag tag = new VueComponentTag(registry, true);
        var method = VueComponentTag.class.getDeclaredMethod("renderNested",
                cc.thonly.wikikernel.common.extension.ParserTagCall.class, String.class);
        method.setAccessible(true);
        String html = (String) method.invoke(tag, null,
                "<b>outer</b><test-component><em>inner</em></test-component>");
        assertTrue(html.contains("<b>outer</b>"));
        assertTrue(html.contains("<em>inner</em>"));
        assertTrue(html.contains("data-vue-component=\"test-component\""));
    }
    @Test
    void changingSettingTakesEffectWithoutRecreatingRenderer() throws Exception {
        ComponentRegistry registry = new ComponentRegistry(null) {
            @Override public Map<String, String> components() { return Map.of("test-component", "组件:test.vue"); }
        };
        var allowed = new java.util.concurrent.atomic.AtomicBoolean(false);
        VueComponentTag tag = new VueComponentTag(registry, allowed::get);
        var method = VueComponentTag.class.getDeclaredMethod("renderNested",
                cc.thonly.wikikernel.common.extension.ParserTagCall.class, String.class);
        method.setAccessible(true);
        assertEquals("&lt;b&gt;test&lt;/b&gt;", method.invoke(tag, null, "<b>test</b>"));
        allowed.set(true);
        assertEquals("<b>test</b>", method.invoke(tag, null, "<b>test</b>"));
        allowed.set(false);
        assertEquals("&lt;b&gt;test&lt;/b&gt;", method.invoke(tag, null, "<b>test</b>"));
    }

    @Test
    void settingsSectionPreservesFeatureSwitchAndUsesSameRuntimeKey() {
        var section = new VueSettingsSection(key -> key, false);
        assertEquals("vue-components", section.id());
        assertEquals(2, section.fields().size());
        assertEquals(cc.thonly.wikikernel.plugin.vuecomponents.VueComponentsPlugin.ENABLED_KEY,
                section.fields().get(0).key());
        var field = section.fields().get(1);
        assertEquals(cc.thonly.wikikernel.plugin.vuecomponents.VueComponentsPlugin.ALLOW_SLOT_HTML_KEY, field.key());
        assertEquals("checkbox", field.type());
        assertEquals("false", field.defaultValue());
        assertEquals("true", new VueSettingsSection(key -> key, true).fields().get(1).defaultValue());
    }
}
