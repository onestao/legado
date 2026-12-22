# Legado TTS 插件开发规范（API v1）

Legado 提供了一套开源、零第三方依赖、同进程加载的 TTS 插件标准（`:modules:tts-plugin-api`）。开发者可以独立构建闭源或开源的伴生插件 APK：

- **无需桌面图标**、**无需后台拉起外部进程**；
- 通过 `PathClassLoader` 直接在 Legado 进程内加载 DEX 与原生 `.so` 库；
- 原生接入 Legado 的 **在线/离线朗读、多角色配音、音色目录、试听、响度均衡、缓存和失败降级** 管线；
- 支持直接导入 **MultiTTS 在线/离线 `.zip` 语音包**，也允许插件注册自定义语音包导入器。

---

## 1. 依赖原则（ABI 隔离）

插件工程必须以 **`compileOnly`** 方式依赖 `:modules:tts-plugin-api`（或其导出的 AAR/JAR），确保运行时通过双亲委派共用宿主中的同一份 API 接口类，避免 `ClassCastException`。

```gradle
dependencies {
    compileOnly project(':modules:tts-plugin-api')
    // 或 compileOnly files('libs/tts-plugin-api.jar')
}
```

`:modules:tts-plugin-api` 刻意不引入 OkHttp、Gson、Coroutines 等第三方库。插件如需发起 HTTP 请求，可直接使用宿主提供的 `host.httpBridge`（自动复用 Legado 网络池与代理设置）。

---

## 2. 插件 APK 清单配置（`AndroidManifest.xml`）

在插件 APK 中声明一个用于被 `PackageManager` 发现的导出占位 `Service`（不需要实际启动或绑定）及 `<meta-data>`：

```xml
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application android:label="My TTS Plugin">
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

**Android 15 / 16（`targetSdk 36`）注意事项：**
- 若插件打包原生 `.so` 库，请使用 AGP 8.5+ / NDK r28+ 以满足 **16KB 页对齐**；
- 仅建议打包 `arm64-v8a`（如与宿主共享 `libc++_shared.so`，需注意版本兼容性或静态链接）；
- 若开启 R8/ProGuard，需保留 `FACTORY_CLASS` 入口类及所有 JNI 绑定类。

---

## 3. 核心接口说明

### 3.1 入口工厂：`TtsPluginFactory`

```kotlin
class MyTtsPluginFactory : TtsPluginFactory {
    override val pluginId = "com.example.tts"
    override val displayName = "示例语音插件"

    override fun createProviders(host: TtsPluginHost): List<TtsEngineProvider> {
        return listOf(
            MyOnlineEngine(host),
            MyOfflineEngine(host)
        )
    }

    override fun createPackImporters(host: TtsPluginHost): List<TtsVoicePackImporter> {
        return listOf(MyCustomPackImporter())
    }
}
```

### 3.2 在线引擎示例（使用 `host.httpBridge`）

```kotlin
class MyOnlineEngine(private val host: TtsPluginHost) : TtsEngineProvider {
    override val descriptor = TtsEngineDescriptor(
        engineCode = "my_online",
        displayName = "示例在线引擎",
        mode = TtsEngineMode.ONLINE,
        supportsVoicePack = true,
        maxConcurrency = 2,
        configFields = listOf(
            TtsConfigField(key = "endpoint", label = "API 地址", required = true),
            TtsConfigField(key = "apiKey", label = "API Key", secret = true)
        )
    )

