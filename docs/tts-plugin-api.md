# Legado TTS 插件开发与接入指南（API v2.0.0）

Legado 提供了一套开源、零第三方依赖、同进程加载的 TTS 插件标准（[`:modules:tts-plugin-api`](../modules/tts-plugin-api)）。开发者可以独立构建开源或闭源的伴生插件 APK：

- **无桌面图标、无外部后台进程**：由宿主通过 `PackageManager` 发现占位 `Service` 后，使用 `PathClassLoader` 直接在 Legado 进程内加载 DEX 与原生 `.so`。
- **原生接入完整听书管线**：支持在线/离线/混合合成、流式播放、多角色配音、音色目录与情感风格、试听、响度均衡、语速校正、缓存指纹与失败降级。
- **零网络库冗余**：宿主注入 HTTP（多值响应头）与 WebSocket 桥，插件无需自行打包 OkHttp、Gson 或 Coroutines。
- **版本与最低系统要求**：`API_VERSION = 2`、`API_MINOR_VERSION = 0`，宿主与插件统一要求 `minSdk = 24`（Android 7.0+）。不再保留旧版 `minSdk 21` 的 D8 `$-CC` 二进制兼容桥，旧 v1 插件会被宿主标记为 `API_INCOMPATIBLE` 并提示更新。

---


## 从 v1.x 向 API v2.0.0（Android 7.0+）迁移

宿主已移除旧版 `minSdk 21` D8 `$-CC` 二进制兼容桥，并将 `tts-plugin-api` 升级为 `API_VERSION = 2`、`API_MINOR_VERSION = 0`（制品版本 `2.0.0`）：

1. 所有伴生插件将 `minSdk` 设为 **24** 或更高，使用 `compileOnly` 引用 `tts-plugin-api-2.0.0.jar`。
2. `AndroidManifest.xml` 中 `io.legado.tts.plugin.API_VERSION` 改为 `2`。
3. 如插件提供独立原生配置页（如 WebView 登录、扫码登录、Cookie 池管理、本地参考音频选择器），可实现 `TtsCustomConfigActivityProvider` 并在 `<activity>` 上声明 `io.legado.tts.plugin.ACTION_TTS_PLUGIN_CONFIG`（或同时在 Service 上声明 `io.legado.tts.plugin.CONFIG_ACTIVITY`）。宿主通过 `startActivityForResult` 拉起该页面并将回传的 `EXTRA_RESULT_CONFIG_JSON` 合并保存进对应引擎配置（值为 `null` 表示删除该键）。

---

## 1. 快速开始（5 分钟接入最小插件）

### 1.1 引入 API 依赖（必须使用 `compileOnly`）

> **重要**：无论采用哪种方式，插件工程都**必须使用 `compileOnly`**，禁止使用 `implementation`。只有这样，运行时才能通过双亲委派共用宿主 Legado 的 API 接口类（`TtsPluginFactory::class.java.classLoader`）；否则会在加载入口类时抛出 `ClassCastException`。

**方式 1（推荐，无需 GitHub Token）：直接下载 Release JAR**

> AGP 8+ 不支持对本地 `.aar` 使用 `compileOnly files(...)`，因此本地文件依赖请使用 Release 资产里的 `.jar`；`.aar` 保留给 Maven / GitHub Packages 使用。

- Release 页面：`https://github.com/onestao/legado/releases/tag/tts-plugin-api-v2.0.0`
- 直接下载 JAR：`https://github.com/onestao/legado/releases/download/tts-plugin-api-v2.0.0/tts-plugin-api-2.0.0.jar`
- 校验文件：`https://github.com/onestao/legado/releases/download/tts-plugin-api-v2.0.0/SHA256SUMS.txt`

将下载后的 JAR 放入 `app/libs/tts-plugin-api.jar`：

```gradle
dependencies {
    compileOnly files("libs/tts-plugin-api.jar")
}
```

**方式 2：GitHub Packages Maven**

```gradle
// settings.gradle
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven {
            url = uri("https://maven.pkg.github.com/onestao/legado")
            credentials {
                username = System.getenv("GITHUB_ACTOR") ?: findProperty("gpr.user")?.toString()
                password = System.getenv("GITHUB_TOKEN") ?: findProperty("gpr.key")?.toString()
            }
        }
    }
}

// app/build.gradle
dependencies {
    compileOnly("io.legado.tts:tts-plugin-api:1.1.0")
}
```

**方式 3：同仓库子模块调试**

```gradle
dependencies {
    compileOnly project(":modules:tts-plugin-api")
}
```

### 1.2 最小插件工程结构

```text
my-legado-tts-plugin/
├── app/
│   ├── build.gradle
│   ├── proguard-rules.pro
│   ├── libs/
│   │   └── tts-plugin-api.jar
│   └── src/main/
│       ├── AndroidManifest.xml
│       └── java/com/example/tts/
│           ├── PluginDescriptorService.kt
│           └── MyTtsPluginFactory.kt
├── build.gradle
└── settings.gradle
```

### 1.3 `app/build.gradle` 模板

> **新插件建议使用 `minSdk = 24`（Android 7.0）。** 新版 Legado 宿主最低 Android 7.0，插件与宿主在同一进程执行。插件仍可根据自身依赖选择更高的最低版本，但不能假设不同最低系统版本的独立 APK 具有相同的 DEX 接口默认方法实现。

