package io.legado.app.help.storage

import android.app.Application
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
class BackupPreferenceXmlTest {
    @Test fun sixTypesAndEscapingMatchActualAndroidPreferencesXml() {
        val app=RuntimeEnvironment.getApplication()
        val file=File(app.cacheDir,"fixture-config.xml")
        val values=linkedMapOf<String,Any?>("string<&" to "空 & < > \" ' \n",
            "bool" to true,"int" to -12,"long" to 123456789012L,"float" to -1.25f,
            "set" to linkedSetOf("a<&","中文",""),"empty-set" to emptySet<String>())
        BackupPreferenceXml.write(file,values)
        assertEquals(values,BackupPreferenceXml.read(file))
        assertEquals(mapOf("set" to values["set"]),BackupPreferenceXml.read(file,setOf("set")))
        val real=app.getSharedPreferences("xml-real-fixture",0)
        real.edit().putString("string<&",values["string<&"] as String)
            .putBoolean("bool",true).putInt("int",-12).putLong("long",123456789012L)
            .putFloat("float",-1.25f).putStringSet("set",setOf("a<&","中文",""))
            .putStringSet("empty-set",emptySet()).commit()
        assertEquals(values,BackupPreferenceXml.read(File(app.applicationInfo.dataDir,
            "shared_prefs/xml-real-fixture.xml")))
        assertTrue(runCatching{BackupPreferenceXml.write(file,mapOf("bad" to setOf(12)))}.isFailure)
        assertEquals(values,BackupPreferenceXml.read(file))
    }
    @Test fun malformedUnknownDuplicateAndEntityFailClosed() {
        val app=RuntimeEnvironment.getApplication()
        val file=File(app.cacheDir,"fixture-bad.xml")
        listOf("<map><string name='x'>one</string><string name='x'>two</string></map>",
            "<map><set name='x'><string>a</string><string>a</string></set></map>",
            "<map><null name='x'/></map>","<map><double name='x' value='1'/></map>",
            "<map><boolean name='x' value='TRUE'/></map>",
            "<!DOCTYPE map [<!ENTITY x SYSTEM 'file:///unavailable'>]><map><string name='x'>&x;</string></map>"
        ).forEach{raw->file.writeText(raw);assertTrue(runCatching{BackupPreferenceXml.read(file)}.isFailure)}
    }
}
