package io.legado.app.help.storage

import android.app.Application
import android.content.pm.PackageManager
import android.content.pm.Signature
import com.google.gson.JsonParser
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.help.config.ReadTipConfig
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiDesignSettings
import io.legado.app.utils.GSON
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

/** Actual ReadBookConfig storage + live reader getter, not a simulated layout data model. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeProtectedSharedStyleTest {
    @Test fun materialNativeSharedTypographyCas()=verify(false,UiDesignEngine.MATERIAL_EXPRESSIVE,false)
    @Test fun miuixEpubSharedTypographyCas()=verify(true,UiDesignEngine.MIUIX,true)
    private fun verify(epub:Boolean,engine:UiDesignEngine,dark:Boolean) {
        assertEquals("true",System.getProperty("native.qa.resources.enabled"))
        val app=RuntimeEnvironment.getApplication()
        app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val info=checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if(info.signatures.isNullOrEmpty()) info.signatures=arrayOf(Signature(byteArrayOf(1,2,3,4)))
        @Suppress("DEPRECATION")
        assertTrue(!app.packageManager.getPackageInfo(app.packageName,PackageManager.GET_SIGNATURES).signatures.isNullOrEmpty())
        val oldDesign=UiDesignPreferences.read(app)
        val oldMode=AppConfig.themeMode
        val oldEpub=ReadBookConfig.usingEpubLayout
        val oldShare=ReadBookConfig.shareLayout
        val files=listOf(ReadBookConfig.shareConfigFileName,ReadBookConfig.epubShareConfigFileName)
            .associateWith { File(app.filesDir,it) }
        val previous=files.mapValues { (_,f)->f.takeIf{it.isFile}?.readBytes() }
        try {
            AppConfig.themeMode=if(dark)"2" else "1"
            UiDesignPreferences.write(app,UiDesignSettings(engine=engine,colorMode=UiDesignColorMode.SEED,seedArgb=0xff983b42.toInt()))
            val owner=if(epub)ReadBookConfig.epubShareConfigFileName else ReadBookConfig.shareConfigFileName
            val other=files.keys.single{it!=owner}
            // The actual object caches initialized layout paths, while each
            // Robolectric method may inject another Application/filesDir. Do not
            // make a mismatching test pass by redirecting files to an old owner.
            val actualOwner=File(if(epub)ReadBookConfig.epubShareConfigFilePath
                else ReadBookConfig.shareConfigFilePath).canonicalFile
            val sameOwner=actualOwner==files.getValue(owner).canonicalFile
            println("NATIVE-SHARED-FIXTURE engine=$engine epub=$epub actualOwnerMatchesFixture=$sameOwner")
            System.out.flush()
            assertTrue("Real cached owner must equal this method's app-private owner",sameOwner)
            val local=ReadBookConfig.Config().apply {
                textSize=27
                textFont="/synthetic/local/font.ttf"
                bgType=2;bgStr="/synthetic/local/page.png"
                readerTemplateId="local-template"
            }
            files.getValue(owner).writeText(GSON.toJson(local))
            files.getValue(other).writeText(GSON.toJson(ReadBookConfig.Config().apply{textSize=31}))
            ReadBookConfig.initShareConfig()
            ReadBookConfig.selectLayout(epub)
            val originalOwnerShare=ReadBookConfig.shareLayout
            try {
                ReadBookConfig.shareLayout=true
                val source=GSON.toJson(local.copy(textSize=34,paddingTop=25,tipColor=-16711936,textFont="/foreign/no.ttf",bgStr="/foreign/no.png",readerTemplateId="foreign-template"))
                val otherBefore=files.getValue(other).readBytes()
                val diskBefore=files.getValue(owner).readText()
                val actualLive=ReadBookConfig.backupLayoutFiles().getValue(owner)
                fun hash(raw:String)=java.security.MessageDigest.getInstance("SHA-256")
                    .digest(raw.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}
                val sameJson=ProtectedSharedStyle.exactRoundTrip(actualLive,diskBefore)
                println("NATIVE-SHARED-FIXTURE engine=$engine epub=$epub sameJson=$sameJson " +
                    "diskHash=${hash(diskBefore)} liveHash=${hash(actualLive)} sdk=${android.os.Build.VERSION.SDK_INT}")
                System.out.flush()
                assertTrue("Actual same owner loaded exact disk semantics",sameJson)
                val p=ReadBookConfig.previewProtectedSharedTypography(owner,source)
                assertFalse(p.blocked)
                assertEquals(ProtectedSharedStyle.State.CONFLICT,p.fields.single{it.name=="textSize"}.state)
                assertEquals(ProtectedSharedStyle.State.DEFAULT_AVAILABLE,p.fields.single{it.name=="paddingTop"}.state)
                assertTrue(ReadBookConfig.applyProtectedSharedTypography(owner,source,p,setOf("paddingTop","tipColor"),emptySet()))
                assertEquals(-16711936,ReadTipConfig.tipColor)
                assertEquals(-16711936,ReadBookConfig.getExportConfig().tipColor)
                assertEquals(25,ReadBookConfig.paddingTop)
                assertEquals(25,ReadBookConfig.getExportConfig().paddingTop)
                assertEquals(27,ReadBookConfig.textSize)
                assertEquals(local.textFont,ReadBookConfig.textFont)
                assertEquals(local.readerTemplateId,ReadBookConfig.shareConfig.readerTemplateId)
                assertEquals(local.bgStr,ReadBookConfig.shareConfig.bgStr)
                assertArrayEquals(otherBefore,files.getValue(other).readBytes())
                assertFalse(ReadBookConfig.applyProtectedSharedTypography(owner,source,p,setOf("textSize"),setOf("textSize")))
                val fresh=ReadBookConfig.previewProtectedSharedTypography(owner,source)
                assertTrue(ReadBookConfig.applyProtectedSharedTypography(owner,source,fresh,setOf("textSize"),setOf("textSize")))
                assertEquals(34,ReadBookConfig.textSize)
                assertEquals(34,ReadBookConfig.getExportConfig().textSize)
                val disk=JsonParser.parseString(files.getValue(owner).readText()).asJsonObject
                assertEquals(34,disk.get("textSize").asInt)
                assertEquals(local.textFont,disk.get("textFont").asString)
                assertArrayEquals(otherBefore,files.getValue(other).readBytes())
                // Real unknown current disk property must survive by blocking any later CAS.
                disk.addProperty("futureReaderStyle","keep")
                files.getValue(owner).writeText(disk.toString())
                val unknown=ReadBookConfig.previewProtectedSharedTypography(owner,source)
                assertTrue(unknown.blocked)
                val before=files.getValue(owner).readBytes()
                assertFalse(ReadBookConfig.applyProtectedSharedTypography(owner,source,unknown,setOf("paddingTop"),emptySet()))
                assertArrayEquals(before,files.getValue(owner).readBytes())
            } finally { ReadBookConfig.shareLayout=originalOwnerShare }
        } finally {
            files.forEach { (name,file)->previous[name]?.let{file.writeBytes(it)} ?: file.delete() }
            ReadBookConfig.initShareConfig()
            ReadBookConfig.selectLayout(oldEpub)
            ReadBookConfig.shareLayout=oldShare
            AppConfig.themeMode=oldMode
            UiDesignPreferences.write(app,oldDesign)
        }
    }
}
