# 代码地图

本页源码路径相对仓库根。Java 根包为 `cc.thonly.wikikernel`；下表 `core Java` 指 `core/src/main/java/cc/thonly/wikikernel/`，`common Java` 指 `common/src/main/java/cc/thonly/wikikernel/common/`。

## 模块与独立边界

| 位置 | 职责与入口 |
| --- | --- |
| `common/` | 共享契约：`extension/` 扩展点、`service/` 平台服务、`data/` 实体、`plugin/` 生命周期和注册上下文、`access/` 权限、`web/WikiUrls.java` URL 构建 |
| `core/` | Web 应用、领域服务、数据库、解析器、插件加载器和默认皮肤。启动入口 `WikiKernelLauncher.java` → `WikiKernelApplication.java` |
| `plugin/<id>/` | 独立插件；目录含 `build.gradle` 即由 `settings.gradle` 自动纳入。先看自身 README、入口 `*Plugin.java` 和 `META-INF/wiki-plugin.properties` |
| `mixin-agent/` | 启动前安装 Mixin：`src/main/java/cc/thonly/wikikernel/mixin/agent/WikiKernelMixinAgent.java`；打包接线在 `core/build.gradle`；与 core 共用 `common/plugin/PluginJarSelection.java`，同 ID 只选择最高版本 |
| `server/oss-server/` | 独立 OSS 服务，自己的 Spring Boot 应用和配置；与 `plugin/oss-extension/` 联动，先看 `server/oss-server/README.md` |
| `docs/` | Docusaurus 文档子模块；专题在 `content/`，构建命令在 `package.json`。父仓库 diff 只显示子模块状态/指针，内容需在子仓库审查 |
| `plugin/thonly-wiki-extensions/` | 站点活动、日历等定制功能的子模块；AI 审核入口 `ai/ActivityAiSessions.java`、`ThonlyAiApiController.java`，前端 `activity-ai.js`；活动问题先搜这里，避免放入通用 core |
| `plugin/kawaii-timeless/` | 独立皮肤子模块 |
| `plugin/citizen/` | 公民皮肤扩展；`CitizenPlugin` 注册 Skin、站点配色设置和 head 初始化，模板/字体/图标全部随插件分发。入口见自身 README |
| `client/` | 独立 Android 仓库，父仓库 `.gitignore` 排除；根 Gradle 在 Android SDK 环境变量或 `local.properties` 存在时纳入 `:client:app`。先看自身 README/构建配置 |
| `plugins/`、`build/dist/` | 构建产物，分别由 `installPlugins`、`dist` 生成；实际运行插件目录可由配置覆盖 |
| `data/`、`run/`、`LocalSettings.yaml` | 本地实例数据/配置。模板在 `LocalSettings.example.yaml`；定位配置时优先读模板、属性类和默认配置 |

子模块是否存在以 `.gitmodules` 和本机 checkout 为准；插件数量以 `settings.gradle` 实际发现结果为准，不依赖 README 中的静态数量。

## 按症状找入口

