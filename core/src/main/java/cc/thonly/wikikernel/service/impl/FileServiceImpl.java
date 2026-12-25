package cc.thonly.wikikernel.service.impl;

import cc.thonly.wikikernel.common.data.WikiFile;
import cc.thonly.wikikernel.common.data.WikiFileVersion;
import cc.thonly.wikikernel.common.data.WikiUser;
import cc.thonly.wikikernel.common.extension.FileChangeEvent;
import cc.thonly.wikikernel.common.extension.FileChangeListener;
import cc.thonly.wikikernel.common.extension.FileUrlResolver;
import cc.thonly.wikikernel.common.service.SiteConfig;
import cc.thonly.wikikernel.common.util.Strings;
import cc.thonly.wikikernel.config.FileStorageProperties;
import cc.thonly.wikikernel.db.mapper.WikiFileMapper;
import cc.thonly.wikikernel.db.mapper.WikiFileVersionMapper;
import cc.thonly.wikikernel.log.LogTypeConfig;
import cc.thonly.wikikernel.plugin.PluginManager;
import cc.thonly.wikikernel.service.FileService;
import cc.thonly.wikikernel.service.LogService;
import cc.thonly.wikikernel.service.ThumbnailService;
import cc.thonly.wikikernel.web.FileTitles;
import cc.thonly.wikikernel.web.MediaTypes;
import cc.thonly.wikikernel.web.SvgSanitizer;
import cc.thonly.wikikernel.web.WikiTitles;
import cc.thonly.wikikernel.common.web.WikiUrls;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 文件服务实现：内容存 {@code wikikernel.run-path}（默认 {@code ./run/files}），
 * 当前版本元信息存 {@code wiki_file}，历史版本存 {@code wiki_file_version}。
 * <p>
 * 类型策略：图片（png/jpg/jpeg/gif/webp）内联预览；音视频（webm/ogv/mp4/ogg/mp3/wav/m4a/flac 等）
 * 在启用多媒体预览时内联播放（否则下载）；常见文档给对应 MIME；其余按二进制下载。
 * 禁止上传可执行 / 会被同源执行的类型（html/js/css 等），防止存储型 XSS；SVG 例外，
 * 上传时由 {@link SvgSanitizer} 清洗后按图片内联展示。
 */
@Service
public class FileServiceImpl implements FileService {

    /** 禁止上传的扩展名（会被浏览器同源执行或注入脚本）。SVG 经清洗后允许上传。 */
    private static final Set<String> BLOCKED_EXTENSIONS = Set.of(
            "html", "htm", "xhtml", "xml", "js", "mjs", "cjs", "css",
            "jsp", "php", "asp", "aspx", "exe", "dll", "bat", "cmd", "sh", "ps1", "jar", "war");

    /** 常见文档类型 → MIME（不信任客户端提交的 Content-Type；图片 / 音视频见 {@link MediaTypes}）。 */
    private static final Map<String, String> CONTENT_TYPES = Map.ofEntries(
            Map.entry("pdf", "application/pdf"),
            Map.entry("txt", "text/plain;charset=UTF-8"),
            Map.entry("md", "text/plain;charset=UTF-8"),
            Map.entry("zip", "application/zip"));

    private final WikiFileMapper wikiFileMapper;
    private final WikiFileVersionMapper wikiFileVersionMapper;
    private final FileStorageProperties properties;
    private final LogService logService;
    private final MessageSource messageSource;
    private final SiteConfig siteConfig;
    private final ThumbnailService thumbnailService;

    /** 文件 URL 解析 / 变更同步扩展（OSS 插件）；独立测试 / 未安装插件时为空。 */
    @Autowired(required = false)
    private PluginManager pluginManager;

    public FileServiceImpl(WikiFileMapper wikiFileMapper,
                           WikiFileVersionMapper wikiFileVersionMapper,
                           FileStorageProperties properties,
                           LogService logService,
                           MessageSource messageSource,
                           SiteConfig siteConfig,
                           ThumbnailService thumbnailService) {
        this.wikiFileMapper = wikiFileMapper;
        this.wikiFileVersionMapper = wikiFileVersionMapper;
        this.properties = properties;
        this.logService = logService;
        this.messageSource = messageSource;
        this.siteConfig = siteConfig;
        this.thumbnailService = thumbnailService;
    }

