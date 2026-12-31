# Legado 声明式文件 TTS 插件协议（`legado.tts/v1`）

本文档定义 G2-R2 独立内核（`io.legado.app.help.readaloud.plugin.file`）使用的声明式 HTTP TTS 插件格式、身份与授权边界、请求渲染上限、严格传输约束、音频校验及热重载语义。

> **范围说明（G2-R2）**：本轮仅维护独立内核、示例、协议文档与 JVM 回归测试；尚未接入生产 `TtsPluginManager`、UI 导入、Room 持久化、目录监听或音频缓存。文件插件完全独立于 MultiTTS 与原生 APK 插件。

---

## 1. 容器格式、结构校验与读取上限

单 JSON（`.json`）与压缩包（`.ltp`，ZIP 根目录 `manifest.json`）共享同一解析器、验证规则与逻辑身份，均在内存中直接读取校验，不落地解压。

| 项目 | 上限 | 违规处理 |
|---|---|---|
| 单 `.json` 文件 | `1 MiB` (`1,048,576` bytes) | 按实际读取字节流立即中止并报错 |
| `.ltp` 压缩包 | `4 MiB` (`4,194,304` bytes) | 按实际读取字节流立即中止并报错 |
| `.ltp` 解压合计 | `8 MiB` (`8,388,608` bytes) | 忽略不可信元数据，按实际解压流量中止 |
| `.ltp` 条目数 | `32` | 超限立即拒绝 |

安全限制：
- `.ltp` 严格校验完整 ZIP 容器结构：EOCD 结束记录（拒绝截断与尾部拼接）、中央目录边界、本地文件头与中央目录一致性（名称/标志/压缩方式/大小/CRC）、连续无夹杂偏移、`data descriptor`（支持 12/16 字节形式）、实际解压字节数与 CRC-32。仅支持 STORED（0）与 DEFLATED（8），拒绝 ZIP64、多卷与加密条目。
- 首版 `.ltp` 仅允许根级 `manifest.json`，拒绝子目录、多余文件、绝对路径、盘符、反斜线、`..`/`.` 路径段及重复条目（精确与大小写不敏感）。
- 拒绝嵌套压缩包（`.ltp`/`.zip`/`.jar`/`.apk`/`.aar`/`.tar`/`.gz`/`.7z`/`.rar` 等）和任何脚本、字节码或原生库（`.dex`/`.so`/`.class`/`.js`/`.sh`/`.exe`/`.wasm` 等）。
- JSON 解析使用严格 `JsonReader`（`Strictness.STRICT`），拒绝重复键（任意层级）、尾部多余内容、非有限数值及超过 32 层嵌套。

---

## 2. 身份模型与内容摘要

身份由「来源 + 插件 ID + 引擎局部 ID (+ 音色 ID)」构成，**不使用文件名、显示名、版本号或内容摘要作为持久身份**，也不得伪造 `io.legado.plugin.*` 或 `io.legado.app*` APK 包名：

- 插件身份：`file:<source>:<pluginId>`（`source` ∈ `{local, imported, dev, sample}`）
- 引擎身份：`file:<source>:<pluginId>/<engine.id>`
- 音色身份：`file:<source>:<pluginId>/<engine.id>#<speaker.id>`
- 内容摘要：`contentSha256`（对原始 `manifest.json` 字节做 SHA-256），独立于 `version`；**同版本修改模板也会更新摘要**，供后续缓存失效使用。

---

## 3. 清单字段（`legado.tts/v1`）

| 字段 | 必填 | 约束 |
|---|---|---|
| `schemaVersion` | 是 | 固定 `"legado.tts/v1"`，未知版本拒绝 |
| `runtime` | 是 | 固定 `"http-template"`，未实现运行时（如 JS/原生）拒绝 |
| `pluginId` | 是 | `^[a-z][a-z0-9._-]{2,95}$`，禁止 `..`、尾部 `.` 及 APK 前缀 |
| `name` / `version` | 是 | 非空字符串 |
| `description` | 否 | 字符串 |
| `capabilities` | 否 | 非空数组，仅支持 `["http_synthesis"]` |
| `engine` | 是 | `{ id, displayName, mode="online", maxConcurrency=1..4, description? }` |
| `network.allowedTargets` | 是 | 非空数组，规范化 `https://host[:port]` origin（按 `(scheme, canonicalHost, effectivePort)` 三元组去重与比较，展示 URI 由标准构造器处理 IPv6 方括号与默认端口 `443`），禁止路径、查询、通配符、userinfo、反斜线与控制字符 |
| `configFields` | 否 | `key` 唯一，`type` ∈ `{TEXT, SECRET, MULTILINE, NUMBER, BOOLEAN, SELECT}`；`SELECT` 必填非空 `options`；`SECRET` **禁止**在清单写死 `defaultValue` |
| `speakers` | 是 | 非空静态音色数组，`id` 唯一；含 `name`、`param`、`locale`、`sampleRate`、`defaultSpeed/Pitch/Volume`（严格范围校验，不静默钳制）、`styles` 等 |
| `request` | 是 | 见下节 |
| `response` | 是 | `{ format: "audio/wav", maxBytes: 1024..16777216 }`；G2 首版仅承诺可严格校验的 PCM16 WAV |

