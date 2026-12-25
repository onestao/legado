package io.legado.app.help.storage

import android.app.Application
import io.legado.app.help.crypto.CompatibleProtectedBackupZip
import io.legado.app.help.crypto.BasicBackupProjection
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Same actual pending-store archive/receipt implementation, test-only isolated
 * instance with ephemeral JCE key; not an AndroidKeyStore proof. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
class NativePendingArchiveStoreTest {
    private fun hash(f:File)=MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it)}
    private fun zip(file:File,secret:String,protected:Boolean=false) {
        ZipOutputStream(file.outputStream()).use{z->
            z.putNextEntry(ZipEntry("config.xml"));z.write("<map><string name=\"themeMode\">2</string></map>".toByteArray());z.closeEntry()
            z.putNextEntry(ZipEntry("httpTTS.json"));z.write("[{\"header\":\"$secret\"}]".toByteArray());z.closeEntry()
            if(protected){z.putNextEntry(ZipEntry(BasicBackupProjection.proofName))
                z.write(BasicBackupProjection.proof(BasicBackupProjection.encode(mapOf("themeMode" to "2"))));z.closeEntry()}
        }
    }
    @Test fun durableProtectedAndLegacyExactBytesBoundedOwnerAndKeyLoss() {
        val context=RuntimeEnvironment.getApplication()
        val owner=File(context.noBackupFilesDir,"restore-pending-v1");assertFalse(owner.exists())
        val work=File(context.cacheDir,"pending-archive-fixture").apply{mkdirs()}
        var key:SecretKey?=null
        var creates=0
        val store=RestorePendingArchives.Store{create->
            if(key==null&&create){creates++;key=KeyGenerator.getInstance("AES").apply{init(256)}.generateKey()}
            key
        }
        val pass="synthetic strong archive password".toCharArray()
        try{
            val raw=File(work,"legacy.zip");zip(raw,"LEGACY-SYNTHETIC-TOKEN")
            val legacyHash=hash(raw)
            assertTrue(store.retain(context,raw,legacyHash,CompatibleProtectedBackupZip.Format.LegacyZip){}.created)
            assertEquals(1,creates)
            val retained=File(owner,legacyHash)
            assertEquals(setOf("receipt.json","archive.sealed"),retained.list()!!.toSet())
            assertFalse(retained.listFiles()!!.any{it.readBytes().toString(Charsets.UTF_8).contains("LEGACY-SYNTHETIC-TOKEN")})
            assertFalse(store.retain(context,raw,legacyHash,CompatibleProtectedBackupZip.Format.LegacyZip){}.created)
            val reopened=File(work,"legacy-reopened.zip")
            store.reopen(context,legacyHash,reopened){}
            assertArrayEquals(raw.readBytes(),reopened.readBytes())
            val inner=File(work,"inner.zip");zip(inner,"PROTECTED-SYNTHETIC-TOKEN",true)
            CompatibleProtectedBackupZip.seal(inner,work,pass,mapOf("themeMode" to "2")).use{sealed->
                val id=hash(sealed.file)
                assertTrue(store.retain(context,sealed.file,id,CompatibleProtectedBackupZip.Format.Protected){}.created)
                assertArrayEquals(sealed.file.readBytes(),File(owner,"$id/archive.sealed").readBytes())
                val restored=File(work,"protected-reopened.zip")
                store.reopen(context,id,restored){}
                assertArrayEquals(sealed.file.readBytes(),restored.readBytes())
                assertEquals(1,creates)
                key=null
                assertEquals(RestorePendingArchives.State.KEY_UNAVAILABLE,store.list(context).single{it.id==legacyHash}.state)
                assertThrows(java.io.IOException::class.java){store.reopen(context,legacyHash,File(work,"unavailable.zip")){}}
                assertEquals(1,creates)
                // Protected exact bytes remain recoverable independently of the lost local key.
                val again=File(work,"protected-again.zip");store.reopen(context,id,again){}
                assertArrayEquals(restored.readBytes(),again.readBytes())
                val third=File(work,"third-inner.zip");zip(third,"THIRD",true)
                CompatibleProtectedBackupZip.seal(third,work,pass,mapOf("themeMode" to "2")).use{thirdSealed->
                    val thirdId=hash(thirdSealed.file)
                    assertTrue(store.retain(context,thirdSealed.file,thirdId,CompatibleProtectedBackupZip.Format.Protected){}.created)
                    val fourth=File(work,"fourth-inner.zip");zip(fourth,"FOURTH",true)
                    CompatibleProtectedBackupZip.seal(fourth,work,pass,mapOf("themeMode" to "2")).use{fourthSealed->
                        assertThrows(IllegalArgumentException::class.java){
                            store.retain(context,fourthSealed.file,hash(fourthSealed.file),CompatibleProtectedBackupZip.Format.Protected){}
                        }
                        assertEquals(3,store.list(context).size)
                    }
                    assertTrue(store.discard(context,thirdId));assertTrue(thirdSealed.file.isFile)
                }
                assertTrue(store.discard(context,legacyHash));assertTrue(raw.isFile)
                assertTrue(store.discard(context,id));assertTrue(sealed.file.isFile)
                assertTrue(store.list(context).isEmpty())
            }
        }finally{pass.fill('\u0000');work.deleteRecursively();owner.deleteRecursively()}
    }
}
