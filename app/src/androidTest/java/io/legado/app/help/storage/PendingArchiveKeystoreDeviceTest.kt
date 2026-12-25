package io.legado.app.help.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.help.crypto.CompatibleProtectedBackupZip
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.config.LocalConfig
import io.legado.app.utils.defaultSharedPreferences
import java.security.KeyStore
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Actual production key provider and durable legacy retention on isolated Android. */
@RunWith(AndroidJUnit4::class)
class PendingArchiveKeystoreDeviceTest {
    @Test fun exactLegacyArchiveRetainedEncryptedAndMissingKeyNeverRegenerated() {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        check(instrumentation.targetContext.packageName.endsWith(".test"))
        val context=instrumentation.targetContext
        check(context.applicationInfo.uid==android.os.Process.myUid())
        val owner=File(context.noBackupFilesDir,"restore-pending-v1")
        val alias="legado.restore.pending.v1"
        fun keys()=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        assertFalse(owner.exists());assertFalse(keys().containsAlias(alias))
        val work=File(context.cacheDir.canonicalFile,"actual-legacy-pending-fixture").apply{check(mkdir())}
        assertTrue("fixture work must be canonical",work.absoluteFile==work.canonicalFile)
        val raw=File(work,"legacy.zip")
        ZipOutputStream(raw.outputStream()).use{z->
            z.putNextEntry(ZipEntry("config.xml"));z.write("<map><string name=\"private\">SYNTHETIC-LEGACY-ONLY</string></map>".toByteArray());z.closeEntry()
        }
        val id=MessageDigest.getInstance("SHA-256").digest(raw.readBytes()).joinToString(""){"%02x".format(it)}
        try{
            assertTrue(RestorePendingArchives.retain(context,raw,id,CompatibleProtectedBackupZip.Format.LegacyZip){}.created)
            assertTrue(keys().containsAlias(alias))
            assertFalse(File(owner,id).listFiles()!!.any{it.readBytes().toString(Charsets.UTF_8).contains("SYNTHETIC-LEGACY-ONLY")})
            val reopened=File(work,"reopened.zip")
            assertTrue("fixture target parent must be same canonical owner",reopened.parentFile==work&&
                reopened.absoluteFile==reopened.canonicalFile)
            RestorePendingArchives.reopen(context,id,reopened){}
            assertArrayEquals(raw.readBytes(),reopened.readBytes())
            assertThrows(IllegalArgumentException::class.java){RestorePendingArchives.reopen(context,id,reopened){}}
            val foreign=File(context.filesDir.canonicalFile,"unowned-pending-"+java.util.UUID.randomUUID()+".zip")
            assertThrows(IllegalArgumentException::class.java){RestorePendingArchives.reopen(context,id,foreign){}}
            assertFalse(foreign.exists())
            if(android.os.Build.VERSION.SDK_INT>=26){
                val alias=File(work,"target-alias.zip")
                java.nio.file.Files.createSymbolicLink(alias.toPath(),File(work,"missing-target.zip").toPath())
                assertThrows(IllegalArgumentException::class.java){RestorePendingArchives.reopen(context,id,alias){}}
                assertTrue(java.nio.file.Files.isSymbolicLink(alias.toPath()))
                assertTrue(alias.delete())
            }
            keys().deleteEntry(alias)
            assertEquals(RestorePendingArchives.State.KEY_UNAVAILABLE,RestorePendingArchives.list(context).single().state)
            assertThrows(java.io.IOException::class.java){RestorePendingArchives.reopen(context,id,File(work,"missing.zip")){}}
            assertFalse(keys().containsAlias(alias))
            assertTrue(RestorePendingArchives.discard(context,id));assertTrue(raw.isFile)
            assertFalse(keys().containsAlias(alias));assertTrue(RestorePendingArchives.list(context).isEmpty())
        }finally{
            if(keys().containsAlias(alias))keys().deleteEntry(alias)
            owner.deleteRecursively();work.deleteRecursively()
        }
    }
    /** Real target app Restore/Room/preferences with the actual device key. The
     * test requires a disposable test package and a previously unused owner. */
    @Test fun actualLegacyRestoreKeepsLocalDataAndRetainsOriginalWithDeviceKey() =
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val context=instrumentation.targetContext
        check(context.packageName.endsWith(".test")&&context.applicationInfo.uid==android.os.Process.myUid())
        val owner=File(context.noBackupFilesDir,"restore-pending-v1")
        val alias="legado.restore.pending.v1"
        fun keys()=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        assertFalse(owner.exists());assertFalse(keys().containsAlias(alias))
        val work=File(context.cacheDir.canonicalFile,"actual-legacy-restore-fixture").apply{check(mkdir())}
        assertTrue("fixture work must be canonical",work.absoluteFile==work.canonicalFile)
        val prefs=context.defaultSharedPreferences
        val previous=prefs.all.toMap()
        val previousPassword=LocalConfig.password
        val oldTime=LocalConfig.lastBackup
        val local=HttpTTS(id=7998841L,name="Keep local synthetic",url="http://127.0.0.1:1/not-called")
        assertNull(appDb.httpTTSDao.get(local.id))
        val requestCount=java.util.concurrent.atomic.AtomicInteger()
        val server=java.net.ServerSocket(0,8,java.net.InetAddress.getByName("127.0.0.1")).apply{soTimeout=150}
        val running=java.util.concurrent.atomic.AtomicBoolean(true)
        val watchdog=Thread {
            while(running.get()) {
                try{server.accept().use{socket->
                    requestCount.incrementAndGet()
                    socket.getOutputStream().write("HTTP/1.1 503 Unavailable\r\nConnection: close\r\nContent-Length: 0\r\n\r\n".toByteArray())
                }}catch(_:java.net.SocketTimeoutException){}catch(_:java.net.SocketException){break}
            }
        }.apply{isDaemon=true;start()}
        try{
            val loopback="http://127.0.0.1:${server.localPort}/"
            assertTrue(prefs.edit().putString(PreferKey.webDavUrl,loopback)
                .putString(PreferKey.webDavAccount,"").putString(PreferKey.webDavPassword,"keep-synthetic")
                .putString(PreferKey.aiApiKey,"keep-local-ai").putString(PreferKey.themeMode,"0")
                .putString("fixture.device.unrelated","local value").commit())
            LocalConfig.password="different-local-receipt-secret"
            appDb.httpTTSDao.insert(local)
            val config=File(work,"config.xml")
            ArchiveTransferCipher.fromPassword(charArrayOf('x')).use{cipher->
                BackupPreferenceXml.write(config,mapOf(PreferKey.themeMode to "1",
                    "fixture.device.legacy" to setOf("a","中文"),
                    PreferKey.webDavUrl to loopback,PreferKey.webDavAccount to "foreign-synthetic",
                    PreferKey.webDavPassword to cipher.encrypt("foreign-synthetic-password"),
                    PreferKey.aiApiKey to "foreign-synthetic-ai"))
            }
            val archive=File(work,"legacy.zip")
            ZipOutputStream(archive.outputStream()).use{z->
                z.putNextEntry(ZipEntry("config.xml"));config.inputStream().use{it.copyTo(z)};z.closeEntry()
            }
            val id=MessageDigest.getInstance("SHA-256").digest(archive.readBytes()).joinToString(""){"%02x".format(it)}
            val prepared=Restore.prepareFetched(Restore.fetchLocal(context,android.net.Uri.fromFile(archive)),charArrayOf('x'))
            assertEquals(CompatibleProtectedBackupZip.Format.LegacyZip,prepared.format)
            assertFalse(Restore.commitPrepared(prepared,emptySet()))
            assertEquals("1",prefs.getString(PreferKey.themeMode,null))
            assertEquals(setOf("a","中文"),prefs.getStringSet("fixture.device.legacy",null))
            assertEquals("keep-synthetic",prefs.getString(PreferKey.webDavPassword,null))
            assertEquals("",prefs.getString(PreferKey.webDavAccount,null))
            assertEquals("keep-local-ai",prefs.getString(PreferKey.aiApiKey,null))
            assertEquals("local value",prefs.getString("fixture.device.unrelated",null))
            assertEquals(local,appDb.httpTTSDao.get(local.id))
            assertEquals("different-local-receipt-secret",LocalConfig.password)
            assertTrue(keys().containsAlias(alias))
            assertEquals(RestorePendingArchives.State.READY,RestorePendingArchives.list(context).single{it.id==id}.state)
            val retained=File(owner,"$id/archive.sealed")
            assertFalse(retained.readBytes().toString(Charsets.UTF_8).contains("foreign-synthetic-password"))
            val reopened=File(work,"reopened.zip")
            assertTrue("fixture target parent must be same canonical owner",reopened.parentFile==work&&
                reopened.absoluteFile==reopened.canonicalFile)
            RestorePendingArchives.reopen(context,id,reopened){}
            assertArrayEquals(archive.readBytes(),reopened.readBytes())
            // The same real retained archive opens through the actual production
            // canonical fetch owner (not just a direct Store fixture).
            val fetched=Restore.fetchPending(context,id)
            try{
                assertEquals(CompatibleProtectedBackupZip.Format.LegacyZip,fetched.format)
                assertArrayEquals(archive.readBytes(),fetched.archive.readBytes())
            }finally{Restore.discardFetched(fetched)}
            assertEquals(0,requestCount.get())
            assertTrue(Restore.discardPending(context,id))
            assertTrue(archive.isFile)
        }finally{
            running.set(false);server.close();watchdog.join(500)
            appDb.httpTTSDao.delete(local)
            prefs.edit().clear().also{edit->previous.forEach{(key,value)->Restore.putPreferenceValue(edit,key,value)}}.commit()
            LocalConfig.password=previousPassword;LocalConfig.lastBackup=oldTime
            RestorePendingArchives.list(context).forEach{RestorePendingArchives.discard(context,it.id)}
            if(keys().containsAlias(alias))keys().deleteEntry(alias)
            owner.deleteRecursively();work.deleteRecursively()
        }
        Unit
    }

}
