# 开发约定与常见陷阱

路径相对仓库根；只读与任务有关的小节。此处保留会影响实现选择的约定，完整 SPI 签名以 `common/src/main/java/cc/thonly/wikikernel/common/` 当前源码为准。

## 插件装配与扩展选择

- 生命周期是 common 根包下 `plugin/WikiPlugin.java` 的 `onStart` / `onStop`；配置、数据目录和扩展注册通过 `PluginContext`。各插件扩展由 core 的 `PluginManager` 聚合。
- 新插件至少检查 `build.gradle`、入口类、`src/main/resources/META-INF/wiki-plugin.properties` 和 `META-INF/services/cc.thonly.wikikernel.common.plugin.WikiPlugin`。若描述文件含 `${pluginName}` 等占位，沿用相邻插件的 `processResources` 展开规则。
- Spring 和 core 已提供的库使用 `compileOnly`，测试按需补 `testImplementation`；`common` 的 compileOnly/implementation 用法跟随所在模块。不把 common、Spring 或 core 实现复制进插件 jar。
- 入口类所在包及子包才在插件子容器扫描范围内。被 Controller / SpecialPage 依赖的服务应注册为 Bean；仅在 `onStart` 中手工 `new`，可能导致真实装载时依赖缺失。
- 子容器可以使用父容器的服务，但代码层通过 common 契约；它不执行完整 Boot 自动配置，`@Transactional`、`@Async`、`@Scheduled` 等按模块需要显式启用。
- `plugin.requires`、`requiresCore`、`clientRequires` 声明运行时关系，不构成添加插件间 Gradle 依赖的理由。AOP 与 Mixin 改动另读 `docs/content/development/mixin.md` 及相关接线。
- 包结构沿用现有模块；按插件开发文档，入口留在根包，main 类达到 6 个时按 `hook`、`web`、`service`、`model` 等职责分包。显式 import，避免新增通配符导入。

| 想扩展什么 | common 中的接口 |
| --- | --- |
| 标签、解析器函数、魔术字、行为开关 | `extension/ParserTag`、`ParserFunction`、`MagicWord`、`BehaviorSwitch` |
| 正文渲染后处理、整页/局部展示、head | `extension/PageRenderHook`、`PageDisplayHook`、`HtmlHeadProvider` |
| 特殊页面、皮肤 | `extension/SpecialPage`、`Skin` |
| 编辑、动作、注册前检查 | `extension/EditGuard`、`ActionGuard`、`RegistrationGuard` |
| 站点设置、个人偏好、安装向导 | `extension/SiteSettingsSection`、`PreferenceSection`、`SetupStep` |
| 操作日志、最近更改活动 | `extension/LogType`、`ActivityProvider` |
| 翻译、文件显示、OAuth | `extension/MessageBundle`、`FileEmbedRenderer`；`externalauth/ExternalAuthProvider` |
| 需要读写页面、文件、用户、配置 | `service/WikiPageStore`、`EditSubmitter`、`PageWriter`、`FileStore`、`FileWriter`、`CurrentUser`、`AccessCheck`、`SiteConfig` |

`PluginContext.lookup(...)` 只查询当前插件自己的扩展，不要当作跨插件聚合接口。

同一插件 ID 的多个 jar 按描述文件 `plugin.version` 选择最高版本，版本逐数字段比较，正式版高于同号预发布版；同版按文件名稳定选择。源文件保留，旧版不启动。core 与 Mixin 启动器共用 `PluginJarSelection`（启动器直接编译这份仅依赖 JDK 的源码）；普通插件在 reload 时可以升级，并按依赖顺序重启相关插件。已启用的 Mixin 插件及其依赖更新需要重启应用。最新版不满足 core 或依赖要求时会报告未启动原因，不回退加载旧版。

## 数据与写操作

- 页面模型/修订在 common `data/`，mapper 和业务实现在 core `db/mapper/` 与 `service/impl/`。页面保存除持久化外还会触发索引、缓存与引用关系更新，直接写表容易漏掉这些副作用。
- 面向用户的插件编辑优先考虑 `EditSubmitter`，它走完整编辑检查。`PageWriter` 可直接保存页面，不能假定它执行同样的网页表单/guard 流程；选用前查看接口契约和调用场景。
- 插件轻量数据用 `KvStore`；插件自有表可用 `PluginDatabase`，在 `WikiPlugin.schemaEntities()` 返回 MyBatis-Plus 实体，由 `PluginSchemaDdl` 在启动前建表/补列。多步写入沿用现有事务接口。
- DDL 基于实体元数据，涉及表字段时同时检查 `DdlSchema`、已有库兼容、默认值和对应测试，不仅验证全新数据库。
- 页面缓存有内存与 Redis 后端，模板变化还会影响引用页；涉及渲染属性、分类或模板展开时检查相关事件监听器。
- 权限使用 `AccessCheck` 或 core 对应服务；页面标题和 URL 使用 `WikiTitles`、`WikiNamespaces`、`WikiUrls`。时间展示复用 `TimeDisplay`，不要在新 UI 中自行固定时区。

