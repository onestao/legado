# Legado

[English](English.md) · [中文](README.md)

<p align="center"><img width="125" height="125" src="docs/archive_icon.svg" alt="Legado"></p>

This fork builds on [gedoor/legado](https://github.com/gedoor/legado) → [Luoyacheng/legado](https://github.com/Luoyacheng/legado) → [Rimchars/legado](https://github.com/Rimchars/legado) (Reading Archive), focusing on an open **in-process TTS plugin ecosystem (API v2.0.0, `minSdk 24` / Android 7.0+)**, **compact P5 TTS & engine management UI**, **MultiTTS voice packs & visual HTTP service grouping**, **M3E liquid glass floating capsule & multi-role AI narration**, **reversible role/relation/voice knowledge import workflows**, and optional **free AI web search**, while retaining native & EPUB dual rendering, page templates, highlight rules, asset library, themes, and scheduled tasks.

The app does not include books or book sources. Add your own sources or import local TXT and EPUB files.

**NO CLAUDE** · [AI Usage Notice](AI-USAGE.md) (the project remains GPLv3-licensed).

## Highlights

- **Dual release package IDs**:
  - `io.legado.app.tts` (default, asset `legado-arm64-v8a_app_<ver>_<code>.apk`) installs side-by-side with upstream `gedoor/legado` / Reading Archive.
  - `io.legado.app.release` (asset `legado-arm64-v8a_app_<ver>_<code>_release-id.apk`) matches upstream `gedoor/legado`'s package ID with this fork's fixed signing key (back up data and uninstall differently signed builds first).
  - `io.legado.app.tts.test` is the debug test package.
- **Open in-process TTS plugin system (API v2.0.0, `minSdk 24` / Android 7.0+)**: Zero-dependency [`:modules:tts-plugin-api`](modules/tts-plugin-api) SPI loaded in-process via `PathClassLoader` (no launcher icon, no separate background service). `API_VERSION = 2`, `API_MINOR_VERSION = 0` drops the legacy `minSdk 21` `$-CC` compat bridge, adds `TtsCustomConfigActivityProvider` / `ACTION_TTS_PLUGIN_CONFIG` for native plugin config UIs (WebView/QR login, Cookie pool, local reference audio picker), isolates the host WebSocket bridge from OkHttp/Cronet interceptors (fixing HTTP 101 upgrades on OkHttp 5.3.2), and keeps HTTP (multi-value headers), incremental streaming, rich typed config forms, live config callbacks, health diagnostics, dynamic speaker refresh, multi-instance & multi-tag management, SHA-256 certificate pinning, per-engine toggles, hot reload, scoped cancellation, and bounded retries. Companion plugins: [onestao/legado-plugin](https://github.com/onestao/legado-plugin/releases).
- **Compact TTS UI, MultiTTS voice packs & visual HTTP gateway**: Built-in safe-subset YAML importer for MultiTTS online/offline `.zip` packs (tag stripping, Zip Slip protection, extraction limits, atomic directory swap), plus extensible plugin importers via `TtsVoicePackImporter`. Direct entry via **My → Read-Aloud Engine Management** with compact P5 layout, visual JSON-free HTTP TTS gateway setup, generic HTTP service grouping, inline preview, failure archive & recovery, custom engine groups, two-level vertical speaker selection, collapsible speaker groups, per-speaker tuning, and live playback speed calibration (`0.50×–2.00×`, speaker override → engine default → `1.00×`).
- **M3E liquid glass floating capsule & multi-role AI narration**: Dual-theme native UI refinements with local glass backdrop effects, floating read-aloud capsule with dual-style preview, persistent "Re-identify this chapter" action (atomic replacement preserving manual edits on failure/cancel), per-speaker emotion/style selection, and loudness normalization.
- **Reversible role, relation & voice evaluation workflows**: Multi-format import (XLSX, CSV/TSV, JSON, YAML, TXT/Markdown, pasted text) with optional AI field mapping and extra instructions, evidence-backed AI relation drafts, local voice matching and substitute recommendations, persistent batch undo with conflict detection across restarts, and full integration with existing local/WebDAV backup and restore.
- **Optional free AI web search (off by default)**: Supports anonymous MCP/REST engines (Parallel, AnySearch, Keenable) and experimental web engines for AI chat and reader Q&A. Sends only public search queries while keeping Tavily Key and custom MCP configurations.
- **Reader foundation (from upstream)**: Native and EPUB text rendering, custom HTML/CSS/JS page templates and EPUB loading screens, local `.red` highlight rules, shared image/font library, day/night themes, scheduled tasks, DoH/DNS routing, and WebDAV/object storage backups.

## Downloads, Builds & Plugin API

- **Releases**: [github.com/onestao/legado/releases](https://github.com/onestao/legado/releases) (the only official application update source, verifying package ID, signer, and digest; each `Private Armv8 Release` produces both `io.legado.app.tts` and `io.legado.app.release` arm64-v8a APKs and attaches `tts-plugin-api.md`; plugin API artifacts are not APKs, and test installs never auto-select production APKs)
- **Debug Test APKs (GitHub Actions)**: [github.com/onestao/legado/actions](https://github.com/onestao/legado/actions) (`main` / `test/tts-ui-p5` support building `legado-debug-apk-arm64-v8a` with package name `io.legado.app.tts.test`)
- **TTS Plugin API v2.0.0**: [tts-plugin-api-v2.0.0](https://github.com/onestao/legado/releases/tag/tts-plugin-api-v2.0.0) (`tts-plugin-api-2.0.0.jar`, `.aar`, `-sources.jar`, `.pom`, and `SHA256SUMS.txt`)
- **Companion TTS Plugins (v2.0.0)**: [github.com/onestao/legado-plugin/releases](https://github.com/onestao/legado-plugin/releases)

## Documentation

- **[TTS Plugin Integration Guide (API v2.0.0, Chinese)](docs/tts-plugin-api.md)** — build independent open- or closed-source companion APKs against `tts-plugin-api-2.0.0.jar` or `io.legado.tts:tts-plugin-api:2.0.0` (`compileOnly`).
- [Free web search (Chinese)](docs/ai-free-search.md)
- [Web & Content Provider API](api.md)
- [Full feature guide (Chinese)](docs/features.md)
- [Page templates (Chinese)](docs/reader-templates.md)
- [Network and DNS (Chinese)](docs/doh-network.md)
- [Visual resource packages (Chinese)](docs/visual-resource-packages.md)
- [Online package import (Chinese)](docs/online-package-import.md)
- [Changelog](CHANGELOG.md)

## Credits

Thanks to [gedoor/legado](https://github.com/gedoor/legado), [Luoyacheng/legado](https://github.com/Luoyacheng/legado), [Rimchars/legado](https://github.com/Rimchars/legado) and their contributors. Thanks to Mingyue for the scheduled task contribution.

See [LICENSE](LICENSE) and the [third-party license notices](app/src/main/assets/LICENSE.md).
