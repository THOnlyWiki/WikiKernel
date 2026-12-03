package cc.thonly.wikikernel.service;

import cc.thonly.wikikernel.i18n.InterfaceLanguage;
import cc.thonly.wikikernel.i18n.SystemMessages;
import cc.thonly.wikikernel.sidebar.SidebarProperties;
import cc.thonly.wikikernel.skin.SkinRegistry;
import cc.thonly.wikikernel.web.ConfigPages;
import cc.thonly.wikikernel.web.WikiNamespaces;
import cc.thonly.wikikernel.web.WikiTitles;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** Only pages actually consumed by WikiKernel have an editing destination. */
@Service
public class MediaWikiEditMappings {
    public record Target(String title, String noteKey) { }

    private static final Map<String, String> CONFIG_PAGES = Map.ofEntries(
            Map.entry("common.css", "WikiKernel:Common.css"),
            Map.entry("common.js", "WikiKernel:Common.js"),
            Map.entry("titleblacklist", ConfigPages.TITLE_BLACKLIST),
            Map.entry("titlewhitelist", ConfigPages.TITLE_WHITELIST),
            Map.entry("email-whitelist", ConfigPages.EMAIL_WHITELIST),
            Map.entry("email-blacklist", ConfigPages.EMAIL_BLACKLIST),
            Map.entry("gadgets-definition", "WikiKernel:Gadgets-definition"));
    private static final Map<String, String> MESSAGE_KEYS = Map.ofEntries(
            Map.entry("navigation", "sidebar.navigation"), Map.entry("help", "sidebar.help"),
            Map.entry("toolbox", "sidebar.tools"), Map.entry("otherlanguages", "sidebar.languages"),
            Map.entry("mainpage", "mainPage"), Map.entry("mainpage-description", "common.home"),
            Map.entry("recentchanges", "special.recentChanges"), Map.entry("randompage", "special.randomPage"),
            Map.entry("listfiles", "files.list"), Map.entry("upload", "tools.upload"),
            Map.entry("search", "common.search"), Map.entry("edit", "common.edit"),
            Map.entry("viewsource", "common.viewSource"), Map.entry("history", "common.history"));

    private final SystemMessages messages;
    private final SidebarProperties sidebar;
    private final SkinRegistry skins;

    public MediaWikiEditMappings(SystemMessages messages, SidebarProperties sidebar, SkinRegistry skins) {
        this.messages = messages;
        this.sidebar = sidebar;
        this.skins = skins;
    }

    public Optional<Target> find(String title) {
        String normalized = WikiTitles.normalize(title);
        boolean mediaWiki = WikiNamespaces.isMediaWiki(normalized);
        if (!mediaWiki && !WikiNamespaces.isWikiKernel(normalized)) return Optional.empty();
        String name = normalized.substring(normalized.indexOf(':') + 1);
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.equals("timeless.css") || lower.equals("timeless.js")) {
            String extension = lower.substring(lower.lastIndexOf('.'));
            return skins.byId("kawaii-timeless").map(skin -> new Target(
                    WikiTitles.normalize("WikiKernel:" + skin.id() + extension),
                    "namespaceEdit.codeNote"));
        }
        if (!mediaWiki) return Optional.empty();
        if (lower.equals("sidebar")) return target(sidebar.getPage(), "namespaceEdit.sidebarNote");
        String config = CONFIG_PAGES.get(lower);
        if (config != null) return target(config, lower.equals("gadgets-definition")
                ? "namespaceEdit.gadgetsNote" : "namespaceEdit.configNote");
        for (var skin : skins.available()) {
            if (lower.equals(skin.id().toLowerCase(Locale.ROOT) + ".css")
                    || lower.equals(skin.id().toLowerCase(Locale.ROOT) + ".js")) {
                return target("WikiKernel:" + skin.id() + name.substring(name.lastIndexOf('.')), "namespaceEdit.codeNote");
            }
        }
        String suffix = "";
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            String language = name.substring(slash + 1);
            if (InterfaceLanguage.parse(language) == null) return Optional.empty();
            suffix = name.substring(slash);
            name = name.substring(0, slash);
            lower = name.toLowerCase(Locale.ROOT);
        }
        String key = MESSAGE_KEYS.get(lower);
        if (key == null) {
            String messageTitle = WikiTitles.normalize("WikiKernel:" + name);
            key = messages.defaults(Locale.SIMPLIFIED_CHINESE).keySet().stream()
                    .filter(candidate -> WikiTitles.normalize("WikiKernel:" + candidate).equals(messageTitle))
                    .findFirst().orElse(null);
        }
        if (key == null && lower.matches("editnotice-[0-9]+")) key = name;
        return key == null ? Optional.empty() : target("WikiKernel:" + key + suffix, "namespaceEdit.messageNote");
    }

    private static Optional<Target> target(String title, String noteKey) {
        return Optional.of(new Target(WikiTitles.normalize(title), noteKey));
    }
}
