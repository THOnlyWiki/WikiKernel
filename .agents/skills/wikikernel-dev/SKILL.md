---
name: wikikernel-dev
description: WikiKernel 项目协作入口，用于本仓库的功能开发、缺陷定位、重构、代码审查和构建验证。提供 core/common/plugin 代码导航、插件 SPI 与运行时装配规则、页面与 Wikitext 调用链、模板和本地化约定，以及按改动范围选择的验证命令。处理独立 Android 客户端、OSS 服务或文档子仓库时先定位对应边界，再遵循其自身约定。
---

# WikiKernel 项目协作

先定位责任模块与调用链，再阅读相关实现和测试。目标是减少重复摸索；这份导航不替代当前源码，也不要求每次通读全部参考资料。

## 开始工作

1. 以包含 `settings.gradle`、`core/`、`common/`、`plugin/` 的目录为仓库根；下文源码路径均相对此处，避免绑定某台机器的盘符。
2. 查看 `git status --short` 和适用的 `AGENTS.md`。`docs`、部分插件是子模块，`client` 是独立仓库，进入后需看其自身状态。
3. 用下面的任务路由挑选参考资料，再打开其中列出的入口、实际调用方和最接近的测试。已有明确文件或类名时直接定位，不重复扫描全仓库。

| 任务 | 优先阅读 |
| --- | --- |
| 不知道入口；页面、API、权限、编辑、缓存、文件、登录问题 | [代码地图](references/code-map.md) 中对应行与调用链 |
| 新增/修改插件、共享接口、数据库字段、模板、语言、前端资源 | [开发约定](references/development.md) 中相关小节，并按代码地图定位实现 |
| 选择测试、打包、运行时装载验证、构建失败 | [验证指南](references/validation.md) |
| 文档、皮肤、Mixin、Android、独立 OSS 服务 | 先看代码地图中的独立边界，再读对应模块 README 或专题文档 |

## 必须保留的项目边界

- Java 21、Spring Boot 4、Gradle Groovy DSL；版本以根 `build.gradle` 和 `gradle.properties` 为准。JSON 使用 Jackson 3（`tools.jackson.*`），沿用现有导入。
- `common` 保存 SPI、共享模型和平台服务接口，不依赖其他项目模块；`core` 和 `plugin/*` 分别依赖 `common`。不增加 `core → plugin`、`plugin → core` 或插件间的 Gradle 项目依赖。
- 插件通过 `PluginContext.register(...)` 发布扩展，由 `PluginManager.extensions(...)` 聚合；需要内核能力时注入 `common.service` 接口。描述文件的运行时依赖与 Gradle 编译依赖是两回事。
- 页面修改要保留权限、修订、事务、钩子以及 `WikiPageChangedEvent` 带动的缓存和索引更新；先找现有服务入口，避免直接写 mapper 绕过流程。
- UI 文案跟随所属模块的消息资源；复用标题、URL、权限、时间和 HTML 清洗工具。跨页缺陷优先查看共享模板、皮肤和钩子。

## 定位与收尾

- 按症状连接「入口请求 → 服务/扩展 → 数据或渲染 → 模板/静态资源 → 测试」。线上列表为空或页面看似没变化时，核对实际 HTML、请求参数、API 结果、访问身份、功能开关与数据可见条件。
- 只在责任模块内搜索；路径失效时用 `rg --files <模块>` 找重命名后的文件。参考资料中的类名是定位锚点，当前源码和构建配置优先。
- 按 [验证指南](references/validation.md) 选择检查，说明结果及覆盖范围。涉及模块边界时运行 `checkPluginDependencies`；纯 skill/文档修改做结构、链接和差异检查即可。
- 若本次任务改变了模块职责、入口、关键调用链或构建方式，同步修正对应导航条目；不要把一次调试记录、线上数据或全部文件清单堆入 skill。
