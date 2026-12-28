package io.legado.app.help.storage

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.system.Os
import android.system.OsConstants
import android.os.ParcelFileDescriptor
import android.widget.Toast
import androidx.core.net.toUri
import com.google.gson.stream.JsonWriter
import io.legado.app.constant.AppLog
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import java.util.concurrent.Callable
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.AppCloudStorage
import io.legado.app.help.crypto.BasicBackupProjection
import io.legado.app.help.crypto.CompatibleProtectedBackupZip
import io.legado.app.lib.cloud.CloudBackupUploadReceipt
import io.legado.app.lib.cloud.CloudBackupPurpose
import io.legado.app.help.DirectLinkUpload
import io.legado.app.lib.cloud.S3CapacityFullException
import io.legado.app.lib.cloud.CloudStorageType
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.AdvancedTitlePackageManager
import io.legado.app.help.config.BubblePackageManager
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.help.config.ThemeConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.model.BookCover
import io.legado.app.model.AutoTask
import io.legado.app.model.AutoTaskImport
import io.legado.app.utils.FileUtils
import io.legado.app.utils.GSON
import io.legado.app.utils.LogUtils
import io.legado.app.utils.compress.ZipUtils
import io.legado.app.utils.createFolderIfNotExist
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.utils.externalFiles
import io.legado.app.utils.getFile
import io.legado.app.utils.isContentScheme
import io.legado.app.utils.normalizeFileName
import io.legado.app.utils.outputStream
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.writeToOutputStream
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import splitties.init.appCtx
import java.io.File
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicLong
import java.util.UUID
import java.io.IOException
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import android.os.SystemClock
import io.legado.app.model.VideoPlay.VIDEO_PREF_NAME

/**
 * 备份
 */
object Backup {

    val backupPath: String by lazy {
        appCtx.filesDir.getFile("backup").createFolderIfNotExist().absolutePath
    }
    // The existing cloud upload methods read this while the same Backup mutex owns the job.
    // A caller outside an active generation must not upload a stale archive.
    @Volatile
    private var activeWorkspace: OwnedBackupWorkspace? = null
    val zipFilePath: String
        get() = checkNotNull(activeWorkspace) { "没有已封存的备份" }.archive.also {
            check(it.isFile) { "没有已封存的备份" }
        }.absolutePath

    data class LocalOutcome(val fileName: String, val retainedPrevious: Boolean, val basicOnly:Boolean=false) {
        fun retainedMessage(): String = if(basicOnly)
            "基础设置已备份到 $fileName，保留了原备份"
        else "已备份到 $fileName，保留了原备份（存储提供方不支持安全覆盖）"
        fun localMessage(): String = if (retainedPrevious) retainedMessage() else if(basicOnly)
            "本地基础设置备份已完成：$fileName" else "本地完整保护备份已完成：$fileName"
    }
    internal const val bookCharactersFileName = "bookCharacters.json"
    internal const val bookCharacterRelationsFileName = "bookCharacterRelations.json"
    internal const val knowledgeRecordsFileName = "knowledgeRecords.json"
    internal const val knowledgeSpeakerGroupsFileName = "knowledgeSpeakerGroups.json"
    internal const val bookCharacterAvatarsDirName = "bookCharacterAvatars"
    internal const val advancedTitlePackagesDirName = "advancedTitlePackages"
    internal const val bubblePackagesDirName = "bubblePackages"

    private const val TAG = "Backup"

    private val mutex = Mutex()

    private val backupFileNames by lazy {
        arrayOf(
            "bookshelf.json",
            "bookmark.json",
            "bookGroup.json",
            "bookSource.json",
            "rssSources.json",
            "rssStar.json",
            "replaceRule.json",
            "readRecord.json",
            "searchHistory.json",
            "sourceSub.json",
            "txtTocRule.json",
            RestoreIdentityPlan.HTTP_FILE,
            RestoreIdentityPlan.EVIDENCE_FILE,
            "keyboardAssists.json",
            "dictRule.json",
            bookCharactersFileName,
            bookCharacterRelationsFileName,
            knowledgeRecordsFileName,
            knowledgeSpeakerGroupsFileName,
            RestoreKnowledgeReferences.GROUP_IDENTITY_FILE,
            *ExtendedFeatureBackup.backupFileNames,
            *RestoreAiPrivateState.files.toTypedArray(),
            "servers.json",
            "autoTask.json",
            DirectLinkUpload.ruleFileName,
            ReadBookConfig.configFileName,
            ReadBookConfig.shareConfigFileName,
            ReadBookConfig.epubConfigFileName,
            ReadBookConfig.epubShareConfigFileName,
            ThemeConfig.configFileName,
            BookCover.configFileName,
            "sourceRuntime.json",
            RestoreExecutableRules.RUNTIME_V2,
            RestoreExecutableRules.LAYOUT_V1,
            "config.xml",
            "videoConfig.xml",
            BasicBackupProjection.proofName
        )
    }

    private fun getNowZipFileName(deviceName:String?): String {
        val backupDate = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
            .format(Date(System.currentTimeMillis()))
        return if (deviceName?.isNotBlank() == true) {
            "backup${backupDate}-${deviceName}.zip"
        } else {
            "backup${backupDate}.zip"
        }.normalizeFileName()
    }

    private fun shouldBackup(context:Context,mode:BackupProtectionState.AutomaticMode): Boolean {
        val last = if(mode==BackupProtectionState.AutomaticMode.BASIC_ONLY)
            BackupProtectionState.lastBasicBackup(context) else LocalConfig.lastBackup
        return last + TimeUnit.DAYS.toMillis(1) < System.currentTimeMillis()
    }