    override fun synthesize(
        request: TtsSynthesisRequest,
        cancellation: TtsCancellationSignal
    ): TtsAudioData {
        cancellation.throwIfCancelled()
        val endpoint = request.engineConfig["endpoint"].orEmpty()
        val apiKey = request.engineConfig["apiKey"].orEmpty()
        val resp = host.httpBridge.execute(
            TtsHttpRequest(
                url = endpoint,
                method = "POST",
                headers = mapOf("Authorization" to "Bearer $apiKey"),
                contentType = "application/json; charset=utf-8",
                body = """{"voice":"${request.speakerCode}","text":"${request.text}"}""".toByteArray()
            ),
            cancellation
        )
        if (resp.code !in 200..299) {
            throw TtsPluginException("HTTP ${resp.code}", retryable = resp.code >= 500)
        }
        return TtsAudioData.Encoded(
            mimeType = resp.contentType ?: "audio/mpeg",
            bytes = resp.body
        )
    }
}
```

### 3.3 离线 `.so` / 模型引擎示例（返回 PCM）

宿主收到 `TtsAudioData.Pcm16Mono` 后会自动封装标准 44 字节 RIFF/WAVE 头，直接交给 ExoPlayer 与缓存系统处理。

```kotlin
class MyOfflineEngine(private val host: TtsPluginHost) : TtsEngineProvider {
    override val descriptor = TtsEngineDescriptor(
        engineCode = "my_offline",
        displayName = "示例离线引擎",
        mode = TtsEngineMode.OFFLINE,
        supportsVoicePack = true,
        maxConcurrency = 1 // 本地推理建议限制并发为 1
    )

