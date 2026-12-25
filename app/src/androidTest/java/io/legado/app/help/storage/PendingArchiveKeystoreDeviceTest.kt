package io.legado.app.help.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.help.crypto.CompatibleProtectedBackupZip
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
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
        val context=instrumentation.context
        val owner=File(context.noBackupFilesDir,"restore-pending-v1")
        val alias="legado.restore.pending.v1"
        fun keys()=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        assertFalse(owner.exists());assertFalse(keys().containsAlias(alias))
        val work=File(context.cacheDir,"actual-legacy-pending-fixture").apply{check(mkdir())}
        val raw=File(work,"legacy.zip")
        ZipOutputStream(raw.outputStream()).use{z->
            z.putNextEntry(ZipEntry("config.xml"));z.write("<map><string name=\"private\">SYNTHETIC-LEGACY-ONLY</string></map>".toByteArray());z.closeEntry()
        }
        val id=MessageDigest.getInstance("SHA-256").digest(raw.readBytes()).joinToString(""){"%02x".format(it)}
        try{
            assertTrue(RestorePendingArchives.retain(context,raw,id,CompatibleProtectedBackupZip.Format.LegacyZip){}.created)
            assertTrue(keys().containsAlias(alias))
            assertFalse(File(owner,id).listFiles()!!.any{it.readBytes().toString(Charsets.UTF_8).contains("SYNTHETIC-LEGACY-ONLY")})
            val reopened=File(work,"reopened.zip");RestorePendingArchives.reopen(context,id,reopened){}
            assertArrayEquals(raw.readBytes(),reopened.readBytes())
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
}
