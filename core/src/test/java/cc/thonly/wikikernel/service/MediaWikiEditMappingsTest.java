package cc.thonly.wikikernel.service;

import cc.thonly.wikikernel.common.extension.Skin;
import cc.thonly.wikikernel.skin.SkinRegistry;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MediaWikiEditMappingsTest {
    @Test
    void timelessAssetsUseInstalledKawaiiTimelessSkinInBothNamespaces() {
        var registry = mock(SkinRegistry.class);
        var skin = mock(Skin.class);
        when(skin.id()).thenReturn("kawaii-timeless");
        when(registry.byId("kawaii-timeless")).thenReturn(Optional.of(skin));
        when(registry.available()).thenReturn(List.of(skin));
        var mappings = new MediaWikiEditMappings(null, null, registry);
        for (String prefix : List.of("MediaWiki:", "WikiKernel:", "mediawiki:")) {
            for (String extension : List.of("js", "css")) {
                var target = mappings.find(prefix + "Timeless." + extension).orElseThrow();
                assertEquals("WikiKernel:Kawaii-timeless." + extension, target.title());
                assertEquals("namespaceEdit.codeNote", target.noteKey());
            }
        }
        assertEquals("WikiKernel:Kawaii-timeless.css",
                mappings.find("MediaWiki:Kawaii-timeless.css").orElseThrow().title());
        assertEquals("WikiKernel:Kawaii-timeless.js",
                mappings.find("MediaWiki:TIMELESS.JS").orElseThrow().title());
        assertTrue(mappings.find("WikiKernel:Timeless.css/subpage").isEmpty());
        assertTrue(mappings.find("用户:Timeless.css").isEmpty());
    }

    @Test
    void unavailableSkinDoesNotOfferAnInactiveDestination() {
        var registry = mock(SkinRegistry.class);
        when(registry.byId("kawaii-timeless")).thenReturn(Optional.empty());
        var mappings = new MediaWikiEditMappings(null, null, registry);
        assertTrue(mappings.find("MediaWiki:Timeless.js").isEmpty());
        assertTrue(mappings.find("WikiKernel:Timeless.css").isEmpty());
    }
}
