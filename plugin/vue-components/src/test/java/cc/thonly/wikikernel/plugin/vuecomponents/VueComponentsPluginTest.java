package cc.thonly.wikikernel.plugin.vuecomponents;

import cc.thonly.wikikernel.common.extension.MessageBundle;
import cc.thonly.wikikernel.common.extension.SiteSettingsSection;
import cc.thonly.wikikernel.common.plugin.support.SimplePluginContext;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class VueComponentsPluginTest {
    @Test
    void startupPublishesLocalizedSettingsMessagesAlongsideTheSettingsSection() {
        var context = SimplePluginContext.create("vue-components", Path.of("."), Map.of());
        new VueComponentsPlugin().onStart(context);
        assertEquals(1, context.lookup(SiteSettingsSection.class).size());
        var bundles = context.lookup(MessageBundle.class);
        assertEquals(1, bundles.size());
        var messages = bundles.getFirst().messages();
        for (String language : java.util.List.of("zh", "en", "ja", "zh-TW", "zh-HK")) {
            assertTrue(messages.get(language).containsKey("vue.settings.allowSlotHtml"));
            assertFalse(messages.get(language).get("vue.settings.title").startsWith("vue.settings."));
        }
    }
}