```gradle
plugins {
    id 'com.android.application'
    id 'org.jetbrains.kotlin.android'
}

android {
    namespace = 'com.example.tts'
    compileSdk = 36

    defaultConfig {
        applicationId = 'com.example.tts'
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = '1.0.0'

        ndk {
            abiFilters 'arm64-v8a'
        }
    }

    signingConfigs {
        release {
            if (project.hasProperty("PLUGIN_STORE_FILE")) {
                storeFile file(project.property("PLUGIN_STORE_FILE"))
                storePassword project.property("PLUGIN_STORE_PASSWORD")
                keyAlias project.property("PLUGIN_KEY_ALIAS")
                keyPassword project.property("PLUGIN_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            if (project.hasProperty("PLUGIN_STORE_FILE")) {
                signingConfig signingConfigs.release
            }
            minifyEnabled false
            proguardFiles getDefaultProguardFile('proguard-android-optimize.txt'), 'proguard-rules.pro'
        }
        debug {
            minifyEnabled false
        }
    }

    compileOptions {
        sourceCompatibility JavaVersion.VERSION_17
        targetCompatibility JavaVersion.VERSION_17
    }

    kotlin {
        jvmToolchain(17)
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }
}

dependencies {
    compileOnly files("libs/tts-plugin-api.jar")
    compileOnly 'androidx.annotation:annotation:1.9.1'
}
```

**Android 15 / 16（`targetSdk 36`）原生 `.so` 注意事项：**
- 若打包原生 `.so`，请使用 **AGP 8.5+ / NDK r28+** 以满足 **16KB 页对齐**；
- 仅建议保留 `arm64-v8a`，并优先静态链接 C++ 运行时，避免与宿主 `libc++_shared.so` 版本冲突。

### 1.4 `AndroidManifest.xml` 与占位 `Service`

在插件 APK 中声明一个导出的占位 `Service`（**不需要任何启动/绑定逻辑**，仅用于 `PackageManager` 发现）及 `<meta-data>`：

```xml
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application android:label="示例 TTS 插件">
        <service
            android:name=".PluginDescriptorService"
            android:exported="true"
            android:enabled="true">
            <intent-filter>
                <action android:name="io.legado.tts.plugin.ACTION_TTS_PLUGIN" />
            </intent-filter>
            <meta-data
                android:name="io.legado.tts.plugin.API_VERSION"
                android:value="1" />
            <meta-data
                android:name="io.legado.tts.plugin.FACTORY_CLASS"
                android:value="com.example.tts.MyTtsPluginFactory" />
            <meta-data
                android:name="io.legado.tts.plugin.DISPLAY_NAME"
                android:value="示例语音插件" />
            <meta-data
                android:name="io.legado.tts.plugin.DESCRIPTION"
                android:value="提供自定义在线/离线 TTS 合成后端" />
        </service>
    </application>
</manifest>
```

对应的空服务实现 `PluginDescriptorService.kt`：

```kotlin
package com.example.tts

import android.app.Service
import android.content.Intent
import android.os.IBinder

class PluginDescriptorService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
}
```

### 1.5 `proguard-rules.pro`（开启 R8/混淆时必配）

API 模块本身通过 [consumer-rules.pro](../modules/tts-plugin-api/consumer-rules.pro) 保留了 `io.legado.tts.plugin.api.**`。插件如开启 `minifyEnabled true`，需额外保留入口工厂类及其无参构造函数与 JNI 类：

```proguard
-keep class com.example.tts.MyTtsPluginFactory {
    public <init>();
}
-keep class com.example.tts.PluginDescriptorService { *; }
# 若有 JNI 绑定类，一并保留
# -keepclasseswithmembernames class * { native <methods>; }
```

---

## 2. 完整 API 参考（v1.1.0）

包名统一为 `io.legado.tts.plugin.api`。

### 2.1 `TtsPluginContract`

| 常量 | 值 | 说明 |
|---|---|---|
| `API_VERSION` | `2` | 主契约版本（宿主严格相等校验） |
| `API_MINOR_VERSION` | `0` | 次版本号（向后兼容增量扩展） |
| `ACTION_TTS_PLUGIN` | `"io.legado.tts.plugin.ACTION_TTS_PLUGIN"` | 占位 `Service` Intent Action |
| `ACTION_TTS_PLUGIN_CONFIG` | `"io.legado.tts.plugin.ACTION_TTS_PLUGIN_CONFIG"` | 插件原生配置 Activity Intent Action |
| `META_API_VERSION` | `"io.legado.tts.plugin.API_VERSION"` | 必填，对应 `API_VERSION` |
| `META_FACTORY_CLASS` | `"io.legado.tts.plugin.FACTORY_CLASS"` | 必填，`TtsPluginFactory` 全限定类名 |
| `META_DISPLAY_NAME` | `"io.legado.tts.plugin.DISPLAY_NAME"` | 插件显示名称 |
| `META_DESCRIPTION` | `"io.legado.tts.plugin.DESCRIPTION"` | 插件简介 |
| `META_CONFIG_ACTIVITY` | `"io.legado.tts.plugin.CONFIG_ACTIVITY"` | 可选，插件默认原生配置 Activity 类名 |
| `EXTRA_ENGINE_CODE` | `"io.legado.tts.plugin.extra.ENGINE_CODE"` | 拉起配置页时传入的引擎代码 |
| `EXTRA_ENGINE_NAME` | `"io.legado.tts.plugin.extra.ENGINE_NAME"` | 拉起配置页时传入的引擎名称 |
| `EXTRA_ENGINE_CONFIG_JSON` | `"io.legado.tts.plugin.extra.ENGINE_CONFIG_JSON"` | 拉起配置页时传入的当前配置 JSON |
| `EXTRA_RESULT_CONFIG_JSON` | `"io.legado.tts.plugin.extra.RESULT_CONFIG_JSON"` | 配置页 `RESULT_OK` 回传的增量配置 JSON（`null` 表示删除键） |
| `EXTRA_RESULT_MESSAGE` | `"io.legado.tts.plugin.extra.RESULT_MESSAGE"` | 配置页可选回传提示文案 |
| `CAP_WEBSOCKET` | `"websocket"` | 宿主提供 `webSocketBridge` |
| `CAP_HTTP_DETAILED` | `"http_detailed"` | 宿主支持 `executeDetailed` |
| `CAP_STREAMING` | `"streaming"` | 宿主支持 `TtsStreamingEngineProvider` |
| `CAP_DIAGNOSTICS` | `"diagnostics"` | 宿主支持 `TtsDiagnosticProvider` |
| `CAP_DYNAMIC_SPEAKERS` | `"dynamic_speakers"` | 宿主支持 `TtsDynamicSpeakerProvider` |
| `CAP_RICH_CONFIG` | `"rich_config"` | 宿主支持 `TtsRichConfigProvider` |
| `CAP_CONFIG_LISTENER` | `"config_listener"` | 宿主支持 `TtsConfigurableProvider` |
| `CAP_CONFIG_ACTIVITY` | `"config_activity"` | 宿主支持 `TtsCustomConfigActivityProvider` 原生配置页 |

