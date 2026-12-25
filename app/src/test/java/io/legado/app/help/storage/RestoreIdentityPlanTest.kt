package io.legado.app.help.storage

import android.app.Application
import androidx.room.Room
import cn.hutool.crypto.symmetric.AES
import io.legado.app.data.AppDatabase
import io.legado.app.data.entities.HttpTTS
import io.legado.app.utils.GSON
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
class RestoreIdentityPlanTest {
    private fun db():AppDatabase = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),AppDatabase::class.java)
        .allowMainThreadQueries().build()
    @Test fun exactTwoRoomContractsNeverReplaceCollidingOrUnknownSources() {
        val a=db(); val b=db()
        val dir=createTempDirectory("restore-id-proof").toFile()
        val aes=AES("0123456789abcdef".encodeToByteArray())
        try {
            MockWebServer().use { sourceServer -> MockWebServer().use { localServer ->
                val exact=HttpTTS(id=123,name="source label",url=sourceServer.url("/speak").toString(),
                    header="{\"Authorization\":\"synthetic-source\"}",concurrentRate="2",synthesisThreadCount=2)
                val collision=exact.copy(name="target",url=localServer.url("/speak").toString())
                val equivalent=exact.copy(id=789,name="renamed",lastUpdateTime=10L)
                val unknown=exact.copy(id=124,header="{\"Authorization\":\"different\"}")
                val builtIn=exact.copy(id=-4)
                val ambiguous=exact.copy(id=125,url=sourceServer.url("/ambiguous").toString())
                a.httpTTSDao.insert(exact,unknown,builtIn,ambiguous)
                b.httpTTSDao.insert(collision,equivalent,builtIn.copy(id=-5),ambiguous.copy(id=800),ambiguous.copy(id=801))
                val initial=b.httpTTSDao.all
                val file=File(dir,RestoreIdentityPlan.HTTP_FILE)
                file.writeText(GSON.toJson(a.httpTTSDao.all))
                assertTrue(runCatching{RestoreIdentityPlan.exportEvidence(dir,{it},{it})}.isFailure)
                assertFalse(File(dir,RestoreIdentityPlan.EVIDENCE_FILE).exists())
                RestoreIdentityPlan.exportEvidence(dir,{aes.encryptBase64(it)},{aes.decryptStr(it)})
                val encoded=File(dir,RestoreIdentityPlan.EVIDENCE_FILE).readText()
                assertFalse(encoded.contains("synthetic-source"))
                assertFalse(aes.decryptStr(encoded).contains("synthetic-source"))
                val first=RestoreIdentityPlan.resolveHttp(b,dir){aes.decryptStr(it)}
                assertTrue(first.valid)
                assertEquals(mapOf(123L to 789L),first.exact)
                assertEquals(3,first.unresolvedCount)
                assertEquals(first,RestoreIdentityPlan.resolveHttp(b,dir){aes.decryptStr(it)})
                assertEquals(initial,b.httpTTSDao.all)
                assertEquals("789",RestoreIdentityPlan.mapDirectHttp("123",first))
                assertTrue(RestoreIdentityPlan.stillExactTarget(b,"789",first))
                b.httpTTSDao.update(equivalent.copy(header="changed after plan"))
                assertFalse(RestoreIdentityPlan.stillExactTarget(b,"789",first))
                b.httpTTSDao.update(equivalent)
                assertNull(RestoreIdentityPlan.mapDirectHttp("124",first))
                assertTrue(RestoreIdentityPlan.requiresPendingPreference(io.legado.app.constant.PreferKey.ttsEngine,"123","123",first))
                assertTrue(RestoreIdentityPlan.requiresPendingPreference(io.legado.app.constant.PreferKey.ttsHttpGroupMembership,"""{"group":[123]}""","""{"group":[123]}""",first))
                val pending=File(dir,"pending")
                val section=ExtendedFeatureBackup.deferFile("HTTP",file,pending,{aes.encryptBase64(it)},{aes.decryptStr(it)})
                assertEquals(ExtendedFeatureBackup.Status.QUARANTINED,section.status)
                val saved=File(pending,"${file.name}.pending")
                val encrypted=saved.readText()
                assertFalse(encrypted.contains("synthetic-source"))
                assertEquals(file.readText(),aes.decryptStr(encrypted.split("\n",limit=3)[2]))
                assertEquals(section,ExtendedFeatureBackup.deferFile("HTTP",file,pending,{aes.encryptBase64(it)},{aes.decryptStr(it)}))
                // Altered source file no longer has the versioned proof; pending slot cannot be overwritten.
                file.writeText(GSON.toJson(listOf(exact.copy(header="changed"))))
                assertFalse(RestoreIdentityPlan.resolveHttp(b,dir){aes.decryptStr(it)}.valid)
                assertEquals(ExtendedFeatureBackup.Status.ERROR,ExtendedFeatureBackup.deferFile("HTTP",file,pending,{aes.encryptBase64(it)},{aes.decryptStr(it)}).status)
                assertEquals(encrypted,saved.readText())
                // Legacy archive without proof: duplicate source IDs are ambiguous, not shorthand.
                File(dir,RestoreIdentityPlan.EVIDENCE_FILE).delete()
                file.writeText(GSON.toJson(listOf(exact,exact.copy(url="https://duplicate.invalid"))))
                val duplicate=RestoreIdentityPlan.resolveHttp(b,dir){aes.decryptStr(it)}
                assertTrue(duplicate.valid);assertTrue(duplicate.exact.isEmpty());assertEquals(2,duplicate.unresolvedCount)
                assertEquals(initial,b.httpTTSDao.all)
                assertEquals(0,sourceServer.requestCount);assertEquals(0,localServer.requestCount)
            } }
        } finally {a.close();b.close();dir.deleteRecursively()}
    }

    @Test fun oneToOneContractMatchingLocksSameIdBeforeRenumberingAndRejectsAmbiguity() {
        val source=db();val target=db()
        val dir=createTempDirectory("identity-one-to-one").toFile()
        try {
            val a=HttpTTS(id=11,name="first",url="https://fixture.invalid/synthesis")
            val b=a.copy(id=12,name="second")
            source.httpTTSDao.insert(a,b)
            fun resolve():RestoreIdentityPlan.HttpMapping {
                File(dir,RestoreIdentityPlan.HTTP_FILE).writeText(GSON.toJson(source.httpTTSDao.all))
                return RestoreIdentityPlan.resolveHttp(target,dir){it}
            }
            val only=a.copy(id=100,name="only")
            target.httpTTSDao.insert(only)
            val ambiguous=resolve()
            assertTrue(ambiguous.exact.isEmpty())
            assertEquals(2,ambiguous.unresolvedCount)
            // Same ID is retained even though the functional contract is shared.
            val same=b.copy(name="local same ID")
            target.httpTTSDao.insert(same)
            val exact=resolve()
            assertEquals(mapOf(12L to 12L,11L to 100L),exact.exact)
            assertEquals(0,exact.unresolvedCount)
            // Two unmatched local candidates leave only the exact identity.
            val another=a.copy(id=101,name="other")
            target.httpTTSDao.insert(another)
            val multi=resolve()
            assertEquals(mapOf(12L to 12L),multi.exact)
            assertEquals(1,multi.unresolvedCount)
            assertEquals(setOf(12L,100L,101L),target.httpTTSDao.all.map{it.id}.toSet())
            // Negative IDs never renumber, even with identical contracts.
            source.httpTTSDao.insert(a.copy(id=-5))
            target.httpTTSDao.insert(a.copy(id=-6))
            assertFalse(resolve().exact.containsKey(-5L))
            target.httpTTSDao.insert(a.copy(id=-5))
            assertEquals(-5L,resolve().exact[-5L])
        } finally {source.close();target.close();dir.deleteRecursively()}
    }

    @Test fun localAssetsRequireExactCurrentOrManagedPathOrVerifiedArchivedBytes() {
        val dir=createTempDirectory("restore-asset-paths").toFile()
        try {
            val managed=File(dir,"current/bg").apply{mkdirs()}
            val archived=File(dir,"archive/bg").apply{mkdirs()}
            val kept=File(managed,"same.png").apply{writeText("local unrelated")}
            val foreign=File(dir,"foreign/bg/same.png").apply{parentFile!!.mkdirs();writeText("different")}
            val unrelated=File(dir,"other.png").apply{writeText("arbitrary")}
            fun resolve(path:String,current:String?=null)=RestoreIdentityPlan.resolveLocalAsset(path,current,managed,archived)
            assertNull(resolve(foreign.absolutePath))
            assertNull(resolve(unrelated.absolutePath))
            assertNull(resolve("same.png"))
            assertEquals(unrelated.canonicalFile,resolve(unrelated.absolutePath,unrelated.absolutePath))
            assertNull(resolve(kept.absolutePath)) // identical Android path is not portable identity
            assertEquals(kept.canonicalFile,resolve(kept.absolutePath,kept.absolutePath))
            assertNull(resolve("https://fixture.invalid/same.png"))
            assertNull(resolve("../other.png"))
            val actual=File(archived,"same.png").apply{writeText("different")}
            assertNull(resolve(foreign.absolutePath))
            assertNull(resolve(kept.absolutePath)) // same absolute managed path, different archive bytes
            actual.writeText("local unrelated")
            assertEquals(kept.canonicalFile,resolve(foreign.absolutePath))
            assertEquals(kept.canonicalFile,resolve(kept.absolutePath))
            assertEquals(kept.canonicalFile,resolve("same.png"))
            assertNull(resolve(File(dir,"another/same.png").absolutePath))
        } finally {dir.deleteRecursively()}
    }

    @Test fun localBackgroundMergeNeverOverwritesCurrentAssetAndRejectsSymlinks() {
        val root=createTempDirectory("local-background-merge").toFile()
        try {
            val archive=File(root,"archive/bg").apply{mkdirs()}
            val target=File(root,"target/bg").apply{mkdirs()}
            val current=File(target,"same.png").apply{writeText("target original")}
            val untouched=File(target,"other.png").apply{writeText("untouched")}
            val source=File(archive,"same.png").apply{writeText("incoming different")}
            val newFile=File(archive,"new.png").apply{writeText("incoming new")}
            val outside=File(root,"outside.png").apply{writeText("outside")}
            java.nio.file.Files.createSymbolicLink(File(archive,"linked.png").toPath(),outside.toPath())
            fun hash(file:File)=java.security.MessageDigest.getInstance("SHA-256").digest(file.readBytes()).toList()
            val oldHash=hash(current); val untouchedHash=hash(untouched)
            assertFalse(Restore.mergeLocalBackgroundDirectory(archive,target))
            assertEquals(oldHash,hash(current))
            assertEquals(untouchedHash,hash(untouched))
            assertEquals(hash(newFile),hash(File(target,"new.png")))
            assertFalse(File(target,"linked.png").exists())
            assertEquals(current.canonicalFile,RestoreIdentityPlan.resolveLocalAsset(current.absolutePath,
                current.absolutePath,target,archive))
            assertNull(RestoreIdentityPlan.resolveLocalAsset("/other-device/bg/same.png",null,target,archive))
            // A subsequent identical archive reuses the files instead of replacing them.
            source.writeText("target original")
            File(archive,"linked.png").delete()
            assertTrue(Restore.mergeLocalBackgroundDirectory(archive,target))
            assertEquals(oldHash,hash(current))
            assertEquals(hash(newFile),hash(File(target,"new.png")))
        } finally {root.deleteRecursively()}
    }

    @Test fun contractIncludesEveryExecutableAndSynthesisFieldButNotPresentation() {
        val source=HttpTTS(id=11,name="label",url="https://source.invalid/synthesis",loginUrl="https://source.invalid/login",
            loginUi="[]",header="{\"key\":\"fake\"}",jsLib="a.js",enabledCookieJar=true,
            loginCheckJs="check()",contentType="audio/mpeg",concurrentRate="2",synthesisThreadCount=3,
            speakersJson="[]",emotionsJson="[]")
        val signed=RestoreIdentityPlan.contract(source)
        assertEquals(signed,RestoreIdentityPlan.contract(source.copy(id=12,name="renamed",lastUpdateTime=123L)))
        listOf(source.copy(url="https://other.invalid"),source.copy(loginUrl=null),source.copy(loginUi=null),
            source.copy(header=null),source.copy(jsLib=null),source.copy(enabledCookieJar=false),
            source.copy(loginCheckJs=null),source.copy(contentType=null),source.copy(concurrentRate=null),
            source.copy(synthesisThreadCount=1),source.copy(speakersJson=""),source.copy(emotionsJson=""))
            .forEach { assertNotEquals(signed,RestoreIdentityPlan.contract(it)) }
    }
}