所有对象均拒绝未知字段（fail-closed）。

---

## 4. 请求模板、授权固定、渲染上限与凭据隔离

- `request.method`：仅支持 `GET` / `POST`。`GET` 禁止 `jsonBody`；`POST` 必填结构化 `jsonBody`。
- `request.url`：必须是固定 HTTPS URL，禁止占位符、userinfo（`@`）、fragment（`#`）、反斜线、控制字符与内嵌查询字符串；其规范化 `(host, port)` 必须在 `network.allowedTargets` 内。
- 模板变量白名单（单遍解析并渲染，**替换结果绝不二次展开**）：
  - `{{request.text}}`、`{{request.speed}}`、`{{request.pitch}}`、`{{request.volume}}`、`{{request.locale}}`、`{{request.emotion}}`
  - `{{speaker.id}}`、`{{speaker.param}}`、`{{speaker.name}}`、`{{speaker.locale}}`
  - `{{config.<key>}}`（必须已在 `configFields` 声明）
  - 禁止访问 `extendParams`、书名、角色名或其他未声明上下文。
- 渲染体积硬上限（`FileTtsRenderLimits`，在大对象分配前按预算拦截，考虑 UTF-8、百分号编码与 JSON 转义）：
  - 单个模板展开：`64 KiB`（`65,536` bytes）；单占位 `NUMBER`/`BOOLEAN` 字段在 `trim()`、大小写转换或 `BigDecimal` 构造前先校验原始输入 UTF-8 字节预算；合法数值字面量/配置值长度上限 `64` 字符。
  - 最终 URL：`8 KiB`（`8,192` bytes）
  - 累计请求头：`16 KiB`（`16,384` bytes）
  - 请求体 JSON：`128 KiB`（`131,072` bytes），通过 Gson `JsonWriter` 直接流式写入有界缓冲，不构造 DOM。
- 请求头规则：禁止覆盖受控头（`Host`、`Content-Length`、`Transfer-Encoding`、`Connection`、`Proxy-Authorization`、`Upgrade` 等）；静态与动态请求头值仅允许可见 ASCII（`0x20..0x7E`）与制表符（`0x09`）；`Content-Type` 禁止使用模板占位符或凭据引用，仅允许静态 `application/json`（可选 `; charset=utf-8`）。
- 凭据与错误收敛：
  - `SECRET` 类型配置项**仅允许**在 `request.headers` 中引用，禁止放入 `url`、`query`、`Content-Type` 或 `jsonBody`。
  - 错误消息不回显不可信响应体片段、原始响应 MIME、WAV 分块名、敏感请求头或原始 `cause`/`suppressed` 异常链；仅保留 HTTP 状态码、固定错误类别、必要数值与 `retryable` 标志。
  - `FilePluginHttpRequest`、`FilePluginHttpResponse`、`RenderContext` 的 `toString()` 仅输出安全摘要（不含头值、`contentType` 字符串、查询值或请求体）。

---

## 5. 受限 HTTP 端口与 PCM16 WAV 校验

- `FilePluginHttpTransport` 要求同时显式声明 `enforcesNoRedirects`、`enforcesStreamingResponseLimit`、`enforcesSingleAttempt`、`enforcesStrictHttps` 均为 `true`。
- `OkHttpFilePluginHttpTransport` 生产构造使用独立客户端：仅允许 TLS（`MODERN_TLS`、`COMPATIBLE_TLS`）、系统默认 CA 与严格主机名校验、`CookieJar.NO_COOKIES`、`Authenticator.NONE`、`followRedirects(false)`、`followSslRedirects(false)`、`retryOnConnectionFailure(false)`；并通过每调用独立的网络层闸门拦截 HTTP `503`/`408` 等由 `RetryAndFollowUpInterceptor` 触发的二次实际发送。
- `TtsHttpBridgeFileTransport` 在 G2 中已**禁用**（所有能力标志均为 `false`，调用前直接拒绝，下游 0 调用），因为宿主 `OkHttpTtsHttpBridge` 依赖的 `mediaHttpClient` 开启了自动重试及宽松证书/主机名验证，且任意 `TtsHttpBridge` 的默认 `executeDetailed` 会回落到 `execute()`。
- `FileTtsAudioValidator`：
  - 拒绝 3xx 重定向、非 2xx（仅保留状态与 `retryable`）、空体、超限、HTML/JSON/XML 伪音频（检查 `Content-Type` 与前缀）。
  - G2 首版仅接受 `audio/wav`（PCM16 单/双声道）：校验 RIFF/WAVE 声明长度与实际字节数一致（拒绝截断与尾部夹杂）、拒绝重复 `fmt`/`data` 分块、严格核对 `blockAlign`、`byteRate` 与帧对齐、双声道下混为单声道、拒绝纯静音。

---

## 6. 同进程热重载、授权不变式与取消隔离

