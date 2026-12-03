package cc.thonly.wikikernel.common.plugin;

import java.io.IOException;
import java.io.InputStreamReader;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.function.Consumer;
import java.util.jar.JarFile;

/** 启动器与内核共用的插件版本选择；只依赖 JDK，可在应用类加载前使用。 */
public final class PluginJarSelection {
    private PluginJarSelection() {
    }

    private record Candidate(Path path, String version) {
    }

    /** 按描述文件中的 id 选择最高版本；同版保留文件名排序靠前的 jar。无描述文件的 SPI jar 留给内核识别。 */
    public static List<Path> latest(List<Path> jars, Consumer<String> log) {
        Map<String, Candidate> selected = new LinkedHashMap<>();
        List<Path> ungrouped = new ArrayList<>();
        for (Path path : jars.stream().sorted(Comparator.comparing(p -> p.getFileName().toString())).toList()) {
            Properties properties = new Properties();
            try (JarFile jar = new JarFile(path.toFile())) {
                var entry = jar.getJarEntry("META-INF/wiki-plugin.properties");
                if (entry != null) {
                    try (var reader = new InputStreamReader(jar.getInputStream(entry), StandardCharsets.UTF_8)) {
                        properties.load(reader);
                    }
                }
            } catch (IOException | IllegalArgumentException exception) {
                log.accept("读取插件描述失败，已跳过 " + path + ": " + exception.getMessage());
                continue;
            }
            String id = properties.getProperty("plugin.id", properties.getProperty("\uFEFFplugin.id", "")).trim();
            if (id.isEmpty()) {
                ungrouped.add(path);
                continue;
            }
            String version = properties.getProperty("plugin.version", "0.0.0").trim();
            Candidate previous = selected.get(id);
            if (previous == null) {
                selected.put(id, new Candidate(path, version));
                continue;
            }
            boolean newer = compareVersions(version, previous.version()) > 0;
            Candidate kept = newer ? new Candidate(path, version) : previous;
            Path ignored = newer ? previous.path() : path;
            selected.put(id, kept);
            log.accept("插件 " + id + " 选择 v" + kept.version() + "（" + kept.path().getFileName()
                    + "），跳过重复版本 " + ignored.getFileName());
        }
        List<Path> result = new ArrayList<>(ungrouped);
        selected.values().forEach(candidate -> result.add(candidate.path()));
        result.sort(Comparator.comparing(path -> path.getFileName().toString()));
        return List.copyOf(result);
    }

    /** 数字段逐段比较；正式版高于同号预发布版，预发布标识按 SemVer 比较，忽略 + 后的构建信息。 */
    public static int compareVersions(String left, String right) {
        String[] a = parts(left);
        String[] b = parts(right);
        String[] mainA = a[0].split("\\.");
        String[] mainB = b[0].split("\\.");
        for (int index = 0; index < Math.max(mainA.length, mainB.length); index++) {
            int compared = comparePart(index < mainA.length ? mainA[index] : "0",
                    index < mainB.length ? mainB[index] : "0", false);
            if (compared != 0) return compared;
        }
        if (a.length == 1 || b.length == 1) return Integer.compare(b.length, a.length);
        String[] preA = a[1].split("\\.");
        String[] preB = b[1].split("\\.");
        for (int index = 0; index < Math.min(preA.length, preB.length); index++) {
            int compared = comparePart(preA[index], preB[index], true);
            if (compared != 0) return compared;
        }
        return Integer.compare(preA.length, preB.length);
    }

    private static String[] parts(String version) {
        String value = version == null || version.isBlank() ? "0.0.0" : version.trim();
        if (value.startsWith("v") || value.startsWith("V")) value = value.substring(1);
        return value.split("\\+", 2)[0].split("-", 2);
    }

    private static int comparePart(String left, String right, boolean prerelease) {
        boolean numericLeft = left.matches("[0-9]+");
        boolean numericRight = right.matches("[0-9]+");
        if (numericLeft && numericRight) return new BigInteger(left).compareTo(new BigInteger(right));
        if (numericLeft != numericRight) {
            int compared = numericLeft ? 1 : -1;
            return prerelease ? -compared : compared;
        }
        return left.compareTo(right);
    }
}