| 需求或症状 | 优先入口（除注明外均在 core Java） | 关联资源/测试线索 |
| --- | --- | --- |
| 词条查看、编辑、历史、差异、首页 | `controller/WikiPageController.java`、`service/impl/WikiPageServiceImpl.java` | `templates/wiki/`；`WikiPageControllerTest`、`WikiRedirectTest`、`SectionEditTest` |
| MediaWiki 配置页编辑引导与内容携带 | `service/MediaWikiEditMappings.java`、`config/NamespaceEditAdvice.java` | 显式配置页/消息键映射；`static/js/namespace-edit.js` 通过同标签页临时存储携带内容，目标页选择采用后仍走普通保存；`NamespaceEditTest` |
| 标题、命名空间、中文/英文特殊页、URL 前缀 | `web/WikiTitles.java`、`WikiNamespaces.java`、`WikiUrlRewriteFilter.java`；common `web/WikiUrls.java` | `config/UrlProperties.java`；`WikiTitleNormalizationTest`、`NamespaceAliasNormalizationTest`、`WikiUrlRewriteFilterTest` |
| Wikitext、模板展开、标签、魔术字 | `wikitext/WikitextRenderer.java`、`WikiTemplateResolver.java`、`RenderContextState.java` | common `extension/ParserTag.java`、`ParserFunction.java`；`wikitext/WikitextRendererTest`、`PluginExtensionRenderTest` |
| 可视化编辑、预览、Lua、TS 代码页 | `controller/VisualEditorApiController.java`、`PagePreviewApiController.java`；`wikitext/VisualEditorService.java`、`lua/`、`typescript/` | `VisualEditorApiTest`、`PagePreviewTest`、`LuaModuleTest`、`TypeScriptCompileTest` |
| 特殊页面或特殊页列表 | `special/*SpecialPage.java`、`service/impl/SpecialWikiPageServiceImpl.java`；common `extension/SpecialPage.java` | `templates/special/`；`controller/*Test.java` |
| 皮肤、全站 head、导航、favicon | `skin/SkinRegistry.java`、`SkinAdvice.java`、`config/PluginHeadAdvice.java`、`sidebar/SidebarService.java`、`controller/FaviconController.java` | `templates/fragments/head.html`、`templates/skins/`、`static/skins/`；`SkinSystemTest`、`SkinSiteAssetsTest`、`SiteNameSettingTest` |
| 页面 CSS/JS 与站点自定义样式 | `service/impl/WikiPageServiceImpl.java` 中 `getCSS`/`getJS`、`config/PageScriptAdvice.java`、`typescript/TypeScriptAssetService.java` | 还需检查 wiki 内保存的 `Wiki.css`、`WikiKernel:Common.css`、`WikiKernel:Wiki.js`、`WikiKernel:Common.js`、皮肤同名 css/js 页、页面子页 |
| 界面显示消息键、语言切换 | `i18n/PluginMessageSource.java`、`InterfaceMessageOverrides.java`、`config/WikiLocaleResolver.java` | core `messages*.properties`；插件 `i18n/messages*.properties`；`SystemMessagesDefaultsTest`、`SystemInterfacePagesTest` |
| 自有 JSON API、MediaWiki 兼容接口 | `controller/*ApiController.java`、`controller/ApiController.java`、`actionapi/ActionApiController.java` / `ActionApiService.java`、`restapi/RestApiController.java`、`controller/MediaWikiCompatController.java` | common `extension/ActionApiModule.java`；core `static/js/mediawiki.js`、`js-compat.js`；`docs/content/api/reference.md` |
| 权限、隐藏页、封禁、保护、登录会话 | `config/SecurityConfig.java`、`service/impl/AccessControlServiceImpl.java`、`PermissionServiceImpl.java`、`BlockServiceImpl.java`、`user/UserSession.java`、`auth/` | common `access/`、`service/AccessCheck.java`；`PageProtectionTest`、`PersistentLoginTest`、`PermissionServiceTest` |
| 第三方登录 | `auth/`；common `externalauth/`；`plugin/external-auth-*/` | `docs/content/administration/third-party-login.md`；对应插件 README |
| AI 管理、厂商配置、密钥、编辑提案 | `ai/AiConfigService.java`、`AiManagementApi.java`、`AiSecrets.java`、`CoreAiProviderFactory.java`；common `ai/`；`plugin/ai-agent/` | core 负责 AI 基础能力，插件负责对话/提案/确认提交；`AiManagementTest`、`OpenAiProviderHttpTest`、`AiAgentServiceTest` |
| 搜索、导入导出、离线包 | `search/SearchService.java`、`DatabaseSearchProvider.java`、`controller/TransferApiController.java`、`transfer/`、`offline/OfflineExportServiceImpl.java` | `PageSearchStoreTest`、`ExportImportTest`；导入写入与离线导出都需保留访问控制 |
| 通知、评论、审核、反滥用、验证码 | `plugin/echo/`、`comments/`、`moderation/`、`abuse-filter/`、`confirm-edit/`、`registration-quiz/` | 先看责任插件 README / `*Plugin.java` 的注册点；相关契约在 common `extension/`，core 接线在 `service/*HookService.java` |
| 保存后内容、分类、引用或搜索没更新 | `service/WikiPageChangedEvent.java`、`service/impl/PageCacheEventListener.java`、`PageIndexEventListener.java`、`PageCategoryEventListener.java`、`PageTemplateEventListener.java`、`PagePropertyEventListener.java` | `PageCacheInvalidationTest`、`PageIndexEventListenerTest`、`PageTemplateIndexTest`、`PagePropertyStoreTest` |
| 正文缓存、Redis、模板失效 | `service/impl/PageCacheServiceImpl.java`、`MemoryPageCacheBackend.java`、`RedisPageCacheBackend.java`、`PageBodyRendererImpl.java` | `config/PageCacheProperties.java`；`PageCacheTest`、`PageCacheRedisDownTest` |
| 数据库表、DDL、插件自有表 | common `data/`；`db/mapper/`、`db/ddl/MybatisPlusAutoDdl.java`、`DdlSchema.java`、`PluginSchemaDdl.java` | `DdlSchemaTest`、`DdlSchemaMetadataTest`、`PluginOwnedTableTest` |
| 文件上传、媒体、缩略图、OSS | `controller/FileApiController.java`、`FileController.java`、`service/impl/FileServiceImpl.java`、`ThumbnailServiceImpl.java`；`plugin/oss-extension/`、`media-viewer/`、`multi-upload/` | common `extension/FileEmbedRenderer.java`、`FileUrlResolver.java`；`ThumbnailServiceTest`、`MultiUploadTest` |
| 最近更改、日志分组、操作详情 | `special/RecentChangesSpecialPage.java`、`log/`、`service/impl/LogServiceImpl.java`、`RecentChangesStoreImpl.java` | `templates/special/recent-changes.html`、`recent-changes-log.html`、`static/css/base.css`；`RecentChangesTest`、`PluginRecentChangesTest` |
| 插件未启动、路由 404、资源或模板缺失、reload | `plugin/PluginManager.java`、`PluginSpringContextFactory.java`、`PluginWebRegistrar.java`、`PluginAssetController.java`、`config/PluginTemplateResolver.java` | 插件描述文件、SPI 文件、包扫描范围；`PluginRuntimeLoadTest`、`PluginDependencyResolutionTest` |
| 安装向导、功能开关、站点配置 | `setup/`、`startup/`、`config/*Properties.java`、`LocalSettingsEnvironmentPostProcessor.java`、`ConfigCatalog.java`、`ConfigSchemaGenerator.java`、`service/impl/SiteSettingsServiceImpl.java` | `core/src/main/resources/application.yaml`、`config-catalog.yaml`、`LocalSettings.example.yaml`；`SetupTest`、`ConfigCatalogConsistencyTest`、`PluginSettingsSectionTest` |
| 新闻嵌入与首页列表 | `plugin/news/.../NewsListTag.java` → `NewsPages.java` / `NewsApi.java` → `NewsService.java`；`static/plugins/news/news.js` | `NewsEmbeddingTest`、`NewsWorkflowTest`；核对 `data-news-limit`、请求的 `homepage`/`limit`、发布/到期时间和可读权限 |
| 私信、礼物、头像、用户页、移动端标签 | `plugin/social-profile/` 下 `web/`、`service/`、`hook/`、`parser/` | 插件 `templates/special/messages.html`、`gifts.html`、`static/plugins/social-profile/`；`SocialProfileSpecialPagesTest`、`SocialProfileApiTest` |