### 2.2 `TtsPluginFactory`

宿主加载 `META_FACTORY_CLASS` 后通过无参构造实例化，并校验 `apiVersion == TtsPluginContract.API_VERSION`：

```kotlin
interface TtsPluginFactory {
    val apiVersion: Int
        get() = TtsPluginContract.API_VERSION

    val pluginId: String
    val displayName: String

    fun createProviders(host: TtsPluginHost): List<TtsEngineProvider>

    fun createPackImporters(host: TtsPluginHost): List<TtsVoicePackImporter> = emptyList()
}
```

### 2.3 `TtsPluginHost`

由宿主创建并传入 `createProviders` / `createPackImporters`：

| 成员 | 说明 |
|---|---|
| `apiVersion: Int` | 宿主主版本（`1`） |
| `apiMinorVersion: Int` | 宿主次版本（`1`） |
| `capabilities: Set<String>` | 宿主支持的可选能力集合（见上表 `CAP_*`） |
| `hostContext: Context` | 宿主应用 Context（用于系统服务、网络等） |
| `pluginContext: Context` | 插件自身 Context（**读取插件自身 `assets`/`res` 请用它**） |
| `httpBridge: TtsHttpBridge` | 复用宿主 OkHttp 客户端（含代理与 DoH 配置） |
| `webSocketBridge: TtsWebSocketBridge` | 复用宿主 OkHttp WebSocket 栈 |
| `getEngineDataDir(engineCode): File` | 按 `engineCode` 隔离的持久数据目录（`filesDir/tts_plugin_data/<safe>`，自动创建） |
| `getEngineCacheDir(engineCode): File` | 按 `engineCode` 隔离的缓存目录（`cacheDir/tts_plugin_cache/<safe>`，自动创建） |
| `getPackDir(engineCode): File?` | 已导入且存在的语音包解压目录（无包返回 `null`） |
| `getEngineConfig(engineCode): Map<String, String>` | 读取用户保存的引擎配置（自动合入字段默认值） |
| `log(level, tag, message, throwable?)` | 写入 Legado 日志（`level >= Log.ERROR` 写入错误日志，其余写入调试日志） |

### 2.4 `TtsEngineProvider`

```kotlin
interface TtsEngineProvider {
    val descriptor: TtsEngineDescriptor

    fun supportsEngine(engineCode: String): Boolean =
        descriptor.engineCode.equals(engineCode, ignoreCase = true)

    fun builtInSpeakers(): List<TtsSpeakerDescriptor> = emptyList()

    fun validatePack(packDir: File): Boolean = true

    fun synthesize(
        request: TtsSynthesisRequest,
        cancellation: TtsCancellationSignal
    ): TtsAudioData

    fun cancel(requestId: String) = Unit

    fun release() = Unit
}
```

### 2.5 核心数据模型（`TtsEngineModels.kt`）

- **`TtsEngineMode`**：`ONLINE`、`OFFLINE`、`HYBRID`。
- **`TtsEngineDescriptor`**：`engineCode`、`displayName`、`mode`、`supportsVoicePack`、`maxConcurrency`（宿主钳位 `1..8`）、`configFields: List<TtsConfigField>`、`description`。
- **`TtsConfigField`**：基础字段 `key`、`label`、`hint`、`secret`、`defaultValue`、`required`。
- **`TtsVoiceStyle`**：`code`、`name`、`paramKey`（默认 `"style"`）。
- **`TtsSpeakerDescriptor`**：
  - `code`、`name`、`groupName`、`gender`（`GENDER_UNKNOWN = 0`、`GENDER_FEMALE = 1`、`GENDER_MALE = 2`、`GENDER_NEUTRAL = 3`）
  - `locale`（默认 `"zh-CN"`）、`sampleRate`（默认 `24000`）、`param`
  - `defaultSpeed`、`defaultPitch`、`defaultVolume`（默认 `1.0f`）
  - `isOnline`、`description`、`avatarPath`、`tags: List<String>`、`styles: List<TtsVoiceStyle>`