    override fun synthesize(
        request: TtsSynthesisRequest,
        cancellation: TtsCancellationSignal
    ): TtsAudioData {
        val packDir = request.packDir
            ?: throw TtsPluginException("请先导入对应的离线语音包")
        // 在 packDir 内读取模型文件，执行本地推理并定期检查 cancellation.throwIfCancelled()
        val pcm: ByteArray = ByteArray(0) // 替换为真实 16-bit LE mono PCM
        return TtsAudioData.Pcm16Mono(sampleRate = request.sampleRate, bytes = pcm)
    }
}
```

### 3.4 自定义语音包导入器：`TtsVoicePackImporter`

宿主已内置 `MultiTtsPackImporter`（支持 MultiTTS 在线/离线 `.zip` 语音包）。若插件需要支持自定义压缩包格式，可实现 `TtsVoicePackImporter` 并在 `createPackImporters` 中返回；宿主会优先询问插件导入器，再回退到内置导入器。

### 3.5 API v1.1 向后兼容扩展（可选实现）

v1.1 保持 `TtsPluginContract.API_VERSION = 1` 与 `API_MINOR_VERSION = 1`，不修改任何 v1.0 数据类构造签名，v1.0 插件 APK 无需重新编译即可正常加载运行。插件可按需检测 `host.capabilities` 并实现以下可选扩展接口：

| 扩展能力 | 常量 / 接口 | 用途 |
|---|---|---|
| 多值响应头与重定向控制 | `CAP_HTTP_DETAILED` / `host.httpBridge.executeDetailed(...)` | 保留重复 `Set-Cookie` 等多值响应头，控制 `followRedirects` 与 `maxResponseBytes` |
| WebSocket 桥 | `CAP_WEBSOCKET` / `host.webSocketBridge.connect(...)` | 复用宿主 OkHttp 栈实现流式在线 TTS WebSocket 协议，支持取消联动 |
| 语音包目录查询 | `host.getPackDir(engineCode)` | 获取已导入并存在的语音包解压目录（无包时返回 `null`） |
| 配置变更监听 | `CAP_CONFIG_LISTENER` / `TtsConfigurableProvider` | 用户在 UI 保存引擎参数后立即回调 `onConfigChanged(engineConfig)` |
| 富类型配置表单 | `CAP_RICH_CONFIG` / `TtsRichConfigProvider` | 声明 `TEXT` / `SECRET` / `MULTILINE` / `NUMBER` / `BOOLEAN` / `SELECT` 控件（优先于 `configFields`） |
| 健康诊断 | `CAP_DIAGNOSTICS` / `TtsDiagnosticProvider` | 在插件管理、引擎列表和参数配置弹窗中执行连通性/模型就绪检测并返回耗时 |
| 动态音色拉取 | `CAP_DYNAMIC_SPEAKERS` / `TtsDynamicSpeakerProvider` | 支持用户点击「刷新音色」从在线或本地动态更新发言人目录，并保留用户调音值 |
| 流式音频输出 | `CAP_STREAMING` / `TtsStreamingEngineProvider` | 通过 `TtsAudioStreamSink` 分块输出编码流（低首包延迟）或 raw PCM16 Mono（自动封装 WAV） |

---

## 4. MultiTTS 语音包字段映射

导入 MultiTTS `.zip` 时（`engines.yaml` + `config.yaml`），宿主使用安全子集 YAML 解析器剥离 `!!org.nobody.multitts.*` 标签，防止反序列化漏洞，并做如下映射：

| MultiTTS 字段 | `TtsSpeakerDescriptor` / `TtsSynthesisRequest` |
|---|---|
| `Engine.code` | `engineCode` |
| `Speaker.code` | `speakerCode` |
| `Speaker.name` | `speakerName` |
| `Speaker.param` | `speakerParam` |
| `Speaker.gender` (`0` 女 / `1` 男) | `gender` (`GENDER_FEMALE=1` / `GENDER_MALE=2`) |
| `Speaker.type` (`0` 离线 / `1` 在线) | `isOnline` |
| `Speaker.sampleRate` | `sampleRate` |
| `Speaker.speed` / `pitch` / `volume` | `defaultSpeed` / `defaultPitch` / `defaultVolume`（合成时 `speed = 语速倍率 * defaultSpeed`） |
| `Speaker.extendUI`（JSON `candidate`） | `styles`（界面映射为情绪/风格），选中项填入 `emotionTag` 及 `extendParams[paramKey]` |
| 包内头像与离线模型文件 | 解压至 `filesDir/tts_packs/<engineCode>/`，通过 `request.packDir` 传入 |

---

## 5. 安全与信任模型

1. 新安装的插件 APK 默认处于 **未启用（DISABLED）** 状态，不会自动加载代码。
2. 用户在「朗读引擎 → 插件管理」中首次启用时，界面会展示完整的 **签名证书 SHA-256 指纹** 与同进程运行风险提示。
3. 启用后，宿主将证书指纹写入本地 `tts_plugin_trust` 表；后续若插件 APK 被替换签名，宿主会拒绝加载并标记为 **证书已变更（CERT_MISMATCH）**。
4. 插件 `createProviders`、`synthesize` 或 `release` 抛出异常均被宿主捕获隔离，不会导致 Legado 启动崩溃。

---

## 6. 方案 A：公开主仓发布 API JAR/AAR + 私有插件仓在 GitHub Actions 自动编译

如果不想开源插件实现，可以把插件放在独立的 **GitHub 私有仓库（Private Repository）**，只通过公开主仓发布的标准 `tts-plugin-api` JAR（本地文件依赖）或 AAR（Maven/GitHub Packages）进行解耦编译。

### 6.1 在公开主仓发布标准 API

本仓库已提供 [.github/workflows/publish-tts-plugin-api.yml](../.github/workflows/publish-tts-plugin-api.yml)，支持两种触发方式：

- **打 Tag 自动发布**：推送 `tts-plugin-api-v1.0.0` 标签；
- **手动触发**：在 GitHub → Actions → `Publish TTS Plugin API` → Run workflow，填写版本号（如 `1.0.0`）。

工作流会自动跑通 `:modules:tts-plugin-api:testDebugUnitTest`，然后产出并发布：
- GitHub Release 资产：`tts-plugin-api-<version>.jar`（供本地 `compileOnly files(...)` 使用，从 AAR 的 `classes.jar` 提取）、`tts-plugin-api-<version>.aar`（供 Maven/参考使用）、`tts-plugin-api-<version>-sources.jar`、`tts-plugin-api-<version>.pom`、`SHA256SUMS.txt`；
- GitHub Packages Maven 坐标：`io.legado.tts:tts-plugin-api:<version>`。

### 6.2 在私有插件仓库引用 API（二选一）

**方式 1（推荐，无需额外 PAT Token）：直接下载 Release JAR**

> AGP 8+ 不支持对本地 `.aar` 使用 `compileOnly files(...)`，因此本地文件依赖请使用 Release 资产中的 `.jar`；`.aar` 保留用于 Maven/GitHub Packages 消费。

在私有插件模块的 `build.gradle` 中：
```gradle
dependencies {
    compileOnly files("libs/tts-plugin-api.jar")
}
```

**方式 2：使用 GitHub Packages Maven**

```gradle
// settings.gradle
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven {
            url = uri("https://maven.pkg.github.com/<你的用户名>/legado")
            credentials {
                username = System.getenv("GITHUB_ACTOR") ?: findProperty("gpr.user")?.toString()
                password = System.getenv("GITHUB_TOKEN") ?: findProperty("gpr.key")?.toString()
            }
        }
    }
}

