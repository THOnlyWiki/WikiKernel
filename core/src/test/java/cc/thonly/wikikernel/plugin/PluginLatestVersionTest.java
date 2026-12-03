package cc.thonly.wikikernel.plugin;

import cc.thonly.wikikernel.plugin.testfixture.FixturePlugin;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 在隔离目录中通过真实发现、子容器和 reload 验证多版本选择，不操作仓库 plugins/。 */
@SpringBootTest(properties = "wikikernel.database.file=:memory:")
class PluginLatestVersionTest {
    private static final Path DIRECTORY = initialJars();

    @DynamicPropertySource
    static void pluginProperties(DynamicPropertyRegistry registry) {
        registry.add("wikikernel.plugins.dir", DIRECTORY::toString);
        registry.add("wikikernel.plugins.runtime-dir", () -> DIRECTORY.resolve("runtime").toString());
        registry.add("wikikernel.plugins.classpath-scan", () -> false);
        registry.add("wikikernel.plugins.aop-bridge", () -> false);
    }

    @Autowired
    PluginManager manager;

    @Test
    void startupSelectsNewestDescriptorBeforeLoadingTheOldEntryClass() throws Exception {
        LoadedPlugin loaded = manager.find("latest-startup").orElseThrow();
        assertEquals("1.10.0", loaded.descriptor().version());
        assertEquals("z-startup-latest.jar", loaded.source());
        assertEquals(1, manager.loadedPlugins().stream()
                .filter(plugin -> plugin.descriptor().id().equals("latest-startup")).count());
        try (var input = loaded.classLoader().getResourceAsStream("fixture-version.txt")) {
            assertEquals("1.10.0", new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
        assertTrue(Files.exists(DIRECTORY.resolve("a-startup-old.jar")));
    }

    @Test
    void reloadUpgradesWithOldJarPresentAndRestartsDependentsOnly() throws Exception {
        LoadedPlugin old = manager.find("upgrade-base").orElseThrow();
        LoadedPlugin dependent = manager.find("upgrade-dependent").orElseThrow();
        LoadedPlugin unrelated = manager.find("unrelated").orElseThrow();
        jar("z-upgrade-v2.jar", "upgrade-base", "2.0.0", "", "", false);

        var result = manager.reload();
        assertTrue(result.unloaded().containsAll(List.of("upgrade-base", "upgrade-dependent")), result.toString());
        assertTrue(result.started().containsAll(List.of("upgrade-base", "upgrade-dependent")), result.toString());
        assertEquals("2.0.0", manager.find("upgrade-base").orElseThrow().descriptor().version());
        assertNotSame(old, manager.find("upgrade-base").orElseThrow());
        assertNotSame(dependent, manager.find("upgrade-dependent").orElseThrow());
        assertSame(unrelated, manager.find("unrelated").orElseThrow());
        assertTrue(Files.exists(DIRECTORY.resolve("a-upgrade-v1.jar")));
        assertEquals(manager.find("upgrade-base").orElseThrow().descriptor().id(), result.started().get(0));

        LoadedPlugin current = manager.find("upgrade-base").orElseThrow();
        jar("a-upgrade-v1.jar", "upgrade-base", "0.9.0", "", "", false);
        assertTrue(manager.reload().unloaded().isEmpty(), "更新被忽略的旧文件不应打断正在运行的新版");
        assertSame(current, manager.find("upgrade-base").orElseThrow());

        jar("z-upgrade-v2.jar", "upgrade-base", "2.1.0", "", "", false);
        assertTrue(manager.reload().started().contains("upgrade-base"));
        assertEquals("2.1.0", manager.find("upgrade-base").orElseThrow().descriptor().version());
        Files.delete(DIRECTORY.resolve("z-upgrade-v2.jar"));
        assertTrue(manager.reload().started().contains("upgrade-base"));
        assertEquals("0.9.0", manager.find("upgrade-base").orElseThrow().descriptor().version());
    }

    @Test
    void reloadCanStartAPluginWhoseDependencyWasAlreadyRunning() throws Exception {
        LoadedPlugin running = manager.find("unrelated").orElseThrow();
        jar("late-dependent.jar", "late-dependent", "1.0.0", "unrelated", "", false);
        var result = manager.reload();
        assertTrue(result.started().contains("late-dependent"), result.toString());
        assertSame(running, manager.find("unrelated").orElseThrow());
    }

    @Test
    void incompatibleLatestDoesNotFallBackToTheOldVersion() throws Exception {
        assertTrue(manager.find("incompatible").isEmpty());
        jar("a-missing-v1.jar", "missing-latest", "1.0.0", "", "", false);
        jar("z-missing-v2.jar", "missing-latest", "2.0.0", "not-installed", "", false);
        var result = manager.reload();
        assertTrue(manager.find("missing-latest").isEmpty());
        assertTrue(result.unavailable().get("missing-latest").contains("依赖"), result.toString());
    }

    @Test
    void unchangedRescanDoesNotRestartLoadedPlugins() {
        long generation = manager.generation();
        var result = manager.reload();
        assertTrue(result.unloaded().isEmpty(), result.toString());
        assertTrue(result.started().isEmpty(), result.toString());
        assertEquals(generation, manager.generation());
    }

    @Test
    void activeMixinAndItsDependenciesRemainPinnedUntilRestart() throws Exception {
        String active = System.getProperty("wikikernel.mixin.active");
        String ids = System.getProperty("wikikernel.mixin.plugins");
        LoadedPlugin base = manager.find("pinned-base").orElseThrow();
        LoadedPlugin mixin = manager.find("pinned-mixin").orElseThrow();
        try {
            System.setProperty("wikikernel.mixin.active", "true");
            System.setProperty("wikikernel.mixin.plugins", "pinned-mixin");
            jar("z-pinned-base-v2.jar", "pinned-base", "2.0.0", "", "", false);
            jar("z-pinned-mixin-v2.jar", "pinned-mixin", "2.0.0", "pinned-base", "", false);
            var result = manager.reload();
            assertSame(base, manager.find("pinned-base").orElseThrow());
            assertSame(mixin, manager.find("pinned-mixin").orElseThrow());
            assertTrue(result.unavailable().get("pinned-mixin").contains("重启"));
            assertTrue(result.unavailable().get("pinned-base").contains("重启"));
            assertFalse(result.unloaded().contains("pinned-base"));
        } finally {
            if (active == null) System.clearProperty("wikikernel.mixin.active");
            else System.setProperty("wikikernel.mixin.active", active);
            if (ids == null) System.clearProperty("wikikernel.mixin.plugins");
            else System.setProperty("wikikernel.mixin.plugins", ids);
            Files.deleteIfExists(DIRECTORY.resolve("z-pinned-base-v2.jar"));
            Files.deleteIfExists(DIRECTORY.resolve("z-pinned-mixin-v2.jar"));
        }
    }

    private static Path initialJars() {
        try {
            Path directory = Files.createTempDirectory("wk-plugin-versions-");
            write(directory, "a-startup-old.jar", "latest-startup", "1.9.0", "", "", true);
            write(directory, "b-startup-rc.jar", "latest-startup", "1.10.0-rc.2", "", "", true);
            write(directory, "z-startup-latest.jar", "latest-startup", "1.10.0", "", "", false);
            write(directory, "a-upgrade-v1.jar", "upgrade-base", "1.0.0", "", "", false);
            write(directory, "upgrade-dependent.jar", "upgrade-dependent", "1.0.0", "upgrade-base", "", false);
            write(directory, "unrelated.jar", "unrelated", "1.0.0", "", "", false);
            write(directory, "a-incompatible-v1.jar", "incompatible", "1.0.0", "", "", false);
            write(directory, "z-incompatible-v2.jar", "incompatible", "2.0.0", "", ">=99.0.0", false);
            write(directory, "a-pinned-base.jar", "pinned-base", "1.0.0", "", "", false);
            write(directory, "a-pinned-mixin.jar", "pinned-mixin", "1.0.0", "pinned-base", "", false);
            return directory;
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static void jar(String name, String id, String version, String requires, String core,
                            boolean brokenEntry) throws IOException {
        write(DIRECTORY, name, id, version, requires, core, brokenEntry);
    }

    private static void write(Path directory, String name, String id, String version, String requires,
                              String core, boolean brokenEntry) throws IOException {
        try (var output = new JarOutputStream(Files.newOutputStream(directory.resolve(name)))) {
            output.putNextEntry(new JarEntry("META-INF/wiki-plugin.properties"));
            String properties = "plugin.id=" + id + "\nplugin.version=" + version
                    + "\nplugin.mainClass=" + (brokenEntry ? "missing.OldEntry" : FixturePlugin.class.getName())
                    + "\nplugin.requires=" + requires + "\nplugin.requiresCore=" + core + "\n";
            output.write(properties.getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
            output.putNextEntry(new JarEntry("fixture-version.txt"));
            output.write(version.getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
        }
    }
}