- **`TtsVoicePackData`**：`engineCode`、`engineName`、`engineType`（默认 `"inner"`）、`note`、`packDir`、`speakers`、`isOfflinePack`。
- **`TtsSynthesisRequest`**：`requestId`、`engineCode`、`speakerCode`、`speakerName`、`speakerParam`、`emotionTag`、`emotionName`、`extendParams`、`text`、`speed`、`pitch`、`volume`、`sampleRate`、`locale`、`packDir`、`engineConfig`。
- **`TtsAudioData`**：
  - `TtsAudioData.Encoded(mimeType: String, bytes: ByteArray)`（MP3/OGG/WAV/OPUS 等）
  - `TtsAudioData.Pcm16Mono(sampleRate: Int, bytes: ByteArray)`（16-bit LE 单声道 PCM，宿主自动封装标准 44 字节 RIFF/WAVE 头）
- **异常**：
  - `TtsPluginException(message, cause = null, retryable = false)`（设为 `retryable = true` 时宿主会做有界重试）
  - `TtsPluginCancelledException(message = "Synthesis cancelled")`（宿主视为取消，不重试）

### 2.6 `TtsCancellationSignal`

线程安全取消令牌，支持多监听器：
- `val isCancelled: Boolean`
- `fun cancel()`
- `fun setOnCancelListener(listener: () -> Unit)`（若已取消会立即回调）
- `fun throwIfCancelled()`（抛出 `TtsPluginCancelledException`）

### 2.7 `TtsHttpBridge`

```kotlin
interface TtsHttpBridge {
    fun execute(
        request: TtsHttpRequest,
        cancellation: TtsCancellationSignal? = null
    ): TtsHttpResponse

    fun executeDetailed(
        request: TtsHttpRequest,
        options: TtsHttpOptions = TtsHttpOptions(),
        cancellation: TtsCancellationSignal? = null
    ): TtsHttpMultiResponse
}
```

- `TtsHttpRequest`：`url`、`method`（默认 `"GET"`）、`headers`、`body: ByteArray?`、`contentType: String?`、`connectTimeoutMs`（默认 `15_000`，宿主钳位 `1_000..120_000`）、`readTimeoutMs`（默认 `30_000`，宿主钳位 `1_000..300_000`）。
- `TtsHttpOptions`：`followRedirects: Boolean = true`、`maxResponseBytes: Int = 16 * 1024 * 1024`（宿主钳位 `64 KiB..32 MiB`）。
- `TtsHttpMultiResponse`：保留多值响应头 `Map<String, List<String>>`（例如多条 `Set-Cookie`），提供大小写不敏感辅助方法 `headerValues(name)` 与 `firstHeader(name)`。

### 2.8 `TtsWebSocketBridge`

```kotlin
data class TtsWebSocketRequest(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val connectTimeoutMs: Int = 15_000,
    val readTimeoutMs: Int = 30_000,
    val pingIntervalMs: Int = 0
)

interface TtsWebSocketSession {
    fun sendText(text: String): Boolean
    fun sendBinary(bytes: ByteArray): Boolean
    fun close(code: Int = 1000, reason: String = ""): Boolean
    fun cancel()
}

interface TtsWebSocketListener {
    fun onOpen(session: TtsWebSocketSession)
    fun onTextMessage(session: TtsWebSocketSession, text: String) = Unit
    fun onBinaryMessage(session: TtsWebSocketSession, bytes: ByteArray) = Unit
    fun onClosing(session: TtsWebSocketSession, code: Int, reason: String) = Unit
    fun onClosed(session: TtsWebSocketSession, code: Int, reason: String) = Unit
    fun onFailure(
        session: TtsWebSocketSession,
        error: Throwable,
        responseCode: Int? = null,
        responseBody: String? = null
    )
}

interface TtsWebSocketBridge {
    fun connect(
        request: TtsWebSocketRequest,
        listener: TtsWebSocketListener,
        cancellation: TtsCancellationSignal? = null
    ): TtsWebSocketSession
}
```

### 2.9 v1.1 可选扩展接口（`TtsEngineExtensions.kt`）

Provider 可按需多实现以下接口（建议先检查 `host.capabilities`）：

| 接口 | 能力常量 | 用途与方法 |
|---|---|---|
| `TtsRichConfigProvider` | `CAP_RICH_CONFIG` | `richConfigFields(): List<TtsRichConfigField>`，优先于 `descriptor.configFields`。支持 `TtsConfigInputType`：`TEXT`、`SECRET`、`MULTILINE`、`NUMBER`、`BOOLEAN`、`SELECT`（配 `options: List<TtsConfigOption>`） |
| `TtsConfigurableProvider` | `CAP_CONFIG_LISTENER` | `onConfigChanged(engineConfig: Map<String, String>)`，用户在 UI 保存配置后立即触发（适合清理 token 缓存或标记重载） |
| `TtsDiagnosticProvider` | `CAP_DIAGNOSTICS` | `checkHealth(engineConfig, packDir, cancellation): TtsEngineHealth(ok, message, latencyMs, details)`，UI 一键测试连通性/模型就绪状态（宿主超时 `15s`） |
| `TtsDynamicSpeakerProvider` | `CAP_DYNAMIC_SPEAKERS` | `fetchSpeakers(engineConfig, packDir, cancellation): List<TtsSpeakerDescriptor>`，UI 一键刷新音色目录并保留用户调音值（宿主超时 `20s`） |
| `TtsStreamingEngineProvider` | `CAP_STREAMING` | `synthesizeStream(request, sink: TtsAudioStreamSink, cancellation)`；`sink` 提供 `onAudioHeader(mimeType, sampleRate, isRawPcm16Mono)`、`onAudioChunk(bytes, offset, length)`、`onComplete()` |
| `TtsCustomConfigActivityProvider` | `CAP_CONFIG_ACTIVITY` | `customConfigEntry(engineCode): TtsCustomConfigEntry?`；返回插件原生配置 `Activity` 类名与按钮文案，宿主通过 `startActivityForResult` 拉起并合并回传 JSON |