- 注册时固定不可变 `FileTtsSecurityGrant`（按 `FileTtsOrigin` 三元组记录的 `allowedTargetOrigins` 与 `target`、`secretKeys` 及各 `SECRET` 键绑定的小写请求头名集合）。
- `FileTtsPluginRuntime.reloadFromFile / reloadFromBytes` 先完整加载并校验新包，在替换前强制验证：
  - 未扩大 `network.allowedTargets`；
  - 未切换请求目标 origin（含端口；即使新目标已在初始 `allowedTargets` 列表内也需重新授权）；
  - 未新增、删除、改名或降级 `SECRET` 键；
  - 未把 `SECRET` 迁移到其他请求头；
  - 未变更同名配置项的 `type`（变更类型需重新授权，拒绝时保留旧快照且**不**写入 `retiredConfigKeys`，不会锁死后续基于原类型的合法编辑）；
  - 未重新引入历史实际已移除的配置键（仅实际删除的普通键进入 `retiredConfigKeys`）。
  任何违背上述规则的重载均拒绝并保留旧快照、旧修订号、旧摘要、旧音色与旧配置。
- `FileTtsPluginSnapshot`、`FileTtsPluginManifest` 及全部公开集合返回均深度冻结，外部修改抛 `UnsupportedOperationException` 或不影响运行态。
- `(snapshot, savedConfig, retiredConfigKeys)` 合并在单个原子 `ProviderState` 中，确保配置更新与热重载交错时每次合成仍使用匹配的清单与配置；未知配置键在 `onConfigChanged` 中被忽略、在 `synthesize` 中被直接拒绝。
- 每次 `synthesize` 在读取 `request.engineConfig` 与渲染模板之前即登记独立 `attemptSignal`，覆盖配置读取、渲染、传输、校验与返回全流程；`cancel(requestId)` 仅取消对应请求，不误伤并发请求或后续重试。

---

## 7. G3A-R4 手动导入、单提交点原子持久化、异常恢复与托管契约

G3A-R4 在独立包 `io.legado.app.help.readaloud.plugin.file` 内提供可重启恢复的 `FileTtsPluginRepository`、`FileTtsPluginStore`、`FileTtsStoragePort`、`FileTtsSecretStore` 与预检/缓存标识模型（仍不接入生产 `TtsPluginManager`、UI 或 Room）：

### 7.1 两阶段手动导入与防 ABA 确认绑定
- `preflightImport(source, fileName, input, expectedPluginId?, expectedEngineId?)`：
  - `source` 强制由调用方传入，包内不可自报；
  - 复用 `FileTtsPackageLoader.loadFromStreamWithRawBytes` 单遍限流读取并完整校验，将原始字节在配额预留后原子写入私有 `staging/<token>.pkg`；
  - **0 网络调用、不注册或修改运行态插件、不修改索引/账本、不在预检阶段改写 `blobs/`**；
  - 显式分类：`FIRST_INSTALL`、`COMPATIBLE_UPDATE`、`SAME_VERSION_CONTENT_UPDATE`、`NO_OP_SAME_CONTENT`（仅当现有包副本经限额、长度与 SHA-256 严格验证完好时返回）、`CROSS_SOURCE_SAME_PLUGIN_ID`、`REAUTH_REQUIRED`、`PLUGIN_ID_MISMATCH`、`ENGINE_ID_MISMATCH`。
- `FileTtsImportConfirmation` 强制绑定：`token`、`source`、`pluginId`、`engineId`、`packageSha256`、`contentSha256`、`targetOrigin`、`allowedTargetOrigins`、`secretKeys`、`secretHeaderBindings`、`expectedGeneration`、`expectedIdentitySeq`、`expectedStatus` 与 `allowReauthorization`。
- 按身份维护并持久化 `identityMutationSeq`（移除后不清空），防止首装 ABA 与跨禁用状态旧确认；其他插件操作不会误伤本插件待确认令牌。
- **独立手动禁用意愿（`manuallyDisabled` / `manualDisableReason`）**：与包可用性/损坏状态（`CORRUPTED_DISABLED`）分离持久化于索引与提交账本。兼容修复、同包修复、回滚、改密与明确重授权均**不会**清除手动禁用状态；仅显式 `enable()` 经重验后才恢复 `ACTIVE`。真实 `remove()` 后全新安装视为独立新实例，默认 `ACTIVE`。

### 7.2 单提交点三文件布局、空基线与读错分类
- 存储目录布局：
  - `index.mirror.json`：主索引的冗余副本；
  - `commit-ledger.json`：**唯一提交点**，绑定 `commitEpoch`、主索引 canonical payload SHA-256、状态、手动禁用标记、授权、凭据槽引用及高水位（`highWaterGeneration`、`highWaterConfigRevision`、`highWaterIdentityMutationSeq`）；
  - `index.json`：主索引副本；
  - `staging/<token>.pkg`：预检暂存区；
  - `blobs/<sha256(pluginId.canonicalKey).take(32)>/<packageSha256>.<json|ltp>`：每个稳定身份仅保留 `current` 与 `previous` 两份已验证包副本。
