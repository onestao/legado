package io.legado.app.lib.cloud

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.ConnectivityManager
import android.net.NetworkInfo
import android.os.Looper
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookSource
import io.legado.app.help.storage.Backup
import io.legado.app.help.storage.BackupProtection
import io.legado.app.help.storage.BackupArchiveExtractor
import io.legado.app.help.storage.BackupPreferenceXml
import io.legado.app.help.storage.ProtectedAppearanceAssets
import io.legado.app.help.crypto.CompatibleProtectedBackupZip
import io.legado.app.utils.externalFiles
import io.legado.app.utils.NetworkUtils
import io.legado.app.utils.defaultSharedPreferences
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkInfo
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Real production owner path, not a fabricated active job. Kept separate from
 * exact fixed-name backend protocol cases and from the future fresh-worker
 * upload/restore cross-process fixture. No external services or user data. */
@Suppress("DEPRECATION")
internal object OwnedMainBackupProducerFixture {
    private const val BOOK = "https://fixture.invalid/owned-book"
    private const val SOURCE = "https://fixture.invalid/owned-source"
    private const val TITLE = "Synthetic owned backup book"

    internal class Published(val name:String, private val localBytes:ByteArray) {
        val size:Long = localBytes.size.toLong()
        private val digest=sha(localBytes)
        fun assertRetained(actual:ByteArray) {
            assertEquals(size,actual.size.toLong())
            assertEquals(digest,sha(actual))
            assertArrayEquals(localBytes,actual)
        }
    }

