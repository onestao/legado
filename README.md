# Legado

[中文](README.md) · [English](English.md)

<p align="center"><img width="125" height="125" src="docs/archive_icon.svg" alt="Legado"></p>

本项目基于 [gedoor/legado](https://github.com/gedoor/legado) → [Luoyacheng/legado](https://github.com/Luoyacheng/legado) → [Rimchars/legado](https://github.com/Rimchars/legado)（阅读 Archive）继续开发，重点强化了 **TTS 插件生态（API v2.0.0，`minSdk 24` / Android 7.0+）**、**P5 紧凑朗读与音源管理 UI**、**MultiTTS 语音包与通用 HTTP 服务归组**、**M3E 液态玻璃悬浮朗读胶囊与多角色 AI 朗读**、**可撤销的角色知识库/关系网/音色评测工作流**，以及可选的 **AI 免费联网搜索**，同时完整保留了正文与 EPUB 双渲染、页面模板、高亮规则、素材库、主题与定时任务等基础能力。

应用不内置书籍内容或书源。你可以自行添加书源，也可以导入本地 TXT、EPUB 书籍。

**NO CLAUDE** · [AI 使用声明](AI-USAGE.md)（项目仍遵循 GPLv3）。

## 本分支核心特性

### 1. 双正式版包名选择（共存版 & 覆盖原版包名版）
- **独立共存版（默认）**：包名 `io.legado.app.tts`（Release 资产名 `legado-arm64-v8a_app_<ver>_<code>.apk`），可与上游 `gedoor/legado` / 阅读 Archive 在同一台设备上并存安装。
- **原版包名版**：包名 `io.legado.app.release`（Release 资产名 `legado-arm64-v8a_app_<ver>_<code>_release-id.apk`），与上游 `gedoor/legado` 包名一致；使用本仓固定签名，若设备已安装不同签名的原版，请先备份数据并卸载旧包后再安装。
- **Debug 测试包**：包名 `io.legado.app.tts.test`。若需从旧版或其他包名迁移数据，请先在旧版导出备份再导入新版。

### 2. 开源同进程 TTS 插件体系（API v2.0.0）
- 提供零第三方依赖的标准接口模块 [`:modules:tts-plugin-api`](modules/tts-plugin-api)，开发者可独立构建开源或闭源的伴生插件 APK。
- 伴生插件**无需桌面图标、无需后台拉起外部进程**，由宿主通过 `PathClassLoader` 同进程加载 DEX 与原生 `.so`。
- **v2.0.0 核心能力**（`API_VERSION = 2`、`API_MINOR_VERSION = 0`，宿主与插件统一要求 `minSdk = 24` / Android 7.0+）：
  - **移除旧版兼容桥**：不再保留 `minSdk 21` 的 D8 `$-CC` 二进制兼容桥，旧 v1 插件会被标记为 `API_INCOMPATIBLE`，请升级至 v2.0.0 插件。
  - **原生插件配置页 SPI**：新增 `TtsCustomConfigActivityProvider` / `ACTION_TTS_PLUGIN_CONFIG`，支持插件内提供原生 WebView 登录、扫码登录、Cookie 池管理、本地参考音频选择等配置界面，无需再内置 WebUI 服务。
  - **宿主网络桥与升级修复**：提供 HTTP（多值响应头、重定向与响应体上限控制）与 WebSocket 桥；WebSocket 桥已隔离应用/网络拦截器链与 Cronet，修复 OkHttp 5.3.2 下的 `HTTP 101` 升级问题。
  - **增量流式合成**：支持编码流低延迟边收边播与 Raw PCM16 Mono 自动封装 WAV。
  - **富类型配置与热更新**：支持 `TEXT` / `SECRET` / `MULTILINE` / `NUMBER` / `BOOLEAN` / `SELECT` 控件，保存即回调 `onConfigChanged`。
  - **健康诊断与动态音色**：管理页一键测试连通性/模型就绪状态、一键刷新音色目录并保留用户调音；支持插件多实例管理及发音人多标签展示与筛选。
  - **安全与生命周期**：新插件默认停用，首次启用锁定签名证书 SHA-256（变更即标记 `CERT_MISMATCH` 拒绝加载）；支持单插件内子引擎独立开关、应用安装/更新/卸载热感知、作用域取消与可重试异常有界重试。
- 官方伴生插件（v2.0.0，含主插件、LLM/MiMo 插件、离线引擎插件、独立豆包插件）：[onestao/legado-plugin](https://github.com/onestao/legado-plugin/releases)。
- 外部开发者请直接查阅 **[TTS 插件开发与接入指南（API v2.0.0）](docs/tts-plugin-api.md)**。

### 3. MultiTTS 语音包、紧凑 TTS UI 与朗读引擎管理
- 内置安全子集 YAML 解析器，批量导入 MultiTTS 在线/离线 `.zip` 语音包（剥离 Java 类标签、Zip Slip 防护、解压上限与原子目录替换）；也支持插件注册自定义 `TtsVoicePackImporter`。
- **「我的 → 内容与规则 → 朗读引擎管理」**直达引擎管理，无需先打开书籍或启动朗读服务，也不改变当前默认引擎；提供紧凑原生 P5 音源与插件管理布局。
- **HTTP 音源管理与通用服务归组**：提供可视化免 JSON HTTP TTS 网关配置、低延迟流式试听、行内直接试听/停止、记录检测结果与失败原因、手动移入「失效归档」并支持复测恢复、多选批量移入自定义引擎分组。
- **发言人与调音**：
  - 「添加发言人」采用**引擎 → 发言人**两级纵向选择，支持跨引擎累计多选、多实例插件管理及多标签筛选；
  - 发言人管理首页支持**整组折叠/展开**、全部折叠/展开与状态持久化；
  - 支持单音色语速/音调/音量微调，以及播放中快捷语速校正（`0.50×–2.00×`，「音色覆盖 → 引擎默认 → 1.00×」继承，不破坏全局语速）。

### 4. M3E 液态玻璃悬浮朗读胶囊与多角色 AI 朗读
- 提供阅读页/跨应用 M3E 液态玻璃悬浮朗读胶囊、双样式预览配置（浅/深双主题原生 UI 适配与局部玻璃效果）。
- 多角色 AI 朗读支持角色识别明细、**常驻「重新识别本章」**（原子替换、失败保留旧结果与手动修正）、自动配音、按发言人选择情绪/风格及响度均衡。

### 5. 可撤销的角色知识库、关系网与音色评测适配
- 支持 **XLSX（多工作表）、CSV/TSV、JSON、YAML、TXT/Markdown 及文本粘贴**多格式导入角色资料、关系网与外部音色评测，支持 AI 辅助字段映射与可选「附加要求」。
- 关系网支持「AI 完善」（区分正文与联网证据、生成待确认草案而非直接改库）。
- 音色评测支持本机音色身份匹配、相似音色替代推荐与按资料推荐分组。
- **完整撤销与备份**：导入、关联、批量分组与重配音均持久化记录批次变更前后快照，跨重启可撤销并做手工修改冲突保护；数据已完整接入现有本地/WebDAV 等备份还原体系。

### 6. AI 免费联网搜索（可选，默认关闭）
- 面向 AI 聊天与阅读页主动提问，默认关闭；仅发送公开搜索词，不自动发送书籍正文或凭据。
- 支持 Parallel、AnySearch、Keenable 等匿名 MCP/REST 及多种实验性引擎，保留原有 Tavily Key 与自定义 MCP 配置。详见 [免费联网搜索说明](docs/ai-free-search.md)。

### 7. 阅读、排版与基础能力（继承自上游）
- 书源与本地 TXT/EPUB 阅读、原生与 EPUB 正文双渲染、书架分组与标签、沉浸详情页。
- 页面模板（含内置主题与独立 EPUB 加载模板）、本地 `.red` 高亮规则、共用图片字体素材库。
- 日夜主题、自定义排版、定时任务、DoH/DNS 分流与测速、WebDAV/对象存储备份与容器管理。

## 功能总览

| 方向 | 主要能力 |
| --- | --- |
| TTS 插件与语音包 | 同进程伴生插件（API v2.0.0，`minSdk 24`）、原生配置页 SPI、隔离 WebSocket 桥、HTTP/流式合成、多实例与多标签管理、MultiTTS `.zip` 导入、签名信任锁定 |
| 朗读与引擎管理 | 紧凑 P5 UI、「我的」直达引擎管理、可视化 HTTP 网关与通用服务归组、直接试听与失效归档、自定义引擎分组、两级选音色、分组整组折叠、M3E 液态玻璃悬浮胶囊、快捷语速校正 |
| 角色知识库与配音 | 多格式角色/关系/音色评测导入、AI 关系草案、AI 重新识别本章、跨重启批次撤销、接入既有备份还原 |
| 阅读与排版 | 书源与本地书籍、原生与 EPUB 双渲染、翻页动画、阅读样式、书签与进度、横排与竖排模板 |
| 高亮与素材 | 本地 `.red` 规则、图案高亮、共用图片字体库、日夜主题、高级标题、页眉页脚与气泡 |
| AI 与联网 | 可配置 AI 服务、书源搜索/读章/记录工具、可选免费联网搜索、Tavily 与自定义 MCP |
| 自动化与网络 | 定时任务、缓存、本地/WebDAV/对象存储备份、DNS/DoH 分流与测速 |

[查看基础阅读功能及模式差异](docs/features.md)

## 下载、构建与插件 API

- **本仓库 Releases**：[github.com/onestao/legado/releases](https://github.com/onestao/legado/releases)（正式版更新仅使用此仓库并校验包名/签名/摘要；每次 `Private Armv8 Release` 同时产出 `io.legado.app.tts` 与 `io.legado.app.release` 两个 arm64-v8a APK 并附上 `tts-plugin-api.md`；插件 API 文件不是安装包，测试包不自动安装正式 APK）
- **测试 APK（GitHub Actions）**：[github.com/onestao/legado/actions](https://github.com/onestao/legado/actions)（`main` / `test/tts-ui-p5` 分支支持构建并产出 `legado-debug-apk-arm64-v8a`，包名 `io.legado.app.tts.test`）
- **TTS 插件 API v2.0.0（供插件工程 `compileOnly` 依赖）**：[tts-plugin-api-v2.0.0](https://github.com/onestao/legado/releases/tag/tts-plugin-api-v2.0.0)（包含 `tts-plugin-api-2.0.0.jar`、`.aar`、`-sources.jar`、`.pom` 与 `SHA256SUMS.txt`）
- **官方伴生 TTS 插件（v2.0.0）**：[github.com/onestao/legado-plugin/releases](https://github.com/onestao/legado-plugin/releases)

## 开发者接入与使用文档

- **[TTS 插件开发与接入指南（API v2.0.0）](docs/tts-plugin-api.md)** — `compileOnly` 引入 `tts-plugin-api-2.0.0.jar` 或 Maven `io.legado.tts:tts-plugin-api:2.0.0`，即可独立开发开源/闭源伴生插件 APK。
- [免费联网搜索（开发验证）](docs/ai-free-search.md)
- [Web 与 Content Provider API](api.md)
- [基础功能与模式差异](docs/features.md)
- [页面模板：应用、分享与编写](docs/reader-templates.md)
- [网络与 DNS](docs/doh-network.md)
- [高级标题等视觉资源包](docs/visual-resource-packages.md)
- [段落规则和气泡包导入](docs/online-package-import.md)
- [更新日志](CHANGELOG.md) · [上游帮助文档](https://www.yuque.com/legado/wiki)

> 历史版本说明见 [第十五版更新文案](docs/releases/2026-09-24-v15.md)、[2026 年 7 月更新记录](docs/changelog/2026-07.md) 与 [上游历史日志](docs/changelog/upstream-2022.md)。

## 开源与致谢

感谢 [gedoor/legado](https://github.com/gedoor/legado)、[Luoyacheng/legado](https://github.com/Luoyacheng/legado)、[Rimchars/legado](https://github.com/Rimchars/legado)（阅读 Archive）及上游贡献者。定时任务功能感谢明月的贡献与支持。

项目使用了 Rhino、Jsoup、OkHttp、Glide、Miuix、Paged.js 等开源组件；各组件保留各自许可。项目许可见 [LICENSE](LICENSE)，应用内使用的组件说明见 [开源许可](app/src/main/assets/LICENSE.md)。