### 2.10 `TtsVoicePackImporter`

```kotlin
interface TtsVoicePackImporter {
    val importerId: String
    val displayName: String

    fun canImport(archiveFile: File, entryNames: Set<String>): Boolean

    fun importPack(archiveFile: File, targetRootDir: File): List<TtsVoicePackData>
}
```

宿主在导入语音包时会**优先询问插件贡献的导入器**，未命中再回退到内置 `MultiTtsPackImporter`。

---

## 3. 完整场景示例

### 3.1 入口工厂：`TtsPluginFactory`

```kotlin
package com.example.tts

import io.legado.tts.plugin.api.TtsEngineProvider
import io.legado.tts.plugin.api.TtsPluginFactory
import io.legado.tts.plugin.api.TtsPluginHost
import io.legado.tts.plugin.api.TtsVoicePackImporter

class MyTtsPluginFactory : TtsPluginFactory {
    override val pluginId = "com.example.tts"
    override val displayName = "示例语音插件"

    override fun createProviders(host: TtsPluginHost): List<TtsEngineProvider> {
        return listOf(
            MyOnlineEngine(host),
            MyStreamingWsEngine(host),
            MyOfflineEngine(host)
        )
    }

    override fun createPackImporters(host: TtsPluginHost): List<TtsVoicePackImporter> {
        return listOf(MyCustomPackImporter())
    }
}
```

### 3.2 在线 HTTP 引擎（富配置 + 诊断 + 动态音色 + 配置监听）

```kotlin
class MyOnlineEngine(private val host: TtsPluginHost) :
    TtsEngineProvider,
    TtsRichConfigProvider,
    TtsConfigurableProvider,
    TtsDiagnosticProvider,
    TtsDynamicSpeakerProvider {

    @Volatile
    private var cachedToken: String? = null

    override val descriptor = TtsEngineDescriptor(
        engineCode = "my_online",
        displayName = "示例在线引擎",
        mode = TtsEngineMode.ONLINE,
        supportsVoicePack = true,
        maxConcurrency = 2,
        description = "通过 HTTP API 合成语音"
    )

    override fun richConfigFields(): List<TtsRichConfigField> = listOf(
        TtsRichConfigField(
            key = "endpoint",
            label = "API 地址",
            type = TtsConfigInputType.TEXT,
            hint = "https://tts.example.com/v1/synthesize",
            required = true
        ),
        TtsRichConfigField(
            key = "apiKey",
            label = "API Key",
            type = TtsConfigInputType.SECRET,
            required = true
        ),
        TtsRichConfigField(
            key = "format",
            label = "输出格式",
            type = TtsConfigInputType.SELECT,
            defaultValue = "mp3",
            options = listOf(
                TtsConfigOption("mp3", "MP3"),
                TtsConfigOption("wav", "WAV")
            )
        ),
        TtsRichConfigField(
            key = "followRedirects",
            label = "跟随重定向",
            type = TtsConfigInputType.BOOLEAN,
            defaultValue = "true"
        )
    )

    override fun onConfigChanged(engineConfig: Map<String, String>) {
        cachedToken = null
    }

    override fun checkHealth(
        engineConfig: Map<String, String>,
        packDir: File?,
        cancellation: TtsCancellationSignal
    ): TtsEngineHealth {
        val endpoint = engineConfig["endpoint"].orEmpty().trim()
        if (endpoint.isEmpty()) {
            return TtsEngineHealth(ok = false, message = "请先填写 API 地址")
        }
        val t0 = System.currentTimeMillis()
        val resp = host.httpBridge.executeDetailed(
            request = TtsHttpRequest(url = endpoint, method = "HEAD"),
            options = TtsHttpOptions(followRedirects = engineConfig["followRedirects"] != "false"),
            cancellation = cancellation
        )
        return TtsEngineHealth(
            ok = resp.code in 200..399,
            message = "HTTP ${resp.code}",
            latencyMs = System.currentTimeMillis() - t0,
            details = mapOf("server" to (resp.firstHeader("Server") ?: "unknown"))
        )
    }

    override fun fetchSpeakers(
        engineConfig: Map<String, String>,
        packDir: File?,
        cancellation: TtsCancellationSignal
    ): List<TtsSpeakerDescriptor> {
        cancellation.throwIfCancelled()
        return listOf(
            TtsSpeakerDescriptor(
                code = "xiaoming",
                name = "小明",
                groupName = "男声",
                gender = TtsSpeakerDescriptor.GENDER_MALE,
                styles = listOf(TtsVoiceStyle("calm", "沉稳"), TtsVoiceStyle("cheerful", "开朗"))
            )
        )
    }

    override fun synthesize(
        request: TtsSynthesisRequest,
        cancellation: TtsCancellationSignal
    ): TtsAudioData {
        cancellation.throwIfCancelled()
        val endpoint = request.engineConfig["endpoint"].orEmpty().trim()
        val apiKey = request.engineConfig["apiKey"].orEmpty().trim()
        val payload = """{"voice":"${request.speakerCode}","text":${quoteJson(request.text)},"speed":${request.speed}}"""
        val resp = host.httpBridge.executeDetailed(
            request = TtsHttpRequest(
                url = endpoint,
                method = "POST",
                headers = mapOf("Authorization" to "Bearer $apiKey"),
                contentType = "application/json; charset=utf-8",
                body = payload.toByteArray(Charsets.UTF_8)
            ),
            options = TtsHttpOptions(
                followRedirects = request.engineConfig["followRedirects"] != "false",
                maxResponseBytes = 16 * 1024 * 1024
            ),
            cancellation = cancellation
        )
        if (resp.code !in 200..299) {
            throw TtsPluginException(
                message = "合成失败：HTTP ${resp.code}",
                retryable = resp.code == 429 || resp.code >= 500
            )
        }
        return TtsAudioData.Encoded(
            mimeType = resp.contentType ?: "audio/mpeg",
            bytes = resp.body
        )
    }

    private fun quoteJson(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
}
```