    private val lastProtectionPrompt=AtomicLong(Long.MIN_VALUE)
    private fun promptProtection(context:Context,message:String) {
        val now=SystemClock.elapsedRealtime()
        val old=lastProtectionPrompt.get()
        // Opening multiple reading activities must not create a prompt storm.
        if((old==Long.MIN_VALUE || now-old>=TimeUnit.HOURS.toMillis(1)) &&
            lastProtectionPrompt.compareAndSet(old,now)) context.toastOnUi(message,Toast.LENGTH_LONG)
    }

    fun autoBack(context: Context) {
        val appContext=context.applicationContext?:context
        val intent=runCatching{AutomaticBackupIntent.capture(appContext)}.getOrElse{return}
        val local=AtomicReference<LocalOutcome?>()
        Coroutine.async {
            val initial=intent.ticket.mode
            if(initial==BackupProtectionState.AutomaticMode.PAUSED||!shouldBackup(appContext,initial))return@async
            delay(5000)
            runAutomaticBackupIfDue(appContext,local::set,intent)?.let{outcome->
                if(outcome.retainedPrevious||outcome.basicOnly)appContext.toastOnUi(outcome.localMessage(),Toast.LENGTH_LONG)
            }
        }.onError {
            // Do not dump source JSON, URLs, credentials or local path exceptions.
            AppLog.put("自动备份未完成")
            local.get()?.let { committed->
                appContext.toastOnUi(committed.localMessage()+"；后续备份未完成",Toast.LENGTH_LONG)
            } ?: promptProtection(appContext,when(it){
                is BackupProtectionRequired,is BackupAssetsPending -> it.message.orEmpty()
                else->"自动备份未完成，请检查备份设置"
            })
        }
    }

    /** The actual auto path, also independently testable without foreground scheduling delay. */
    internal suspend fun runAutomaticBackupIfDue(context:Context,onLocalPublished:(LocalOutcome)->Unit={},
        intent:AutomaticBackupIntent=AutomaticBackupIntent.capture(context)):LocalOutcome? =
        mutex.withLock {
            withContext(IO+intent) {
                val mode=intent.ticket.mode
                if(!intent.isCurrent(context)||mode==BackupProtectionState.AutomaticMode.PAUSED||
                    !shouldBackup(context,mode))return@withContext null
                val protection=try{BackupProtectionState.withCurrentTicket(context,intent.ticket){
                    BackupProtectionState.automaticProtection(context,mode)
                }}
                catch(e:BackupProtectionRequired){
                    if(BackupProtectionState.automaticMode(context)!=BackupProtectionState.AutomaticMode.PAUSED)
                        promptProtection(context,e.message.orEmpty())
                    return@withContext null
                }
                try{
                    // No workspace, DAO export or network before explicit mode/password resolution.
                    backup(context,intent.path,protection,onLocalPublished=onLocalPublished)
                }finally{protection.close()}
            }
        }

    /** Old UI call sites cannot silently emit plaintext full or downgrade to basic. */
    suspend fun backupLocked(
        context:Context,path:String?,uploadCloud:Boolean=true,uploadWebDavFallback:Boolean=false,
        onLocalPublished:(LocalOutcome)->Unit={}
    ):LocalOutcome = withContext(IO) {
        val protection=BackupProtectionState.configuredFull(context)
        try {backupLocked(context,path,protection,uploadCloud,uploadWebDavFallback,onLocalPublished)}
        finally{protection.close()}
    }

    /** Takes ownership of the explicit protection object, even if cancelled before the mutex. */
    internal suspend fun backupLocked(
        context:Context,path:String?,protection:BackupProtection,
        uploadCloud:Boolean=true,uploadWebDavFallback:Boolean=false,onLocalPublished:(LocalOutcome)->Unit={}
    ):LocalOutcome = try {
        mutex.withLock { withContext(IO) {backup(context,path,protection,uploadCloud,uploadWebDavFallback,onLocalPublished)} }
    } finally {protection.close()}

    private suspend fun backup(
        context: Context,
        path: String?,
        protection:BackupProtection,
        uploadCloud:Boolean=true,
        uploadWebDavFallback:Boolean=false,
        onLocalPublished:(LocalOutcome)->Unit={}
    ):LocalOutcome {
        val password=(protection as? BackupProtection.Full)?.takePassword()
        var stage=BackupGenerationStage.WORKSPACE
        val reached:(BackupGenerationStage)->Unit={stage=it}
        try{
            currentCoroutineContext().ensureActive()
            currentCoroutineContext()[AutomaticBackupIntent]?.requireCurrent(context)
            check(activeWorkspace==null)
            val workspace=OwnedBackupWorkspace.begin(appCtx.filesDir)
            try{
                return if(password!=null)generateAndPublish(context,path,uploadCloud,uploadWebDavFallback,
                    workspace,password,onLocalPublished,reached)
                else generateBasicAndPublish(context,path,workspace,uploadCloud,uploadWebDavFallback,onLocalPublished,reached)
            }finally{
                activeWorkspace=null
                // Cleanup is limited to this exclusive marked owner's known tree.
                if(!runCatching{workspace.close()}.getOrDefault(false))AppLog.put("备份临时文件未完全清除")
            }
        }catch(e:CancellationException){throw e}
        catch(e:S3CapacityFullException){throw S3CapacityFullException(scope=e.scope)}
        catch(e:BackupProtectionRequired){throw e}
        catch(e:BackupAssetsPending){throw e}
        catch(e:BackupGenerationFailed){throw e}
        catch(e:BackupPublicationUncertain){throw e}
        catch(e:Exception){throw BackupGenerationFailed(stage,BackupFailureCategory.of(e))}
        finally{password?.fill('\u0000')}
    }