    /**
     * 上传类型判定（可配置，见站点设置 wikikernel.upload.*）：
     * <ol>
     *     <li>内置硬黑名单永远禁止（html/js/css/svg/可执行文件等会被同源执行的类型），配置也放不开；</li>
     *     <li>{@code wikikernel.upload.blocked-extensions} 里额外禁止的扩展名；</li>
     *     <li>{@code wikikernel.upload.allowed-extensions}：留空 = 只受前两条限制；填了则以它为准（白名单）。</li>
     * </ol>
     */
    private boolean typeAllowed(String extension) {
        if (extension == null || extension.isEmpty()) {
            return false;
        }
        if (BLOCKED_EXTENSIONS.contains(extension)) {
            return false;
        }
        if (configuredExtensions("upload.blocked-extensions").contains(extension)) {
            return false;
        }
        java.util.Set<String> allowed = configuredExtensions("upload.allowed-extensions");
        return allowed.isEmpty() || allowed.contains(extension);
    }

    /** 读逗号分隔的站点设置并归一化成小写扩展名集合。 */
    private java.util.Set<String> configuredExtensions(String key) {
        String raw = siteConfig.get(key, "");
        if (raw == null || raw.isBlank()) {
            return java.util.Set.of();
        }
        java.util.Set<String> result = new java.util.LinkedHashSet<>();
        for (String piece : raw.split("[,\\s;]+")) {
            String value = piece.trim().toLowerCase(java.util.Locale.ROOT);
            if (value.startsWith(".")) {
                value = value.substring(1);
            }
            if (!value.isEmpty()) {
                result.add(value);
            }
        }
        return result;
    }

    @Override
    public WikiFile store(WikiUser uploader, String name, String description, byte[] content) {
        return store(uploader, name, description, FileService.DEFAULT_LICENSE, content);
    }

    @Override
    public WikiFile store(WikiUser uploader, String name, String description,
                          String license, byte[] content) {
        return storeContent(uploader, name, description, license, content, false);
    }

    @Override
    public synchronized WikiFile storeNew(WikiUser uploader, String name, String description, String license, byte[] content) {
        return storeContent(uploader, name, description, license, content, true);
    }

