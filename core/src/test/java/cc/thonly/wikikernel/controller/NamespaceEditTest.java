package cc.thonly.wikikernel.controller;

import cc.thonly.wikikernel.common.data.WikiUser;
import cc.thonly.wikikernel.db.mapper.WikiUserMapper;
import cc.thonly.wikikernel.service.MediaWikiEditMappings;
import cc.thonly.wikikernel.service.PermissionService;
import cc.thonly.wikikernel.service.WikiPageService;
import cc.thonly.wikikernel.user.UserSession;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {"wikikernel.database.file=:memory:", "wikikernel.sidebar.page=WikiKernel:Custom-navigation"})
@AutoConfigureMockMvc
class NamespaceEditTest {
    @Autowired MediaWikiEditMappings mappings;
    @Autowired MockMvc mvc;
    @Autowired WikiPageService pages;
    @Autowired WikiUserMapper users;
    @Autowired PermissionService permissions;

    @Test
    void mapsActualConfigurationAndRenamedMessagesRatherThanReplacingEveryPrefix() {
        var expected = Map.of(
                "mediawiki:common.css", "WikiKernel:Common.css",
                "MediaWiki:Navigation", "WikiKernel:Sidebar.navigation",
                "MediaWiki:Navigation/en", "WikiKernel:Sidebar.navigation/en",
                "MediaWiki:Sidebar", "WikiKernel:Custom-navigation",
                "MediaWiki:Mainpage", "WikiKernel:MainPage",
                "MediaWiki:Titleblacklist", "WikiKernel:Titleblacklist",
                "MediaWiki:Sitenotice/zh-tw", "WikiKernel:Sitenotice/zh-tw",
                "MediaWiki:Editnotice-8", "WikiKernel:Editnotice-8");
        expected.forEach((source, target) -> assertEquals(target, mappings.find(source).orElseThrow().title(), source));
        for (String source : new String[]{"MediaWiki:Unknown-extension", "MediaWiki:Unknown-skin.css", "MediaWiki:Common.css/subpage",
                "MediaWiki:Navigation/unknown", "MediaWiki讨论:Navigation", "WikiKernel:Navigation", "NormalPage"}) {
            assertTrue(mappings.find(source).isEmpty(), source);
        }
    }

    @Test
    void offersOptionalGuideAndKeepsBothPagesAndTargetRevisionUntouched() throws Exception {
        var session = manager();
        pages.editPage(null, "MediaWiki:Navigation", "原始内容 </textarea><script>example</script>");
        pages.editPage(null, "WikiKernel:Sidebar.navigation", "目标已有内容");
        var targetPage = pages.getByTitle("WikiKernel:Sidebar.navigation").orElseThrow();
        var revision = pages.getLatestRevision(targetPage.getId()).orElseThrow().getId();
        var source = Jsoup.parse(mvc.perform(get("/wiki/MediaWiki:Navigation").param("action", "edit").session(session))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertEquals("WikiKernel:Sidebar.navigation", source.selectFirst("#namespace-edit-go").attr("data-target"));
        assertEquals("/wiki/WikiKernel%3ASidebar.navigation?action=edit", source.selectFirst("#namespace-edit-go").attr("data-url"));
        assertNotNull(source.selectFirst("#namespace-edit-stay"));
        assertEquals("原始内容 </textarea><script>example</script>", source.selectFirst("textarea[name=content]").wholeText());
        var target = Jsoup.parse(mvc.perform(get("/wiki/WikiKernel:Sidebar.navigation").param("action", "edit").session(session))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertNull(target.selectFirst("#namespace-edit-guide"));
        assertTrue(target.selectFirst("#namespace-edit-incoming").hasAttr("hidden"));
        assertEquals("目标已有内容", target.selectFirst("textarea[name=content]").text());
        assertEquals(revision, pages.getLatestRevision(targetPage.getId()).orElseThrow().getId());
        assertEquals("目标已有内容", pages.getLatestContent(targetPage.getId()).orElseThrow());
    }

    @Test
    void unknownPagesAndReadOnlyViewsDoNotOfferTransfer() throws Exception {
        for (String title : new String[]{"MediaWiki:Unknown-extension", "普通页面"}) {
            var html = mvc.perform(get("/wiki/{title}", title).param("action", "edit").session(manager()))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
            assertNull(Jsoup.parse(html).selectFirst("#namespace-edit-go"));
        }
        var html = mvc.perform(get("/wiki/MediaWiki:Navigation").param("action", "edit"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertNull(Jsoup.parse(html).selectFirst("#namespace-edit-go"));
    }

    private MockHttpSession manager() {
        var user = new WikiUser();
        user.setUsername("NamespaceEdit" + System.nanoTime()); user.setPassword("unused"); users.insert(user);
        permissions.grant(user.getId(), PermissionService.GROUP_INTERFACE_ADMIN, null);
        permissions.grant(user.getId(), PermissionService.GROUP_ADMIN, null);
        var session = new MockHttpSession(); session.setAttribute(UserSession.ATTRIBUTE, user.toTransferCopy()); return session;
    }
}