    private suspend fun generateAndPublish(
        context: Context,
        path: String?,
        uploadCloud: Boolean,
        uploadWebDavFallback: Boolean,
        workspace: OwnedBackupWorkspace,
        password:CharArray,
        onLocalPublished: (LocalOutcome) -> Unit,
        reached: (BackupGenerationStage) -> Unit
    ): LocalOutcome {
        reached(BackupGenerationStage.ARCHIVE_CIPHER)
        return ArchiveTransferCipher.fromPassword(password).use { aes ->
        LogUtils.d(TAG, "开始完整保护备份")
        val backupPath=workspace.payload.absolutePath
        val coroutine=currentCoroutineContext()
        val checkActive={coroutine.ensureActive()}
        // One captured preference/layout/theme snapshot is used by both private config and
        // public projection/appearance evidence; no live preference reads later to build projection.
        reached(BackupGenerationStage.SNAPSHOT)
        val preferences=io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
            .withPluginSpeakerPolicyBackupDefault(appCtx.defaultSharedPreferences.all.toMap())
        val videoPreferences=appCtx.getSharedPreferences(VIDEO_PREF_NAME,Context.MODE_PRIVATE).all.toMap()
        val capturedLayouts=ReadBookConfig.backupLayoutFiles().toMap()
        val capturedThemes=GSON.toJson(ThemeConfig.configList)
        reached(BackupGenerationStage.BOOKS_AND_SOURCES)
        writeBookshelfToJson(backupPath)
        writeListToJson(appDb.bookmarkDao.all, "bookmark.json", backupPath)
        writeListToJson(appDb.bookGroupDao.all, "bookGroup.json", backupPath)
        writeListToJson(appDb.bookSourceDao.all, "bookSource.json", backupPath)
        writeListToJson(appDb.rssSourceDao.all, "rssSources.json", backupPath)
        writeListToJson(appDb.rssStarDao.all, "rssStar.json", backupPath)
        writeListToJson(appDb.replaceRuleDao.all, "replaceRule.json", backupPath)
        writeListToJson(appDb.readRecordDao.all, "readRecord.json", backupPath)
        writeListToJson(appDb.searchKeywordDao.all, "searchHistory.json", backupPath)
        writeListToJson(appDb.ruleSubDao.all, "sourceSub.json", backupPath)
        writeListToJson(appDb.txtTocRuleDao.all, "txtTocRule.json", backupPath)
        writeListToJson(appDb.httpTTSDao.all, RestoreIdentityPlan.HTTP_FILE, backupPath)
        try {
            if (File(backupPath,RestoreIdentityPlan.HTTP_FILE).isFile)
                RestoreIdentityPlan.exportEvidence(File(backupPath),{ aes.encrypt(it) },{ aes.decrypt(it) })
        } catch(error:Throwable) {
            throw error
        }
        writeListToJson(appDb.keyboardAssistsDao.all, "keyboardAssists.json", backupPath)
        writeListToJson(appDb.dictRuleDao.all, "dictRule.json", backupPath)
        // Keep knowledge undo snapshots in sync with the character/relationship backup.
        reached(BackupGenerationStage.KNOWLEDGE)
        val knowledgeAndRoleCache = appDb.runInTransaction(Callable {
            val roles=appDb.bookCharacterDao.allCharacters()
            Triple(roles,appDb.bookCharacterDao.allRelations(),
                appDb.knowledgeDao.all() to io.legado.app.help.knowledge.KnowledgeStore(appDb).groupsWithIdentityForBackup()) to
                RestoreRoleCacheReferences.captureBackup(appDb,roles)
        })
        val knowledgeSnapshot=knowledgeAndRoleCache.first
        writeListToJson(knowledgeSnapshot.first, bookCharactersFileName, backupPath)
        writeListToJson(knowledgeSnapshot.second, bookCharacterRelationsFileName, backupPath)
        writeListToJson(knowledgeSnapshot.third.first, knowledgeRecordsFileName, backupPath)
        writeListToJson(knowledgeSnapshot.third.second.map{it.second}, knowledgeSpeakerGroupsFileName, backupPath)
        try {
            RestoreKnowledgeReferences.exportGroupIdentity(File(backupPath),knowledgeSnapshot.third.second,
                {aes.encrypt(it)},{aes.decrypt(it)})
            reached(BackupGenerationStage.EXTENDED)
            val bgm=try {
                BgmAssetOwnership.withOperation {
                    ExtendedFeatureBackup.captureBgm(appDb).also {
                        ProtectedBgmAssets.export(appCtx.filesDir,workspace.payload,it,checkActive)
                    }
                }
            }catch(e:CancellationException){throw e}
            catch(_:Exception){throw BackupAssetsPending(audio=true)}
            ExtendedFeatureBackup.exportAll(appDb, File(backupPath),
                encrypt = { aes.encrypt(it) }, decrypt = { aes.decrypt(it) },
                capturedRoleCache=knowledgeAndRoleCache.second,capturedBgm=bgm)
            try { ProtectedBgmAssets.verifySnapshot(workspace.payload,checkActive) }
            catch(e:CancellationException){throw e}
            catch(_:Exception){throw BackupAssetsPending(audio=true)}
        } catch (error: Throwable) {
            // No archive is created or published after an encryption failure.
            throw error
        }
        reached(BackupGenerationStage.TASKS_AND_VISUALS)
        AutoTask.all().takeIf { it.isNotEmpty() }?.let { rules ->
            FileUtils.createFileIfNotExist(backupPath + File.separator + "autoTask.json")
                .writeText(AutoTaskImport.exportJson(rules), Charsets.UTF_8)
        }
        exportBookCharacterAvatars(backupPath,checkActive)
        exportVisualResourcePackages(backupPath,checkActive)
        reached(BackupGenerationStage.SERVER_CONFIG)
        GSON.toJson(appDb.serverDao.all).let { json ->
            val encrypted=ExtendedFeatureBackup.encryptVerified(json,aes::encrypt,aes::decrypt)
            FileUtils.createFileIfNotExist(backupPath+File.separator+"servers.json").writeText(encrypted)
        }
        currentCoroutineContext().ensureActive()
        reached(BackupGenerationStage.LAYOUTS)
        capturedLayouts.forEach { (name, json) ->
            FileUtils.createFileIfNotExist(backupPath + File.separator + name).writeText(json)
        }
        capturedThemes.let {
            FileUtils.createFileIfNotExist(backupPath + File.separator + ThemeConfig.configFileName)
                .writeText(it)
        }
        DirectLinkUpload.getConfig()?.let { rule ->
            val json=DirectLinkUpload.encodeRule(rule).getOrThrow()
            FileUtils.createFileIfNotExist(backupPath+File.separator+DirectLinkUpload.ruleFileName).writeText(json)
        }
        BookCover.getConfig()?.let {
            FileUtils.createFileIfNotExist(backupPath + File.separator + BookCover.configFileName)
                .writeText(GSON.toJson(it))
        }
        reached(BackupGenerationStage.RUNTIME)
        try { exportSourceRuntime(backupPath,{aes.encrypt(it)},{aes.decrypt(it)}) }
        catch(error:Throwable){throw error}
        currentCoroutineContext().ensureActive()
        reached(BackupGenerationStage.PREFERENCES)
        val projection:Map<String,Any>
        val capturedConfiguration:Map<String,Any?>
        try {
            RestoreAiPrivateState.export(File(backupPath),preferences,{aes.encrypt(it)},{aes.decrypt(it)})
            fun cipher(value:String)=ExtendedFeatureBackup.encryptVerified(value,{aes.encrypt(it)},{aes.decrypt(it)})
            preferences[PreferKey.readMenuButtonLayout]?.takeIf{BackupConfig.keyIsNotIgnore(PreferKey.readMenuButtonLayout)}?.let{raw->
                require(raw is String)
                if(raw.isNotBlank())RestoreExecutableRules.export(File(backupPath),RestoreExecutableRules.LAYOUT_V1,GSON.toJsonTree(raw),
                    {aes.encrypt(it)},{aes.decrypt(it)})
            }
            val configValues=preferences.filterKeys{it !in RestoreAiPrivateState.keys && it!=PreferKey.readMenuButtonLayout && BackupConfig.keyIsNotIgnore(it)}
                .mapValues{(key,value)->when(key){
                    PreferKey.webDavPassword,PreferKey.s3SecretKey,PreferKey.s3SessionToken->cipher(value as String)
                    PreferKey.s3Containers->{
                        // Preserve the existing list format, but operate on the captured
                        // snapshot (the old manager could normalize/write live prefs and
                        // silently return plaintext on encryption failures).
                        val raw=value as String
                        if(raw.isBlank())raw else {
                            val array=com.google.gson.JsonParser.parseString(raw).asJsonArray
                            array.forEach{element->
                                val item=element.asJsonObject
                                listOf("secretKey","sessionToken").forEach{name->
                                    item.get(name)?.takeUnless{it.isJsonNull}?.let{field->
                                        require(field.isJsonPrimitive && field.asJsonPrimitive.isString)
                                        val plain=field.asString
                                        if(plain.isNotBlank())item.addProperty(name,cipher(plain))
                                    }
                                }
                            }
                            GSON.toJson(array)
                        }
                    }
                    else->value
                }}
            val configFile=File(backupPath,"config.xml")
            BackupPreferenceXml.write(configFile,configValues)
            // Actual protected config readback (including type) is the sole projection source.
            capturedConfiguration=BackupPreferenceXml.read(configFile)
            projection=BasicBackupProjection.project(capturedConfiguration)
            File(backupPath,BasicBackupProjection.proofName).writeBytes(BasicBackupProjection.proof(
                BasicBackupProjection.encode(projection)))
            RestoreAiPrivateState.verifyNoPlainPrivate(File(backupPath))
            BackupPreferenceXml.write(File(backupPath,"videoConfig.xml"),
                videoPreferences.filterKeys{it !in RestoreAiPrivateState.keys && it!=PreferKey.readMenuButtonLayout})
        } catch(error:Throwable) {
            throw error
        }
        checkActive()
        reached(BackupGenerationStage.APPEARANCE)
        val appearance=try{
            ProtectedAppearanceAssets.export(appCtx.externalFiles.canonicalFile,workspace.payload,
                capturedLayouts,capturedThemes,capturedConfiguration,checkActive)
        }catch(e:CancellationException){throw e}
        catch(_:Exception){throw BackupAssetsPending()}
        if(appearance is ProtectedAppearanceAssets.Result.Partial)throw BackupAssetsPending()
        checkActive()
        reached(BackupGenerationStage.INNER_ZIP)
        val auto=coroutine[AutomaticBackupIntent]
        val zipFileName=getNowZipFileName(if(auto!=null)auto.deviceName else AppConfig.webDavDeviceName)
        val paths = arrayListOf(*backupFileNames)
        for (i in 0 until paths.size) {
            paths[i] = backupPath + File.separator + paths[i]
        }
        File(backupPath, bookCharacterAvatarsDirName).takeIf { it.exists() }?.let { paths.add(it.absolutePath) }
        File(backupPath, advancedTitlePackagesDirName).takeIf { it.exists() }?.let { paths.add(it.absolutePath) }
        File(backupPath, bubblePackagesDirName).takeIf { it.exists() }?.let { paths.add(it.absolutePath) }
        File(backupPath, io.legado.app.help.book.highlight.HighlightRules.BACKUP_DIR)
            .takeIf { it.exists() }?.let { paths.add(it.absolutePath) }
        File(backupPath, io.legado.app.help.reader.ReaderAssets.BACKUP_DIR)
            .takeIf { it.exists() }?.let { paths.add(it.absolutePath) }
        File(backupPath,ProtectedAppearanceAssets.DIRECTORY).takeIf { it.isDirectory }?.let {paths.add(it.absolutePath)}
        File(backupPath,ProtectedBgmAssets.DIRECTORY).takeIf { it.isDirectory }?.let {paths.add(it.absolutePath)}
        val backupFileName=if(auto?.onlyLatest?:AppConfig.onlyLatestBackup) "backup.zip" else zipFileName
        val inner=File(workspace.directory,"inner.zip")
        check(!inner.exists())
        // No active path until all private inner bytes, proof and outer structure are verified.
        if(!ZipUtils.zipFiles(paths,inner.absolutePath))throw BackupGenerationFailed(BackupGenerationStage.INNER_ZIP,BackupFailureCategory.REJECTED)
        reached(BackupGenerationStage.INNER_VERIFY)
        VerifiedBackupPublication.verifyZip(inner,checkActive)
        reached(BackupGenerationStage.OUTER_SEAL)
        val proof=CompatibleProtectedBackupZip.seal(inner,workspace.directory,password,projection,checkActive).use { sealed->
            installVerifiedOuter(workspace,sealed.file,checkActive)
        }
        reached(BackupGenerationStage.PRIVATE_CLEANUP)
        check(inner.delete()) {"无法清理备份内部临时文件"}
        publishSealed(context,path,workspace,proof,backupFileName,zipFileName,false,
            uploadCloud,uploadWebDavFallback,onLocalPublished,checkActive,reached)
        }
    }

