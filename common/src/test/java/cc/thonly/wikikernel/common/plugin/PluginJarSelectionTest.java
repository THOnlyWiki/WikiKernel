package cc.thonly.wikikernel.common.plugin;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginJarSelectionTest {
    @TempDir
    Path directory;

    @Test
    void comparesNumericSegmentsAndSemverPrereleases() {
        for (var pair : List.of(List.of("1.10.0", "1.9.0"), List.of("2.0.0", "1.99.99"),
                List.of("1.0.0", "1.0.0-SNAPSHOT"), List.of("1.0.0", "1.0.0-rc.9"),
                List.of("1.0.0-rc.10", "1.0.0-rc.2"), List.of("1.0.0-beta", "1.0.0-alpha"),
                List.of("1.0.0-alpha.1", "1.0.0-alpha"), List.of("99999999999999999999.0", "2.0"))) {
            assertTrue(PluginJarSelection.compareVersions(pair.get(0), pair.get(1)) > 0, pair.toString());
            assertTrue(PluginJarSelection.compareVersions(pair.get(1), pair.get(0)) < 0, pair.toString());
        }
        assertEquals(0, PluginJarSelection.compareVersions("1.0", "1.0.0"));
        assertEquals(0, PluginJarSelection.compareVersions("v1.2.0+build.1", "1.2.0+build.9"));
    }

    @Test
    void usesDescriptorVersionAndKeepsTheSourceFiles() throws Exception {
        Path old = jar("a-newest-name-99.jar", "plugin.id=demo\nplugin.version=1.9.0\n");
        Path latest = jar("z-oldest-name-1.jar", "plugin.id=demo\nplugin.version=1.10.0\n");
        var logs = new ArrayList<String>();
        assertEquals(List.of(latest), PluginJarSelection.latest(List.of(latest, old), logs::add));
        assertTrue(Files.isRegularFile(old));
        assertTrue(logs.get(0).contains("1.10.0"));
    }

    @Test
    void stableTiesAndBomDescriptorsUseTheSameRule() throws Exception {
        Path a = jar("a.jar", "\uFEFFplugin.id=demo\nplugin.version=1.0.0\n");
        Path z = jar("z.jar", "plugin.id=demo\nplugin.version=1.0.0\n");
        assertEquals(List.of(a), PluginJarSelection.latest(List.of(z, a), ignored -> { }));
    }

    @Test
    void keepsSpiJarsAndSkipsBrokenJarsWithoutLosingOtherPlugins() throws Exception {
        Path spi = jar("spi.jar", null);
        Path good = jar("good.jar", "plugin.id=good\nplugin.version=1.0.0\n");
        Path broken = directory.resolve("broken.jar");
        Files.writeString(broken, "not a jar");
        var logs = new ArrayList<String>();
        assertEquals(List.of(good, spi), PluginJarSelection.latest(List.of(broken, spi, good), logs::add));
        assertTrue(logs.get(0).contains("broken.jar"));
    }

    private Path jar(String name, String descriptor) throws Exception {
        Path path = directory.resolve(name);
        try (var output = new JarOutputStream(Files.newOutputStream(path))) {
            if (descriptor != null) {
                output.putNextEntry(new JarEntry("META-INF/wiki-plugin.properties"));
                output.write(descriptor.getBytes(StandardCharsets.UTF_8));
                output.closeEntry();
            }
        }
        return path;
    }
}