### 3.3 WebSocket 增量流式引擎

```kotlin
class MyStreamingWsEngine(private val host: TtsPluginHost) :
    TtsEngineProvider,
    TtsStreamingEngineProvider {

    override val descriptor = TtsEngineDescriptor(
        engineCode = "my_ws_stream",
        displayName = "示例流式引擎",
        mode = TtsEngineMode.ONLINE,
        maxConcurrency = 2
    )

    override fun synthesizeStream(
        request: TtsSynthesisRequest,
        sink: TtsAudioStreamSink,
        cancellation: TtsCancellationSignal
    ) {
        if (!host.capabilities.contains(TtsPluginContract.CAP_WEBSOCKET)) {
            throw TtsPluginException("当前宿主不支持 WebSocket 桥")
        }
        val done = CountDownLatch(1)
        var failure: Throwable? = null
        sink.onAudioHeader(mimeType = "audio/mpeg", sampleRate = request.sampleRate, isRawPcm16Mono = false)

        val session = host.webSocketBridge.connect(
            request = TtsWebSocketRequest(
                url = "wss://tts.example.com/stream",
                headers = mapOf("Authorization" to "Bearer ${request.engineConfig["apiKey"].orEmpty()}"),
                pingIntervalMs = 15_000
            ),
            listener = object : TtsWebSocketListener {
                override fun onOpen(session: TtsWebSocketSession) {
                    session.sendText("""{"voice":"${request.speakerCode}","text":"${request.text}"}""")
                }

                override fun onBinaryMessage(session: TtsWebSocketSession, bytes: ByteArray) {
                    sink.onAudioChunk(bytes)
                }

                override fun onClosed(session: TtsWebSocketSession, code: Int, reason: String) {
                    done.countDown()
                }

                override fun onFailure(
                    session: TtsWebSocketSession,
                    error: Throwable,
                    responseCode: Int?,
                    responseBody: String?
                ) {
                    failure = TtsPluginException(
                        message = "WebSocket 失败（HTTP ${responseCode ?: "-"}）：${error.message}",
                        cause = error,
                        retryable = (responseCode ?: 500) >= 500
                    )
                    done.countDown()
                }
            },
            cancellation = cancellation
        )

        cancellation.setOnCancelListener { session.cancel() }
        done.await()
        cancellation.throwIfCancelled()
        failure?.let { throw it }
        sink.onComplete()
    }

    override fun synthesize(
        request: TtsSynthesisRequest,
        cancellation: TtsCancellationSignal
    ): TtsAudioData {
        val out = ByteArrayOutputStream()
        var mime = "audio/mpeg"
        synthesizeStream(request, object : TtsAudioStreamSink {
            override fun onAudioHeader(mimeType: String, sampleRate: Int, isRawPcm16Mono: Boolean) {
                mime = mimeType
            }
            override fun onAudioChunk(bytes: ByteArray, offset: Int, length: Int) {
                out.write(bytes, offset, length)
            }
            override fun onComplete() = Unit
        }, cancellation)
        return TtsAudioData.Encoded(mime, out.toByteArray())
    }
}
```

### 3.4 离线 `.so` / 模型引擎（返回 PCM16）

```kotlin
class MyOfflineEngine(private val host: TtsPluginHost) : TtsEngineProvider {
    override val descriptor = TtsEngineDescriptor(
        engineCode = "my_offline",
        displayName = "示例离线引擎",
        mode = TtsEngineMode.OFFLINE,
        supportsVoicePack = true,
        maxConcurrency = 1 // 本地推理建议限制并发为 1
    )

    override fun validatePack(packDir: File): Boolean {
        return File(packDir, "model.onnx").isFile
    }

    override fun synthesize(
        request: TtsSynthesisRequest,
        cancellation: TtsCancellationSignal
    ): TtsAudioData {
        val packDir = request.packDir
            ?: throw TtsPluginException("请先导入对应的离线语音包")
        if (!validatePack(packDir)) {
            throw TtsPluginException("语音包缺少 model.onnx")
        }
        cancellation.throwIfCancelled()
        // 执行本地推理并输出 16-bit LE mono PCM；宿主会自动补写 WAV 头
        val pcm: ByteArray = ByteArray(0) // 替换为真实 PCM 数据
        return TtsAudioData.Pcm16Mono(sampleRate = request.sampleRate, bytes = pcm)
    }

    override fun release() {
        // 插件卸载或停用时释放原生模型会话
    }
}
```