    fun publish(context:Context, uploadWebDavFallback:Boolean=false):Published {
        check(System.getProperty("native.qa.resources.enabled")=="true")
        val app=context.applicationContext as Application
        val info=checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        if(info.signatures.isNullOrEmpty()) info.signatures=arrayOf(Signature(byteArrayOf(1,2,3,4)))
        assertTrue(!app.packageManager.getPackageInfo(app.packageName,PackageManager.GET_SIGNATURES).signatures.isNullOrEmpty())
        if(!NetworkUtils.isAvailable()) {
            val cm=app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            shadowOf(cm).setActiveNetworkInfo(ShadowNetworkInfo.newInstance(
                NetworkInfo.DetailedState.CONNECTED,ConnectivityManager.TYPE_WIFI,0,true,true))
        }
        assertTrue(NetworkUtils.isAvailable())
        // Deterministic safe object name; retain rather than replace earlier dated archives.
        assertTrue(app.defaultSharedPreferences.edit()
            .putBoolean(PreferKey.onlyLatestBackup,false)
            .putString(PreferKey.webDavDeviceName,"owner-fixture").commit())

        val out=java.nio.file.Files.createTempDirectory(app.cacheDir.toPath(),"owned-main-fixture-").toFile()
        val prior=File(out,"backup-previous.zip")
        ZipOutputStream(prior.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("fixture.txt"))
            zip.write("earlier synthetic archive".toByteArray())
            zip.closeEntry()
        }
        val previous=prior.readBytes()
        val password="synthetic owned protected archive password".toCharArray()
        val backgroundFile=File(app.externalFiles,"backgroundImage/owned-main-fixture.png")
        check(!backgroundFile.exists())
        backgroundFile.parentFile!!.mkdirs()
        backgroundFile.writeBytes(File("src/main/res/mipmap-mdpi/ic_launcher.png").readBytes())
        val oldBackground=app.defaultSharedPreferences.getString(PreferKey.bgImage,null)
        assertTrue(app.defaultSharedPreferences.edit().putString(PreferKey.bgImage,backgroundFile.absolutePath).commit())
        try {
            background("seed") {
                appDb.bookSourceDao.insert(BookSource(bookSourceUrl=SOURCE,bookSourceName="Synthetic owned source"))
                appDb.bookDao.insert(Book(bookUrl=BOOK,origin=SOURCE,name=TITLE,author="Fixture",
                    durChapterIndex=3,durChapterPos=17))
            }
            val notified=AtomicReference<Backup.LocalOutcome?>()
            val activeDigest=AtomicReference<String?>()
            val outcome=background("production owner") {
                Backup.backupLocked(app,out.absolutePath,BackupProtection.Full.authorized(password),uploadCloud=true,
                    uploadWebDavFallback=uploadWebDavFallback,onLocalPublished={
                        val sealed=File(Backup.zipFilePath)
                        check(CompatibleProtectedBackupZip.detect(sealed)==CompatibleProtectedBackupZip.Format.Protected)
                        activeDigest.set(sha(sealed.readBytes()))
                        notified.set(it)
                    })
            }
            assertEquals(outcome,notified.get())
            assertFalse(outcome.basicOnly)
            assertTrue(outcome.fileName.matches(Regex("backup[0-9]{4}-[0-9]{2}-[0-9]{2}-owner-fixture\\.zip")))
            val file=File(out,outcome.fileName)
            assertEquals(setOf(prior.name,file.name),out.listFiles().orEmpty().map{it.name}.toSet())
            assertTrue(file.isFile && file.length()>0L)
            assertArrayEquals(previous,prior.readBytes())
            assertEquals(CompatibleProtectedBackupZip.Format.Protected,CompatibleProtectedBackupZip.detect(file))
            assertEquals(sha(file.readBytes()),activeDigest.get())
            ZipFile(file).use { archive ->
                assertNotNull(archive.getEntry("config.xml"))
                assertNull(archive.getEntry("bookshelf.json"));assertNull(archive.getEntry("bookSource.json"))
            }
            val unlocked=File(out,"authenticated-inner").apply{check(mkdir())}
            try{
                CompatibleProtectedBackupZip.openVerified(file,unlocked,password).use{opened->
                    val extracted=File(unlocked,"extracted")
                    BackupArchiveExtractor.extract(opened.file,extracted)
                    opened.verifyProjectionOf(BackupPreferenceXml.read(File(extracted,"config.xml")))
                    val books=com.google.gson.JsonParser.parseString(File(extracted,"bookshelf.json").readText()).asJsonArray
                    val book=books.map{it.asJsonObject}.single{it.get("bookUrl").asString==BOOK}
                    assertEquals(TITLE,book.get("name").asString)
                    assertEquals(3,book.get("durChapterIndex").asInt)
                    assertEquals(17,book.get("durChapterPos").asInt)
                    assertTrue(File(extracted,"bookSource.json").isFile)
                    val appearance=File(extracted,ProtectedAppearanceAssets.DIRECTORY)
                    assertTrue(File(appearance,"manifest.json").isFile)
                    assertTrue(File(appearance,"blobs").listFiles().orEmpty().any{sha(it.readBytes())==sha(backgroundFile.readBytes())})
                }
            }finally{unlocked.deleteRecursively()}
            assertTrue("Production owner must release its private workspace",
                File(app.filesDir,"backup-work-v1").listFiles().orEmpty().isEmpty())
            try {
                Backup.zipFilePath
                fail("The real completed owner must not leave its archive getter active")
            } catch(_:IllegalStateException) { /* actual owner released */ }
            return Published(file.name,file.readBytes())
        } finally {
            password.fill('\u0000')
            app.defaultSharedPreferences.edit().apply{
                if(oldBackground==null)remove(PreferKey.bgImage)else putString(PreferKey.bgImage,oldBackground)
            }.commit()
            backgroundFile.delete()
            out.deleteRecursively()
        }
    }

    private fun <T> background(label:String, block:suspend()->T):T {
        println("OWNED-MAIN $label begin");System.out.flush()
        val job=FutureTask { runBlocking { block() } }
        val worker=Thread(job,"owned-main-backup-fixture").apply{isDaemon=true;start()}
        try {
            repeat(1200) { index ->
                if(job.isDone) return job.get(2,TimeUnit.SECONDS).also{
                    println("OWNED-MAIN $label end");System.out.flush()
                }
                if(index%50==0){println("OWNED-MAIN $label pump $index");System.out.flush()}
                shadowOf(Looper.getMainLooper()).runOneTask()
                Thread.sleep(20)
            }
            throw AssertionError("Synthetic owned backup timed out: $label")
        } finally {
            if(!job.isDone){job.cancel(true);worker.interrupt()}
        }
    }
    private fun sha(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString(""){"%02x".format(it)}
}
