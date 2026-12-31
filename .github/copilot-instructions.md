# GitHub Copilot — ATAK 卫星追踪插件

- 本仓库是 ATAK-CIV 5.6.0 独立插件，包名/插件 ID：`com.atakmap.plugins.sattracker`。
- 详见 `README.md` 与 `RELEASE-*.md`。
- **禁止在源码、资源、文档、注释、测试数据、Commit 信息中出现任何真实呼号**（中国呼号格式 `B[A-Z][0-9][A-Z]{3}`，含带 SSID 后缀的写法）。
- 示例/测试只允许使用 `N0ABC`、`N0XYZ` 等虚构呼号；第三方 TLE 服务地址保持为可配置常量，不要新增人名/呼号域名。
- 构建前 Gradle 任务 `checkNoRealCallsigns` 会扫描源码/文档并在命中时让 `preBuild` 失败；打包脚本 `tools/package-tpp.ps1` 也会在生成 TPP 源码包前做同样检查。