    private WikiFile storeContent(WikiUser uploader, String name, String description,
                                  String license, byte[] content, boolean createOnly) {
        String licenseValue = license == null || license.isBlank()
                ? FileService.DEFAULT_LICENSE : license.trim();
        if (licenseValue.length() > 80) {
            licenseValue = licenseValue.substring(0, 80);
        }
        String fileName = normalizeName(name);
        // 文件名也遵循标题规则（非法字符 / 过长等直接拒绝；仿 MediaWiki 的文件名校验）
        WikiTitles.validate(fileName).ifPresent(error -> {
            throw new IllegalArgumentException("files.invalidName");
        });
        if (content == null || content.length == 0) {
            throw new IllegalArgumentException("files.empty");
        }
        int maxBytes = Math.max(1, properties.getMaxFileSizeMb()) * 1024 * 1024;
        if (content.length > maxBytes) {
            throw new IllegalArgumentException("files.tooLarge");
        }
        String extension = extensionOf(fileName);
        if (!typeAllowed(extension)) {
            throw new IllegalArgumentException("files.invalidType");
        }
        content = sanitizeSvgIfNeeded(content, extension);
        WikiFile existing = findAnyByName(fileName).orElse(null);
        if (existing != null && Boolean.TRUE.equals(existing.getDeleted())) {
            throw new IllegalArgumentException("files.deletedExists");
        }

        if (createOnly) {
            if (existing != null) throw new IllegalArgumentException("files.exists");
            // Compare active local originals of identical size, never return other files' metadata.
            var candidates = wikiFileMapper.selectList(Wrappers.<WikiFile>lambdaQuery()
                    .eq(WikiFile::getDeleted, false).eq(WikiFile::getSize, (long) content.length));
            byte[] buffer = new byte[8192];
            for (WikiFile candidate : candidates) {
                Path original = pathOf(candidate);
                if (!Files.isRegularFile(original)) continue;
                try (var stream = Files.newInputStream(original)) {
                    int i = 0;
                    while (i < content.length) {
                        int count = stream.readNBytes(buffer, 0, Math.min(buffer.length, content.length - i));
                        if (count == 0 || !java.util.Arrays.equals(buffer, 0, count, content, i, i + count)) break;
                        i += count;
                    }
                    if (i == content.length && stream.read() == -1) throw new IllegalArgumentException("files.sameContent");
                } catch (IOException failure) {
                    throw new IllegalStateException("files.writeFailed", failure);
                }
            }
        }
        String storedName = uniqueStoredName(extension);
        Path path = baseDirectory().resolve(storedName).normalize();
        try {
            Files.createDirectories(path.getParent());
            Files.write(path, content);
        } catch (IOException exception) {
            throw new IllegalStateException("files.writeFailed", exception);
        }

        String comment = Strings.trimToEmpty(description);
        Long uploaderId = uploader == null ? null : uploader.getId();
        LocalDateTime now = LocalDateTime.now();
        ThumbnailService.Dimensions dimensions = isImage(fileName) ? thumbnailService.measure(path) : null;
        Integer imageWidth = dimensions == null ? null : dimensions.width();
        Integer imageHeight = dimensions == null ? null : dimensions.height();

        WikiFile file;
        if (existing == null) {
            file = new WikiFile();
            file.setName(fileName);
            file.setStoredName(storedName);
            file.setContentType(contentTypeOf(extension));
            file.setSize((long) content.length);
            file.setWidth(imageWidth);
            file.setHeight(imageHeight);
            file.setUploaderId(uploaderId);
            file.setDescription(comment);
            file.setLicense(licenseValue);
            file.setCreatedAt(now);
            file.setVersion(1);
            file.setDeleted(false);
            wikiFileMapper.insert(file);
        } else {
            int next = currentVersion(existing) + 1;
            archiveCurrent(existing);
            String contentType = contentTypeOf(extension);
            long size = content.length;
            wikiFileMapper.update(null, Wrappers.<WikiFile>lambdaUpdate()
                    .eq(WikiFile::getId, existing.getId())
                    .set(WikiFile::getStoredName, storedName)
                    .set(WikiFile::getContentType, contentType)
                    .set(WikiFile::getSize, size)
                    .set(WikiFile::getWidth, imageWidth)
                    .set(WikiFile::getHeight, imageHeight)
                    .set(WikiFile::getUploaderId, uploaderId)
                    .set(WikiFile::getDescription, comment)
                    .set(WikiFile::getLicense, licenseValue)
                    .set(WikiFile::getCreatedAt, now)
                    .set(WikiFile::getVersion, next));
            applyVersion(existing, storedName, contentType, size, imageWidth, imageHeight,
                    uploaderId, comment, now, next);
            file = existing;
        }

        thumbnailService.generate(file);
        notifyFileChanged(new FileChangeEvent(FileChangeEvent.Type.UPLOAD, file.getId(), file.getName(),
                storedName, file.getContentType(), file.getSize(), currentVersion(file), path, true));
        logService.record(LogTypeConfig.UPLOAD, uploaderId, fileName, null, file.getDescription());
        return file;
    }

    @Override
    public Optional<WikiFile> findById(long id) {
        return Optional.ofNullable(wikiFileMapper.selectById(id));
    }

    @Override
    public Optional<WikiFile> findByName(String name) {
        return findByNameVariant(name, false);
    }

    @Override
    public Optional<WikiFile> findAnyByName(String name) {
        return findByNameVariant(name, true);
    }

    /**
     * 文件名查询：先精确匹配，再在「下划线 ↔ 空格」之间重试
     * （仿 MediaWiki：文件名里的下划线等价于空格，{@code File:My_File.png} 能打开 {@code My File.png}）。
     */
    private Optional<WikiFile> findByNameVariant(String name, boolean includeDeleted) {
        // 文件名与标题一样规范化（首字母大写等），保证「小写 / 下划线写法」都能命中
        String value = FileTitles.normalizeName(name);
        if (value.isEmpty()) {
            return Optional.empty();
        }
        Optional<WikiFile> found = queryByName(value, includeDeleted);
        if (found.isPresent()) {
            return found;
        }
        String variant = value.indexOf('_') >= 0
                ? value.replace('_', ' ')
                : value.replace(' ', '_');
        if (variant.equals(value)) {
            return Optional.empty();
        }
        return queryByName(variant, includeDeleted);
    }

    private Optional<WikiFile> queryByName(String value, boolean includeDeleted) {
        return Optional.ofNullable(wikiFileMapper.selectOne(Wrappers.<WikiFile>lambdaQuery()
                .eq(WikiFile::getName, value)
                .eq(!includeDeleted, WikiFile::getDeleted, false)
                .last("LIMIT 1")));
    }

