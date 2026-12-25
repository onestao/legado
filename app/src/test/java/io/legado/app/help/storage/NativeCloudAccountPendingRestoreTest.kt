package io.legado.app.help.storage

import android.app.Application
import android.content.pm.Signature
import android.os.Looper
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.help.book.library.LibraryContainerConfig
import io.legado.app.help.book.library.LibraryContainerManager
import io.legado.app.lib.cloud.S3Container
import io.legado.app.lib.cloud.S3ContainerManager
import io.legado.app.utils.defaultSharedPreferences
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import splitties.init.injectAsAppCtx
import java.io.File
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Actual initial full ZIP -> exact encrypted retained original -> separately
 * selected rows -> manager/Room receipts -> no resurrection after local deletion. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeCloudAccountPendingRestoreTest {
    @Test fun actualProtectedContinuationPreservesRoutesAndDeletedAccount() {
        check(System.getProperty("native.qa.resources.enabled")=="true")
        val app=RuntimeEnvironment.getApplication();app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val info=checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if(info.signatures.isNullOrEmpty())info.signatures=arrayOf(Signature(byteArrayOf(1,2,3,4)))
        val prefs=app.defaultSharedPreferences
        assertTrue(prefs.edit().clear().commit())
        val out=File(app.cacheDir,"cloud-account-pending-zip").apply{mkdirs()}
        fun <T> io(label:String,block:suspend()->T):T {
            val job=FutureTask{runBlocking{block()}}
            val worker=Thread(job,"cloud-account-pending-worker").apply{isDaemon=true;start()}
            try{
                repeat(900){
                    if(job.isDone)return job.get(2,TimeUnit.SECONDS)
                    shadowOf(Looper.getMainLooper()).runOneTask();Thread.sleep(20)
                }
                error("Fixture timed out: $label")
            }finally{if(!job.isDone){job.cancel(true);worker.interrupt()}}
        }
        try{
            MockWebServer().use { server->
                server.start()
                fun account(id:String,bucket:String,prefix:String="private")=S3Container(
                    id=id,name="Fixture $id",endpoint=server.url("/").toString().trimEnd('/'),
                    bucket=bucket,prefix=prefix,region="us-east-1",pathStyle=true,
                    accessKey="synthetic-access-$id",secretKey="synthetic-secret-$id",
                    sessionToken="synthetic-token-$id",capacityMb=100,enabled=true)
                val archived=account("same-id","archived-bucket")
                val archivedLibrary=LibraryContainerConfig(account("archived-library","archive-library","Library"),
                    "synthetic-library-password",setOf("https://example.invalid/unapproved-source"))
                S3ContainerManager.saveContainers(listOf(archived))
                S3ContainerManager.select(S3ContainerManager.SCOPE_BACKUP,archived.id)
                LibraryContainerManager.upsert(archivedLibrary)
                LibraryContainerManager.select(archivedLibrary.id)
                prefs.edit().putString(PreferKey.cloudStorageType,"s3").putBoolean(PreferKey.syncBookProgress,true)
                    .putBoolean(PreferKey.syncBookProgressPlus,true)
                    .putString(PreferKey.webDavUrl,server.url("/archive-dav/").toString())
                    .putString(PreferKey.webDavAccount,"fixture-archive")
                    .putString(PreferKey.webDavPassword,"synthetic-archived-dav-secret")
                    .putString(PreferKey.webDavDir,"archive-private").commit()
                io("original writer"){ProtectedZipFixture.write(app,out.absolutePath)}
                val zip=checkNotNull(out.listFiles()?.singleOrNull{it.extension=="zip"})
                val local=account("same-id","local-bucket")
                val localLibrary=LibraryContainerConfig(account("local-library","local-library","Library"),
                    "local-synthetic-password")
                S3ContainerManager.saveContainers(listOf(local))
                S3ContainerManager.select(S3ContainerManager.SCOPE_BACKUP,local.id)
                LibraryContainerManager.delete(archivedLibrary.id)
                LibraryContainerManager.upsert(localLibrary)
                LibraryContainerManager.select(localLibrary.id)
                prefs.edit().putBoolean(PreferKey.syncBookProgress,false)
                    .putBoolean(PreferKey.syncBookProgressPlus,false)
                    .putString(PreferKey.webDavUrl,server.url("/local-dav/").toString())
                    .putString(PreferKey.webDavAccount,"fixture-current")
                    .putString(PreferKey.webDavPassword,"synthetic-local-dav-secret")
                    .putString(PreferKey.webDavDir,"current-private").commit()
                val activationKeys=setOf(PreferKey.cloudStorageType,
                    PreferKey.s3ContainerSelections,PreferKey.libraryS3ContainerSelections,
                    PreferKey.syncBookProgress,PreferKey.syncBookProgressPlus,
                    PreferKey.webDavUrl,PreferKey.webDavAccount,PreferKey.webDavPassword,PreferKey.webDavDir)
                val beforeInitial=prefs.all.filterKeys{it in activationKeys}
                val initial=io("initial prepare"){ProtectedZipFixture.prepare(app,zip)}
                assertFalse(io("initial with no cloud selection"){Restore.commitPrepared(initial,emptySet())})
                assertEquals(listOf(local.toConfig()),S3ContainerManager.containers().map{it.toConfig()})
                assertEquals(listOf(localLibrary.normalized()),LibraryContainerManager.containers())
                assertEquals(beforeInitial,prefs.all.filterKeys{it in activationKeys})
                val stale=io("preview prior current authority"){ProtectedZipFixture.preparePending(app,zip)}
                val staleToken=stale.pendingSections.single{it.kind==Restore.PendingSectionKind.CLOUD_S3_ACCOUNT}.token
                // A current connection setting changes after preview. No cloud
                // account addition, no marker authorization, no network.
                assertTrue(prefs.edit().putString(PreferKey.webDavPassword,"synthetic-new-local-dav-secret").commit())
                val selectedBefore=prefs.all.filterKeys{it in activationKeys}
                val staleResult=runCatching{io("stale authority must fail"){Restore.commitPendingSections(stale,setOf(staleToken))}}
                assertTrue(staleResult.isFailure)
                io("discard stale preview"){Restore.discardPrepared(stale)}
                assertEquals(listOf(local.toConfig()),S3ContainerManager.containers().map{it.toConfig()})
                assertEquals(selectedBefore,prefs.all.filterKeys{it in activationKeys})
                val first=io("reopen retained"){ProtectedZipFixture.preparePending(app,zip)}
                val archiveDigest=first.preview.archiveDigest
                val target=first.pendingSections.single{it.kind==Restore.PendingSectionKind.CLOUD_S3_ACCOUNT}
                val library=first.pendingSections.single{it.kind==Restore.PendingSectionKind.CLOUD_LIBRARY_ACCOUNT}
                assertTrue(target.available);assertTrue(library.available)
                assertFalse(first.pendingSections.any{listOf(it.sourceValue,it.currentValue,it.fieldName).any{
                    value->value?.contains("synthetic-secret")==true||value?.contains("synthetic-library-password")==true||
                        value?.contains("synthetic-archived-dav-secret")==true||value?.contains("synthetic-new-local-dav-secret")==true}})
                val result=io("only S3 confirmed"){Restore.commitPendingSections(first,setOf(target.token))}
                assertEquals(1,result.cloudAccountsApplied);assertTrue(Restore.PendingSectionKind.CLOUD_S3_ACCOUNT in result.applied)
                assertEquals(listOf(localLibrary.normalized()),LibraryContainerManager.containers())
                val imported=S3ContainerManager.containers().single{it.bucket==archived.bucket}
                assertNotEquals(local.id,imported.id);assertEquals(archived.toConfig(),imported.toConfig())
                assertFalse(imported.enabled)
                val second=io("verify completion and independent library"){ProtectedZipFixture.preparePending(app,zip)}
                assertFalse(second.pendingSections.any{it.kind==Restore.PendingSectionKind.CLOUD_S3_ACCOUNT})
                io("discard preview only"){Restore.discardPrepared(second)}
                // Simulate loss of Room receipt only; durable intent remains.
                // A currently present row does not let the dialog silently
                // mark it complete or authorize a fresh import.
                io("drop synthetic cloud receipt"){
                    val receipts=appDb.cacheDao.restoreKnowledgeReceipts("restore.identity.cloud-accounts.v1.$archiveDigest.")
                    assertEquals(1,receipts.size)
                    receipts.forEach{appDb.cacheDao.delete(it.key)}
                }
                val missingReceipt=io("reopen with ambiguous marker"){ProtectedZipFixture.preparePending(app,zip)}
                assertFalse(missingReceipt.pendingSections.single{it.kind==Restore.PendingSectionKind.CLOUD_S3_ACCOUNT}.available)
                assertTrue(missingReceipt.pendingSections.single{it.kind==Restore.PendingSectionKind.CLOUD_LIBRARY_ACCOUNT}.available)
                io("discard ambiguous preview"){Restore.discardPrepared(missingReceipt)}
                assertFalse(S3ContainerManager.containers().single{it.id==imported.id}.enabled)
                // Ordinary actual local deletion must not turn prior consent into
                // automatic resurrection, while unrelated unselected library can proceed.
                S3ContainerManager.delete(imported.id)
                val third=io("reopen after deletion"){ProtectedZipFixture.preparePending(app,zip)}
                val blocked=third.pendingSections.single{it.kind==Restore.PendingSectionKind.CLOUD_S3_ACCOUNT}
                assertFalse(blocked.available)
                val next=third.pendingSections.single{it.kind==Restore.PendingSectionKind.CLOUD_LIBRARY_ACCOUNT}
                assertTrue(next.available)
                val last=io("only independent library"){Restore.commitPendingSections(third,setOf(next.token))}
                assertEquals(1,last.cloudAccountsApplied);assertTrue(Restore.PendingSectionKind.CLOUD_LIBRARY_ACCOUNT in last.applied)
                assertEquals(listOf(local.toConfig()),S3ContainerManager.containers().map{it.toConfig()})
                val restored=LibraryContainerManager.containers().single{it.id==archivedLibrary.id}
                assertFalse(restored.container.enabled)
                assertTrue(restored.sourceUrls.isEmpty())
                assertEquals(archivedLibrary.password,restored.password)
                assertEquals(selectedBefore,prefs.all.filterKeys{it in activationKeys})
                assertEquals(0,server.requestCount)
            }
        }finally{out.deleteRecursively()}
    }
}