    private suspend fun generateBasicAndPublish(context:Context,path:String?,workspace:OwnedBackupWorkspace,
        uploadCloud:Boolean,uploadWebDavFallback:Boolean,onLocalPublished:(LocalOutcome)->Unit,
        reached:(BackupGenerationStage)->Unit):LocalOutcome {
        val coroutine=currentCoroutineContext();val checkActive={coroutine.ensureActive()}
        // Only positively allowed simple settings. No full exporter, appDb, video or assets.
        reached(BackupGenerationStage.BASIC_PROJECTION)
        val projection=BasicBackupProjection.project(appCtx.defaultSharedPreferences.all.toMap(),BackupConfig::keyIsNotIgnore)
        val date=SimpleDateFormat("yyyy-MM-dd",Locale.ROOT).format(Date())
        val name="basic-backup-$date-${UUID.randomUUID()}.zip"
        reached(BackupGenerationStage.OUTER_SEAL)
        val proof=CompatibleProtectedBackupZip.sealBasic(workspace.directory,projection,checkActive).use { sealed->
            installVerifiedOuter(workspace,sealed.file,checkActive)
        }
        return publishSealed(context,path,workspace,proof,name,name,true,uploadCloud,uploadWebDavFallback,onLocalPublished,checkActive,reached)
    }

