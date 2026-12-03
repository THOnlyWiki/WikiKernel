# 验证与运行

命令在仓库根的 PowerShell 执行；需要 Java 21 或兼容 toolchain。使用仓库 Gradle Wrapper。下列是按任务选择的命令，不要求每次全部运行。

## 按改动范围选择

| 改动 | 建议验证 |
| --- | --- |
| 纯 skill / 导航文档 | skill 结构、引用路径、实际文件名与 `git diff --check` |
| 解析器/纯逻辑 | 同模块最接近的单元测试；新增有意义的行为断言 |
| Controller、模板、权限、持久化、配置 | 对应 core Spring/MockMvc 测试；跨入口行为检查网页与 API 路径 |
| 插件内部逻辑 | `:plugin:<id>:test`；模板/静态资源改动还需检查打包内容或实际渲染 |
| 插件 Bean、SPI、描述文件、加载与卸载 | 先 `installPlugins`，再独立执行 `PluginRuntimeLoadTest`，确认没有跳过 |
| common SPI 或模块依赖 | 受影响模块测试及 `checkPluginDependencies`；影响范围大时完整 build |
| 交付可运行发行包 | `dist`，检查 `build/dist/`，说明与运行实例的关系 |
| 完整代码变更的合入检查 | README 要求 `build` 和 `checkPluginDependencies`；CI 还执行 `dist` |

```powershell
# 例：正文解析与插件扩展接线
.\gradlew.bat :core:test --tests '*WikitextRendererTest' --tests '*PluginExtensionRenderTest' --console=plain

# 例：最近更改或共享 head
.\gradlew.bat :core:test --tests '*RecentChangesTest' --tests '*SiteNameSettingTest' --console=plain

# 例：目标插件
.\gradlew.bat :plugin:news:test --console=plain
.\gradlew.bat :plugin:social-profile:test --console=plain

# 模块依赖方向
.\gradlew.bat checkPluginDependencies --console=plain

# 完整代码合入检查与发行包（按需要选用）
.\gradlew.bat build checkPluginDependencies --console=plain
.\gradlew.bat dist --console=plain

# 工作区差异
git diff --check
```

不确定测试名时先用 `rg --files core/src/test plugin/<id>/src/test` 定位，避免无匹配 selector 被当作验证完成。测试报告在各模块 `build/reports/tests/test/` 和 `build/test-results/test/`。

## 测试环境的非显然约束

- 根 `build.gradle` 为 Test 固定中文 locale、默认 URL 前缀，并把 working directory 放到模块的 `build/test-working-dir`，防止误读仓库根 `LocalSettings.yaml`。不要为修测试而改真实实例配置。
- `core/src/test/resources/application.properties` 关闭安装向导；安装流程测试自行覆盖。core 集成测试常用 `@SpringBootTest(properties = "wikikernel.database.file=:memory:")` 和 Boot 4 的 `@AutoConfigureMockMvc`，复制最近的同类测试设置。
- core 测试的模板和插件目录通过 `wk.templates.dir`、`wk.plugins.dir` 等系统属性提供；手工 IDE 运行与 Wrapper 运行目录可能不同。
- `PluginRuntimeLoadTest` 使用根 `plugins/` 的真实 jar，没有 jar 时会跳过；先构建插件再验证，不能把 skipped 当通过。为了避免 Gradle 的跨任务排序或 up-to-date 结果掩盖装载验证，分两次调用：

```powershell
.\gradlew.bat installPlugins --console=plain
.\gradlew.bat :core:test --tests '*PluginRuntimeLoadTest' --rerun-tasks --console=plain
```

该测试会临时移动一个源插件 jar 后恢复，以验证 reload 和 Windows 文件锁。使用无人共享的开发产物目录；已有本地服务使用该目录时先确认实际影响，不在生产插件目录上执行。它还断言一组内置插件存在，只有局部插件的裁剪 checkout 需另选装载验证。

## 构建、运行与浏览器验证

- `:core:bootJar` 构建 core 启动 jar，嵌入 `:mixin-agent:agentJar`；`installPlugins` 构建并收集插件到根 `plugins/`，排除 `*-demo-*`。
- `dist` 将启动器、插件、脚本、示例配置同步到 `build/dist/`。输出目录是 Sync 产物，不在里面存放需要保留的手工文件。
- 实例运行涉及工作目录及其配置/数据；启动前先核对任务需要的实例。测试启动不应无意指向当前真实数据。`run.bat` 默认传入 `--server.port=18080`；直接运行 jar 或 bootRun 时需核对 `server.port`，不能假定也监听 18080。
- 本地开发可用 `:core:bootRun`（构建脚本提供 Agent）；Mixin 的启动期限制见专题文档。发行启动时从发行目录运行，确保工作目录一致：

```powershell
Push-Location build/dist
try { java -jar wikikernel-server.jar --server.port=18080 } finally { Pop-Location }
```

- 没有 `LocalSettings.yaml` 时可能进入 `/init`；运行包不会自动复制本机真实配置。启动/热重载只在本次任务需要且针对预期实例时执行。
- MockMvc 可以证明服务端状态与输出，不能证明移动端布局、Safari 图标缓存或浏览器脚本行为。涉及这些症状时检查实际 DOM、资源/接口请求和浏览器；报告时区分已验证与未覆盖部分。

## 文档与其他模块

- `docs/` 是独立 Docusaurus 子模块。按修改需要，在 docs 目录执行 `npm run check:links`、`npm run typecheck`、`npm run build`；依赖以其 `package.json` / lockfile 为准。
- OSS 服务可用 `:server:oss-server:test` / `:server:oss-server:bootJar`，具体运行参数见模块 README。
- Android 是否进入根 Gradle 由 `settings.gradle` 判断；客户端任务优先遵循 `client/README.md` 和自身 Gradle 配置，不将缺 Android SDK 误判为服务端代码问题。
