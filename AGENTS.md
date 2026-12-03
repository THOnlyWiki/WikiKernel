# WikiKernel 协作入口

本仓库的主要项目 skill 是 [wikikernel-dev](.agents/skills/wikikernel-dev/SKILL.md)。

处理 WikiKernel 的开发、排错、重构或审查时，先读该 skill，再按任务读取需要的参考资料。用户已明确指定文件时，直接定位相关条目和代码，避免全仓库重复探索。

- [代码地图](.agents/skills/wikikernel-dev/references/code-map.md)：模块职责、请求与渲染链、常见问题入口。
- [开发约定](.agents/skills/wikikernel-dev/references/development.md)：插件装配、平台服务、数据库、模板、本地化与资源。
- [验证指南](.agents/skills/wikikernel-dev/references/validation.md)：定向测试、插件装载、打包与测试环境约束。

路径均以当前 checkout 为准。进入子模块或独立仓库后，继续遵循该处适用的协作说明。

## 版本迭代

- 已获项目维护者授权：根据完成的更新自行迭代版本号，无需逐次询问。修复和小幅调整递增补丁版本，兼容的新功能递增次版本，不兼容变更递增主版本。
- 按实际影响范围升级 core 或相关插件；插件使用各自的 `gradle.properties` 中的 `pluginVersion`，不因其他模块更新而统一升级。
- 保持构建版本、jar 文件名和插件描述文件的 `plugin.version` 一致；core 同步根构建默认版本、`WikiKernelInfo.VERSION` 和启动脚本中的备用 jar 路径。
- 交付时说明本次版本变化和验证结果。版本号递增不代表已经部署、发布或提交。