    @Override
    public Optional<StoredFile> resolveStored(String storedName) {
        String value = Strings.trimToEmpty(storedName);
        if (value.isEmpty()) {
            return Optional.empty();
        }
        WikiFile file = wikiFileMapper.selectOne(Wrappers.<WikiFile>lambdaQuery()
                .eq(WikiFile::getStoredName, value)
                .last("LIMIT 1"));
        if (file != null) {
            return Optional.of(new StoredFile(file.getName(), file.getStoredName(),
                    file.getContentType(), Boolean.TRUE.equals(file.getDeleted())));
        }
        WikiFileVersion version = wikiFileVersionMapper.selectOne(Wrappers.<WikiFileVersion>lambdaQuery()
                .eq(WikiFileVersion::getStoredName, value)
                .last("LIMIT 1"));
        if (version == null) {
            return Optional.empty();
        }
        WikiFile owner = wikiFileMapper.selectById(version.getFileId());
        if (owner == null) {
            return Optional.empty();
        }
        return Optional.of(new StoredFile(owner.getName(), version.getStoredName(),
                version.getContentType(), Boolean.TRUE.equals(owner.getDeleted())));
    }

    @Override
    public List<WikiFile> recent(int limit) {
        return wikiFileMapper.selectList(Wrappers.<WikiFile>lambdaQuery()
                .eq(WikiFile::getDeleted, false)
                .orderByDesc(WikiFile::getId)
                .last("LIMIT " + Math.max(1, limit)));
    }

    @Override
    public List<WikiFile> all() {
        return wikiFileMapper.selectList(Wrappers.<WikiFile>lambdaQuery()
                .eq(WikiFile::getDeleted, false)
                .orderByDesc(WikiFile::getId));
    }

    @Override
    public List<WikiFile> deleted() {
        return wikiFileMapper.selectList(Wrappers.<WikiFile>lambdaQuery()
                .eq(WikiFile::getDeleted, true)
                .orderByDesc(WikiFile::getId));
    }

    @Override
    public List<WikiFileVersion> versions(WikiFile file) {
        if (file == null || file.getId() == null) {
            return List.of();
        }
        return wikiFileVersionMapper.selectList(Wrappers.<WikiFileVersion>lambdaQuery()
                .eq(WikiFileVersion::getFileId, file.getId())
                .orderByDesc(WikiFileVersion::getVersion));
    }

    @Override
    public WikiFile revert(WikiUser user, String name, int version) {
        WikiFile file = findByName(name)
                .orElseThrow(() -> new IllegalArgumentException("files.notFound"));
        int current = currentVersion(file);
        if (version == current) {
            throw new IllegalArgumentException("files.revertCurrent");
        }
        WikiFileVersion target = wikiFileVersionMapper.selectOne(Wrappers.<WikiFileVersion>lambdaQuery()
                .eq(WikiFileVersion::getFileId, file.getId())
                .eq(WikiFileVersion::getVersion, version)
                .last("LIMIT 1"));
        if (target == null) {
            throw new IllegalArgumentException("files.versionNotFound");
        }

        // 复制旧版本内容为新文件（每个版本各自一份磁盘文件，彻底删除时一并清理）
        byte[] content;
        try {
            content = read(target.getStoredName());
        } catch (IOException exception) {
            throw new IllegalStateException("files.readFailed", exception);
        }
        content = sanitizeSvgIfNeeded(content, extensionOf(file.getName()));
        String storedName = uniqueStoredName(extensionOf(file.getName()));
        Path path = baseDirectory().resolve(storedName).normalize();
        try {
            Files.createDirectories(path.getParent());
            Files.write(path, content);
        } catch (IOException exception) {
            throw new IllegalStateException("files.writeFailed", exception);
        }

        int next = current + 1;
        archiveCurrent(file);
        Long userId = user == null ? null : user.getId();
        String comment = message("files.revertComment", version);
        LocalDateTime now = LocalDateTime.now();
        ThumbnailService.Dimensions dimensions = isImage(file.getName()) ? thumbnailService.measure(path) : null;
        Integer imageWidth = dimensions == null ? null : dimensions.width();
        Integer imageHeight = dimensions == null ? null : dimensions.height();
        wikiFileMapper.update(null, Wrappers.<WikiFile>lambdaUpdate()
                .eq(WikiFile::getId, file.getId())
                .set(WikiFile::getStoredName, storedName)
                .set(WikiFile::getContentType, target.getContentType())
                .set(WikiFile::getSize, target.getSize())
                .set(WikiFile::getWidth, imageWidth)
                .set(WikiFile::getHeight, imageHeight)
                .set(WikiFile::getUploaderId, userId)
                .set(WikiFile::getDescription, comment)
                .set(WikiFile::getCreatedAt, now)
                .set(WikiFile::getVersion, next));
        applyVersion(file, storedName, target.getContentType(), target.getSize(), imageWidth, imageHeight,
                userId, comment, now, next);

        thumbnailService.generate(file);
        notifyFileChanged(new FileChangeEvent(FileChangeEvent.Type.UPLOAD, file.getId(), file.getName(),
                storedName, file.getContentType(), file.getSize(), next, path, true));
        logService.record(LogTypeConfig.UPLOAD, userId, file.getName(), null, comment);
        return file;
    }