- **已提交副本前置保护（`ensureCommittedStateProtectedBeforeWrite`）**：
  - **epoch-0 空基线初始化**：在首个含插件的用户提交执行 `commitIndexAtomic` 之前，先经 `writeAtomic` 持久化并回读核对严格可识别的 epoch-0 空基线（`index.json`、`index.mirror.json`、`commit-ledger.json` 均为空集合且所有计数为 0）。初始化自身在任一步中断均可安全重试；首个用户提交在写完 `mirror` 后、写 `ledger` 前中断时，内存保持空态、进程内可继续首装 A/B、直接重启恢复为空并清理未提交孤儿包。非空或矛盾孤立副本**绝不**被当作空基线。
  - 账本缺失/损坏且主备一致时：在覆盖任一副本前先按验证一致的旧状态重建并回读核对 `commit-ledger.json`；重建或核对失败则直接拒写，保持旧主备原样不变。
  - 账本有效但主索引过期/缺失/损坏时：先从账本验证过的 `index.mirror.json` 原子修复 `index.json`；修复失败则拒写，绝不覆盖唯一匹配的 `mirror` 或 `ledger`。
  - 主备矛盾或无有效仲裁时：保持 fail-closed 安全隔离，绝不采信未提交镜像。
  - 启动恢复若索引/账本/镜像修复失败，跳过孤儿包清理与孤儿凭据槽回收。
- `DefaultFileTtsStoragePort`：
  - 严禁在不支持 `ATOMIC_MOVE` 时降级为非原子 `REPLACE_EXISTING`（fail-closed 拒绝）。
  - `listFiles(dir)` 严格区分目录不存在（返回空列表）、路径非目录（`ConfirmedCorruptionException`）与已存在目录返回 `null`（`TransientReadException`）。配额核算遇到无法枚举目录时直接拒绝写入且不滞留暂存；提交后遍历失败仍保留已提交成功返回、记录脱敏诊断并安排 `PrunePluginBlobs` 重扫。`deleteRecursivelyInternal` 对 `listFiles() == null` 同样抛出 `TransientReadException`。
- **读错与授权校验严格分离**：`readAndVerifyBlobPackage` 与 `isBlobIntact` 仅将 `BlobMissingException` 和 `ConfirmedCorruptionException` 视作缺失或已证实损坏；任何其他异常（含存储端口抛出的普通 `FileTtsPluginException` 包装 `IOException`）一律转为 `TransientReadException` 中止打开，**禁止**将其写入 `CORRUPTED_DISABLED`、丢弃 `previous` 或回收凭据槽。字节验证通过后，再在内存中单独执行授权与退役键校验。
- **同摘要坏副本修复与历史保留**：修复与当前 `packageSha256`/`contentSha256` 相同的内容时，保留原有合法 `previous`（不会把当前版写成自己的上一版，无历史时维持 `hasPreviousVersion = false`），并通过原子替换修复磁盘副本与核算峰值配额，写失败绝不报告成功。
- 兼容回滚（`rollback`）与损坏自动恢复持久化并比对 `configFieldTypes` 非敏感契约，同样记录移除键进入 `retiredConfigKeys`；缺失契约时保守触发 `REAUTH_REQUIRED`。

### 7.3 不可变凭据槽、托管配置契约与延迟回收
- `FileTtsSecretStore` 采用一次写入不可变版本槽（`readSlot` / `writeSlot` / `deleteSlot` / `listSlotRefs`）。索引与账本仅存不含秘密的 `authInstanceId` 与 `secretSlotRef`。
- 首次安装、明确重授权及移除重装均分配全新 `authInstanceId` 与 `secretSlotRef = null`，绝不按 `pluginId` 回找旧槽。改密/撤密在 `commitLock` 外制备新槽，再由单次提交切换引用。
- 在途请求进入时原子固定 `(snapshot, authInstanceId, secretSlotRef)` 与 `cacheIdentity`；旧槽通过 `retireSecretSlot` 延迟到最后一个固定它的读者退出后回收；重授权仅取消旧 `authInstanceId` 的在途请求。
- **托管模式契约（`managedMode = true`）**：`onConfigChanged(...)`（含空 Map）直接拒绝，`synthesizeWithMetadata` / `checkHealth` 对非空外部 `request.engineConfig` 直接拒绝且 0 下游调用（G4 接入须传空 Map）。G2 非托管模式对外行为保持兼容。

### 7.4 无锁读并发、统一配额与作用域化容错清理
- 读路径读取 `AtomicReference<RepositorySnapshot>` 不可变快照，**零锁、零阻塞**；写路径严守 `perPluginLock(pluginId) -> commitLock -> 叶子锁`（长 I/O 与凭据槽制备在 `commitLock` 外执行）。
- 统一磁盘配额核算整个 `rootDir` 并叠加写入峰值临时空间；并发写入经 `quotaLock` 预留并在 `finally` 释放。
- **作用域化清理与重扫队列（`PendingCleanupTask`）**：区分 `StagingFile`、`PluginBlobFile(pluginId, file)`、`RemovedPluginDir(pluginId, removedSeq)` 与 `PrunePluginBlobs(pluginId)`。提交后目录遍历或删除失败（含底层 `listFiles()==null`）**不会**覆盖已提交返回值，仅记录不含用户数据的诊断并安排重扫；重试在 `perPluginLock(pluginId)` 内使用实时 `current`/`previous` 核对引用（若已重装则废弃旧目录删除任务），避免误删重装版本或丢失重试。`reserveQuota` 内部仅执行无锁反转风险的 `StagingFile` 与未引用凭据槽重试。