## 页面、前端与皮肤

- core 模板：`core/src/main/resources/templates/`；资源：`static/css/`、`static/js/`、`static/skins/`。插件模板在自身 `templates/`，资源在 `static/plugins/<id>/`，通过 `/plugins/<id>/...` 暴露。
- 项目 UI 以 Thymeleaf + CSS/JS 为主；不要为小修改引入前端构建链。已有 `.d.ts` 描述的公共 JS 契约变化时同步声明；`mw` 兼容层还需检查 `mediawiki.js` / `js-compat.js`。
- 共享 head 位于 `core/src/main/resources/templates/fragments/head.html`；页面差异还可能来自插件 head、皮肤 layout、页面 CSS/JS 或数据库保存的站点样式。
- 皮肤选择检查 `SkinRegistry.active`：URL 的 `useskin`、用户偏好、站点默认与 fallback；应核对当前请求实际生效的皮肤，而非只看默认配置。
- 模板消息表达式放在 Thymeleaf 属性中：例如 `th:data-label="#{messages.colTime}"`。普通 `data-label="#{...}"` 会把表达式原样交给浏览器。排查类似问题时检查同模块的关联视图。
- Wikitext 标签可能只输出占位 HTML，由 JS 请求数据。排查顺序可用「标签输出 → data 属性 → 资源是否注入 → 浏览器请求 → API 返回 → 数据可见条件」。例如新闻 API 的空数组需检查发布快照、发布时间、首页到期窗口、功能开关与访问权限。
- 最近更改的折叠日志要保留条数、最近执行者、目标与操作详情，展开显示每条记录；同类型记录交错出现时仍应按稳定的日期/类型键聚合。相关契约在 `RecentChangesTest`。
- HTML/脚本输出沿用项目清洗与转义规则：`wikitext/HtmlSanitizer`、`CssSanitizer`、`web/SvgSanitizer` 等；不要因处理模板显示问题绕开它们。

## 本地化

- core 文案：`core/src/main/resources/messages*.properties`；插件文案：各自 `src/main/resources/i18n/messages*.properties`，不要写到 core。
- 默认简体中文，现有语言还包括英文、日文、繁体台湾和香港；新增/修改键时检查所属模块已有语言文件，至少保持中英文键对齐。
- properties 用 UTF-8 无 BOM；按 properties 规则处理分隔符和反斜杠。模板用 `#{key}`，Java 侧复用消息接口；缺翻译显示 key，不添加硬编码中文兜底掩盖问题。
- 插件消息包通常继承 `ResourceMessageBundle` 并注册为 `MessageBundle`；插件展示名/描述键为 `plugin.<id>.name`、`plugin.<id>.description`。
- 界面文字也可能被 wiki 系统消息页覆盖，资源键存在却显示不同内容时查 `InterfaceMessageOverrides` 和 `SystemInterfaceService`。

## 配置、子仓库与运行环境

- 默认值先查 `core/src/main/resources/application.yaml`、`config/*Properties.java`、`LocalSettings.example.yaml`；站点设置还涉及数据库中的 `SiteConfig`，不要假定 YAML 是唯一来源。
- 新增 core 配置字段时检查 `core/src/main/resources/config-catalog.yaml`、配置元数据与 `static/schemas/wikikernel-config-schema.json`；使用 `ConfigSchemaGenerator` 的现有入口更新生成内容，并运行 `ConfigCatalogConsistencyTest`。Schema 要保留 LF（`.gitattributes` 指定），测试会逐字节比较。
- 进入 docs 或插件子模块后，分别查看其 `git status` / diff；`client/` 由自身仓库管理。不要把生成资源或父仓库中的子模块状态当作源码修改已经提交。
- 插件装载问题同时检查实际配置目录、jar 是否更新、描述文件开关/依赖、子容器错误和动态路由。源码目录 `plugin/` 与装载目录 `plugins/` 不同，发行目录构建也不代表运行进程已加载新 jar。