    private fun installVerifiedOuter(workspace:OwnedBackupWorkspace,sealed:File,
                                    checkActive:()->Unit):VerifiedBackupPublication.Proof {
        check(sealed.canonicalFile.parentFile==workspace.directory.canonicalFile && !workspace.archive.exists())
        val proof=VerifiedBackupPublication.verifyZip(sealed,checkActive)
        checkActive()
        // Both names are within this exclusive marked owner; destination is never an old archive.
        ArchiveAtomicFiles.move(sealed,workspace.archive)
        check(workspace.archive.isFile && workspace.archive.length()==proof.bytes) {"封存校验失败"}
        return proof
    }

    private suspend fun publishSealed(context:Context,path:String?,workspace:OwnedBackupWorkspace,
        proof:VerifiedBackupPublication.Proof,fileName:String,cloudName:String,basicOnly:Boolean,
        uploadCloud:Boolean,uploadWebDavFallback:Boolean,onLocalPublished:(LocalOutcome)->Unit,
        checkActive:()->Unit,reached:(BackupGenerationStage)->Unit):LocalOutcome {
        reached(BackupGenerationStage.LOCAL_PUBLISH)
        check(activeWorkspace==null)
        checkActive()
        val auto=currentCoroutineContext()[AutomaticBackupIntent]
        auto?.requireCurrent(context)
        // This is the only active path, after actual outer proof and owner install.
        activeWorkspace=workspace
        val checkOwner={checkActive();auto?.requireCurrent(context);Unit}
        val publishRename:((()->Unit)->Unit)={commit->
            if(auto==null)commit() else auto.publishIfCurrent(context){checkActive();commit()}
        }
        val publication=when{
            path.isNullOrBlank()->copyBackup(workspace.archive,proof,checkNotNull(context.getExternalFilesDir(null)),fileName,checkOwner,publishRename)
            path.isContentScheme()->copyBackup(workspace.archive,proof,context,path.toUri(),fileName,cloudName,checkOwner)
            else->copyBackup(workspace.archive,proof,File(path),fileName,checkOwner,publishRename)
        }
        val outcome=LocalOutcome(publication.fileName,publication.retainedPrevious,basicOnly)
        runCatching{onLocalPublished(outcome)}.onFailure{AppLog.put("本地备份结果通知失败")}
        AppLog.put(if(basicOnly)"本地基础设置备份已提交" else "本地完整保护备份已提交")
        checkActive()
        if(uploadCloud) {
            auto?.requireCurrent(context)
            reached(BackupGenerationStage.CLOUD_ACK)
            // Dedicated Basic route/list namespace: do not infer purpose from the filename
            // or use the normal full backup path for a basic archive.
            val receipt=when{
                basicOnly && uploadWebDavFallback -> AppCloudStorage.backupBasicToWebDav(cloudName,proof)
                basicOnly -> AppCloudStorage.backupBasic(cloudName,proof)
                uploadWebDavFallback -> AppCloudStorage.backupToWebDav(cloudName)
                else -> AppCloudStorage.backup(cloudName)
            }
            val (bytes,sha,status)=when(receipt){
                is CloudBackupUploadReceipt.WebDavAcknowledged->Triple(receipt.size,receipt.sealedLocalSha256,receipt.httpStatus)
                is CloudBackupUploadReceipt.S3Acknowledged->Triple(receipt.size,receipt.sealedLocalSha256,receipt.httpStatus)
            }
            val purpose=if(basicOnly)CloudBackupPurpose.BASIC else CloudBackupPurpose.FULL
            check(receipt.purpose==purpose && receipt.objectName==cloudName && bytes==proof.bytes &&
                sha==proof.sha256 && status in 200..299 && (!uploadWebDavFallback || receipt.backend==CloudStorageType.WEBDAV)) {
                "云端确认与封存备份不一致"
            }
            AppLog.put("云端备份上传已确认") // HTTP acknowledgement, not server-side digest proof.
        }
        checkActive()
        reached(BackupGenerationStage.CLOCK)
        fun markClock(){
            checkActive()
            if(basicOnly)BackupProtectionState.markBasicBackup(context,System.currentTimeMillis())
            else LocalConfig.lastBackup=System.currentTimeMillis()
        }
        // Known account writers and protection edits cannot rebind a late
        // successful acknowledgement to a different scheduled owner.
        if(auto!=null)auto.markClockIfCurrent(context,::markClock)
        else markClock()
        // Protected full includes managed appearance evidence in the sealed archive.
        // Never send plaintext background assets as a side effect of backup.
        return outcome
    }