---

## 4. 宿主运行时约定与行为边界

| 机制 | 宿主实际行为 |
|---|---|
| **线程模型** | 合成、流式、诊断、动态拉音色均在 `Dispatchers.IO` 调用；插件内共享缓存或原生句柄必须自行保证线程安全 |
| **并发控制** | `descriptor.maxConcurrency` 会被宿主钳位在 `1..8` |
| **路由匹配** | `engineCode` 大小写不敏感；先尝试精确匹配，再按注册顺序用 `supportsEngine(code)` 匹配。多插件注册同一 `engineCode` 时，卸载其中之一会自动恢复其余已加载插件的所有权 |
| **单引擎启停** | 用户可在插件管理中单独启停某个子引擎，无需卸载插件或删除语音包 |
| **语速换算** | `request.speed = ((speechRate / 10f).coerceIn(0.25f, 3.0f) * speakerSpeed).coerceIn(0.25f, 3.0f)`，播放端快捷语速校正不会二次乘算 |
| **重试策略** | 仅当 `synthesize` 抛出 `TtsPluginException(retryable = true)` 时宿主会重试，最多尝试 **3 次**（退避 `500 ms`、`1200 ms`）；`TtsPluginCancelledException` 不重试 |
| **取消与作用域** | 取消时宿主先触发 `cancellation.cancel()`，再调用 `provider.cancel(requestId)`。按作用域隔离：朗读（`read_aloud`）、试听（`sample`）、AI 对话（`ai_chat`）、诊断（`diagnostic`），互不误杀 |
| **流式音频限制** | 编码流（MP3/OGG 等）通过管道边收边播；`isRawPcm16Mono = true` 时宿主会缓冲并自动封装 WAV 头（PCM 上限 **32 MiB**） |
| **缓存指纹** | 音频缓存键自动纳入 `插件包名:versionCode`、引擎 `configJson`、`updatedAt` 以及音色 `speed`/`pitch`/`volume`/`param`/`extendUiJson`，改配置自动失效旧缓存 |

---

## 5. MultiTTS 语音包格式与字段映射

宿主内置 `MultiTtsPackImporter`，导入 MultiTTS `.zip`（`config.yaml` + 可选 `engines.yaml`）时使用安全子集 YAML 解析器剥离 `!!org.nobody.multitts.*` Java 类标签，并执行以下安全防护：
- 路径归一化与 **Zip Slip 防护**；
- 最大条目数上限 **`20,000`**；
- 总解压字节上限 **`4 GiB`**；
- 先解压到临时目录，校验通过后再原子替换目标目录 `filesDir/tts_packs/<engineCode>/`。

字段映射表：

| MultiTTS 字段 | `TtsSpeakerDescriptor` / `TtsSynthesisRequest` |
|---|---|
| `Engine.code` | `engineCode` |
| `Speaker.code` | `speakerCode` |
| `Speaker.name` | `speakerName` |
| `Speaker.param` | `speakerParam` |
| `Speaker.gender`（`0` 女 / `1` 男） | `gender`（`GENDER_FEMALE = 1` / `GENDER_MALE = 2`） |
| `Speaker.type`（`0` 离线 / `1` 在线） | `isOnline` |
| `Speaker.sampleRate` | `sampleRate` |
| `Speaker.speed` / `pitch` / `volume` | `defaultSpeed` / `defaultPitch` / `defaultVolume` |
| `Speaker.extendUI`（JSON `candidate`） | `styles`，选中项填入 `emotionTag` 及 `extendParams[paramKey]` |
| 包内头像与离线模型文件 | 解压至 `filesDir/tts_packs/<engineCode>/`，通过 `request.packDir` 传入 |

---

## 6. 安全模型、状态机与排错

### 6.1 信任与签名锁定
1. 新安装的插件 APK 默认处于 **`DISABLED`**，不会自动加载代码。
2. 用户在「朗读引擎管理 → 插件管理」首次启用时，界面会展示完整的 **签名证书 SHA-256 指纹** 与同进程风险提示。
3. 确认启用后指纹写入本地 `tts_plugin_trust` 表；后续若插件 APK 被更换签名，宿主会拒绝加载并标记 `CERT_MISMATCH`。
4. 插件 `createProviders`、`synthesize`、`release` 抛出的异常都会被宿主捕获隔离，不会导致 Legado 启动崩溃。
5. 宿主监听 `ACTION_PACKAGE_*` 广播，插件安装/更新/卸载会自动热感知并刷新目录。

### 6.2 插件状态排查（`TtsPluginStatus`）

| 状态 | 含义 | 处理方式 |
|---|---|---|
| `DISABLED` | 已发现但用户未启用 | 在插件管理页核对签名后开启总开关 |
| `LOADED` | 校验通过并已注册 Provider | 正常使用；如无声音可点「诊断」或检查子引擎开关 |
| `CERT_MISMATCH` | 安装包签名 SHA-256 与首次启用时不一致 | 确认使用同一 Keystore 签名；如确属更换签名需在 UI 确认重新信任 |
| `API_INCOMPATIBLE` | `META_API_VERSION` 或 `factory.apiVersion != 2` | 对齐 `API_VERSION = 2` 并使用 `minSdk 24` 重新编译 |
| `LOAD_ERROR` | 类加载、实例化或 `createProviders` 抛出异常 | 检查 `FACTORY_CLASS` 拼写、混淆规则、`compileOnly` 配置与错误详情 |