表中资源路径默认在责任模块的 `src/main/resources/` 下，测试类在该模块 `src/test/java/` 下；用文件名搜索即可定位，不必记完整包路径。

## 关键调用链

- 页面正文：`WikiPageController` → 正文缓存（未命中时）→ `PageBodyRendererImpl` → `WikitextRenderer.createContext/renderWithMeta` → 按顺序执行 `PageRenderHook.afterRender` → `PageBody`。展示阶段再结合皮肤、`PageDisplayHook` 和 head 注入；修改解析器不能只验证独立字符串输出。
- 页面写入：网页/API/插件写入入口 → 相应 guard 和页面服务 → 页面与修订记录 → `WikiPageChangedEvent` → 缓存、索引、分类、模板关系和页面属性监听器。注意 `EditSubmitter` 与 `PageWriter` 的 guard 语义不同，见开发约定。
- 插件启动：目录中的 jar → 描述文件/依赖检查 → 类加载器与子 Spring 容器 → 插件表结构准备/路由接线 → `onStart` 注册扩展。具体时序查 `PluginManager`，涉及 Mixin 时还需看启动前 Agent。

## 已有专题文档

按需读取 `docs/content/` 下的：`development/plugin-development.md`、`development/extensions.md`、`development/skins.md`、`development/mixin.md`、`administration/configuration-reference.md`、`administration/third-party-login.md`、`api/reference.md`、`guides/wikitext.md`、`guides/features.md`。子模块未检出时，以本页锚点和当前源码继续工作。

站点管理入口：`special/AccessControlSpecialPage.java`（保留「权限配置」地址，别名「站点管理」），模板 `templates/special/management/` 按 site/login/plugins/cache/access 分区读取；`SiteSettingsApiController` 用 `settings-section` 标记处理未勾选项。页面、规则 API、Redis 连接测试均限定行政员；Redis 测试入口为 `RedisConnectionTestController`。
