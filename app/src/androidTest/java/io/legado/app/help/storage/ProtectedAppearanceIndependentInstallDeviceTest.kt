package io.legado.app.help.storage

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.help.config.ReaderFontWeight
import io.legado.app.help.crypto.CompatibleProtectedBackupZip
import io.legado.app.help.reader.ReaderAssetFormat
import io.legado.app.utils.NetworkUtils
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.utils.externalFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * Isolated disposable Android emulator fixture using two separately cleared app installations.
 * Actual local writer -> authenticated protected archive -> independent target -> explicit
 * shared-font and shared-typography continuation. No remote request or protected-user assets.
 * Non-shared background mapping deliberately remains pending; this is NOT all appearance assets
 * restore acceptance. The runner must guard exact installed APK pair, offline and emulator-only
 * before clearing this test package; never run this class on a personal installation.
 */
@RunWith(AndroidJUnit4::class)
class ProtectedAppearanceIndependentInstallDeviceTest {
    private val ins get()=InstrumentationRegistry.getInstrumentation()
    private val context get()=ins.targetContext
    private val args get()=InstrumentationRegistry.getArguments()
    private val prefs get()=context.defaultSharedPreferences
    private val root:File get(){
        // Android may expose the trusted private filesDir through /data/user/0
        // while File canonicalizes it to /data/data. Resolve that parent only;
        // the fixture child must itself stay exact, never a redirected path.
        val parent=context.filesDir.canonicalFile
        return File(parent,"appearance-independent-fixture").also{
            check(it.parentFile==parent&&it.canonicalFile==it.absoluteFile){"Fixture private root redirected"}
        }
    }
    private val managed get()=context.externalFiles.canonicalFile
    private val fontRoot get()=File(managed,"font")
    private val bgRoot get()=File(managed,"bg")
    private val run get()=checkNotNull(args.getString("appearance_run"))
    private val native=ReadBookConfig.shareConfigFileName
    private val epub=ReadBookConfig.epubShareConfigFileName
    private val nativeArray=ReadBookConfig.configFileName
    private fun password()="synthetic protected appearance archive key".toCharArray()
    private fun hash(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString(""){"%02x".format(it)}
    private fun hash(file:File)=hash(file.readBytes())
    private fun hashText(value:String)=hash(value.toByteArray(Charsets.UTF_8))
    private fun status(key:String,value:String)=ins.sendStatus(2,Bundle().apply{putString(key,value)})

    private fun offline() {
        require(!NetworkUtils.isAvailable())
        require(Settings.Global.getInt(context.contentResolver,Settings.Global.AIRPLANE_MODE_ON,0)==1)
    }
    private fun initialize(owner:String) {
        require(context.packageName=="io.legado.app.tts.test"&&context.applicationInfo.uid==android.os.Process.myUid())
        require(args.getString("appearance_fixture")=="disposable-emulator-only")
        require(args.getString("appearance_owner")==owner&&run.matches(Regex("[0-9a-f]{32}")))
        require(android.os.Build.FINGERPRINT.lowercase().contains("generic")||
            android.os.Build.MODEL.lowercase().contains("sdk"))
        require(android.os.Build.VERSION.SDK_INT>=26)
        offline()
        val marker=File(context.noBackupFilesDir,"appearance-independent-owner")
        check(marker.createNewFile()){"Independent fresh application data required"}
        marker.writeText("$run:$owner")
        assertTrue(RestorePendingArchives.list(context).isEmpty())
        assertFalse(BackupConfig.ignoreReadConfig)
        LocalConfig.password="synthetic local appearance receipt key $owner"
        assertTrue(prefs.edit().putBoolean(PreferKey.onlyLatestBackup,true)
            .putBoolean(PreferKey.syncBookProgress,false).putBoolean(PreferKey.syncBookProgressPlus,false)
            .putBoolean(PreferKey.autoCheckNewBackup,false).putString(PreferKey.webDavPassword,"synthetic-local-only-$owner").commit())
    }
    private fun newFile(dir:File,name:String):File {
        check(dir.isDirectory||dir.mkdirs())
        check(dir.canonicalFile==dir.absoluteFile)
        return File(dir,name).apply{check(createNewFile())}
    }
    // Real Android-provided font, not fabricated invalid SFNT. Only these system font names
    // may be copied into the exact fixture-owned managed font path.
    private fun actualSystemFont():File =
        listOf("/system/fonts/Roboto-Regular.ttf","/system/fonts/RobotoFlex-Regular.ttf",
            "/system/fonts/NotoSans-Regular.ttf").map(::File).firstOrNull{
            it.isFile&&it.length() in 12..8L*1024*1024&&runCatching{
                ReaderAssetFormat.inspect(it.readBytes()).let{kind->kind.kind=="font"&&kind.extension=="ttf"}&&
                    Typeface.createFromFile(it)!=null
            }.getOrDefault(false)
        }?:error("No supported actual fixture system font")
    private fun image(name:String,color:Int):File {
        val target=newFile(bgRoot,name)
        val bmp=Bitmap.createBitmap(32,24,Bitmap.Config.ARGB_8888)
        try{
            bmp.eraseColor(color)
            target.outputStream().use{check(bmp.compress(Bitmap.CompressFormat.PNG,100,it))}
        }finally{bmp.recycle()}
        assertEquals("image",ReaderAssetFormat.inspect(target.readBytes()).kind)
        return target
    }
    private fun localLayoutFiles():Map<String,String> = ReadBookConfig.backupLayoutFiles()
    private fun shared(owner:String)=JSONObject(localLayoutFiles().getValue(owner))
    private fun privateTextSlot()=org.json.JSONArray(localLayoutFiles().getValue(nativeArray)).getJSONObject(0)
    private fun assertDiskLive() {
        for((name,raw) in localLayoutFiles()) {
            assertTrue("Typed reader owner must persist its actual live value",raw==File(context.filesDir,name).readText())
        }
    }
    private suspend fun setSourceStyle(font:File,bg:File)=withContext(Dispatchers.Main.immediate) {
        val old=ReadBookConfig.usingEpubLayout
        try{
            ReadBookConfig.selectLayout(false)
            ReadBookConfig.shareConfig=ReadBookConfig.shareConfig.copy(textFont=font.absolutePath,textSize=34,paddingTop=25)
            ReadBookConfig.configList[0]=ReadBookConfig.configList[0].copy(bgType=2,bgStr=bg.absolutePath)
            ReadBookConfig.saveLayoutFiles()
            assertDiskLive()
        }finally{ReadBookConfig.selectLayout(old)}
    }
    private suspend fun setTargetStyle(bg:File)=withContext(Dispatchers.Main.immediate) {
        val old=ReadBookConfig.usingEpubLayout
        try{
            ReadBookConfig.selectLayout(false)
            ReadBookConfig.shareConfig=ReadBookConfig.shareConfig.copy(textFont="",textSize=27,paddingTop=6)
            ReadBookConfig.configList[0]=ReadBookConfig.configList[0].copy(bgType=2,bgStr=bg.absolutePath)
            ReadBookConfig.selectLayout(true)
            ReadBookConfig.shareConfig=ReadBookConfig.shareConfig.copy(textSize=31)
            ReadBookConfig.saveLayoutFiles()
            assertDiskLive()
        }finally{ReadBookConfig.selectLayout(old)}
    }
    /** The fresh synthetic native defaults may still store legacy weight 0
     * (normal = 400). A normal full restore invokes the local reader repair.
     * Establish the actual canonical B baseline first, while proving that
     * this preflight converts only that one semantic representation and
     * cannot conceal any other owner/field/credential change. */
    private suspend fun canonicalTargetBaseline():Map<String,String> = withContext(Dispatchers.Main.immediate) {
        val before=localLayoutFiles()
        val selectionKeys=setOf(PreferKey.readStyleSelect,PreferKey.epubReadStyleSelect,PreferKey.comicStyleSelect)
        val selection=prefs.all.filterKeys{it in selectionKeys}
        val clock=LocalConfig.lastBackup
        val localKey=LocalConfig.password
        val localSecret=prefs.getString(PreferKey.webDavPassword,null)
        val beforeNative=before.getValue(nativeArray)
        val expectedNative=org.json.JSONArray(beforeNative)
        assertTrue("Legacy normal weight must mean canonical 400",ReaderFontWeight.normalize(0)==400&&ReaderFontWeight.normalize(400)==400)
        var legacyCount=0
        for(i in 0 until expectedNative.length()){
            val row=expectedNative.getJSONObject(i)
            val weight=row.getInt("textBold")
            assertTrue("Synthetic native default weight is neither legacy nor current normal",weight==0||weight==400)
            if(weight==0){legacyCount++;row.put("textBold",400)}
        }
        val legacyField=Regex("""(?m)(^\s*"textBold"\s*:\s*)0(?=\s*[,}])""")
        assertEquals(legacyCount,legacyField.findAll(beforeNative).count())
        val expectedNativeRaw=legacyField.replace(beforeNative){it.groupValues[1]+"400"}
        val first=ReadBookConfig.repairAndReload()
        val after=localLayoutFiles()
        assertTrue("Reader owner set changed during canonical fixture preflight",after.keys==before.keys)
        assertTrue("Canonical preflight may normalize only native normal weight",expectedNativeRaw==after.getValue(nativeArray)&&
            expectedNative.toString()==org.json.JSONArray(after.getValue(nativeArray)).toString())
        for(owner in before.keys.filterNot{it==nativeArray})
            assertTrue("Canonical preflight changed another reader owner",before.getValue(owner)==after.getValue(owner))
        assertEquals(legacyCount>0,first.readConfigChanged)
        assertFalse(first.shareConfigChanged)
        assertDiskLive()
        val second=ReadBookConfig.repairAndReload()
        assertFalse(second.readConfigChanged);assertFalse(second.shareConfigChanged)
        assertTrue("Canonical preflight is not idempotent",after==localLayoutFiles())
        assertTrue("Canonical preflight changed reader owner selection",selection==prefs.all.filterKeys{it in selectionKeys})
        assertEquals(clock,LocalConfig.lastBackup)
        assertTrue("Local archive credential unchanged",localKey==LocalConfig.password)
        assertTrue("Local cloud credential unchanged",localSecret==prefs.getString(PreferKey.webDavPassword,null))
        assertDiskLive()
        after
    }
    private suspend fun write(dir:File,protection:BackupProtection):File {
        check(dir.mkdir())
        val result=Backup.backupLocked(context,dir.absolutePath,protection,uploadCloud=false)
        val file=File(dir,result.fileName)
        check(file.isFile&&dir.listFiles()?.count{it.extension=="zip"}==1)
        return file
    }
    private fun entryBytes(zip:ZipFile,path:String):ByteArray {
        val entry=checkNotNull(zip.getEntry(path))
        check(entry.size in 1..64L*1024*1024)
        return zip.getInputStream(entry).use{it.readBytes()}
    }

    @Test fun sourceActualProtectedAndBasicAppearance()=runBlocking(Dispatchers.IO) {
        initialize("A")
        check(root.mkdir())
        val srcFont=newFile(fontRoot,"fixture-source-$run.ttf")
        actualSystemFont().inputStream().use{input->srcFont.outputStream().use{input.copyTo(it)}}
        check(Typeface.createFromFile(srcFont)!=null)
        val srcBg=image("fixture-source-$run.png",Color.rgb(13,107,191))
        val fontSha=hash(srcFont);val bgSha=hash(srcBg)
        setSourceStyle(srcFont,srcBg)
        val layouts=localLayoutFiles()
        val key=password()
        val full=try{write(File(root,"full-output"),BackupProtection.Full.authorized(key))}
                finally{key.fill('\u0000')}
        assertEquals(CompatibleProtectedBackupZip.Format.Protected,CompatibleProtectedBackupZip.detect(full))
        val fullSha=hash(full)
        val fullClock=LocalConfig.lastBackup
        // The same real writer explicitly chosen for Basic must not export any asset payload.
        val basic=write(File(root,"basic-output"),BackupProtection.BasicExplicit)
        assertEquals(CompatibleProtectedBackupZip.Format.BasicOnly,CompatibleProtectedBackupZip.detect(basic))
        assertEquals(fullSha,hash(full))
        assertEquals(fullClock,LocalConfig.lastBackup)
        val proj=CompatibleProtectedBackupZip.openBasic(basic)
        assertFalse(proj.containsKey(PreferKey.webDavPassword))
        assertFalse(proj.values.any{it.toString().contains(srcFont.name)||it.toString().contains(srcBg.name)})
        ZipFile(basic).use { assertEquals(2,it.size());assertNull(it.getEntry(native));assertNull(it.getEntry(nativeArray)) }
        ZipFile(full).use{assertNull(it.getEntry(native));assertNull(it.getEntry(nativeArray));
            assertFalse(it.entries().asSequence().any{e->e.name.startsWith(ProtectedAppearanceAssets.DIRECTORY+"/")})}
        val innerDir=File(root,"verified-inner").apply{check(mkdir())}
        val inspectKey=password()
        try{
            CompatibleProtectedBackupZip.openVerified(full,innerDir,inspectKey).use { verified ->
                ZipFile(verified.file).use{zip->
                    val prefix=ProtectedAppearanceAssets.DIRECTORY
                    val manifest=JSONObject(entryBytes(zip,"$prefix/manifest.json").toString(Charsets.UTF_8))
                    assertEquals(1,manifest.getInt("version"))
                    assertEquals(0,manifest.getJSONArray("pending").length())
                    val refs=manifest.getJSONArray("references")
                    fun proof(owner:String,index:Int,field:String,sha:String,source:File) {
                        val matching=(0 until refs.length()).map(refs::getJSONObject).filter {
                            val ref=it.getJSONObject("reference")
                            ref.getString("owner")==owner&&ref.getInt("index")==index&&ref.getString("field")==field
                        }
                        val row=matching.single();val ref=row.getJSONObject("reference")
                        assertEquals(sha,row.getString("sha256"))
                        assertEquals(source.length(),row.getLong("bytes"))
                        assertEquals(hashText(layouts.getValue(owner)),ref.getString("snapshotSha256"))
                        assertEquals(hashText(source.absolutePath),ref.getString("valueSha256"))
                        assertArrayEquals(source.readBytes(),entryBytes(zip,"$prefix/blobs/$sha"))
                    }
                    proof(native,0,"textFont",fontSha,srcFont)
                    proof(nativeArray,0,"bgStr",bgSha,srcBg)
                    assertTrue("Archived native shared layout differs",layouts.getValue(native)==entryBytes(zip,native).toString(Charsets.UTF_8))
                    assertTrue("Archived native style array differs",layouts.getValue(nativeArray)==entryBytes(zip,nativeArray).toString(Charsets.UTF_8))
                }
            }
        }finally{inspectKey.fill('\u0000')}
        val transferFull=newFile(root,"full.zip")
        val transferBasic=newFile(root,"basic.zip")
        full.inputStream().use{input->transferFull.outputStream().use{input.copyTo(it)}}
        basic.inputStream().use{input->transferBasic.outputStream().use{input.copyTo(it)}}
        assertEquals(fullSha,hash(transferFull));assertEquals(hash(basic),hash(transferBasic))
        val proof=JSONObject().put("run",run).put("fullSha",fullSha).put("basicSha",hash(basic))
            .put("fontSha",fontSha).put("bgSha",bgSha).put("sourceTextSize",34).put("sourcePaddingTop",25)
        newFile(root,"source.json").writeText(proof.toString()+"\n")
        offline()
        status("appearance_source","1")
        Unit
    }

    /** Failure-only synthetic diagnostic. No raw layout, arbitrary path,
     * credential or production exception text is emitted. Read the exact
     * bounded local fixture owner/receipt state; never recover or mutate it. */
    private suspend fun fontContinuationFailure(outcome:Restore.PendingSectionOutcome,
        before:Map<String,String>,fontSha:String,localKey:String?,localSecret:String?,localClock:Long):String {
        val reasonCodes=mapOf(
            "共享阅读配置本机状态已变化，请重新预览" to "PREFLIGHT_CHANGED",
            "旧外观恢复与本机新修改存在冲突，保留本机配置，未写入" to "JOURNAL_CONFLICT",
            "共享阅读配置无法建立恢复日志，未写入" to "JOURNAL_BEGIN",
            "共享字体安装已写入，完成凭据待核验" to "COMPLETION_PROOF",
            "共享字体安装已写入，保护凭据待核验" to "RECEIPT_PENDING",
            "共享阅读配置未全部完成，请保留原备份；如显示未同步请重启" to "INSTALL_OR_TYPED_FAILURE")
        val codes=outcome.pendingReasons.mapNotNull(reasonCodes::get).distinct().sorted()
        val report=JSONObject().put("fontReasonCodes",JSONArray(codes))
            .put("otherReasonCount",outcome.pendingReasons.count{it !in reasonCodes})
            .put("appliedKinds",JSONArray(outcome.applied.map{it.name}.sorted()))
            .put("appliedCount",outcome.appearanceFieldsApplied)
        runCatching {
            val after=withContext(Dispatchers.Main.immediate){localLayoutFiles()}
            val nativeBefore=JSONObject(before.getValue(native))
            val nativeAfter=JSONObject(after.getValue(native))
            val oldFont=nativeBefore.getString("textFont")
            val actualFont=nativeAfter.getString("textFont")
            nativeAfter.put("textFont",oldFont)
            check(fontSha.matches(Regex("[0-9a-f]{64}")))
            val dest=File(fontRoot,"$fontSha.ttf")
            val safeDest=dest.canonicalFile==dest.absoluteFile&&dest.parentFile==fontRoot
            val assetExists=safeDest&&dest.isFile
            val assetMatches=assetExists&&dest.length() in 12..8L*1024*1024&&hash(dest)==fontSha
            report.put("selectedFontChanged",actualFont!=oldFont).put("selectedFontExpected",actualFont==dest.absolutePath)
                .put("selectedNonFontFieldsSame",nativeBefore.toString()==nativeAfter.toString())
                .put("unselectedOwnersSame",before.keys==after.keys&&before.keys.filterNot{it==native}.all{before[it]==after[it]})
                .put("diskLiveAllSame",after.all{(name,json)->File(context.filesDir.canonicalFile,name).let{
                    it.canonicalFile==it.absoluteFile&&it.isFile&&it.length()<=512L*1024&&it.readText()==json}})
                .put("assetExists",assetExists).put("assetHashMatches",assetMatches)
                .put("assetNativeRenderable",assetMatches&&runCatching{Typeface.createFromFile(dest)!=null}.getOrDefault(false))
                .put("localArchiveCredentialSame",localKey==LocalConfig.password)
                .put("localCloudCredentialSame",localSecret==prefs.getString(PreferKey.webDavPassword,null))
                .put("fullClockSame",localClock==LocalConfig.lastBackup)
        }.onFailure{if(it is kotlinx.coroutines.CancellationException)throw it;report.put("layoutProbeUnavailable",true)}
        runCatching {
            // Only fixed application-private children and marker names. Do not
            // read arbitrary paths from a persisted journal or reveal UUIDs.
            val parent=splitties.init.appCtx.filesDir
            val journalRoot=File(parent.canonicalFile,"restore_journal")
            val stateFile=File(journalRoot,"state.json")
            report.put("productionPrivateParentAlias",parent.absoluteFile!=parent.canonicalFile)
                .put("legacyJournalSnapshotAlias",File(parent,"restore_journal/snapshot/0").let{it.absoluteFile!=it.canonicalFile})
            val states=setOf("applying","appearance_prewrite","appearance_conflict","pending","crashed","rolling_back")
            val state=if(stateFile.isFile&&stateFile.canonicalFile==stateFile.absoluteFile&&stateFile.length() in 1..512L*1024)
                JSONObject(stateFile.readText())else null
            report.put("journalState",state?.optString("status")?.takeIf{it in states}?:if(stateFile.exists())"UNKNOWN" else "ABSENT")
                .put("journalTyped",state?.let{it.has("protectedAppearance")&&!it.isNull("protectedAppearance")}==true)
            val entries=state?.optJSONArray("entries")
            var canonicalMatch=false;var aliasMatch=false
            if(entries!=null&&entries.length()<=256){
                for(i in 0 until entries.length()){
                    val e=entries.optJSONObject(i)?:continue
                    if(e.optString("targetPath")==File(parent.canonicalFile,native).absolutePath){
                        val expected=File(journalRoot,"snapshot/$i").absolutePath
                        val alias=File(parent,"restore_journal/snapshot/$i").absolutePath
                        canonicalMatch=e.optString("snapshotPath")==expected
                        aliasMatch=alias!=expected&&e.optString("snapshotPath")==alias
                    }
                }
            }
            report.put("selectedJournalSnapshotCanonical",canonicalMatch).put("selectedJournalSnapshotAlias",aliasMatch)
            val receipts=File(parent.canonicalFile,ProtectedAppearanceInstall.RECEIPTS_DIRECTORY)
            val dirs=if(receipts.exists()) {
                check(receipts.isDirectory&&receipts.canonicalFile==receipts.absoluteFile)
                checkNotNull(receipts.listFiles()).also{check(it.size<=256)}
            }else emptyArray()
            val owned=dirs.filter{it.isDirectory&&it.canonicalFile==it.absoluteFile&&
                it.name.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))}
            val marks=JSONObject()
            for(name in listOf("intent","created-0","verified-0","typed-committed","journal-pending","released","removed-0"))
                marks.put(name,owned.count{dir->File(dir,name).let{it.canonicalFile==it.absoluteFile&&it.isFile}})
            report.put("receiptMarkerCounts",marks)
        }.onFailure{if(it is kotlinx.coroutines.CancellationException)throw it;report.put("journalProbeUnavailable",true)}
        return report.toString()
    }
    /** Positive native proof only after a real selected typed commit.
     * Validate the exact published snapshot spelling and old/new hashes,
     * without interpreting any arbitrary path from journal JSON. */
    private fun requireCanonicalTypedJournal(owner:String) {
        check(owner==native||owner==epub)
        val parent=context.filesDir.canonicalFile
        val journal=protectedAppearancePublishedJournalRoot(context.filesDir)
        val stateFile=File(journal,"state.json")
        check(stateFile.canonicalFile==stateFile.absoluteFile&&stateFile.isFile&&stateFile.length() in 1..512L*1024)
        val state=JSONObject(stateFile.readText())
        assertEquals("pending",state.getString("status"))
        val entries=state.getJSONArray("entries")
        val target=File(parent,owner)
        val indices=(0 until entries.length()).filter{entries.getJSONObject(it).getString("targetPath")==target.absolutePath}
        assertEquals(1,indices.size)
        val index=indices.single()
        val row=entries.getJSONObject(index)
        val snapshot=File(journal,"snapshot/$index")
        assertTrue("Typed journal snapshot is not the exact canonical owner",row.getString("snapshotPath")==snapshot.absolutePath&&
            snapshot.canonicalFile==snapshot.absoluteFile&&!row.getBoolean("directory"))
        val proofs=state.getJSONArray("protectedAppearance")
        val matching=(0 until proofs.length()).map{proofs.getJSONObject(it)}.filter{it.getString("owner")==owner}
        assertEquals(1,matching.size)
        val proof=matching.single()
        assertTrue("Typed journal old snapshot hash differs",ProtectedAppearanceJournalProof.snapshotProof(snapshot,row.getBoolean("existed"))==proof.getString("before"))
        assertTrue("Typed journal new owner hash differs",ProtectedAppearanceJournalProof.proof(target)==proof.getString("after"))
    }
    @Test fun targetActualSelectedAppearanceContinuation()=runBlocking(Dispatchers.IO){
        initialize("B")
        // Only the runner may transfer the three exact fixture-private files into a newly cleared B.
        val inbox=File(root,"inbox")
        check(inbox.canonicalFile==inbox.absoluteFile&&inbox.parentFile==root){"Fixture inbox redirected"}
        check(inbox.listFiles()?.map{it.name}?.toSet()==setOf("full.zip","basic.zip","source.json"))
        check(!File(fontRoot,"fixture-source-$run.ttf").exists())
        check(!File(bgRoot,"fixture-source-$run.png").exists())
        val proof=JSONObject(File(inbox,"source.json").readText())
        assertEquals(run,proof.getString("run"))
        assertEquals(34,proof.getInt("sourceTextSize"));assertEquals(25,proof.getInt("sourcePaddingTop"))
        val full=File(inbox,"full.zip");val basic=File(inbox,"basic.zip")
        val fullSha=hash(full);assertEquals(proof.getString("fullSha"),fullSha)
        assertEquals(proof.getString("basicSha"),hash(basic))
        val targetBg=image("fixture-target-$run.png",Color.rgb(217,61,29))
        setTargetStyle(targetBg)
        val original=canonicalTargetBaseline()
        val originalBg=hash(targetBg)
        assertNotEquals(proof.getString("bgSha"),originalBg)
        val localClock=LocalConfig.lastBackup
        val localKey=LocalConfig.password
        val localSecret=prefs.getString(PreferKey.webDavPassword,null)
        val basicPreview=Restore.prepareFetched(Restore.fetchLocal(context,Uri.fromFile(basic)),null)
        try{
            assertEquals(CompatibleProtectedBackupZip.Format.BasicOnly,basicPreview.format)
            assertTrue(basicPreview.pendingSections.isEmpty())
            assertTrue(Restore.commitPrepared(basicPreview,emptySet()))
        }finally{Restore.discardPrepared(basicPreview)}
        assertTrue("Unselected reader layouts changed",original==localLayoutFiles())
        assertEquals(localClock,LocalConfig.lastBackup);assertTrue("Local archive credential unchanged", localKey==LocalConfig.password)
        assertTrue("Local cloud credential unchanged", localSecret==prefs.getString(PreferKey.webDavPassword,null))
        assertTrue(RestorePendingArchives.list(context).isEmpty())
        val fetched=Restore.fetchLocal(context,Uri.fromFile(full))
        assertEquals(fullSha,fetched.digest)
        val wrong="synthetic wrong appearance archive key".toCharArray()
        try{Restore.prepareFetched(fetched,wrong);fail("Wrong password accepted")}
        catch(_:Restore.ArchivePasswordRejected){}
        assertTrue(wrong.all{it=='\u0000'})
        assertTrue("Unselected reader layouts changed",original==localLayoutFiles())
        val first=Restore.prepareFetched(fetched,password())
        try {
            assertFalse(first.allowRemoteAssets)
            assertFalse(first.isContinuation)
            assertTrue(first.pendingSections.none{it.kind==Restore.PendingSectionKind.APPEARANCE_SHARED_TEXT||
                it.kind==Restore.PendingSectionKind.TYPOGRAPHY_SHARED_TEXT})
            assertFalse(Restore.commitPrepared(first,emptySet()))
        }finally{Restore.discardPrepared(first)}
        assertTrue("Unselected reader layouts changed",original==localLayoutFiles())
        assertTrue("Local archive credential unchanged", localKey==LocalConfig.password)
        assertTrue("Local cloud credential unchanged", localSecret==prefs.getString(PreferKey.webDavPassword,null))
        assertEquals(RestorePendingArchives.State.READY,RestorePendingArchives.list(context).single{it.id==fullSha}.state)
        val font=Restore.prepareFetched(Restore.fetchPending(context,fullSha),password())
        try {
            assertTrue(font.pendingReview.any{it.contains("其他阅读背景、外观或独立样式资源仍待明确映射")})
            val selected=font.pendingSections.single{it.kind==Restore.PendingSectionKind.APPEARANCE_SHARED_TEXT}
            assertTrue(selected.available)
            val pendingType=font.pendingSections.single{it.kind==Restore.PendingSectionKind.TYPOGRAPHY_SHARED_TEXT&&it.fieldName=="textSize"}
            assertTrue(pendingType.available&&pendingType.requiresOverwrite)
            assertTrue(runCatching{Restore.commitPendingSections(font,setOf(selected.token,pendingType.token))}.isFailure)
            assertTrue("Unselected reader layouts changed",original==localLayoutFiles())
            val outcome=Restore.commitPendingSections(font,setOf(selected.token))
            val fontFailed=outcome.appearanceFieldsApplied!=1||Restore.PendingSectionKind.APPEARANCE_SHARED_TEXT !in outcome.applied
            val diagnostic=if(fontFailed)fontContinuationFailure(outcome,original,proof.getString("fontSha"),localKey,localSecret,localClock)
                else "Shared font continuation"
            assertEquals(diagnostic,1,outcome.appearanceFieldsApplied)
            assertTrue(diagnostic,Restore.PendingSectionKind.APPEARANCE_SHARED_TEXT in outcome.applied)
            requireCanonicalTypedJournal(native)
        }finally{Restore.discardPrepared(font)}
        val restoredPath=File(shared(native).getString("textFont"))
        assertEquals(fontRoot.canonicalFile,restoredPath.canonicalFile.parentFile)
        assertEquals(restoredPath.absoluteFile,restoredPath.canonicalFile)
        assertNotEquals("fixture-source-$run.ttf",restoredPath.name)
        assertEquals(proof.getString("fontSha"),hash(restoredPath))
        assertTrue(Typeface.createFromFile(restoredPath)!=null)
        assertEquals(27,shared(native).getInt("textSize"))
        assertEquals(6,shared(native).getInt("paddingTop"))
        assertTrue("Unselected EPUB shared typography changed",original.getValue(epub)==localLayoutFiles().getValue(epub))
        assertTrue("Unselected native styles changed",original.getValue(nativeArray)==localLayoutFiles().getValue(nativeArray))
        assertEquals(originalBg,hash(targetBg))
        val typography=Restore.prepareFetched(Restore.fetchPending(context,fullSha),password())
        try {
            assertTrue(typography.pendingSections.none{it.kind==Restore.PendingSectionKind.APPEARANCE_SHARED_TEXT})
            val fields=typography.pendingSections.filter{it.kind==Restore.PendingSectionKind.TYPOGRAPHY_SHARED_TEXT&&
                it.fieldName in setOf("textSize","paddingTop")}
            assertEquals(setOf("textSize","paddingTop"),fields.map{it.fieldName}.toSet())
            assertTrue(fields.all{it.available})
            assertTrue(fields.single{it.fieldName=="textSize"}.requiresOverwrite)
            val result=Restore.commitPendingSections(typography,fields.map{it.token}.toSet())
            assertEquals(2,result.appearanceFieldsApplied)
            assertTrue(Restore.PendingSectionKind.TYPOGRAPHY_SHARED_TEXT in result.applied)
            requireCanonicalTypedJournal(native)
        }finally{Restore.discardPrepared(typography)}
        assertEquals(34,shared(native).getInt("textSize"))
        assertEquals(25,shared(native).getInt("paddingTop"))
        assertEquals(restoredPath.absolutePath,shared(native).getString("textFont"))
        assertEquals(proof.getString("fontSha"),hash(restoredPath))
        assertTrue("Unselected EPUB shared typography changed",original.getValue(epub)==localLayoutFiles().getValue(epub))
        assertTrue("Unselected native styles changed",original.getValue(nativeArray)==localLayoutFiles().getValue(nativeArray))
        assertEquals(targetBg.absolutePath,privateTextSlot().getString("bgStr"))
        assertFalse(File(bgRoot,"fixture-source-$run.png").exists())
        assertEquals(originalBg,hash(targetBg))
        withContext(Dispatchers.Main.immediate){
            assertDiskLive()
            val selected=ReadBookConfig.usingEpubLayout
            ReadBookConfig.selectLayout(false)
            val oldShare=ReadBookConfig.shareLayout
            try{
                ReadBookConfig.shareLayout=true
                assertEquals(34,ReadBookConfig.textSize);assertEquals(25,ReadBookConfig.paddingTop)
                assertEquals(restoredPath.absolutePath,ReadBookConfig.getExportConfig().textFont)
            }finally{ReadBookConfig.shareLayout=oldShare;ReadBookConfig.selectLayout(selected)}
        }
        val again=Restore.prepareFetched(Restore.fetchPending(context,fullSha),password())
        try {
            assertTrue(again.pendingSections.none{it.kind==Restore.PendingSectionKind.APPEARANCE_SHARED_TEXT||
                (it.kind==Restore.PendingSectionKind.TYPOGRAPHY_SHARED_TEXT&&it.fieldName in setOf("textSize","paddingTop"))})
            assertTrue(again.pendingReview.any{it.contains("其他阅读背景、外观或独立样式资源仍待明确映射")})
        }finally{Restore.discardPrepared(again)}
        assertTrue("Local archive credential unchanged", localKey==LocalConfig.password)
        assertTrue("Local cloud credential unchanged", localSecret==prefs.getString(PreferKey.webDavPassword,null))
        offline()
        newFile(root,"target.json").writeText(JSONObject().put("run",run).put("fullSha",fullSha)
            .put("basicSha",hash(basic)).put("restoredFontSha",hash(restoredPath))
            .put("preservedTargetBgSha",originalBg).put("textSize",34).put("paddingTop",25)
            .put("basicNoLayouts",true).put("wrongPassDenied",true).put("fullPreviewNoLayoutMutation",true)
            .put("separateApprovedFontAndTypography",true).put("nonSharedPending",true)
            .put("localCredentialsUnchanged",true).put("offline",true).toString()+"\n")
        status("appearance_target","1")
        Unit
    }
}