### 6.3 常见问题

- **`ClassCastException: ... cannot be cast to TtsPluginFactory`**：插件误用了 `implementation` 把 API 打进了自己的 APK；改为 `compileOnly`。
- **`ClassNotFoundException`**：检查 `AndroidManifest.xml` 中 `META_FACTORY_CLASS` 是否为完整类名，以及 R8/ProGuard 是否保留了无参构造。
- **Android 15/16 加载 `.so` 失败**：检查 `.so` 是否按 16KB 页对齐（AGP 8.5+ / NDK r28+），以及 `useLegacyPackaging = false`。
- **修改配置后音频没变**：检查是否使用了宿主合成（插件配置变更会自动刷新 `cacheFingerprint`）；若插件内部自行缓存了 token/会话，请实现 `TtsConfigurableProvider.onConfigChanged`。

---

## 7. CI 构建与独立插件仓解耦发布

### 7.1 在 Legado 主仓发布 API

本仓库已内置 [.github/workflows/publish-tts-plugin-api.yml](../.github/workflows/publish-tts-plugin-api.yml)：
- **打 Tag 自动发布**：推送 `tts-plugin-api-v1.1.0`（或后续版本标签）；
- **手动触发**：GitHub → Actions → `Publish TTS Plugin API` → Run workflow。

产物包括 `tts-plugin-api-<ver>.jar`、`.aar`、`-sources.jar`、`.pom`、`SHA256SUMS.txt` 以及 GitHub Packages `io.legado.tts:tts-plugin-api:<ver>`。

### 7.2 一次性生成插件固定签名 Keystore

避免每次构建换签名导致宿主触发 `CERT_MISMATCH`：

```bash
keytool -genkeypair -v \
  -keystore plugin-release.jks \
  -alias ttsplugin \
  -keyalg RSA -keysize 2048 -validity 10000

# Linux/macOS 生成 Base64 填入 Secret KEYSTORE_BASE64
base64 -w 0 plugin-release.jks

# Windows PowerShell 生成 Base64 填入 Secret KEYSTORE_BASE64
[Convert]::ToBase64String([IO.File]::ReadAllBytes("plugin-release.jks"))
```

在插件仓库 `Settings → Secrets and variables → Actions` 配置：`KEYSTORE_BASE64`、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`。

### 7.3 插件仓库 `.github/workflows/build-plugin.yml` 模板

```yaml
name: Build TTS Plugin APK

on:
  push:
    branches: [ main ]
    tags: [ 'v*' ]
  workflow_dispatch:

permissions:
  contents: write

env:
  LEGADO_REPO: "onestao/legado"
  API_VERSION: "1.1.0"

jobs:
  build:
    runs-on: ubuntu-latest

    steps:
      - name: Checkout plugin repo
        uses: actions/checkout@v4

      - name: Set up JDK 17
        uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: 17
          cache: gradle

      - name: Download standard tts-plugin-api JAR
        run: |
          mkdir -p app/libs
          curl -fSL \
            "https://github.com/${LEGADO_REPO}/releases/download/tts-plugin-api-v${API_VERSION}/tts-plugin-api-${API_VERSION}.jar" \
            -o app/libs/tts-plugin-api.jar
          ls -lh app/libs/tts-plugin-api.jar

      - name: Decode fixed release keystore
        env:
          KEYSTORE_BASE64: ${{ secrets.KEYSTORE_BASE64 }}
        run: |
          echo "$KEYSTORE_BASE64" | base64 --decode > app/plugin-release.jks

      - name: Build signed release APK
        env:
          KEYSTORE_PASSWORD: ${{ secrets.KEYSTORE_PASSWORD }}
          KEY_ALIAS: ${{ secrets.KEY_ALIAS }}
          KEY_PASSWORD: ${{ secrets.KEY_PASSWORD }}
        run: |
          chmod +x gradlew
          ./gradlew :app:assembleRelease \
            -PPLUGIN_STORE_FILE=plugin-release.jks \
            -PPLUGIN_STORE_PASSWORD="$KEYSTORE_PASSWORD" \
            -PPLUGIN_KEY_ALIAS="$KEY_ALIAS" \
            -PPLUGIN_KEY_PASSWORD="$KEY_PASSWORD" \
            --no-daemon --stacktrace

      - name: Print APK signing certificate SHA-256
        run: |
          APK_PATH=$(find app/build/outputs/apk/release -name '*.apk' | head -n 1)
          APKSIGNER=$(find "$ANDROID_HOME/build-tools" -name apksigner | sort -V | tail -n 1)
          "$APKSIGNER" verify --print-certs "$APK_PATH"

      - name: Upload APK artifact
        uses: actions/upload-artifact@v4
        with:
          name: tts-plugin-release-apk
          path: app/build/outputs/apk/release/*.apk
          retention-days: 30

      - name: Publish GitHub Release (on tag)
        if: startsWith(github.ref, 'refs/tags/v')
        env:
          GH_TOKEN: ${{ secrets.GITHUB_TOKEN }}
        run: |
          gh release create "${GITHUB_REF_NAME}" app/build/outputs/apk/release/*.apk \
            --generate-notes
```