    @Override
    public boolean delete(WikiUser user, long id, boolean hard) {
        WikiFile file = wikiFileMapper.selectById(id);
        if (file == null) {
            return false;
        }
        Long userId = user == null ? null : user.getId();
        if (hard) {
            List<WikiFileVersion> versions = versions(file);
            Set<String> storedNames = new LinkedHashSet<>();
            storedNames.add(file.getStoredName());
            for (WikiFileVersion version : versions) {
                storedNames.add(version.getStoredName());
            }
            wikiFileVersionMapper.delete(Wrappers.<WikiFileVersion>lambdaQuery()
                    .eq(WikiFileVersion::getFileId, id));
            wikiFileMapper.deleteById(id);
            for (String storedName : storedNames) {
                try {
                    Files.deleteIfExists(pathOf(storedName));
                    thumbnailService.delete(storedName);
                } catch (IOException exception) {
                    throw new IllegalStateException("files.deleteFailed", exception);
                }
            }
            notifyFileChanged(new FileChangeEvent(FileChangeEvent.Type.DELETE, file.getId(), file.getName(),
                    file.getStoredName(), file.getContentType(), file.getSize(),
                    currentVersion(file), null, true));
            for (WikiFileVersion version : versions) {
                notifyFileChanged(new FileChangeEvent(FileChangeEvent.Type.DELETE, file.getId(), file.getName(),
                        version.getStoredName(), version.getContentType(), version.getSize(),
                        version.getVersion() == null ? 1 : version.getVersion(), null, false));
            }
            logService.record(LogTypeConfig.FILEDELETE, userId, file.getName(), null,
                    message("files.hardDeleteComment"));
            return true;
        }
        if (!Boolean.TRUE.equals(file.getDeleted())) {
            wikiFileMapper.update(null, Wrappers.<WikiFile>lambdaUpdate()
                    .eq(WikiFile::getId, id)
                    .set(WikiFile::getDeleted, true)
                    .set(WikiFile::getDeletedBy, userId)
                    .set(WikiFile::getDeletedAt, LocalDateTime.now()));
            notifyFileChanged(new FileChangeEvent(FileChangeEvent.Type.SOFT_DELETE, file.getId(), file.getName(),
                    file.getStoredName(), file.getContentType(), file.getSize(),
                    currentVersion(file), null, true));
        }
        logService.record(LogTypeConfig.FILEDELETE, userId, file.getName(), null, null);
        return true;
    }

    @Override
    public boolean restore(WikiUser user, long id) {
        WikiFile file = wikiFileMapper.selectById(id);
        if (file == null) {
            return false;
        }
        if (!Boolean.TRUE.equals(file.getDeleted())) {
            return true;
        }
        wikiFileMapper.update(null, Wrappers.<WikiFile>lambdaUpdate()
                .eq(WikiFile::getId, id)
                .set(WikiFile::getDeleted, false)
                .set(WikiFile::getDeletedBy, null)
                .set(WikiFile::getDeletedAt, null));
        notifyFileChanged(new FileChangeEvent(FileChangeEvent.Type.RESTORE, file.getId(), file.getName(),
                file.getStoredName(), file.getContentType(), file.getSize(),
                currentVersion(file), null, true));
        logService.record(LogTypeConfig.FILERESTORE, user == null ? null : user.getId(),
                file.getName(), null, null);
        return true;
    }

