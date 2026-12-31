package io.legado.app.help.readaloud.plugin.file

import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.ConnectivityManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.help.readaloud.plugin.file.android.*
import io.legado.app.help.readaloud.plugin.FileTtsHostAdapter
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.storage.RestorePendingArchives
import io.legado.app.model.ReadBook
import io.legado.app.service.AudioPlayService
import io.legado.app.service.BaseReadAloudService
import io.legado.app.utils.defaultSharedPreferences
import io.legado.tts.plugin.api.TtsCancellationSignal
import java.io.File
import java.security.KeyStore
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real Android content resolver and AndroidKeyStore through the frozen gateway.
 * Same-UID FileProvider URI, NOT proof of system OpenDocument picker/grants.
 * Never runs against the normal application root or default key alias.
 */
@RunWith(AndroidJUnit4::class)
class FileTtsAndroidGateDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext.applicationContext
    private val args = InstrumentationRegistry.getArguments()

    private fun shell(command: String): String {
        // Exit sentinel is appended only after a successful fixed read-only command.
        val output = ParcelFileDescriptor.AutoCloseInputStream(
            inst.uiAutomation.executeShellCommand("$command && printf '\\nG4M_SHELL_OK\\n'")
        ).use {
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (true) {
                val count = it.read(buffer)
                if (count < 0) break
                check(out.size()+count <= 65536) { "unexpected shell output size" }
                out.write(buffer,0,count)
            }
            out.toString("UTF-8").trim()
        }
        check(output.endsWith("G4M_SHELL_OK")) { "read-only shell command failed" }
        return output.removeSuffix("G4M_SHELL_OK").trim()
    }

    private fun offline() {
        check(shell("settings get global airplane_mode_on") == "1") { "airplane mode required" }
        check(shell("ip -4 route show table all").lineSequence().none { it.trimStart().startsWith("default ") })
        check(shell("ip -6 route show table all").lineSequence().none { it.trimStart().startsWith("default ") })
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        check(cm.activeNetwork == null) { "active network is present" }
    }

    private fun ownedMarker(): String {
        assumeTrue("explicit disposable fixture opt-in required", args.containsKey("g4m_fixture"))
        check(args.getString("g4m_fixture") == "disposable-emulator-only")
        check(args.getString("g4m_host_mode") == "integrated-a1-prelaunch-v1")
        val owner = args.getString("g4m_owner").orEmpty()
        check(owner.matches(Regex("[a-f0-9]{48}")))
        check(app.packageName == "io.legado.app.tts.test")
        check(inst.context.packageName == app.packageName + ".test")
        check(Process.myUid() == app.applicationInfo.uid)
        check(app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        check(Build.VERSION.SDK_INT == 36 && args.getString("g4m_fingerprint") == Build.FINGERPRINT)
        check(shell("getprop ro.kernel.qemu") == "1" && shell("am get-current-user") == "0")
        offline()
        val data = File(app.applicationInfo.dataDir).canonicalFile
        val marker = File(data,"g4m-android-gate-owner")
        check(marker.absoluteFile == marker.canonicalFile && marker.isFile && marker.length() == 48L)
        check(marker.readText(Charsets.US_ASCII) == owner)
        // Host creates this second attestation only after fresh install and before any app launch,
        // after independently verifying the default root does not yet exist. Do not self-attest.
        val prelaunch = File(data,"g4m-android-gate-prelaunch")
        val expected = "integrated-a1-prelaunch-v1\n" + owner
        check(prelaunch.absoluteFile == prelaunch.canonicalFile && prelaunch.isFile &&
            prelaunch.length() == expected.length.toLong())
        check(prelaunch.readText(Charsets.US_ASCII) == expected)
        return owner
    }

    private fun freshDirectory(parent: File, leaf: String): File {
        val canonicalParent = parent.canonicalFile
        val f = File(canonicalParent, leaf)
        check(f.absoluteFile == f.canonicalFile && f.parentFile == canonicalParent && !f.exists())
        check(f.mkdir())
        return f
    }

    // Read-only A1 singleton observation. Do not call ensureReady/managementList or open a second
    // gateway on the default root: the gate must witness automatic initialization, not cause it.
    private fun awaitDefaultHostReady() {
        val deadline = SystemClock.elapsedRealtime() + 15000L
        do {
            val snapshot = FileTtsHostAdapter.initializationSnapshot()
            check(snapshot.publishedCount == 0) { "default host contains file-plugin publications" }
            if (snapshot.initialized) return
            SystemClock.sleep(50L)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("automatic A1 default host initialization not observed")
    }

    // Exact clean frozen root structure: writer lease, empty repo blobs/staging and secrets.
    // No default manifests, index, ledger, plugin configuration, secret slots or dev bindings.
    // Never read any default file contents, never follow symlinks, fail on unknown path.
    private fun defaultHostStructure(root: File): Map<String,Long> {
        val snapshot = FileTtsHostAdapter.initializationSnapshot()
        check(snapshot.initialized && snapshot.publishedCount == 0)
        val expected = mapOf(
            "" to setOf("writer.lock","repo","secrets"),
            "repo" to setOf("blobs","staging"),
            "repo/blobs" to emptySet<String>(),
            "repo/staging" to emptySet<String>(),
            "secrets" to emptySet<String>()
        )
        val structure = expected.mapValues { (relative, names) ->
            val dir = if (relative.isEmpty()) root else File(root,relative)
            check(dir.absoluteFile == dir.canonicalFile && dir.isDirectory)
            check(dir.list()?.toSet() == names) { "unexpected default host structure" }
            dir.lastModified()
        }
        val lease = File(root,"writer.lock")
        check(lease.absoluteFile == lease.canonicalFile && lease.isFile && lease.length() == 0L)
        // Lease handle metadata is not a repository mutation; no arbitrary file is ignored.
        check(!keyStore().containsAlias(AndroidKeystoreSecretKeyProvider.DEFAULT_KEY_ALIAS))
        return structure
    }

    private fun keyStore() = KeyStore.getInstance(AndroidKeystoreSecretKeyProvider.ANDROID_KEYSTORE).apply { load(null) }

    private fun json(marker: String): String = """{"schemaVersion":"legado.tts/v1","runtime":"http-template","pluginId":"fixture.native.g4m","name":"G4M synthetic fixture","version":"1.0.0","description":"Offline test fixture","capabilities":["http_synthesis"],"engine":{"id":"standard","displayName":"Synthetic","mode":"online","maxConcurrency":2,"description":"Synthetic"},"network":{"allowedTargets":["https://127.0.0.1:8443"]},"configFields":[{"key":"apiKey","label":"API Key","type":"SECRET","required":true,"hint":"仅通过 Authorization 请求头发送"},{"key":"profile","label":"合成档案","type":"TEXT","defaultValue":"v1-default"}],"speakers":[{"id":"narrator_a","name":"旁白 A","param":"voice_a","groupName":"示例音色","gender":1,"locale":"zh-CN","sampleRate":24000,"tags":["HTTP","示例"]},{"id":"hero_b","name":"主角 B","param":"voice_b","groupName":"示例音色","gender":2,"locale":"zh-CN","sampleRate":24000,"tags":["HTTP","示例"]}],"request":{"method":"POST","url":"https://127.0.0.1:8443/v1/synthesize-a","connectTimeoutMs":5000,"readTimeoutMs":15000,"headers":{"Authorization":"Bearer {{config.apiKey}}","X-Template-Version":"v1"},"jsonBody":{"model":"example-tts-v1","profile":"{{config.profile}}","voice":"{{speaker.param}}","text":"{{request.text}}","speed":"{{request.speed}}","emotion":"{{request.emotion}}"}},"response":{"format":"audio/wav","maxBytes":1048576}}""".replace("/v1/synthesize-a","/v1/synthesize-"+marker)

    private fun makeLtp(file: File, body: String) {
        ZipOutputStream(file.outputStream()).use {
            it.putNextEntry(ZipEntry(FileTtsPackageLoader.ROOT_MANIFEST_NAME))
            it.write(body.toByteArray(Charsets.UTF_8))
            it.closeEntry()
        }
    }
    private fun ref(file: File): FileTtsDocumentRef = FileTtsDocumentRef(
        FileProvider.getUriForFile(app, app.packageName+".fileProvider", file).toString()
    )

    private fun reject(action: () -> Unit) {
        try { action(); fail("expected frozen gateway rejection") }
        catch (_: FileTtsPluginException) { /* sanitized exception only */ }
    }

    @Test
    fun actualAndroidResolverKeyStoreImportUpdateRollbackAndReopen() {
        val owner = ownedMarker()
        val defaultRoot = File(app.noBackupFilesDir.canonicalFile,FileTtsStorageLayout.DEFAULT_NO_BACKUP_SUBDIR)
        val alias = "legado_g4m_android_fixture_" + owner
        check(!keyStore().containsAlias(AndroidKeystoreSecretKeyProvider.DEFAULT_KEY_ALIAS))
        check(!keyStore().containsAlias(alias))
        check(!AndroidMainThreadChecker.isMainThread())
        check(!BaseReadAloudService.isRun && !AudioPlayService.isRun && ReadBook.book==null && ReadBook.curTextChapter==null)
        check(appDb.bookDao.allBookCount==0 && appDb.bookSourceDao.allCount()==0 &&
            RestorePendingArchives.list(app).isEmpty())
        check(LocalConfig.all["password"].let { it==null || it is String && it.isBlank() })
        val raw = app.defaultSharedPreferences.all
        check(listOf(PreferKey.aiProviderList,PreferKey.aiModelConfigList,PreferKey.aiModelList).all { key ->
            raw[key].let { it==null || it is String && (it.isBlank() || it.trim()=="[]") }
        })
        check(app.contentResolver.persistedUriPermissions.isEmpty()) { "fresh fixture must not have persisted URI grants" }
        awaitDefaultHostReady()
        offline()
        val defaultBefore = defaultHostStructure(defaultRoot)
        val plannedOwned = File(app.filesDir.canonicalFile,"g4m-gate-"+owner)
        check(plannedOwned.absoluteFile == plannedOwned.canonicalFile && !plannedOwned.exists())
        val defaultPath = defaultRoot.absolutePath
        val fixturePath = plannedOwned.absolutePath
        check(defaultPath != fixturePath && !defaultPath.startsWith(fixturePath+File.separator) &&
            !fixturePath.startsWith(defaultPath+File.separator)) { "fixture and default root are not disjoint" }
        val owned = freshDirectory(app.filesDir,"g4m-gate-"+owner)
        check(owned == plannedOwned)
        val store = freshDirectory(owned,"gateway")
        val docs = freshDirectory(owned,"docs")
        val trace = File(owned,"gate-metrics.txt")
        check(trace.createNewFile())
        fun record(stage:String) { trace.appendText(stage+"\n") }
        val a = File(docs,"a.json").apply { writeText(json("a")) }
        val b = File(docs,"b.ltp").apply { makeLtp(this,json("b")) }
        val bad = File(docs,"bad.json").apply { writeText("{invalid") }
        val blocked = AtomicInteger(0)
        val transport = object : FilePluginHttpTransport {
            override val enforcesNoRedirects = true
            override val enforcesStreamingResponseLimit = true
            override val enforcesSingleAttempt = true
            override val enforcesStrictHttps = true
            override fun execute(request:FilePluginHttpRequest,maxResponseBytes:Int,cancellation:TtsCancellationSignal):FilePluginHttpResponse {
                blocked.incrementAndGet()
                error("transport must not be called in fixture")
            }
        }
        fun open() = FileTtsManualHostGateway.openForTest(
            baseRootDir=store, transport=transport,
            keyProvider=AndroidKeystoreSecretKeyProvider(alias),
            documentAccess=AndroidSafDocumentAccess(app),
            isMainThread=AndroidMainThreadChecker::isMainThread
        )
        val id=FilePluginId(FilePluginSource.IMPORTED,"fixture.native.g4m")
        val syntheticSecret="fixture-only-"+owner.take(16)
        fun health(g:FileTtsManualHostGateway) {
            assertEquals(FileTtsSecretHealthStatus.HEALTHY,g.diagnoseSecretHealth(id).status)
            check(g.getPluginState(id)?.hasConfiguredSecrets == true)
            check(keyStore().containsAlias(alias))
        }
        lateinit var aIdentity:FileTtsCacheIdentity
        lateinit var bIdentity:FileTtsCacheIdentity
        lateinit var bState:FileTtsPluginRecordState
        lateinit var rollbackIdentity:FileTtsCacheIdentity
        open().use { g ->
            check(g.listPluginStates().isEmpty())
            val aRef=ref(a)
            val preA=g.manualImporter.beginImport(aRef)
            assertEquals(FileTtsPreflightKind.FIRST_INSTALL,preA.report.kind)
            assertEquals(FilePluginSource.IMPORTED,preA.report.source)
            assertEquals(PackageContainerKind.SINGLE_JSON,preA.report.containerKind)
            assertEquals(id,preA.report.pluginId)
            check(a.delete()) // confirmation cannot reopen the now absent source file
            val stateA=g.manualImporter.confirmImport(preA.token)
            g.replaceSecrets(stateA.toSecretWriteExpectation(),mapOf("apiKey" to syntheticSecret))
            health(g)
            aIdentity=g.currentCacheIdentity(id)!!
            assertTrue(aIdentity.configRevision > stateA.configRevision)
            assertEquals(preA.report.contentSha256,aIdentity.contentSha256)
            reject { g.manualImporter.confirmImport(preA.token) }
            record("A-json-staged-confirm-keystore-healthy")
            val preB=g.manualImporter.beginImport(ref(b),expectedPluginId=id)
            assertEquals(FileTtsPreflightKind.SAME_VERSION_CONTENT_UPDATE,preB.report.kind)
            assertEquals(PackageContainerKind.LTP_ARCHIVE,preB.report.containerKind)
            assertTrue(g.manualImporter.cancelImport(preB.token))
            reject { g.manualImporter.confirmImport(preB.token) }
            assertEquals(aIdentity,g.currentCacheIdentity(id))
            val nextB=g.manualImporter.beginImport(ref(b),expectedPluginId=id)
            check(b.delete())
            bState=g.manualImporter.confirmImport(nextB.token)
            bIdentity=g.currentCacheIdentity(id)!!
            assertEquals(stateA.version,bState.version)
            assertNotEquals(aIdentity.contentSha256,bIdentity.contentSha256)
            assertTrue(bIdentity.generation>aIdentity.generation)
            assertEquals(nextB.report.contentSha256,bIdentity.contentSha256)
            health(g)
            val slots=g.secretSlotCount()
            reject { g.manualImporter.beginImport(ref(bad),expectedPluginId=id) }
            assertEquals(bIdentity,g.currentCacheIdentity(id))
            assertEquals(slots,g.secretSlotCount())
            assertEquals(bState.authInstanceId,g.getPluginState(id)!!.authInstanceId)
            reject { g.replaceSecrets(stateA.toSecretWriteExpectation(),mapOf("apiKey" to "stale-fixture")) }
            assertEquals(bIdentity,g.currentCacheIdentity(id))
            assertTrue(app.contentResolver.persistedUriPermissions.isEmpty())
            record("B-ltp-cancel-replay-denied-update-bad-preserved")
            g.close();assertTrue(g.awaitClosed(5000L))
        }
        offline()
        open().use { g ->
            assertEquals(bIdentity,g.currentCacheIdentity(id))
            assertEquals(bState.authInstanceId,g.getPluginState(id)!!.authInstanceId)
            health(g)
            val rolled=g.rollback(id,bIdentity.generation)
            rollbackIdentity=g.currentCacheIdentity(id)!!
            assertEquals(aIdentity.contentSha256,rollbackIdentity.contentSha256)
            assertTrue(rolled.generation>bIdentity.generation)
            health(g)
            record("B-reopen-rollback-A-new-generation")
            g.close();assertTrue(g.awaitClosed(5000L))
        }
        open().use { g ->
            assertEquals(rollbackIdentity,g.currentCacheIdentity(id))
            reject { g.rollback(id,bIdentity.generation) }
            assertEquals(rollbackIdentity,g.currentCacheIdentity(id))
            health(g)
            g.close();assertTrue(g.awaitClosed(5000L))
        }
        // Bounded synthetic-storage check; never inspect unrelated app files.
        store.walkTopDown().filter { it.isFile }.forEach {
            check(it.absoluteFile==it.canonicalFile && it.length()<=16L*1024*1024)
            check(!it.readBytes().toString(Charsets.ISO_8859_1).contains(syntheticSecret)) { "plaintext fixture credential appeared in owned store" }
        }
        assertEquals(0,blocked.get())
        assertEquals("default host structure changed during private fixture",defaultBefore,defaultHostStructure(defaultRoot))
        check(!keyStore().containsAlias(AndroidKeystoreSecretKeyProvider.DEFAULT_KEY_ALIAS))
        assertTrue(app.contentResolver.persistedUriPermissions.isEmpty())
        offline()
        record("A-second-reopen-healthy-zero-transport-complete")
        // Deliberately retain only this unique alias and owned evidence for host disposal.
        // Never reset/delete aliases or mutate normal application storage.
    }
}
