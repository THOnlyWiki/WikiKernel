package cc.thonly.wikikernel.mixin.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MixinPluginScannerTest {
    @TempDir
    Path directory;

    @Test
    void onlyNewestVersionProvidesMixinConfigurationAndClassResources() throws Exception {
        Path sources = Files.createDirectory(directory.resolve("plugins"));
        jar(sources.resolve("a-old.jar"), "1.9.0", true);
        jar(sources.resolve("z-new.jar"), "1.10.0", true);
        var result = MixinPluginScanner.scan(sources, directory.resolve("staged"));
        assertEquals(1, result.loaderJars().size());
        assertEquals(1, result.resourceJars().size());
        assertEquals(1, result.configs().size());
        assertTrue(new String(result.configs().get(0).bytes(), StandardCharsets.UTF_8).contains("1.10.0"));
        assertTrue(result.loaderJars().get(0).getFileName().toString().startsWith("z-new-"));
        assertTrue(Files.isRegularFile(sources.resolve("a-old.jar")));
    }

    @Test
    void newestVersionWithoutMixinsDoesNotKeepTheOldVersionsMixins() throws Exception {
        Path sources = Files.createDirectory(directory.resolve("plugins"));
        jar(sources.resolve("a-old.jar"), "1.0.0", true);
        jar(sources.resolve("z-new.jar"), "2.0.0", false);
        var result = MixinPluginScanner.scan(sources, directory.resolve("staged"));
        assertTrue(result.configs().isEmpty());
        assertTrue(result.loaderJars().isEmpty());
        assertTrue(result.pluginIds().isEmpty());
        assertEquals(1, result.resourceJars().size());
        assertTrue(result.resourceJars().get(0).getFileName().toString().startsWith("z-new-"));
    }

    private void jar(Path path, String version, boolean mixin) throws Exception {
        try (var output = new JarOutputStream(Files.newOutputStream(path))) {
            output.putNextEntry(new JarEntry("META-INF/wiki-plugin.properties"));
            output.write(("plugin.id=demo\nplugin.version=" + version + "\n").getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
            if (mixin) {
                output.putNextEntry(new JarEntry("demo.mixins.json"));
                output.write(("{\"version\":\"" + version + "\"}").getBytes(StandardCharsets.UTF_8));
                output.closeEntry();
            }
        }
    }
}