    @Override
    public Path pathOf(WikiFile file) {
        return pathOf(file.getStoredName());
    }

    @Override
    public Path pathOf(String storedName) {
        Path base = baseDirectory();
        Path path = base.resolve(Strings.trimToEmpty(storedName)).normalize();
        if (!path.startsWith(base)) {
            throw new IllegalArgumentException("files.invalidName");
        }
        return path;
    }

    @Override
    public byte[] read(WikiFile file) throws IOException {
        return read(file.getStoredName());
    }

    @Override
    public byte[] read(String storedName) throws IOException {
        return Files.readAllBytes(pathOf(storedName));
    }

    @Override
    public boolean isImage(WikiFile file) {
        return isImage(file.getName());
    }

    @Override
    public boolean isImage(String fileName) {
        return MediaTypes.kindOf(fileName) == MediaTypes.Kind.IMAGE;
    }

    @Override
    public String mediaKind(WikiFile file) {
        return mediaKind(file.getName());
    }

    @Override
    public String mediaKind(String fileName) {
        return MediaTypes.kindOf(fileName).name().toLowerCase(Locale.ROOT);
    }

    @Override
    public boolean remoteOriginalsRequired() {
        FileUrlResolver resolver = resolver(false);
        return resolver != null && resolver.handlesOriginals();
    }

    @Override
    public boolean remoteOriginalsAvailable() {
        FileUrlResolver resolver = resolver(false);
        return resolver == null || resolver.available();
    }

    @Override
    public String urlOf(WikiFile file) {
        if (file != null) {
            FileUrlResolver resolver = resolver(false);
            if (resolver != null && resolver.handlesOriginals()) {
                if (!resolver.available()) {
                    // OSS all 模式：原图不在本地兜底，明确给一个不存在的路径让访问 404
                    return "/files/__oss_unavailable__";
                }
                String remote = resolver.originalUrl(file);
                if (remote != null && !remote.isBlank()) {
                    return remote;
                }
            }
        }
        return "/files/" + file.getStoredName();
    }

    @Override
    public String urlOf(WikiFileVersion version) {
        FileUrlResolver resolver = resolver(false);
        if (resolver != null && resolver.handlesOriginals() && resolver.available()) {
            String remote = resolver.originalUrl(version.getStoredName());
            if (remote != null && !remote.isBlank()) {
                return remote;
            }
        }
        return "/files/" + version.getStoredName();
    }

    @Override
    public String thumbnailUrl(WikiFile file, int requestedWidth) {
        if (file == null) {
            return "";
        }
        if (requestedWidth <= 0 || !isImage(file)) {
            return urlOf(file);
        }
        Integer sourceWidth = file.getWidth();
        if (sourceWidth == null || sourceWidth <= 0) {
            return urlOf(file);
        }
        String variant;
        if ((long) requestedWidth * 4 <= sourceWidth) {
            variant = ThumbnailService.QUARTER;
        } else if ((long) requestedWidth * 2 <= sourceWidth) {
            variant = ThumbnailService.HALF;
        } else {
            return urlOf(file);
        }
        FileUrlResolver resolver = resolver(true);
        if (resolver != null && resolver.handlesThumbnails() && resolver.available()) {
            String remote = resolver.thumbnailUrl(file, variant);
            if (remote != null && !remote.isBlank()) {
                return remote;
            }
        }
        if (!thumbnailService.exists(file.getStoredName(), variant)) {
            // OSS 不可用 / 未接管时，本地按需补齐缩略图
            if (!thumbnailService.exists(file.getStoredName(), variant)) {
                thumbnailService.generate(file);
            }
        }
        if (thumbnailService.exists(file.getStoredName(), variant)) {
            return thumbnailService.url(file.getStoredName(), variant);
        }
        return urlOf(file);
    }

    @Override
    public String pageUrlOf(WikiFile file) {
        return pageUrl(file.getName());
    }

    @Override
    public String pageUrl(String fileName) {
        return WikiUrls.pagePath(FileTitles.titleOf(fileName));
    }

    // ==================== 内部实现 ====================

    /** 找第一个接管原图 / 缩略图 URL 的插件；多个 OSS 插件时按加载顺序。 */
    private FileUrlResolver resolver(boolean thumbnails) {
        if (pluginManager == null) {
            return null;
        }
        for (FileUrlResolver resolver : pluginManager.extensions(FileUrlResolver.class)) {
            if (thumbnails ? resolver.handlesThumbnails() : resolver.handlesOriginals()) {
                return resolver;
            }
        }
        return null;
    }