    private fun exportSourceRuntime(backupPath:String,encrypt:(String)->String,decrypt:(String)->String) {
        if (BackupConfig.ignoreSourceRuntime) return
        val sources=appDb.bookSourceDao.all.map{"bookSource" to it.getKey()}+
            appDb.rssSourceDao.all.map{"rssSource" to it.getKey()}+
            appDb.httpTTSDao.all.map{"httpTts" to it.getKey()}+
            appDb.paragraphRuleDao.all().map{"paragraphRule" to "paragraph_rule_${it.id}"}+
            appDb.readMenuCustomButtonDao.all().map{"readMenuButton" to "read_menu_button_${it.id}"}
        val grouped=sources.groupBy{it.second}
        RestoreExecutableRules.checkRuntimeBounds(appDb)
        val caches=appDb.cacheDao.getSourceRuntimeCaches().filter{it.deadline==0L||it.deadline>System.currentTimeMillis()}
        require(caches.size<=100_000)
        val localCrypto by lazy { io.legado.app.help.crypto.SymmetricCryptoAndroid("AES",
            io.legado.app.constant.AppConst.androidId.encodeToByteArray(0,16)) }
        val byKey=caches.associateBy{it.key}
        val memory=io.legado.app.help.CacheManager::getFromMemory
        fun raw(key:String):String? {
            val disk=byKey[key]?.value
            val mem=memory(key)
            require(mem==null||mem is String)
            require(mem==null||disk==null||mem==disk){"源运行期资料正在变化，暂未生成新备份"}
            return mem as? String?:disk
        }
        fun owners(full:String):Set<String> {
            // Actual runtime delimiter. Keys can themselves contain underscores.
            val keys=linkedSetOf<String>()
            var index=full.indexOf('_',2)
            while(index>=0){full.substring(2,index).takeIf{it in grouped}?.let(keys::add);index=full.indexOf('_',index+1)}
            return keys
        }
        val items=mutableListOf<SourceRuntimeBackupItem>()
        sources.forEach{(type,key)->
            val login=raw("userInfo_$key")?.let{cipher->
                val json=requireNotNull(io.legado.app.utils.GSONStrict.fromJson(localCrypto.decryptStr(cipher),com.google.gson.JsonObject::class.java))
                require(json.entrySet().all{it.value.isJsonPrimitive&&it.value.asJsonPrimitive.isString})
                json.entrySet().associate{it.key to it.value.asString}
            }
            // Paragraph getVariable is backed by paragraph_rule_vars, already
            // included in the encrypted paragraph snapshot, not a BaseSource cache.
            val variable=if(type=="paragraphRule")null else raw("sourceVariable_$key")?.takeIf{it.isNotBlank()}
            val values=linkedMapOf<String,String>()
            caches.asSequence().filter{it.key.startsWith("v_${key}_")}.forEach{entry->
                require(owners(entry.key)==setOf(key)&&grouped[key]?.size==1){"源运行期命名空间冲突，未生成新备份"}
                raw(entry.key)?.let{values[entry.key.removePrefix("v_${key}_")]=it}
            }
            if(login!=null||variable!=null||values.isNotEmpty()){
                require(grouped[key]?.size==1){"源运行期命名空间冲突，未生成新备份"}
                items.add(SourceRuntimeBackupItem(type,key,login,variable,values))
            }
        }
        if(items.isNotEmpty())RestoreExecutableRules.export(File(backupPath),RestoreExecutableRules.RUNTIME_V2,
            GSON.toJsonTree(SourceRuntimeBackup(version=2,items=items)),encrypt,decrypt)
    }