### 7.5 JVM 验证边界说明
- 当前验收基于真实临时目录、不可变内存假凭据库、可控存储故障注入、并发屏障、假传输及新建仓库对象模拟进程重启；**不含**真实 Android 断电/Kernel 掉电、`ContentResolver`/SAF、Android Keystore 加密存储、目录监听、生产 `TtsPluginManager`/Room/UI 接入或公网实测（留给 G3B/G4）。
- 仍仅承诺可严格校验的 PCM16 WAV（单/双声道）。

---

## 8. 示例位置

- POST JSON（V1）：[example-post-v1.json](../app/src/test/resources/tts-file/example-post-v1.json)
- POST JSON（同 ID 同版本 V2）：[example-post-v2.json](../app/src/test/resources/tts-file/example-post-v2.json)
- GET 查询（WAV）：[example-get-v1.json](../app/src/test/resources/tts-file/example-get-v1.json)
- 损坏清单（用于失败保留测试）：[example-broken-v3.json](../app/src/test/resources/tts-file/example-broken-v3.json)

---

## 9. G3B Android 适配层规范（手动导入、加密凭据与开发目录自动重载）

本阶段在独立子包 `io.legado.app.help.readaloud.plugin.file.android` 提供可供 G4 显式创建与关闭的宿主适配层，不自动注册到生产 `TtsPluginManager` 或朗读链路。为打通提交前最终失效决策边界，`FileTtsPluginRepository` 在 G3B-R2/R3 阶段最小化扩展了可选 `preCommitGuard` 重载（经 `commitWithQuota` 传入，默认 `null`，不改变 G2/G3A/`IMPORTED` 对外契约与既有恢复语义）。

### 9.1 私有目录布局与单写者租约
- 根目录：`context.applicationContext.noBackupFilesDir/legado-tts-file-v1`（免备份私有目录）。
- 三个独立清理域：`repo/`（仓库索引与包副本）、`secrets/`（AES-GCM 加密凭据槽）、`dev-bindings/`（开发绑定配置）。
- `FileTtsRootWriterLease` 在创建仓库、凭据库与绑定存储之前同时获取进程内规范路径锁和 OS `FileChannel.tryLock()`（`writer.lock`）；冲突时直接抛出 `WRITER_LOCK_CONFLICT`，禁止重开实例清掉他人暂存或凭据。

### 9.2 最短 G4 调用顺序、线程与生命周期
1. **打开网关（非主线程）**：
   - **普通文件模式（M 批独立入口，推荐仅需手动导入的场景使用）**：`val gw = FileTtsManualHostGateway.openAndroid(context, transport)`（JVM 测试对应 `openForTest(...)`）。与 `FileTtsHostGateway` 复用同一内部 `FileTtsGatewayCore` 实现，不复制第二套网关逻辑；不实例化 `FileTtsDevBindingStore` 或 `FileTtsDevDirectoryWatcher`，不创建或修改 `dev-bindings/`，不调用任何开发目录枚举、监听、授权取权/撤权或 DEV 事件接口。仅暴露 `IMPORTED` 来源的查询、Provider 检索与变更能力（对非 `IMPORTED` 的写操作或凭据健康检查直接拒绝并抛出 `FileTtsAdapterErrorCode.UNSUPPORTED_SOURCE`）；共享 `FileTtsPluginRepository` 仍会按原有恢复规则加载并校验各来源记录、在预检时识别同 ID 的其他来源（`CROSS_SOURCE_SAME_PLUGIN_ID`），但不将 `DEV` 记录暴露为普通记录，也不删除既有历史数据或开发绑定文件。
   - **完整模式（含前台开发目录监听器）**：`val gw = FileTtsHostGateway.openAndroid(context, transport)`。
   - 两个入口均收口 `repository` 与 `secretStore` 为私有字段，防止旁路绕过关闭写屏障、来源范围约束或授权绑定凭据提交；同一私有根目录仍由 `FileTtsRootWriterLease` 统一互斥（两个入口之间同样互斥）。