    /** 通知文件变更监听器；插件失败只记日志，不影响上传 / 删除本身。 */
    private void notifyFileChanged(FileChangeEvent event) {
        if (pluginManager == null || event == null) {
            return;
        }
        for (FileChangeListener listener : pluginManager.extensions(FileChangeListener.class)) {
            try {
                listener.onFileChanged(event);
            } catch (RuntimeException exception) {
                org.slf4j.LoggerFactory.getLogger(FileServiceImpl.class)
                        .warn("文件变更监听器 {} 失败：{}", listener.getClass().getName(), event, exception);
            }
        }
    }

    /** 当前版本号（历史数据可能为空，按 1 处理）。 */
    private static int currentVersion(WikiFile file) {
        return file.getVersion() == null ? 1 : file.getVersion();
    }

    /** 把当前版本归档进 wiki_file_version（上传新版本 / 恢复旧版本前调用）。 */
    private void archiveCurrent(WikiFile file) {
        WikiFileVersion archived = new WikiFileVersion();
        archived.setFileId(file.getId());
        archived.setVersion(currentVersion(file));
        archived.setStoredName(file.getStoredName());
        archived.setContentType(file.getContentType());
        archived.setSize(file.getSize());
        archived.setUploaderId(file.getUploaderId());
        archived.setComment(file.getDescription());
        archived.setCreatedAt(file.getCreatedAt());
        wikiFileVersionMapper.insert(archived);
    }

    /** 更新内存里的当前版本信息（与上面的 UPDATE 同步，返回值直接用）。 */
    private static void applyVersion(WikiFile file, String storedName, String contentType,
                                     Long size, Integer width, Integer height,
                                     Long uploaderId, String comment,
                                     LocalDateTime createdAt, int version) {
        file.setStoredName(storedName);
        file.setContentType(contentType);
        file.setSize(size);
        file.setWidth(width);
        file.setHeight(height);
        file.setUploaderId(uploaderId);
        file.setDescription(comment);
        file.setCreatedAt(createdAt);
        file.setVersion(version);
    }

    private Path baseDirectory() {
        return Path.of(Strings.trimToEmpty(properties.getRunPath())).toAbsolutePath().normalize();
    }

    private String normalizeName(String name) {
        String value = FileTitles.normalizeName(name);
        if (value.isEmpty()) {
            throw new IllegalArgumentException("files.nameRequired");
        }
        if (value.length() > 150) {
            throw new IllegalArgumentException("files.nameTooLong");
        }
        return value;
    }

    private String uniqueStoredName(String extension) {
        String suffix = extension.isEmpty() ? "" : "." + extension;
        for (int i = 0; i < 5; i++) {
            String candidate = System.currentTimeMillis() + "-"
                    + UUID.randomUUID().toString().substring(0, 8) + suffix;
            boolean used = wikiFileMapper.selectCount(Wrappers.<WikiFile>lambdaQuery()
                    .eq(WikiFile::getStoredName, candidate)) > 0
                    || wikiFileVersionMapper.selectCount(Wrappers.<WikiFileVersion>lambdaQuery()
                    .eq(WikiFileVersion::getStoredName, candidate)) > 0;
            if (!used && !Files.exists(baseDirectory().resolve(candidate))) {
                return candidate;
            }
        }
        throw new IllegalStateException("files.writeFailed");
    }

    private static String extensionOf(String name) {
        return MediaTypes.extensionOf(name);
    }

    /** SVG 先清洗再落盘（移除 script / on* / foreignObject / 不安全外链）；其它类型原样返回。 */
    private static byte[] sanitizeSvgIfNeeded(byte[] content, String extension) {
        if (!"svg".equals(extension)) {
            return content;
        }
        try {
            return SvgSanitizer.sanitize(content);
        } catch (SvgSanitizer.InvalidSvgException exception) {
            throw new IllegalArgumentException("files.invalidSvg", exception);
        }
    }

    private static String contentTypeOf(String extension) {
        String media = MediaTypes.contentTypeOf(extension);
        if (media != null) {
            return media;
        }
        return CONTENT_TYPES.getOrDefault(extension, "application/octet-stream");
    }

    private String message(String key, Object... args) {
        return messageSource.getMessage(key, args, key, LocaleContextHolder.getLocale());
    }
}
