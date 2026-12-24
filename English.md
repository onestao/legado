# Legado

[English](English.md) · [中文](README.md)

<p align="center"><img width="125" height="125" src="docs/archive_icon.svg" alt="Legado"></p>

This fork builds on [gedoor/legado](https://github.com/gedoor/legado) → [Luoyacheng/legado](https://github.com/Luoyacheng/legado) → [Rimchars/legado](https://github.com/Rimchars/legado) (Reading Archive), focusing on an open **in-process TTS plugin ecosystem (API v1.1.0)**, **MultiTTS voice pack and engine management**, **floating read-aloud capsule & multi-role AI narration**, **reversible role/relation/voice knowledge import workflows**, and optional **free AI web search**, while retaining native & EPUB dual rendering, page templates, highlight rules, asset library, themes, and scheduled tasks.

The app does not include books or book sources. Add your own sources or import local TXT and EPUB files.

**NO CLAUDE** · [AI Usage Notice](AI-USAGE.md) (the project remains GPLv3-licensed).

## Highlights

- **Isolated package IDs**: Release builds use `io.legado.app.tts` and debug builds use `io.legado.app.tts.test`, allowing side-by-side installation with upstream `io.legado.app.Archive` / `io.legado.app.debug`. Export a backup before migrating from an older build.
- **Open in-process TTS plugin system (API v1.1.0)**: Zero-dependency [`:modules:tts-plugin-api`](modules/tts-plugin-api) SPI loaded in-process via `PathClassLoader` (no launcher icon, no separate background service). Includes host HTTP (multi-value headers) and WebSocket bridges, incremental streaming (encoded streams & PCM16 Mono auto-wrapped as WAV), rich typed config forms, live config change callbacks, health diagnostics, dynamic speaker refresh, SHA-256 certificate pinning, per-engine enable/disable toggles, hot reload on package install/update/remove, scoped cancellation, and bounded retries.
- **MultiTTS voice pack & engine management**: Built-in safe-subset YAML importer for MultiTTS online/offline `.zip` packs (tag stripping, Zip Slip protection, extraction limits, atomic directory swap), plus extensible plugin importers via `TtsVoicePackImporter`. Direct entry via **My → Read-Aloud Engine Management** with inline HTTP preview, failure archive & recovery, custom engine groups, two-level vertical speaker selection, collapsible speaker groups, per-speaker tuning, and live playback speed calibration (`0.50×–2.00×`, speaker override → engine default → `1.00×`).
- **Floating capsule & multi-role AI narration**: Floating read-aloud capsule with dual-style preview, persistent "Re-identify this chapter" action (atomic replacement preserving manual edits on failure/cancel), per-speaker emotion/style selection, and loudness normalization.
- **Reversible role, relation & voice evaluation workflows**: Multi-format import (XLSX, CSV/TSV, JSON, YAML, TXT/Markdown, pasted text) with optional AI field mapping and extra instructions, evidence-backed AI relation drafts, local voice matching and substitute recommendations, persistent batch undo with conflict detection across restarts, and full integration with existing local/WebDAV backup and restore.
- **Optional free AI web search (off by default)**: Supports anonymous MCP/REST engines (Parallel, AnySearch, Keenable) and experimental web engines for AI chat and reader Q&A. Sends only public search queries while keeping Tavily Key and custom MCP configurations.
- **Reader foundation (from upstream)**: Native and EPUB text rendering, custom HTML/CSS/JS page templates and EPUB loading screens, local `.red` highlight rules, shared image/font library, day/night themes, scheduled tasks, DoH/DNS routing, and WebDAV/object storage backups.

## Downloads, Builds & Plugin API

- **Releases**: [github.com/onestao/legado/releases](https://github.com/onestao/legado/releases) (the only official application update source; plugin API artifacts are not APKs, and test installs never auto-select production APKs)
- **Debug Test APKs (GitHub Actions)**: [github.com/onestao/legado/actions](https://github.com/onestao/legado/actions) (pushes to `fix/legado-tts` build and verify `legado-debug-apk-arm64-v8a` with package name `io.legado.app.tts.test`)
- **TTS Plugin API v1.1.0**: [tts-plugin-api-v1.1.0](https://github.com/onestao/legado/releases/tag/tts-plugin-api-v1.1.0) (`tts-plugin-api-1.1.0.jar`, `.aar`, `-sources.jar`, `.pom`, and `SHA256SUMS.txt`)

## Documentation

- **[TTS Plugin Integration Guide (API v1.1.0, Chinese)](docs/tts-plugin-api.md)** — build independent open- or closed-source companion APKs against `tts-plugin-api-1.1.0.jar` or `io.legado.tts:tts-plugin-api:1.1.0` (`compileOnly`).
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
