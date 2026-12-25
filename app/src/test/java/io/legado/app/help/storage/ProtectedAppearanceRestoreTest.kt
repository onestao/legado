package io.legado.app.help.storage

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProtectedAppearanceRestoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private val image get() = File("src/main/res/mipmap-mdpi/ic_launcher.png").readBytes()
    private val otherImage get() = File("src/main/res/mipmap-hdpi/ic_launcher.png").readBytes()
    private val font get() = File("src/main/assets/font/number.ttf").readBytes()
    private fun dir(name:String)=temporary.newFolder(name).canonicalFile
    private fun file(root:File,folder:String,name:String,bytes:ByteArray)=
        File(File(root,folder).apply{mkdirs()},name).apply{writeBytes(bytes)}
    private fun layout(native:String="[]",shared:String="{}",epub:String="[]",epubShared:String="{}")=
        linkedMapOf("readConfig.json" to native,"shareReadConfig.json" to shared,
            "epubReadConfig.json" to epub,"epubShareReadConfig.json" to epubShared)
    private fun snapshot(l:Map<String,String> = layout(), themes:String="[]", prefs:Map<String,*> = emptyMap<String,String>()) =
        ProtectedAppearanceRestore.Snapshot(l,themes,prefs)
    private data class Fixture(val sourceRoot:File,val inner:File,val stage:File,val target:File)
    private fun fixture()=Fixture(dir("source"),dir("inner"),dir("stage"),dir("target"))
    private fun exported(f:Fixture,s:ProtectedAppearanceRestore.Snapshot)=
        ProtectedAppearanceAssets.exportForSdk(26,f.sourceRoot,f.inner,s.layouts,s.themes,s.preferences,reserve=0)
    private fun prepare(f:Fixture, source:ProtectedAppearanceRestore.Snapshot, current:ProtectedAppearanceRestore.Snapshot,
                        selections:List<ProtectedAppearanceRestore.Selection> = emptyList(),sdk:Int=26,
                        cancel:()->Unit={}, reserve:Long=0)=
        ProtectedAppearanceRestore.prepareForSdk(sdk,f.inner,f.stage,f.target,source,current,selections,cancel,reserve)
    private fun result(f:Fixture, source:ProtectedAppearanceRestore.Snapshot, current:ProtectedAppearanceRestore.Snapshot,
                       selections:List<ProtectedAppearanceRestore.Selection> = emptyList()) =
        prepare(f,source,current,selections) as ProtectedAppearanceRestore.Result.Prepared
    private fun manifest(f:Fixture)=File(f.inner,"appearanceAssetsV1/manifest.json")
    private fun prepared(f:Fixture)=File(f.stage,ProtectedAppearanceRestore.PREPARED_DIRECTORY)
    private fun verify(f:Fixture,p:ProtectedAppearanceRestore.Result.Prepared,current:ProtectedAppearanceRestore.Snapshot)=
        ProtectedAppearanceRestore.verifyPreparedForSdk(26,p,f.target,f.stage,current)

    @Test fun actualExportFourLayoutsSevenRootsAndFontPrepareOnlyWithExplicitMapping() {
        val f=fixture()
        file(f.sourceRoot,"bg","same.png",image)
        val fontFile=file(f.sourceRoot,"font","mine.ttf",font)
        val roots=listOf("backgroundImage","backgroundImageNight","bookInfoBackgroundImage","bookInfoBackgroundImageNight",
            "panelBackgroundImage","panelBackgroundImageNight")
        val prefs=roots.associateWith { file(f.sourceRoot,it,"same.png",image).path } + ("ui_font_path" to fontFile.path)
        val source=snapshot(layout("""[{"name":"source","bgType":2,"bgStr":"same.png","textFont":"${fontFile.path}"}]""",
            """{"bgTypeNight":2,"bgStrNight":"same.png"}""",
            """[{"name":"source E","bgTypeEInk":2,"bgStrEInk":"same.png"}]""",
            """{"bgType":2,"bgStr":"same.png"}"""),
            """[{"themeName":"source","isNightTheme":false,"backgroundImgPath":"${prefs["backgroundImage"]}"}]""",prefs)
        val current=snapshot(layout("""[{"name":"different approved local style"}]""","{}",
            """[{"name":"local E"}]""","{}"),"""[{"themeName":"local","isNightTheme":false}]""")
        val export=exported(f,source)
        assertTrue(export is ProtectedAppearanceAssets.Result.Complete)
        val selections=export.manifest.references.filter{it.reference.owner in setOf("readConfig.json","epubReadConfig.json","themeConfig.json")}
            .map { ProtectedAppearanceRestore.Selection(it.reference,
                ProtectedAppearanceRestore.targetIdentity(current,it.reference.owner,0)) }
        val plan=result(f,source,current,selections)
        assertEquals(export.manifest.references.size,plan.rewrites.size)
        assertTrue(plan.pending.isEmpty())
        assertTrue(plan.satisfied.isEmpty())
        assertEquals(setOf("bg","font")+roots,plan.rewrites.map{it.destination.root}.toSet())
        assertEquals(2,plan.stagedSha256.size)
        assertEquals(plan.stagedSha256,prepared(f).list()!!.toSet())
        assertTrue(plan.rewrites.all{it.replacementValue.startsWith(f.target.path+"/") &&
            !it.replacementValue.startsWith(f.sourceRoot.path) && it.destination.fileName.startsWith(it.destination.sha256)})
        assertTrue(plan.rewrites.filter{it.typeField!=null}.all{it.expectedType==0 && it.replacementType==2})
        assertTrue(f.target.list()!!.isEmpty())
        assertTrue(verify(f,plan,current))
    }

    @Test fun noImplicitIndexOrNameAndLocalManualConflictWinsWhileSameBytesSatisfied() {
        val f=fixture()
        val sourceBg=file(f.sourceRoot,"backgroundImage","same.png",image)
        file(f.sourceRoot,"bg","same.png",image)
        val localBg=file(f.target,"backgroundImage","local.png",image)
        file(f.target,"bg","local.png",otherImage)
        val source=snapshot(layout("""[{"name":"same name","bgType":2,"bgStr":"same.png"}]""",
            """{"bgType":2,"bgStr":"same.png"}"""),prefs=mapOf("backgroundImage" to sourceBg.path))
        val current=snapshot(layout("""[{"name":"same name"}]""",
            """{"bgType":2,"bgStr":"local.png"}"""),prefs=mapOf("backgroundImage" to localBg.path))
        exported(f,source)
        val plan=result(f,source,current)
        assertEquals(0,plan.rewrites.size)
        assertEquals(1,plan.satisfied.size)
        assertEquals(setOf(ProtectedAppearanceRestore.PendingReason.TARGET_UNMAPPED,
            ProtectedAppearanceRestore.PendingReason.LOCAL_CONFLICT),plan.pending.map{it.reason}.toSet())
        assertArrayEquals(otherImage,File(f.target,"bg/local.png").readBytes())
        assertTrue(verify(f,plan,current))
        localBg.writeBytes(otherImage)
        assertFalse(verify(f,plan,current))
    }

    @Test fun destinationReuseConflictAndStaleSnapshotAndTamperedStage() {
        val f=fixture()
        val sourceBg=file(f.sourceRoot,"backgroundImage","same.png",image)
        val night=file(f.sourceRoot,"backgroundImageNight","same.png",otherImage)
        file(f.sourceRoot,"bg","same.png",image)
        val source=snapshot(layout(shared="""{"bgType":2,"bgStr":"same.png"}"""),prefs=mapOf(
            "backgroundImage" to sourceBg.path,"backgroundImageNight" to night.path))
        val current=snapshot()
        val export=exported(f,source)
        val dayBound=export.manifest.references.single{it.reference.root=="backgroundImage"}
        val nightBound=export.manifest.references.single{it.reference.root=="backgroundImageNight"}
        val reused=file(f.target,"backgroundImage",dayBound.sha256+".png",image)
        val conflict=file(f.target,"backgroundImageNight",nightBound.sha256+".png",image)
        val plan=result(f,source,current)
        assertEquals(2,plan.rewrites.size)
        assertTrue(plan.rewrites.single{it.destination.root=="backgroundImage"}.destination.reused)
        assertEquals(ProtectedAppearanceRestore.PendingReason.TARGET_PATH_CONFLICT,plan.pending.single().reason)
        assertTrue(verify(f,plan,current))
        assertFalse(verify(f,plan,snapshot(prefs=mapOf("ui_font_path" to "/changed"))))
        val stageBlob=File(prepared(f),plan.stagedSha256.single())
        stageBlob.writeBytes(otherImage)
        assertFalse(verify(f,plan,current))
        assertArrayEquals(image,reused.readBytes())
        assertArrayEquals(image,conflict.readBytes())
    }

    @Test fun snapshotDigestMismatchMissingDuplicateUnknownManifestAndWrongBlobRejected() {
        val f=fixture()
        file(f.sourceRoot,"bg","valid.png",image)
        val source=snapshot(layout(shared="""{"bgType":2,"bgStr":"valid.png"}"""))
        val exp=exported(f,source)
        val mf=manifest(f)
        val original=mf.readText()
        assertThrows(IllegalArgumentException::class.java) {
            result(f,snapshot(layout(shared="""{"bgType":2,"bgStr":"valid.png","name":"changed"}""")),snapshot())
        }
        assertFalse(prepared(f).exists())
        for (bad in listOf(original.replace("\"version\":1","\"version\":1,\"version\":1"),
            original.replace("\"version\":1","\"version\":1,\"unapproved\":true"),
            original.replace("\"field\":\"bgStr\"","\"field\":\"foreignField\""),
            original.replace("\"root\":\"bg\"","\"root\":\"../../x\""),
            """{"version":1,"references":[],"pending":[],"uniqueBytes":0}""")) {
            mf.writeText(bad)
            assertThrows(IllegalArgumentException::class.java){result(f,source,snapshot())}
            assertFalse(prepared(f).exists())
        }
        val duplicate=com.google.gson.JsonParser.parseString(original).asJsonObject
        duplicate.getAsJsonArray("references").add(duplicate.getAsJsonArray("references")[0].deepCopy())
        mf.writeText(duplicate.toString())
        assertThrows(IllegalArgumentException::class.java){result(f,source,snapshot())}
        assertFalse(prepared(f).exists())
        mf.writeText(original)
        val blob=File(mf.parentFile,"blobs/"+exp.manifest.references.single().sha256)
        val tampered=image.clone().apply{this[lastIndex]=(this[lastIndex].toInt() xor 1).toByte()}
        blob.writeBytes(tampered)
        assertThrows(IllegalArgumentException::class.java){result(f,source,snapshot())}
        assertFalse(prepared(f).exists())
    }

    @Test fun partialSourceUnknownAliasAndUnsupportedPlatformExplicit() {
        val f=fixture()
        val src=snapshot(layout(shared="""{"bgType":2,"bgStr":"https://invalid.example/no-fetch","textFont":"@font:unknown"}"""))
        assertTrue(exported(f,src) is ProtectedAppearanceAssets.Result.Partial)
        for(sdk in listOf(24,25)) assertSame(ProtectedAppearanceRestore.Result.UnsupportedPlatform,
            prepare(f,src,snapshot(),sdk=sdk))
        assertFalse(prepared(f).exists())
        val p=result(f,src,snapshot())
        assertEquals(2,p.pending.size)
        assertTrue(p.pending.all{it.reason==ProtectedAppearanceRestore.PendingReason.SOURCE_PENDING})
        assertTrue(p.rewrites.isEmpty())
        assertTrue(f.target.list()!!.isEmpty())
    }

    @Test fun cancellationAndDiskFailureOnlyOwnedStageRemoved() {
        val f=fixture()
        file(f.sourceRoot,"bg","valid.png",image)
        val src=snapshot(layout(shared="""{"bgType":2,"bgStr":"valid.png"}"""))
        exported(f,src)
        val foreign=File(f.stage,"existing").apply{writeText("untouched")}
        assertThrows(IllegalArgumentException::class.java){prepare(f,src,snapshot(),reserve=Long.MAX_VALUE)}
        assertFalse(prepared(f).exists())
        assertThrows(CancellationException::class.java){prepare(f,src,snapshot(),cancel={
            if(prepared(f).list()?.isNotEmpty()==true) throw CancellationException()
        })}
        assertFalse(prepared(f).exists())
        assertEquals("untouched",foreign.readText())
        assertTrue(f.target.list()!!.isEmpty())
        assertTrue(manifest(f).isFile)
    }

    @Test fun realStaleMappingAndNewDestinationBeforeCommitFailClosed() {
        val f=fixture()
        file(f.sourceRoot,"bg","valid.png",image)
        val src=snapshot(layout("""[{"name":"A","bgType":2,"bgStr":"valid.png"}]""",
            """{"bgType":2,"bgStr":"valid.png"}"""))
        val current=snapshot(layout("""[{"name":"local"}]"""))
        val export=exported(f,src)
        val ref=export.manifest.references.single{it.reference.owner=="readConfig.json"}.reference
        val identity=ProtectedAppearanceRestore.targetIdentity(current,"readConfig.json",0)
        val plan=result(f,src,current,listOf(ProtectedAppearanceRestore.Selection(ref,identity.copy(rowSha256="0".repeat(64)))))
        assertEquals(ProtectedAppearanceRestore.PendingReason.TARGET_UNMAPPED,plan.pending.single().reason)
        assertEquals(1,plan.rewrites.size)
        assertTrue(verify(f,plan,current))
        val planned=plan.rewrites.single().destination
        val foreign=file(f.target,planned.root,planned.fileName,image)
        // Identical new file created by someone else after prepare is not our owned publication.
        assertFalse(verify(f,plan,current))
        assertArrayEquals(image,foreign.readBytes())
    }

    @Test fun linkedBlobAndDuplicateTargetAndStaleExplicitMappingRejected() {
        val f=fixture()
        file(f.sourceRoot,"bg","valid.png",image)
        val src=snapshot(layout("""[{"name":"A","bgType":2,"bgStr":"valid.png"},{"name":"B","bgType":2,"bgStr":"valid.png"}]"""))
        val current=snapshot(layout("""[{"name":"local"}]"""))
        val e=exported(f,src)
        val t=ProtectedAppearanceRestore.targetIdentity(current,"readConfig.json",0)
        val selections=e.manifest.references.map{ProtectedAppearanceRestore.Selection(it.reference,t)}
        assertThrows(IllegalArgumentException::class.java){result(f,src,current,selections)}
        assertFalse(prepared(f).exists())
        val stale=selections.take(1).map{it.copy(target=t.copy(rowSha256="0".repeat(64)))}
        val blob=File(manifest(f).parentFile,"blobs/"+e.manifest.references.first().sha256)
        val external=File(f.sourceRoot,"external.png").apply{writeBytes(image)}
        assertTrue(blob.delete())
        Files.createSymbolicLink(blob.toPath(),external.toPath())
        assertThrows(IllegalArgumentException::class.java){result(f,src,current,stale)}
        assertFalse(prepared(f).exists())
        assertArrayEquals(image,external.readBytes())
    }
}