    private fun exportBookCharacterAvatars(backupPath:String,checkActive:()->Unit) {
        val sourceDir = appCtx.externalFiles.getFile("bookCharacters", "avatars")
        if (!sourceDir.exists() || !sourceDir.isDirectory) {
            return
        }
        val targetDir = File(backupPath, bookCharacterAvatarsDirName)
        check(sourceDir.canonicalFile==sourceDir.absoluteFile)
        val children=sourceDir.listFiles()?:throw IOException("头像目录读取失败")
        if(children.isNotEmpty())copyDir(sourceDir,targetDir,checkActive)
    }

    private fun exportVisualResourcePackages(backupPath:String,checkActive:()->Unit) {
        io.legado.app.help.reader.ReaderAssets.store.backupTo(
            File(backupPath, io.legado.app.help.reader.ReaderAssets.BACKUP_DIR)
        )
        io.legado.app.help.book.highlight.HighlightRules.store.backupTo(
            File(backupPath, io.legado.app.help.book.highlight.HighlightRules.BACKUP_DIR)
        )
        AdvancedTitlePackageManager.exportPackagesTo(
            File(backupPath, advancedTitlePackagesDirName)
        )
        copyPackageDirectories(
            BubblePackageManager.rootDir,
            File(backupPath, bubblePackagesDirName),checkActive
        ) { name -> name !in setOf("temp", "remote_cache", BubblePackageManager.BUILTIN_DIR_NAME) }
    }

    private fun copyPackageDirectories(
        sourceRoot: File,
        targetRoot: File,
        checkActive:()->Unit,
        include:(String)->Boolean
    ) {
        if(!sourceRoot.exists())return
        check(sourceRoot.isDirectory && sourceRoot.canonicalFile==sourceRoot.absoluteFile)
        (sourceRoot.listFiles()?:throw IOException("资源目录读取失败"))
            .filter { it.isDirectory && include(it.name) }
            .forEach { directory ->
                copyDir(directory,File(targetRoot,directory.name),checkActive)
            }
    }