2. **手动导入（`IMPORTED`，非主线程）**：
   - 用户选择 `content://` 文档后：`val session = gw.beginManualImportAsync(FileTtsDocumentRef(uri))`（单次开流，不持久持有 URI 权限）。
   - UI 展示 `session.report` 的结构化差异；确认时调用 `gw.confirmManualImportAsync(session.token, allowReauthorization)`（仅消费私有暂存，绝不重开外部源）。
   - 取消、替换、过期或关闭时调用 `gw.manualImporter.cancelImport(session.token)` 或 `gw.close()`（主线程调用时立即失效会话并异步派发暂存清理/授权释放，不阻塞主线程）。`cancelImport`、`discardAll`、`sweepExpiredSessions` 在主线程先取得 `CleanupTicket` 再移走内存令牌并在 `ticket.useForCleanup` 内删除私有暂存；`FileTtsGatewayCore.close()` 立即在内存中释放活跃 provider 取消合成请求，同时将 `repository.close()` 延迟至 `FileTtsWriterGate` 释放根租约前的 `beforeLeaseReleaseHook`。正常 I/O 下，`FencedFileTtsStoragePort` 追踪本实例写入的 `repo/staging/*.pkg`：若关闭与在途 `beginImport` 预检写盘或 `confirmImport` 提交交叠，会在根租约释放前（写入线程自身及 `closeTicket` 后台清理阶段，不扫盘、不在主线程扫盘）删净本次私有暂存；若底层遇到真实删除 I/O 失败，不会阻塞关闭或泄漏根租约，残留 `.pkg` 仍由下次安全重开时的 `cleanupRootTempAndStaging()` 回收。
   - 普通导入流取消边界（与 `DEV` 开发确认区分）：普通 `IMPORTED` 确认消费的是独立私有暂存快照，不受前台目录监听会话启停或目录文件后续撤回影响；`beginImport` 受入口并发上限（`MAX_CONCURRENT_IMPORTS = 4`）与全局清理容量预留（`FileTtsCancelDispatcher.tryReserveOperation()`）共同约束，不持有根写锁跨越外部 `ContentResolver` 查询或流读取；清理队列满时在开始外部读取前直接返回可重试 `PROVIDER_UNAVAILABLE`。`AndroidSafDocumentAccess` 在 `openInputStream` 返回后二次核对取消标记（若已取消立即关闭新流）。清单解析异常经 `FileTtsSanitizer.sanitizePluginException` 按封闭白名单分类，仅返回固定诊断类别与固定字段定位（`cause = null`、`suppressed` 为空），绝不回显键名、模板片段或解析器原文。关闭时在调用线程立即翻转失效状态，经严格双池硬上限 `FileTtsCancelDispatcher`（8 取消线程 / 128 队列 + 4 独立关流线程 / 64 队列，零无界 `overflow` 线程、不回退主线程）使用预留槽位异步派发 `CancellationSignal` 监听回调及独立关闭各在途流；读线程自行完成关闭时会通过 `onStreamClosedOnCallerThread()` 从共享队列即时合并回收已完成任务。合作型提供方（`close()` 可唤醒 `read()`）无需外力即可立即退出并交还根租约，**不配合取消的第三方提供方**仍会在退出时因 `CLOSED` 拒绝写入与颁发令牌，但关闭在主线程上绝不等待其返回。
3. **凭据保存与失效恢复（非主线程）**：
   - 打开凭据表单时记录 `val expectation = state.toSecretWriteExpectation()`（固定 `pluginId`、`authInstanceId`、`generation`、`configRevision`）。
   - 整批保存：`gw.replaceSecrets(expectation, completeSecretMap)`（整批写新槽 + 单次索引提交，不提前清空旧槽，无需解密旧槽，过期表单/重授权后直接拒绝且 0 下游泄漏）。主动清空独立使用 `gw.clearSecrets(expectation)`。
   - 健康检查：`val health = gw.diagnoseSecretHealth(pluginId)`（仅检查当前引用槽）。仅当 `status == KEY_INVALIDATED` 且 `health.keyResetToken != null` 时，才由用户确认调用 `gw.resetInvalidatedSecretKey(health.keyResetToken)`；过时令牌或健康密钥一律拒绝重置。