// app/build.gradle
dependencies {
    compileOnly("io.legado.tts:tts-plugin-api:1.0.0")
}
```

### 6.3 一次性生成固定签名 Keystore（避免每次更新触发 `CERT_MISMATCH`）

`TtsPluginManager` 会在首次启用插件时锁定插件 APK 的签名证书 SHA-256。请在本地生成一次固定密钥库，并把 Base64 与密码配置到私有插件仓库的 `Settings → Secrets and variables → Actions`：

```bash
keytool -genkeypair -v \
  -keystore plugin-release.jks \
  -alias ttsplugin \
  -keyalg RSA -keysize 2048 -validity 10000

# Linux/macOS 输出 Base64 填入 Secret KEYSTORE_BASE64
base64 -w 0 plugin-release.jks

# Windows PowerShell 输出 Base64 填入 Secret KEYSTORE_BASE64
[Convert]::ToBase64String([IO.File]::ReadAllBytes("plugin-release.jks"))
```

需要在私有插件仓库配置的 Secrets：
- `KEYSTORE_BASE64`
- `KEYSTORE_PASSWORD`
- `KEY_ALIAS`
- `KEY_PASSWORD`

### 6.4 私有插件仓库 `.github/workflows/build-plugin.yml` 模板

将 `<OWNER>` 替换为你的公开 Legado 仓库用户名，按需调整 `API_VERSION` 和模块路径：

```yaml
name: Build Private TTS Plugin APK

on:
  push:
    branches: [ main ]
    tags: [ 'v*' ]
  workflow_dispatch:

permissions:
  contents: write

env:
  LEGADO_REPO: "<OWNER>/legado"
  API_VERSION: "1.0.0"

jobs:
  build:
    runs-on: ubuntu-latest

    steps:
      - name: Checkout private plugin repo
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
          echo "APK=$APK_PATH"
          APKSIGNER=$(find "$ANDROID_HOME/build-tools" -name apksigner | sort -V | tail -n 1)
          "$APKSIGNER" verify --print-certs "$APK_PATH"

      - name: Upload APK artifact
        uses: actions/upload-artifact@v4
        with:
          name: tts-plugin-release-apk
          path: app/build/outputs/apk/release/*.apk
          retention-days: 30

      - name: Publish private GitHub Release (on tag)
        if: startsWith(github.ref, 'refs/tags/v')
        env:
          GH_TOKEN: ${{ secrets.GITHUB_TOKEN }}
        run: |
          gh release create "${GITHUB_REF_NAME}" app/build/outputs/apk/release/*.apk \
            --generate-notes
```

对应的私有插件 `app/build.gradle` 签名段示例：

```gradle
android {
    defaultConfig {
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
            signingConfig signingConfigs.release
            minifyEnabled false
        }
    }
}
```

