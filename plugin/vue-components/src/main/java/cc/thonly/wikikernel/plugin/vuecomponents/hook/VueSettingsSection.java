package cc.thonly.wikikernel.plugin.vuecomponents.hook;

import cc.thonly.wikikernel.common.extension.SettingField;
import cc.thonly.wikikernel.common.extension.SiteSettingsSection;
import cc.thonly.wikikernel.plugin.vuecomponents.VueComponentsPlugin;
import java.util.List;
import java.util.function.Function;

/** Vue settings shown and saved by the shared access-control settings page. */
public final class VueSettingsSection implements SiteSettingsSection {
    private final Function<String, String> message;
    private final boolean allowSlotHtmlDefault;

    public VueSettingsSection(Function<String, String> message, boolean allowSlotHtmlDefault) {
        this.message = message;
        this.allowSlotHtmlDefault = allowSlotHtmlDefault;
    }

    @Override public String id() { return "vue-components"; }
    @Override public String title() { return message.apply("vue.settings.title"); }
    @Override public String description() { return message.apply("vue.settings.description"); }

    @Override
    public List<SettingField> fields() {
        return List.of(
                SettingField.checkbox(VueComponentsPlugin.ENABLED_KEY, message.apply("vue.settings.enabled"), true),
                SettingField.checkbox(VueComponentsPlugin.ALLOW_SLOT_HTML_KEY,
                        message.apply("vue.settings.allowSlotHtml"), allowSlotHtmlDefault));
    }
}