    // Existing avatar/bubble managed resources only. Do not follow aliases/symlinks or
    // overwrite unrelated owner contents; abort rather than publish a partial complete backup.
    private fun copyDir(source:File,target:File,checkActive:()->Unit) {
        check(source.isDirectory && source.canonicalFile==source.absoluteFile &&
            target.canonicalFile==target.absoluteFile)
        check(target.isDirectory || target.mkdirs())
        val children=source.listFiles()?:throw IOException("资源目录读取失败")
        for(file in children) {
            checkActive()
            check(file.canonicalFile==file.absoluteFile)
            val destination=File(target,file.name)
            check(destination.canonicalFile==destination.absoluteFile && !destination.exists())
            if(file.isDirectory)copyDir(file,destination,checkActive)
            else{
                check(file.isFile)
                val size=file.length()
                val modified=file.lastModified()
                check(size in 0..512L*1024*1024 && target.usableSpace>=size+256L*1024*1024)
                val original=MessageDigest.getInstance("SHA-256")
                val copied=MessageDigest.getInstance("SHA-256")
                // API21 O_NOFOLLOW prevents a final component symlink being opened.
                // Duplicate the proven descriptor into its own closeable stream.
                val fd=Os.open(file.absolutePath,OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW,0)
                val initial=try{Os.fstat(fd)}catch(e:Throwable){Os.close(fd);throw e}
                val descriptor=try{
                    check(OsConstants.S_ISREG(initial.st_mode)&&initial.st_size==size)
                    ParcelFileDescriptor.dup(fd)
                }finally{Os.close(fd)}
                ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input->
                    FileOutputStream(destination).use { output->
                        val buffer=ByteArray(64*1024);var count=0L
                        while(true){
                            checkActive();val n=input.read(buffer);if(n<0)break
                            count+=n;check(count<=size)
                            original.update(buffer,0,n);output.write(buffer,0,n)
                        }
                        check(count==size);output.fd.sync()
                    }
                    val after=Os.fstat(descriptor.fileDescriptor)
                    val current=Os.lstat(file.absolutePath)
                    check(OsConstants.S_ISREG(current.st_mode) && after.st_dev==initial.st_dev &&
                        after.st_ino==initial.st_ino && after.st_size==initial.st_size &&
                        after.st_mtime==initial.st_mtime && current.st_dev==initial.st_dev &&
                        current.st_ino==initial.st_ino && current.st_mtime==initial.st_mtime)
                }
                FileInputStream(destination).use{input->
                    val buffer=ByteArray(64*1024);var count=0L
                    while(true){checkActive();val n=input.read(buffer);if(n<0)break;count+=n;check(count<=size);copied.update(buffer,0,n)}
                    check(count==size)
                }
                check(MessageDigest.isEqual(original.digest(),copied.digest()) &&
                    file.canonicalFile==file.absoluteFile && file.length()==size && file.lastModified()==modified)
            }
        }
    }

    private suspend fun writeListToJson(list: List<Any>, fileName: String, path: String) {
        currentCoroutineContext().ensureActive()
        withContext(IO) {
            if (list.isNotEmpty()) {
                LogUtils.d(TAG, "阅读备份 $fileName 列表大小 ${list.size}")
                val file = FileUtils.createFileIfNotExist(path + File.separator + fileName)
                file.outputStream().buffered().use {
                    GSON.writeToOutputStream(it, list)
                }
                LogUtils.d(TAG, "阅读备份 $fileName 写入大小 ${file.length()}")
            } else {
                LogUtils.d(TAG, "阅读备份 $fileName 列表为空")
            }
        }
    }

    private suspend fun writeBookshelfToJson(path: String) {
        currentCoroutineContext().ensureActive()
        withContext(IO) {
            val bookUrls = appDb.bookDao.allBookUrls
            if (bookUrls.isEmpty()) {
                LogUtils.d(TAG, "Backup bookshelf.json list is empty")
                return@withContext
            }
            LogUtils.d(TAG, "Backup bookshelf.json list size ${bookUrls.size}")
            val file = FileUtils.createFileIfNotExist(path + File.separator + "bookshelf.json")
            file.outputStream().buffered().use { output ->
                JsonWriter(OutputStreamWriter(output, Charsets.UTF_8)).use { writer ->
                    writer.beginArray()
                    bookUrls.chunked(50).forEach { chunk ->
                        currentCoroutineContext().ensureActive()
                        appDb.bookDao.getBooksSafe(chunk, chunkSize = 50).forEach { book ->
                            GSON.toJson(book, book.javaClass, writer)
                        }
                    }
                    writer.endArray()
                }
            }
            LogUtils.d(TAG, "Backup bookshelf.json written size ${file.length()}")
        }
    }

    private fun copyBackup(source: File, proof: VerifiedBackupPublication.Proof, context: Context, uri: Uri,
                           fileName: String, datedName: String, checkActive: () -> Unit): VerifiedBackupPublication.Outcome {
        val resolver = context.contentResolver
        val treeId = DocumentsContract.getTreeDocumentId(uri)
        val parent = DocumentsContract.buildDocumentUriUsingTree(uri, treeId)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri, treeId)
        val documents = object : VerifiedBackupPublication.Documents {
            private fun document(id: String) = DocumentsContract.buildDocumentUriUsingTree(uri, id)
            override fun list(): List<VerifiedBackupPublication.Document> {
                val result = arrayListOf<VerifiedBackupPublication.Document>()
                val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val cursor = resolver.query(children, columns, null, null, null)
                    ?: throw NoStackTraceException("无法读取备份目录")
                cursor.use {
                    require(!it.extras.getBoolean(DocumentsContract.EXTRA_LOADING) &&
                        it.extras.getString(DocumentsContract.EXTRA_ERROR).isNullOrBlank()) { "备份目录尚未加载完成或读取失败" }
                    val idColumn = it.getColumnIndexOrThrow(columns[0])
                    val nameColumn = it.getColumnIndexOrThrow(columns[1])
                    while (it.moveToNext()) {
                        require(result.size < 100_000) { "备份目录超限" }
                        result.add(VerifiedBackupPublication.Document(
                            it.getString(idColumn) ?: throw NoStackTraceException("无法确认备份文件"),
                            it.getString(nameColumn) ?: throw NoStackTraceException("无法确认备份文件名")
                        ))
                    }
                }
                return result
            }

            override fun create(fileName: String): String {
                val created = DocumentsContract.createDocument(resolver, parent, "application/zip", fileName)
                    ?: throw NoStackTraceException("创建备份文件失败")
                require(created.authority == uri.authority && DocumentsContract.isDocumentUri(context, created))
                return DocumentsContract.getDocumentId(created)
            }

            override fun openWrite(id: String) = resolver.openOutputStream(document(id), "w")
                ?: throw NoStackTraceException("打开备份文件失败")
            override fun openRead(id: String) = resolver.openInputStream(document(id))
                ?: throw NoStackTraceException("读取备份校验失败")
            override fun delete(id: String) = DocumentsContract.deleteDocument(resolver, document(id))
        }
        return VerifiedBackupPublication.publishDocument(source, proof, documents, fileName, datedName, checkActive)
    }

    private fun copyBackup(source: File, proof: VerifiedBackupPublication.Proof, rootFile: File,
                           fileName: String, checkActive: () -> Unit, publishRename: (()->Unit)->Unit): VerifiedBackupPublication.Outcome =
        VerifiedBackupPublication.publishFile(source, proof, rootFile, fileName, checkActive) { stage, target ->
            // Same-directory single atomic replace, never truncate or use a fallback.
            publishRename { ArchiveAtomicFiles.move(stage,target,replace=true) }
        }

    suspend fun clearCache() = mutex.withLock {
        withContext(IO) {
            runCatching { OwnedBackupWorkspace.cleanupAbandoned(appCtx.filesDir) }
                .onFailure { AppLog.put("备份临时文件清理失败", it) }
            Unit
        }
    }
}