4. **开发目录绑定与前台自动重载（`DEV`，默认关闭）**：
   - 列举直接子文档：`gw.devWatcher.listBindableCandidates(FileTtsTreeRef(treeUri))`；`previewBind(...)` 入口同样强校验直接子文档、过滤隐藏/临时文件。
   - 同内容重绑：当编辑器原子替换导致 `documentId` 变化且内容相同时，`previewBind` 返回 `NO_OP_SAME_CONTENT` 预览，`confirmBind` 仅更新绑定而不增代次、不清凭据。
   - 待确认变更与提交前失效：`confirmPendingDevUpdate` 在等待最终提交前受 `ActivePendingConfirmation` 保护，若遇文件撤回（`NO_OP_SAME_CONTENT` / 缺失 / 坏包 / 自动更新）、新候选取代（保留新候选供独立确认）、`stop()` 或关闭，均在进入不可取消账本写入之前失效（`EXPIRED_PREFLIGHT`/`CANCELLED`/`CLOSED`，新增提交 0、代次/缓存/原凭据/授权不变）；重复扫描同一待确认候选保持令牌稳定且提交后不留重复项。显式 `confirmBind` 同样透传 `preCommitGuard` 拦截提交前停止/关闭（失败后释放最后独占目录引用）。一旦跨过 `commit-ledger.json` 持久提交点则保留真实提交结果，并在会话已停止/失效时抑制迟到 UI 事件。
   - 前台会话：`onStart` / `onResume` 调 `gw.devWatcher.start()`；`onStop` / `onPause` 调 `gw.devWatcher.stop()`（短内存锁即时翻状态，**不等待**后台绑定写盘或授权锁；主线程安全，经 `FileTtsCancelDispatcher` 双有界池及每操作预留槽位异步派发取消信号与独立流关闭，异步释放观察者/暂存/未引用独占授权，并同时失效自动补扫与进行中的手动刷新）。`previewBind` 与 `scanSingleBinding` 均受 `MAX_CONCURRENT_SAF_OPS = 8` 与全局清理容量预留双重约束：忙时 `previewBind` 与手动 `refreshNow` 立即返回可重试 `PROVIDER_UNAVAILABLE`（不打开外部文档、**不递增 `scanSeq`**，绝不让已受理的在途扫描失效），后台周期刷新则静默跳过不卡死。`previewBind` 在 `stateLock` 内原子登记新交付的流；若打开流期间已停止、重启或关闭，立即关闭新流（0 字节读取、0 预检令牌/暂存残留并归还独占授权）。读取期若因停止/关闭被唤醒而抛出底层 `IOException`，统一脱敏映射为 `CLOSED`/`CANCELLED`（`cause = null`，绝不泄露原始 URI、正文或异常链）；非取消的普通读错、拒权和清单格式错误分别脱敏为可重试 `PROVIDER_UNAVAILABLE`、`PERMISSION_DENIED` 和按封闭白名单分类且无 `cause` 的 `FileTtsPluginException`（不回显键名、模板片段或解析器原文）。
   - **清理票据、运行期重载、持久/临时授权与有序关闭**：`cancelPreview`、`stop`、`sweepExpiredPendingAsyncIfMain`、异步令牌丢弃及公开 `devWatcher.close()` 在移走任何引用前均先取得 `writerGate` 的 `CleanupTicket`（无论主线程还是后台线程，均在票据保护内通过 `useForCleanup` 完成持久化移除归属与提供方撤权）；`beginCloseForGateway()` 通过 `closed.compareAndSet(false, true)` 保持幂等，与直接调用 `devWatcher.close()` 协调避免重复清理或无票据撤权。内部单独维护 `persistedBindingTrees` 记录真实落盘绑定：首次绑定写盘失败产生的内存失败占位不视为跨重开持久绑定，直接关闭（主/后台或先 `devWatcher.close()`）会在有效根租约与目录锁内释放其独占授权；若故障恢复后调用 `resumeTracking` 等重试写入成功，绑定与独占归属一并持久化。运行期 `reloadBindings()` 在 `withWriteFence` 下调用 `reconcileInternal(isStartup = false)`，仅对当前内存中未暂停的 `TEMPORARY` 绑定实时核验 `GRANTED` 后才保持运行态（不解除其他暂停；启动对账 `isStartup = true` 无条件将 `TEMPORARY` 标为 `PERMISSION_LOST`），并完整核对 `bindings`、`pendingPreviews`、`inFlightTreeAcquisitions` 与 `inFlightTreeConfirmations`；仅在离开 `bindingPersistLock` 后按 `treeGrantLockFor -> bindingPersistLock -> stateLock` 锁序回收确为本功能独占且零引用的孤儿目录（宿主已有授权与未知归属永不释放）。若关闭期持久化写盘失败则保留归属记录并在下次安全重开时重试。`FileTtsWriterGate` 严格区分“开始释放”与“释放完成”：`isFullyClosed()` / `awaitClosed()` 仅在 `fileLock.release()`、通道关闭及进程内占用清除全部结束后返回 `true`，无其他写者时随后立即重开零 `WRITER_LOCK_CONFLICT`。
   - **绑定事务与目录引用连续性**：全部绑定写入统一通过 `commitBindingMutation` 在 `bindingPersistLock` 内完成「基于最新内存表读改 → 保存快照 → 同步发布 `bindings`/`persistedOwnedTrees`/`liveBindingsRef`」；严禁以旧对象兜底复活已解除绑定，也严禁在 `stateLock` 内执行磁盘 I/O 或反向取锁。开关与重绑/解绑交错时，后入队列的操作必定看到前序已发布结果。同一目录授权引用在 `previewBind`（`inFlightTreeAcquisitions`）→ `pendingPreviews` → `confirmBind`（`inFlightTreeConfirmations`）→ `bindings` 之间连续交接（短 `stateLock` 原子增减与归零清理）；只有最后一个引用退出且确为本功能独占时才释放一次，宿主已有授权永不释放。
   - **过期扫描拦截**：`pauseBindingIfMatching` 与 `discardPendingConfirmationIfMatching` 强制透传 `ScanContext`（`sessionEpoch`、`invalidationEpoch`、`scanSeq`、`isManualRefresh`），覆盖目录枚举/开流抛 `SecurityException` 与 `!bindingStoreReady` 内存回退路径；在取得 `bindingPersistLock` 之后、写入暂停状态之前再次复核会话、绑定代次与 `scanSeq`，失效扫描严禁暂停有效绑定、严禁撤销新扫描建立的待确认候选、严禁发出迟到 UI 事件。
   - **提交决策与账本持久提交双边界**：`applyImport(confirmation, preCommitGuard)` 在写新包前、配额预留前，以及 `store.ensureCommittedStateProtectedBeforeWrite()` 完成保护（读旧 `commit-ledger.json` 与双副本、必要时修复）之后且真正进入 `store.commitArtifacts(artifacts)` **之前**核对会话/绑定/扫描序号。后者是“决定开始不可取消写入”的最终时刻；`commit-ledger.json` 落盘则是“持久提交生效”时刻。停止或关闭开关在旧账本读取期间发生时，新增 `commitIndexAtomic` 为 0、仓库/绑定/重启均保持旧版且 0 迟到事件；一旦跨过提交账本落盘，仓库真实提交结果与绑定对齐保持不变，仅抑制过期 UI 事件，并将持久化失败等保守暂停信息写入有界脱敏诊断队列 `gw.devWatcher.recentBindingDiagnostics()`。
   - 批量扫描身份冻结：每批扫描在短锁内同时冻结完整绑定身份（含目录、`documentId`、`authInstanceId`、代次、包摘要）与 `bindingEpoch`，同内容重绑后旧文档的后续改动/消失/重授权均不会影响新绑定。
   - 绑定持久化失败：若 `reloadBindings()` 前处于加载失败状态，严禁覆盖写入空表；`unbind` / `setAutoReloadEnabled` / `resumeTracking` 写失败会抛出 `BINDING_PERSISTENCE_FAILED` 并保留原绑定/授权、保守暂停；若仓库已提交但绑定文件写失败，则抛出携带 `committedPluginState` 的 `FileTtsBindingPersistenceException`。
   - 回滚保护：必须经 `gw.rollback(pluginId, expectedGeneration)` 调用，回滚后绑定进入 `ROLLED_BACK_HOLD`，后续补扫不会自动升回新版；需用户明确调用 `gw.devWatcher.resumeTracking(pluginId)` 才恢复跟踪。
