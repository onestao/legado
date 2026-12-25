package io.legado.app.lib.cloud

import android.app.Application
import io.legado.app.constant.PreferKey
import io.legado.app.help.book.library.LibraryContainerConfig
import io.legado.app.help.book.library.LibraryContainerManager
import io.legado.app.help.storage.ArchiveTransferCipher
import io.legado.app.help.storage.RestoreCloudConfiguration
import io.legado.app.utils.GSON
import io.legado.app.utils.defaultSharedPreferences
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import splitties.init.injectAsAppCtx

/** Real preferences, existing manager authority, caller-selected inner cipher.
 * Synthetic loopback accounts must never receive a connection test or transfer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeCloudConfigurationRestoreTest {
    private val digest="a".repeat(64)
    private val prefs get()=RuntimeEnvironment.getApplication().defaultSharedPreferences
    private val helper=RestoreCloudConfiguration
    @Before fun setup(){
        check(System.getProperty("native.qa.resources.enabled")=="true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        assertTrue(prefs.edit().clear().putString(PreferKey.cloudStorageType,"s3").commit())
    }
    private fun account(server:MockWebServer,id:String,bucket:String,prefix:String="private")=
        S3Container(id=id,name="Fixture $id",endpoint=server.url("/").toString().trimEnd('/'),
            bucket=bucket,prefix=prefix,region="us-east-1",pathStyle=true,
            accessKey="synthetic-access-$id",secretKey="synthetic-secret-$id",sessionToken="synthetic-token-$id",
            capacityMb=100,usedBytes=13,lastRefreshTime=7,enabled=true)
    private fun cipher()=ArchiveTransferCipher.fromPassword("synthetic archive password".toCharArray())
    private fun archive(c:ArchiveTransferCipher,s3:List<S3Container>,library:List<LibraryContainerConfig> = emptyList()) =
        mapOf(PreferKey.s3Containers to GSON.toJson(s3.map{it.copy(secretKey=c.encrypt(it.secretKey),
            sessionToken=it.sessionToken?.let(c::encrypt))}),PreferKey.libraryS3Containers to GSON.toJson(library))

    @Test fun actualDormantMergePreservesActiveRoutesUsageAndMappings(){
        MockWebServer().use{server->server.start();cipher().use{c->
            val active=account(server,"active","bucket-a")
            val library=LibraryContainerConfig(account(server,"known-library","bucket-library","Library"),
                "synthetic-library-password",setOf("https://example.invalid/source"),lockedImported=true)
            S3ContainerManager.saveContainers(listOf(active))
            S3ContainerManager.select(S3ContainerManager.SCOPE_DEFAULT,active.id)
            S3ContainerManager.select(S3ContainerManager.SCOPE_BACKUP,active.id)
            LibraryContainerManager.upsert(library)
            LibraryContainerManager.select(library.id)
            val conflict=account(server,active.id,"bucket-conflict")
                .copy(secretKey="different-synthetic-secret")
            val fresh=account(server,"new","bucket-new")
            val incomingLibrary=LibraryContainerConfig(account(server,"new-library","bucket-new-library","Library"),
                "synthetic-other-password",setOf("https://example.invalid/unreviewed"),lockedImported=true)
            val blocked=LibraryContainerConfig(active.copy(id="blocked-library"),"synthetic-blocked-password")
            val values=archive(c,listOf(conflict,fresh),listOf(incomingLibrary,blocked))
            val before=prefs.all
            val preview=helper.preview(digest,values,before,c::decrypt,true)
            assertEquals(4,preview.rows.size)
            assertEquals(3,preview.rows.count{it.available})
            assertEquals(before,prefs.all)
            assertFalse(preview.rows.any{it.label.contains("synthetic-secret")})
            S3ContainerManager.updateUsage(active.id,99,false)
            val outcome=helper.apply(digest,values,before,preview.rows.filter{it.available}.map{it.token}.toSet(),c::decrypt,true){false}
            assertEquals(3,outcome.applied.size)
            val rows=S3ContainerManager.containers()
            assertEquals(3,rows.size)
            assertEquals(99L,rows.single{it.id==active.id}.usedBytes)
            assertTrue(rows.single{it.id==active.id}.enabled)
            assertEquals(active.toConfig(),rows.single{it.id==active.id}.toConfig())
            assertTrue(rows.filter{it.id!=active.id}.all{!it.enabled&&it.usedBytes==0L&&!it.isFull})
            assertEquals(conflict.toConfig(),rows.single{it.bucket=="bucket-conflict"}.toConfig())
            assertNotEquals(active.id,rows.single{it.bucket=="bucket-conflict"}.id)
            assertEquals(active.id,S3ContainerManager.selectedId(S3ContainerManager.SCOPE_BACKUP))
            assertEquals(before[PreferKey.s3ContainerSelections],prefs.all[PreferKey.s3ContainerSelections])
            assertEquals(before[PreferKey.libraryS3ContainerSelections],prefs.all[PreferKey.libraryS3ContainerSelections])
            assertEquals(library.normalized(),LibraryContainerManager.containers().single{it.id==library.id})
            val added=LibraryContainerManager.containers().single{it.id==incomingLibrary.id}
            assertFalse(added.container.enabled)
            assertTrue(added.sourceUrls.isEmpty())
            assertTrue(added.lockedImported)
            val after=helper.preview(digest,values,prefs.all,c::decrypt,true)
            assertFalse(after.rows.any{it.available})
            outcome.applied.forEach{(key,proof)->assertEquals(proof,after.rows.single{it.stableKey==key}.completionProof)}
            val imported=rows.single{it.id==fresh.id}
            S3ContainerManager.upsert(imported.copy(enabled=true))
            val edited=helper.preview(digest,values,prefs.all,c::decrypt,true)
            val original=after.rows.single{it.label=="Fixture new"}
            assertNotEquals(original.completionProof,edited.rows.single{it.stableKey==original.stableKey}.completionProof)
            assertEquals(0,server.requestCount)
        }}
    }

    @Test fun staleRouteAndBusyRejectBeforeAnyWrite(){
        MockWebServer().use{server->server.start();cipher().use{c->
            val active=account(server,"active","bucket-a")
            S3ContainerManager.saveContainers(listOf(active))
            S3ContainerManager.select(S3ContainerManager.SCOPE_BACKUP,active.id)
            val values=archive(c,listOf(account(server,"new","bucket-new")))
            val before=prefs.all
            val token=helper.preview(digest,values,before,c::decrypt,true).rows.single().token
            assertThrows(IllegalStateException::class.java){
                helper.apply(digest,values,before,setOf(token),c::decrypt,true){true}
            }
            assertEquals(before,prefs.all)
            S3ContainerManager.upsert(active.copy(secretKey="changed-synthetic"))
            val changed=prefs.all
            assertThrows(IllegalArgumentException::class.java){
                helper.apply(digest,values,before,setOf(token),c::decrypt,true){false}
            }
            assertEquals(changed,prefs.all)
            assertEquals(0,server.requestCount)
        }}
    }

    @Test fun strictDecodeNoLegacyPlaintextFallbackAndLegacyCurrentRoutePreserved(){
        MockWebServer().use{server->server.start();cipher().use{c->
            val local=account(server,"default","bucket-local").copy(sessionToken=null)
            assertTrue(prefs.edit().putString(PreferKey.s3Endpoint,local.endpoint)
                .putString(PreferKey.s3Bucket,local.bucket).putString(PreferKey.s3Region,local.region)
                .putString(PreferKey.s3Prefix,local.prefix).putBoolean(PreferKey.s3PathStyle,true)
                .putString(PreferKey.s3AccessKey,local.accessKey).putString(PreferKey.s3SecretKey,local.secretKey).commit())
            val raw=account(server,"new","bucket-new")
            val library=LibraryContainerConfig(account(server,"lib","bucket-library"),"synthetic-library-secret")
            val before=prefs.all
            val values=archive(c,listOf(raw),listOf(library))
            val legacy=helper.preview(digest,values,before,c::decrypt,false)
            assertEquals(1,legacy.rows.count{it.available})
            assertFalse(legacy.rows.single{it.kind==RestoreCloudConfiguration.Kind.LIBRARY_ACCOUNT}.available)
            val plain=mapOf(PreferKey.s3Containers to GSON.toJson(listOf(raw)))
            assertFalse(helper.preview(digest,plain,before,{it},false).rows.single().available)
            assertFalse(helper.preview(digest,values,before,{error("Rejected synthetic ciphertext")},false).rows.any{it.available})
            val duplicate=mapOf(PreferKey.s3Containers to """[{"id":"x","id":"y"}]""")
            assertFalse(helper.preview(digest,duplicate,before,c::decrypt,true).rows.single().available)
            val empty=mapOf(PreferKey.s3SecretKey to c.encrypt(""),PreferKey.s3SessionToken to c.encrypt(""))
            assertTrue(helper.preview(digest,empty,before,c::decrypt,true).rows.isEmpty())
            assertEquals(before,prefs.all)
            val selected=legacy.rows.single{it.available}
            assertEquals(1,helper.apply(digest,values,before,setOf(selected.token),c::decrypt,false){false}.applied.size)
            assertEquals(local.toConfig(),S3ContainerManager.selected(S3ContainerManager.SCOPE_BACKUP)?.toConfig())
            assertFalse(S3ContainerManager.containers().single{it.id==raw.id}.enabled)
            assertEquals(0,server.requestCount)
        }}
    }

    @Test fun combinedNewPrivateSharedBoundaryRejectedAtomically(){
        MockWebServer().use{server->server.start();cipher().use{c->
            val ordinary=account(server,"ordinary","bucket-a","private")
            val shared=LibraryContainerConfig(ordinary.copy(id="shared",prefix="private/shared"))
            val values=archive(c,listOf(ordinary),listOf(shared))
            val before=prefs.all
            val preview=helper.preview(digest,values,before,c::decrypt,true)
            assertEquals(2,preview.rows.count{it.available})
            var intentWritten=0
            assertThrows(IllegalArgumentException::class.java){
                helper.apply(digest,values,before,preview.rows.map{it.token}.toSet(),c::decrypt,true,
                    beforeWrite={intentWritten++}){false}
            }
            assertEquals(0,intentWritten)
            val one=preview.rows.single{it.kind==RestoreCloudConfiguration.Kind.S3_ACCOUNT}
            assertThrows(IllegalStateException::class.java){
                helper.apply(digest,values,before,setOf(one.token),c::decrypt,true,beforeWrite={
                    intentWritten++;error("Synthetic marker write failed")
                }){false}
            }
            assertEquals(1,intentWritten)
            assertEquals(before,prefs.all)
            // Simulate a concurrent independent WebDAV authority edit while
            // the (file-only) durable-intent callback is in progress.
            assertThrows(IllegalArgumentException::class.java){
                helper.apply(digest,values,before,setOf(one.token),c::decrypt,true,beforeWrite={
                    intentWritten++
                    assertTrue(prefs.edit().putString(PreferKey.webDavPassword,"synthetic-new-current-authority").commit())
                }){false}
            }
            assertEquals(2,intentWritten)
            assertEquals(before+mapOf(PreferKey.webDavPassword to "synthetic-new-current-authority"),prefs.all)
            assertEquals(0,server.requestCount)
        }}
    }
}