5. **关闭（任意线程安全）**：`gw.close()`（先禁新写、失效在途扫描并中止流、关闭调度/监听；若有提交已在执行且未在超时内退出，**保持** `writer.lock` 直到最后写线程退出，杜绝双写者脑裂；可用 `isFullyClosed()` / `awaitClosed(timeoutMs)` 查询）。

### 9.3 G3B → G3B-R1 旧/新调用映射（G4 对齐）
| 旧调用（G3B，已收口移除） | 新调用（G3B-R1） |
|---|---|
| `gw.repository.getPluginState/getProvider/listPluginStates/currentCacheIdentity/recentDiagnostics` | `gw.getPluginState / gw.getProvider / gw.listPluginStates / gw.currentCacheIdentity / gw.recentDiagnostics` |
| `gw.repository.updateNonSecretConfig(id, map)` | `gw.updateNonSecretConfig(id, map)` |
| `gw.repository.putSecret / removeSecret / clearSecrets` 或 `gw.reconfigureSecrets(...)` | `gw.replaceSecrets(state.toSecretWriteExpectation(), secrets)` / `gw.clearSecrets(state.toSecretWriteExpectation())` |
| `gw.secretStore.resetInvalidatedKey()` | `gw.resetInvalidatedSecretKey(health.keyResetToken!!)` |
| `gw.secretStore.listSlotRefs().size` | `gw.secretSlotCount()` |

### 9.4 默认扫描时序与延迟预期
- `ContentObserver` 变更去抖：`debounceMs = 300 ms`。
- 前台周期核对（覆盖不发通知或尺寸/时间戳不变的提供方）：`periodicCheckIntervalMs = 3,000 ms`。
- 预期延迟：有系统通知时约 `300–600 ms`；无通知时不超过约 `3.5 s`。禁止忙轮询、后台常驻服务或按朗读请求扫描。

### 9.5 Android 加密凭据与权限边界
- 独立 Keystore 别名 `legado_file_tts_secrets_v1_aes_gcm`（`AES/GCM/NoPadding`，**AES-256 密钥 + 12 字节随机 IV**，AAD 绑定格式版本与完整 `slotRef`），不复用 `BackupProtectionState` 或 `RelaySecurity`。
- 严格扁平映射：`auth-<uuid>/slot-<uuid>` -> `slot__<authUuid>__<slotUuid>.enc`，限制单槽 32KB 明文 / 64KB 密文 / 32 键，总量 256 槽 / 4MB。
- 读旧槽严禁自动创建新密钥；密钥暂不可用、已失效、密文破损或槽缺失时拒绝受影响合成（传输调用 0 次），不误删其他槽。
- **持久授权按目录管理**：`ownedPersistableTrees` 持久化于 `bindings.json`，通过按目录串行锁（`treeGrantLockFor(treeUri)`，始终在 `stateLock` 外且非主线程）协调取得、验证失败回退、预览取消/过期与最后一个绑定解绑释放；仅在确认本功能独占且最后一个引用结束时释放一次。查询权限异常时返回 `TRANSIENT_ERROR`，不误判为永久失权。
- 仅兼容 `minSdk 24+` 平台 API（无 `java.util.Base64` 或 API 26+ 调用）。
- 当前验证仍为 JVM 测试（临时目录、可控 SAF/调度/密钥夹具与真实 AES-256-GCM 密文读写），未执行真机 Android Keystore、SAF 跨应用授权、掉电或公网实测。

### 9.6 后续真机验收步骤（G4 集成后执行）
1. 在 API 24 与高版本（API 34+）设备安装测试包，从系统文件管理器与第三方云盘/编辑器各选择 `.json` / `.ltp` 导入，验证取消、拒权及无持久授权下的重启保留。
2. 写入凭据并重启应用进程确认可读；变更系统锁屏/生物识别触发 Keystore 失效场景，验证合成拒绝（0 网络请求）及 `diagnoseSecretHealth` → `resetInvalidatedSecretKey(token)` → `replaceSecrets(expectation, ...)` 恢复路径。
3. 绑定 SAF 开发目录，验证编辑器原地保存（含原子替换与临时文件）、同内容重绑、前台 `onStop`/`onStart` 切换、回滚后不自动升回、撤销目录权限后提示重选且保留已验证旧版。
