package io.legado.app.help.storage

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.system.Os
import android.system.OsConstants
import io.legado.app.help.crypto.CompatibleProtectedBackupZip
import io.legado.app.help.crypto.BasicBackupProjection
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.CancellationException
import java.io.IOException
import androidx.documentfile.provider.DocumentFile
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import io.legado.app.BuildConfig
import io.legado.app.R
import io.legado.app.constant.AppConst.androidId
import io.legado.app.constant.AppLog
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookGroup
import io.legado.app.data.entities.Bookmark
import io.legado.app.data.entities.DictRule
import io.legado.app.data.entities.KeyboardAssist
import io.legado.app.data.entities.ReadRecord
import io.legado.app.data.entities.ReplaceRule
import io.legado.app.data.entities.RssStar
import io.legado.app.data.entities.RuleSub
import io.legado.app.data.entities.SearchKeyword
import io.legado.app.data.entities.TxtTocRule
import io.legado.app.help.AppCloudStorage
import io.legado.app.help.DirectLinkUpload
import io.legado.app.help.LauncherIconHelp
import io.legado.app.help.book.isLocal
import io.legado.app.help.book.upType
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.AdvancedTitleDirectoryRestorer
import io.legado.app.help.config.AdvancedTitleDirectoryTree
import io.legado.app.help.config.BubbleDirectoryTransaction
import io.legado.app.help.config.AdvancedTitlePackageManager
import io.legado.app.help.config.BubblePackageManager
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.CoverCollectionManager
import io.legado.app.help.config.NavigationBarIconConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.help.config.ThemeConfig
import io.legado.app.help.config.ThemePackageManager
import io.legado.app.help.config.TopBarConfig
import io.legado.app.model.VideoPlay.VIDEO_PREF_NAME
import io.legado.app.model.BookCover
import io.legado.app.model.localBook.LocalBook
import io.legado.app.model.localBook.epubcore.template.EpubReaderTemplateStore
import io.legado.app.utils.FileUtils
import io.legado.app.utils.GSON
import io.legado.app.utils.LogUtils
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.utils.fromJsonArray
import io.legado.app.utils.fromJsonObject
import io.legado.app.utils.externalFiles
import io.legado.app.utils.getFile
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.getPrefInt
import io.legado.app.utils.getPrefString
import io.legado.app.utils.getSharedPreferences
import io.legado.app.utils.isContentScheme
import io.legado.app.utils.isJsonArray
import io.legado.app.utils.openInputStream
import io.legado.app.utils.postEvent
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers.Main
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import splitties.init.appCtx
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID

/**
 * 恢复
 */
object Restore {

    private val mutex = Mutex()

    private const val TAG = "Restore"
    private const val RESTORE_INSERT_BATCH_SIZE = 500

    internal val backgroundAssetDirNames = arrayOf(
        PreferKey.bgImage,
        PreferKey.bgImageN,
        PreferKey.bookInfoBgImage,
        PreferKey.bookInfoBgImageN,
        PreferKey.panelBgImage,
        PreferKey.panelBgImageN
    )

    private val protectedConnectionKeys=setOf(
        PreferKey.webDavUrl,PreferKey.webDavAccount,PreferKey.webDavPassword,PreferKey.webDavDir,
        PreferKey.cloudStorageType,PreferKey.s3Endpoint,PreferKey.s3Region,PreferKey.s3Bucket,
        PreferKey.s3Prefix,PreferKey.s3AccessKey,PreferKey.s3SecretKey,PreferKey.s3SessionToken,
        PreferKey.s3PathStyle,PreferKey.s3Containers,PreferKey.s3ContainerSelections,
        PreferKey.libraryS3Containers,PreferKey.libraryS3ContainerSelections,PreferKey.remoteServerId,
        PreferKey.aiProviderList,PreferKey.aiCurrentProviderId,PreferKey.aiModelConfigList,
        PreferKey.aiCurrentModelId,PreferKey.aiAskModelId,PreferKey.aiSummaryModelId,
        PreferKey.aiReadAloudRoleModelId,PreferKey.aiReadAloudRoleBackupModelId,
        PreferKey.aiReadAloudAudioModelId,PreferKey.aiReadAloudAudioBackupModelId,
        PreferKey.aiMcpServerList,PreferKey.aiImageProviderList,PreferKey.aiCurrentImageProviderId,
        PreferKey.aiTavilyEnabled,PreferKey.aiTavilyApiKey,PreferKey.aiTavilyBaseUrl,
        PreferKey.aiApiKey,PreferKey.aiBaseUrl,PreferKey.aiCurrentModel,PreferKey.aiModelList,
        PreferKey.aiFreeSearchSearxngUrl,PreferKey.aiFreeSearchDegoogUrl,PreferKey.themePackageSyncTasks,
        PreferKey.aiAssistantEnabled,PreferKey.aiFreeSearchEnabled,PreferKey.aiEnabledToolNames,
        PreferKey.aiEnabledToolNamesVersion,PreferKey.aiChatAgentMode,PreferKey.aiReadToolMode,
        PreferKey.backupPath,PreferKey.onlyLatestBackup,PreferKey.autoSwitchS3Container,PreferKey.exportToWebDav,
        PreferKey.syncThemePackages,PreferKey.autoCheckNewBackup,PreferKey.webDavDeviceName,
        PreferKey.syncBookProgress,PreferKey.syncBookProgressPlus,
        PreferKey.publicWebRelayEnabled,PreferKey.publicWebRelayWorkerUrl,PreferKey.publicWebRelayDeviceName,
        PreferKey.publicWebRelayDeviceId,PreferKey.publicWebRelayDeviceHandle,PreferKey.publicWebRelayPairedWorkerUrl,
        PreferKey.publicWebRelayPermanentShare,PreferKey.publicWebRelayShareProgressSync,
        PreferKey.internalBetaUpdateUrl,PreferKey.internalBetaUpdateEnabled,
        PreferKey.modernDiscoverySourceUrl,PreferKey.modernDiscoveryTagUrls,PreferKey.modernRssSourceUrl
    )
    private val unverifiedDirectAppearanceKeys=setOf(PreferKey.uiFontPath,PreferKey.uiFontPathN,PreferKey.titleFontPath,
        PreferKey.titleFontPathN,PreferKey.fontFolder,PreferKey.welcomeImage,PreferKey.welcomeImageDark)
    private val protectedAppearanceKeys=backgroundAssetDirNames.toSet()+setOf(
        PreferKey.dThemeName,PreferKey.dNThemeName,PreferKey.dThemeDirName,PreferKey.dNThemeDirName,
        PreferKey.topBarPackageDay,PreferKey.topBarPackageNight,PreferKey.navigationBarPackageDay,
        PreferKey.navigationBarPackageNight,PreferKey.uiFontPath,PreferKey.uiFontPathN,
        PreferKey.titleFontPath,PreferKey.titleFontPathN,PreferKey.fontFolder,
        PreferKey.advancedTitlePackage,PreferKey.advancedHeaderPackage,PreferKey.advancedFooterPackage,
        PreferKey.paragraphBubblePackage
    )

    /** Owned, fetched once, selection authority expires on another selection. */
    internal class FetchedArchive internal constructor(
        val token:String, internal val directory:File, internal val archive:File,
        internal val digest:String, val format:CompatibleProtectedBackupZip.Format,
        internal val allowRemoteAssets:Boolean, val isContinuation:Boolean=false
    )
    internal class ArchivePasswordRejected:IOException("备份口令不正确或认证失败")
    internal enum class PendingSectionKind { AI_CATALOGUE, AI_ROUTES, KNOWLEDGE_REFERENCES, ROLE_CACHE, BGM_ASSETS, CLOUD_S3_ACCOUNT, CLOUD_LIBRARY_ACCOUNT, SAFE_READER_LAYOUT, APPEARANCE_SHARED_TEXT, APPEARANCE_SHARED_EPUB, TYPOGRAPHY_SHARED_TEXT, TYPOGRAPHY_SHARED_EPUB }
    internal data class PendingSection(val token:String,val kind:PendingSectionKind,val available:Boolean,
        val fieldName:String?=null,val sourceValue:String?=null,val currentValue:String?=null,val requiresOverwrite:Boolean=false)
    internal data class PendingSectionOutcome(val applied:Set<PendingSectionKind>,val sourceApplied:Int,
        val privateComplete:Boolean,val executableComplete:Boolean,val runtimeComplete:Boolean,val pendingReasons:Set<String>,
        val appearanceFieldsApplied:Int=0,val roleCachesQueued:Int=0,val bgmTracksApplied:Int=0,
        val cloudAccountsApplied:Int=0)
    internal data class PreparedRestore internal constructor(
        val token:String,internal val directory:File,internal val archive:File,
        internal val extracted:File,internal val extractedHash:String,val preview:RestoreSourceApproval.Preview,
        val allowRemoteAssets:Boolean,val playbackActive:Boolean,
        val aiPrivate:RestoreAiPrivateState.Preview,val aiBusy:Boolean,
        val executable:RestoreExecutableRules.Preview,
        val format:CompatibleProtectedBackupZip.Format=CompatibleProtectedBackupZip.Format.LegacyZip,
        val basicProjection:Map<String,Any> = emptyMap(),
        val pendingReview:Set<String> = emptySet(),
        val isContinuation:Boolean=false,
        val pendingSections:List<PendingSection> = emptyList(),
        val runtimeNeedsExecutableSelection:Boolean=false
    )
    private var fetched:FetchedArchive?=null
    private var prepared:PreparedRestore?=null
    // Never put password or cipher in a token/Bundle. Only this in-memory operation owns it.
    private var archiveCipher:ArchiveTransferCipher?=null
    private var compatibilityCipher:BackupAES?=null
    private var localKeyProof:String?=null
    private fun keyProof(local:BackupAES)=local.encryptBase64("legado restore local store context v1")
    /** Keep the existing local runtime AES derivation exactly; never pad a
     * missing/short Android device ID or substitute the archive password.
     * Only a separately authorized runtime application calls this helper. */
    private fun runtimeCryptoOrNull():io.legado.app.help.crypto.SymmetricCryptoAndroid? = try{
        val id=androidId
        if(id.length<16||id.take(16).isBlank())null
        else {
            val key=id.encodeToByteArray(0,16)
            if(key.size!=16)null
            else io.legado.app.help.crypto.SymmetricCryptoAndroid("AES",key).also{crypto->
                // Exercise actual local cipher before any runtime writes.
                val proof="legado runtime local key proof v1"
                ExtendedFeatureBackup.encryptVerified(proof,crypto::encryptBase64,crypto::decryptStr)
            }
        }
    }catch(e:kotlinx.coroutines.CancellationException){throw e}
    catch(_:Exception){null}

    private fun serversNeedReview(dir:File,decrypt:(String)->String):Boolean {
        val file=File(dir,"servers.json")
        if(!file.isFile)return false
        return runCatching {
            require(file.length() in 1..(16L*1024*1024))
            val raw=file.readText(Charsets.UTF_8)
            val json=if(raw.isJsonArray())raw else decrypt(raw)
            val array=JsonParser.parseString(json).asJsonArray
            array.size()>0
        }.getOrDefault(true)
    }
    private fun pendingReview(dir:File,protectedArchive:Boolean,decrypt:(String)->String):Set<String> = buildSet {
        val config=BackupPreferenceXml.read(File(dir,"config.xml"))
        val current=appCtx.defaultSharedPreferences.all
        if(config.any{(key,value)->key in protectedConnectionKeys && BackupConfig.keyIsNotIgnore(key) && current[key]!=value})
            add("连接与账户配置待单独确认")
        if(serversNeedReview(dir,decrypt))add("服务器配置待单独确认")
        if(File(dir,DirectLinkUpload.ruleFileName).isFile||File(dir,BookCover.configFileName).isFile)
            add("直链或封面规则待单独确认")
        if(File(dir,ThemeConfig.configFileName).isFile || protectedArchive &&
            (File(dir,ProtectedAppearanceAssets.DIRECTORY).exists() || File(dir,ReadBookConfig.configFileName).isFile))
            add("外观资源待核验")
    }
    private enum class Completion { NONE, COMPLETE, CHANGED }
    private data class ContinuationPreview(val ai:RestoreAiPrivateState.Preview,
        val exec:RestoreExecutableRules.Preview,val sections:List<PendingSection>,val changed:Set<String>,
        val provider:RestoreAiProviderConfiguration.Preview,val execPreviouslyComplete:Boolean,val runtimeNeedsDefinitions:Boolean,
        val roleCache:RestoreRoleCacheReferences.Preview,val bgm:ProtectedBgmAssets.Preview,val cloud:CloudContinuation)
    private fun digestValue(value:Any?)=java.security.MessageDigest.getInstance("SHA-256")
        .digest(GSON.toJson(value).toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}
    /** Bounded actual current data proof. No loaded chapter content, remote or AI request. */
    private fun privateSectionProof():String {
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        var total=0L;var count=0
        appDb.runInTransaction(java.util.concurrent.Callable {
            listOf("SELECT * FROM ai_memory_items ORDER BY memoryId",
                "SELECT * FROM ai_memory_fragments ORDER BY fragmentId",
                "SELECT * FROM book_ai_chapter_summaries ORDER BY cacheKey").forEach{sql->
                digest.update(sql.toByteArray(Charsets.UTF_8))
                appDb.query(sql,emptyArray()).use{cursor->while(cursor.moveToNext()){
                    require(++count<=100_000)
                    for(i in 0 until cursor.columnCount){
                        val raw=if(cursor.isNull(i))null else cursor.getString(i).toByteArray(Charsets.UTF_8)
                        val size=raw?.size?:-1
                        if(raw!=null){total+=raw.size;require(raw.size<=262144&&total<=32L*1024*1024)}
                        digest.update(java.nio.ByteBuffer.allocate(4).putInt(size).array())
                        if(raw!=null)digest.update(raw)
                    }
                }}
            }
        })
        return digestValue(listOf(RestoreAiPrivateState.proof(appCtx.defaultSharedPreferences.all),
            digest.digest().joinToString(""){"%02x".format(it)}))
    }
    private fun sectionProof(kind:String):String=when(kind){
        "private"->privateSectionProof()
        "executable"->RestoreExecutableRules.snapshot(appDb,appCtx.defaultSharedPreferences.all,"definitions")
        "runtime"->RestoreExecutableRules.snapshot(appDb,appCtx.defaultSharedPreferences.all,
            RestoreExecutableRules.runtimeFingerprint(appDb,io.legado.app.help.CacheManager::getFromMemory))
        "catalogue","routes"->{
            RestoreAiProviderConfiguration.completionProof(appCtx.defaultSharedPreferences.all,kind=="catalogue")
        }
        else->appearanceCompletionProof(kind)
    }
    private fun completion(archive:String,kind:String,local:BackupAES):Completion = try{
        val receipt=RestoreIdentityReceipt(appDb,File(appCtx.filesDir,"restore-quarantine"),archive,
            local::encryptBase64,local::decryptStr,"section-complete")
        if(!receipt.hasMarker("section",kind))Completion.NONE
        else if(receipt.allows("section",kind,kind,sectionProof(kind)))Completion.COMPLETE else Completion.CHANGED
    }catch(_:Exception){Completion.CHANGED}
    private fun markComplete(archive:String,kind:String,local:BackupAES,expectedProof:String?=null):Boolean=try{
        val proof=sectionProof(kind)
        require(expectedProof==null||expectedProof==proof)
        appDb.runInTransaction(java.util.concurrent.Callable {
            require(sectionProof(kind)==proof)
            val receipt=RestoreIdentityReceipt(appDb,File(appCtx.filesDir,"restore-quarantine"),archive,
                local::encryptBase64,local::decryptStr,"section-complete")
            if(receipt.hasMarker("section",kind))return@Callable receipt.allows("section",kind,kind,proof)
            receipt.record("section",kind,kind,proof);receipt.finish()
            true
        })
    }catch(_:Exception){false}

    private fun continuationPreview(dir:File,archive:String,local:BackupAES,decrypt:(String)->String,
        protectedArchive:Boolean,sourceFingerprint:String,checkpoint:()->Unit):ContinuationPreview {
        val prefs=appCtx.defaultSharedPreferences.all
        val ai=RestoreAiPrivateState.preview(dir,archive,decrypt)
        val exec=RestoreExecutableRules.preview(appDb,dir,archive,prefs,decrypt,io.legado.app.help.CacheManager::getFromMemory)
        val provider=RestoreAiProviderConfiguration.preview(archive,BackupPreferenceXml.read(File(dir,"config.xml")),prefs)
        val privateState=completion(archive,"private",local)
        val execState=completion(archive,"executable",local)
        val runtimeState=completion(archive,"runtime",local)
        val catalogueState=completion(archive,"catalogue",local)
        val routeState=completion(archive,"routes",local)
        val changed=linkedSetOf<String>()
        fun flag(state:Completion,name:String){if(state==Completion.CHANGED)changed.add("$name：本机资料已变化或确认记录不可核验，不覆盖")}
        flag(privateState,"私人AI");flag(execState,"脚本定义");flag(runtimeState,"运行期资料")
        flag(catalogueState,"AI供应商");flag(routeState,"AI模型分配")
        val roleCache=RestoreRoleCacheReferences.preview(dir,archive,decrypt,protectedArchive)
        val bgm=ProtectedBgmAssets.preview(appDb,appCtx.filesDir,dir,archive,protectedArchive,{bgmReceipt(archive,local)},checkpoint)
        val cloud=cloudContinuation(dir,archive,local,decrypt,protectedArchive,prefs)
        val sections=buildList{
            if(provider.cataloguePresent&&catalogueState!=Completion.COMPLETE)
                add(PendingSection(provider.catalogueToken,PendingSectionKind.AI_CATALOGUE,provider.valid&&catalogueState==Completion.NONE))
            if(provider.routesPresent&&routeState!=Completion.COMPLETE)
                add(PendingSection(provider.routesToken,PendingSectionKind.AI_ROUTES,provider.valid&&routeState==Completion.NONE))
            if(roleCache.present)add(PendingSection(
                digestValue(listOf(archive,"role-cache",sourceFingerprint,roleCache.fingerprint)),
                PendingSectionKind.ROLE_CACHE,roleCache.valid&&roleCache.available>0,
                "章节角色缓存","归档 ${roleCache.total} 项／具备核验证据 ${roleCache.available} 项，仅排队等待实际当前章节",
                roleCache.pendingReason))
            if(bgm.present&&!bgm.complete)add(PendingSection(
                digestValue(listOf(archive,"bgm-assets",bgm.fingerprint)),PendingSectionKind.BGM_ASSETS,bgm.available,
                sourceValue="归档音频 ${bgm.count} 项；仅保存停用副本",currentValue=bgm.blockedReason))
            addAll(cloud.sections)
        }
        roleCache.pendingReason?.let{changed.add(it)}
        bgm.blockedReason?.let{changed.add(it)}
        changed+=cloud.reasons
        return ContinuationPreview(ai.copy(present=ai.present&&privateState!=Completion.COMPLETE,
            valid=ai.valid&&privateState!=Completion.CHANGED),
            exec.copy(executablePresent=exec.executablePresent&&execState!=Completion.COMPLETE,
                executableValid=exec.executableValid&&execState!=Completion.CHANGED,
                runtimePresent=exec.runtimePresent&&runtimeState!=Completion.COMPLETE,
                runtimeValid=exec.runtimeValid&&runtimeState!=Completion.CHANGED),
            sections,changed,provider,execState==Completion.COMPLETE,RestoreExecutableRules.runtimeNeedsDefinitions(dir,decrypt),roleCache,bgm,cloud)
    }
    private fun bgmReceipt(archive:String,local:BackupAES)=RestoreIdentityReceipt(appDb,
        File(appCtx.filesDir,"restore-quarantine"),archive,local::encryptBase64,local::decryptStr,"bgm-assets")
    private data class CloudContinuation(
        val sections:List<PendingSection>,val eligible:Map<String,RestoreCloudConfiguration.Row>,
        val fingerprint:String,val reasons:Set<String>)
    private fun cloudArchiveValues(dir:File)=BackupPreferenceXml.read(File(dir,"config.xml"))
        .filterKeys{BackupConfig.keyIsNotIgnore(it)}
    private fun cloudReceipt(archive:String,local:BackupAES)=RestoreIdentityReceipt(appDb,
        File(appCtx.filesDir,"restore-quarantine"),archive,local::encryptBase64,local::decryptStr,"cloud-accounts")
    private fun cloudContinuation(dir:File,archive:String,local:BackupAES,decrypt:(String)->String,
        protectedArchive:Boolean,prefs:Map<String,*>):CloudContinuation {
        val preview=RestoreCloudConfiguration.preview(archive,cloudArchiveValues(dir),prefs,decrypt,protectedArchive)
        if(preview.rows.isEmpty())return CloudContinuation(emptyList(),emptyMap(),preview.fingerprint,emptySet())
        // Receipt corruption/missing device key is a blocked domain, not consent to retry.
        val receipt=try{cloudReceipt(archive,local)}catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(_:Exception){null}
        val eligible=linkedMapOf<String,RestoreCloudConfiguration.Row>()
        val reasons=linkedSetOf<String>()
        val sections=preview.rows.mapNotNull{row->
            val attempted=receipt==null||receipt.hasMarker("cloud-intent",row.stableKey)||
                receipt.hasMarker("cloud-account",row.stableKey)
            val confirmed=receipt!=null&&receipt.hasMarker("cloud-account",row.stableKey)&&
                receipt.allows("cloud-account",row.stableKey,row.stableKey,row.completionProof)
            if(confirmed)return@mapNotNull null
            val kind=when(row.kind){
                RestoreCloudConfiguration.Kind.S3_ACCOUNT->PendingSectionKind.CLOUD_S3_ACCOUNT
                RestoreCloudConfiguration.Kind.LIBRARY_ACCOUNT->PendingSectionKind.CLOUD_LIBRARY_ACCOUNT
            }
            val allowed=!attempted&&row.available
            // Hash binds helper token and full preview, including current account/route proof.
            val token=digestValue(listOf(archive,kind.name,row.token,preview.fingerprint))
            if(allowed)eligible[token]=row
            val current=if(attempted){
                reasons.add("先前云账户资料已变化或提交记录未确认；保留本机状态，不重新创建")
                "先前提交记录或本机资料待核验"
            }else row.currentValue
            PendingSection(token,kind,allowed,row.label,row.sourceValue,current)
        }
        return CloudContinuation(sections,eligible,preview.fingerprint,reasons)
    }

    private fun applyCloudContinuation(dir:File,archive:String,local:BackupAES,decrypt:(String)->String,
        protectedArchive:Boolean,expected:Map<String,*>,choice:CloudContinuation,selected:Set<String>,
        busy:()->Boolean,checkpoint:()->Unit):Triple<Int,Set<PendingSectionKind>,Set<String>> {
        require(selected.isNotEmpty()&&selected.all{it in choice.eligible})
        checkpoint()
        check(!busy())
        check(cloudContinuation(dir,archive,local,decrypt,protectedArchive,appCtx.defaultSharedPreferences.all)==choice)
        val rows=selected.map{choice.eligible.getValue(it)}
        val receipt=cloudReceipt(archive,local)
        require(rows.all{!receipt.hasMarker("cloud-intent",it.stableKey)&&!receipt.hasMarker("cloud-account",it.stableKey)})
        rows.forEach{receipt.record("cloud-intent",it.stableKey,it.stableKey,choice.fingerprint)}
        val values=cloudArchiveValues(dir)
        // Durable intent is written only after the actual manager preconditions
        // pass, immediately before preference publication. No Room access in
        // this callback. A crash/missing proof never authorizes a second import.
        val outcome=RestoreCloudConfiguration.apply(archive,values,expected,rows.mapTo(hashSetOf()){it.token},
            decrypt,protectedArchive,beforeWrite={
                checkpoint()
                receipt.prepareMarker()
                checkpoint()
            },busy=busy)
        checkpoint()
        val current=RestoreCloudConfiguration.preview(archive,values,appCtx.defaultSharedPreferences.all,decrypt,protectedArchive)
        val recorded=linkedSetOf<RestoreCloudConfiguration.Row>()
        val confirmed=cloudReceipt(archive,local)
        rows.forEach{row->
            require(confirmed.intentProof("cloud-intent",row.stableKey,row.stableKey)==choice.fingerprint)
            val proof=outcome.applied[row.stableKey]
            if(proof!=null&&current.rows.singleOrNull{it.stableKey==row.stableKey}?.completionProof==proof){
                confirmed.record("cloud-account",row.stableKey,row.stableKey,proof)
                recorded.add(row)
            }
        }
        checkpoint()
        confirmed.prepareMarker()
        checkpoint()
        val verified=appDb.runInTransaction(java.util.concurrent.Callable{
            // Re-read immediately before confirming; account mutation between
            // this and later UI is detected by fresh proof on reopen.
            val actual=RestoreCloudConfiguration.preview(archive,values,appCtx.defaultSharedPreferences.all,decrypt,protectedArchive)
            val matched=recorded.filter{row->
                actual.rows.singleOrNull{it.stableKey==row.stableKey}?.completionProof==outcome.applied[row.stableKey]
            }
            confirmed.commitRowsSelected(matched.mapTo(hashSetOf()){ "cloud-account" to it.stableKey })
            matched
        })
        val kinds=verified.mapTo(linkedSetOf()){row->when(row.kind){
            RestoreCloudConfiguration.Kind.S3_ACCOUNT->PendingSectionKind.CLOUD_S3_ACCOUNT
            RestoreCloudConfiguration.Kind.LIBRARY_ACCOUNT->PendingSectionKind.CLOUD_LIBRARY_ACCOUNT
        }}
        return Triple(verified.size,kinds,outcome.pendingReasons+if(verified.size!=rows.size)
            setOf("部分云账户提交或本机身份待核验")else emptySet())
    }

    private data class TypographyChoice(val owner:String,val source:String,val preview:ProtectedSharedStyle.Preview,
                                         val field:ProtectedSharedStyle.Field)
    private data class AppearanceChoices(val stage:File?,val plan:ProtectedAppearanceRestore.Result.Prepared?,
        val fonts:Map<String,String>,val fontProofs:Map<String,ReadBookConfig.ProtectedSharedFontProof>,
        val typography:Map<String,TypographyChoice>,
        val sections:List<PendingSection>,val reasons:Set<String>)
    private var appearanceChoices:AppearanceChoices?=null
    private val sharedOwners=setOf(ReadBookConfig.shareConfigFileName,ReadBookConfig.epubShareConfigFileName)
    private fun fontKind(owner:String)=if(owner==ReadBookConfig.shareConfigFileName)
        PendingSectionKind.APPEARANCE_SHARED_TEXT else PendingSectionKind.APPEARANCE_SHARED_EPUB
    private fun typographyKind(owner:String)=if(owner==ReadBookConfig.shareConfigFileName)
        PendingSectionKind.TYPOGRAPHY_SHARED_TEXT else PendingSectionKind.TYPOGRAPHY_SHARED_EPUB
    private fun safeOwner(kind:String):String=when(kind){
        "text"->ReadBookConfig.shareConfigFileName
        "epub"->ReadBookConfig.epubShareConfigFileName
        else->error("Unknown shared reader owner")
    }
    private fun ownerId(owner:String)=if(owner==ReadBookConfig.shareConfigFileName)"text" else "epub"
    private fun fontCompletion(owner:String)="font-"+ownerId(owner)
    private fun typographyCompletion(owner:String,field:String)="typography-"+ownerId(owner)+":"+field
    private fun sharedJson(owner:String):String {
        require(owner in sharedOwners)
        return ReadBookConfig.backupLayoutFiles().getValue(owner)
    }
    private fun appearanceCompletionProof(kind:String):String {
        if(kind.startsWith("font-")){
            val owner=safeOwner(kind.removePrefix("font-"))
            val raw=JsonParser.parseString(sharedJson(owner)).asJsonObject.get("textFont")?.asString.orEmpty()
            val root=appCtx.externalFiles.canonicalFile.getFile("font")
            val file=File(raw)
            require(raw.isNotBlank()&&inside(root,file)&&file.isFile&&file.canonicalFile.parentFile==root.canonicalFile&&file.length() in 1..64L*1024*1024)
            return digestValue(listOf(raw,file.length(),archiveHash(file)))
        }
        require(kind.startsWith("typography-"))
        val values=kind.removePrefix("typography-").split(":",limit=2)
        require(values.size==2&&values[1] in ProtectedSharedStyle.fieldNames)
        val raw=JsonParser.parseString(sharedJson(safeOwner(values[0]))).asJsonObject.get(values[1])
        require(raw!=null&&raw.isJsonPrimitive)
        return digestValue(raw)
    }
    private suspend fun currentAppearance():ProtectedAppearanceRestore.Snapshot = withContext(Main.immediate){
        ProtectedAppearanceRestore.Snapshot(ReadBookConfig.backupLayoutFiles(),GSON.toJson(ThemeConfig.configList),
            appCtx.defaultSharedPreferences.all)
    }
    private fun appearanceSource(dir:File):ProtectedAppearanceRestore.Snapshot {
        val names=listOf(ReadBookConfig.configFileName,ReadBookConfig.shareConfigFileName,
            ReadBookConfig.epubConfigFileName,ReadBookConfig.epubShareConfigFileName)
        fun json(name:String):String{
            val file=File(dir,name)
            require(inside(dir,file)&&file.isFile&&file.length() in 1..8L*1024*1024)
            return file.readText(Charsets.UTF_8)
        }
        return ProtectedAppearanceRestore.Snapshot(names.associateWith(::json),json(ThemeConfig.configFileName),
            BackupPreferenceXml.read(File(dir,"config.xml")))
    }
    private suspend fun prepareAppearance(value:FetchedArchive,dir:File,local:BackupAES,checkpoint:()->Unit):AppearanceChoices? {
        if(!value.isContinuation||value.format!=CompatibleProtectedBackupZip.Format.Protected||BackupConfig.ignoreReadConfig)return null
        return AppearanceRestoreOwnership.withOperation {
            val reasons=linkedSetOf<String>();val sections=mutableListOf<PendingSection>()
            if(RestoreJournal.hasProtectedAppearanceConflict())reasons.add("上次阅读外观恢复后本机资料已变化，保留原配置与保护凭据")
            val fonts=linkedMapOf<String,String>();val typography=linkedMapOf<String,TypographyChoice>()
            val fontProofs=linkedMapOf<String,ReadBookConfig.ProtectedSharedFontProof>()
            var stage:File?=null
            var plan:ProtectedAppearanceRestore.Result.Prepared?=null
            if(File(dir,ProtectedAppearanceAssets.DIRECTORY).isDirectory){
                try{
                    val current=currentAppearance()
                    val source=appearanceSource(dir)
                    val ownerStage=File(value.directory,"appearance-plan").apply{check(mkdir())}
                    stage=ownerStage
                    val result=ProtectedAppearanceRestore.prepareSharedFonts(dir,ownerStage,appCtx.externalFiles.canonicalFile,source,current,
                        sharedOwners,checkpoint)
                    if(result is ProtectedAppearanceRestore.Result.Prepared){
                        plan=result
                        // The real shared config only consumes font, never its inert
                        // background metadata. Per-style/array/pref refs remain pending.
                        ProtectedAppearanceInstall.eligibleSharedFonts(result).forEach fontLoop@{rewrite->
                            val owner=rewrite.target.owner
                            val state=completion(value.digest,fontCompletion(owner),local)
                            if(state==Completion.COMPLETE)return@fontLoop
                            val proof=try{withContext(Main.immediate){ReadBookConfig.previewProtectedSharedFont(owner)}}
                            catch(e:CancellationException){throw e}
                            catch(_:Exception){reasons.add("共享字体本机保存状态待核验");return@fontLoop}
                            val fontAvailable=!proof.blocked&&proof.currentSha==rewrite.target.snapshotSha256
                            val token=digestValue(listOf(value.digest,fontKind(owner).name,result.manifestSha256,
                                result.localSnapshotSha256,rewrite.target,rewrite.destination.sha256,rewrite.destination.bytes,proof))
                            fonts[token]=owner;fontProofs[owner]=proof
                            sections+=PendingSection(token,fontKind(owner),state==Completion.NONE&&fontAvailable)
                            if(!fontAvailable)reasons.add("共享字体本机保存状态待核验")
                            if(state==Completion.CHANGED)reasons.add("共享字体本机资料已变化，不覆盖")
                        }
                        if(result.pending.any{it.source.owner in sharedOwners&&it.source.field=="textFont"})
                            reasons.add("本机共享字体已有不同配置或资源不可核验，未替换")
                        if(result.pending.any{it.source.owner !in sharedOwners||it.source.field!="textFont"}||
                            result.rewrites.any{it.field!="textFont"||it.target.owner !in sharedOwners})
                            reasons.add("其他阅读背景、外观或独立样式资源仍待明确映射")
                    }else reasons.add("当前系统不支持受保护外观资源安装")
                }catch(e:CancellationException){throw e}
                catch(_:Exception){reasons.add("外观资源身份或空间无法核验，保留原档")}
            }
            // Missing/corrupt external assets don't prevent safe independent shared typography.
            sharedOwners.forEach ownerLoop@{owner->
                try{
                    val file=File(dir,owner)
                    if(!file.isFile)return@ownerLoop
                    require(inside(dir,file)&&file.length() in 1..ProtectedSharedStyle.MAX_JSON.toLong())
                    val source=file.readText(Charsets.UTF_8)
                    val style=withContext(Main.immediate){ReadBookConfig.previewProtectedSharedTypography(owner,source)}
                    style.fields.forEach fieldLoop@{field->
                        if(field.state==ProtectedSharedStyle.State.SAME||field.state==ProtectedSharedStyle.State.MISSING)return@fieldLoop
                        val state=completion(value.digest,typographyCompletion(owner,field.name),local)
                        if(state==Completion.COMPLETE)return@fieldLoop
                        val token=digestValue(listOf(value.digest,typographyKind(owner).name,style.sourceSha256,
                            style.currentSha256,style.diskSha256,field))
                        val conflict=field.state==ProtectedSharedStyle.State.CONFLICT
                        val available=!style.blocked&&state==Completion.NONE&&(conflict||field.state==ProtectedSharedStyle.State.DEFAULT_AVAILABLE)
                        typography[token]=TypographyChoice(owner,source,style,field)
                        sections+=PendingSection(token,typographyKind(owner),available,field.name,field.sourceValue,field.currentValue,conflict)
                    }
                    if(style.blocked)reasons.add("共享排版本机保存状态待核验")
                }catch(e:CancellationException){throw e}
                catch(_:Exception){reasons.add("共享排版格式无法核验")}
            }
            AppearanceChoices(stage,plan,fonts,fontProofs,typography,sections,reasons)
        }
    }

    private suspend fun applyAppearance(value:PreparedRestore,selected:Set<String>,local:BackupAES,
                                        checkpoint:()->Unit):Pair<Set<PendingSectionKind>,Pair<Int,Set<String>>> {
        val choices=checkNotNull(appearanceChoices)
        val selectedFonts=selected.mapNotNull{choices.fonts[it]}.toSet()
        val selectedTypography=selected.mapNotNull{choices.typography[it]}
        require(selectedFonts.isEmpty()||selectedTypography.isEmpty()){"字体与排版请分开确认"}
        if(selectedFonts.isEmpty()&&selectedTypography.isEmpty())return emptySet<PendingSectionKind>() to (0 to emptySet())
        val reasons=linkedSetOf<String>();val applied=linkedSetOf<PendingSectionKind>()
        var count=0
        return AppearanceRestoreOwnership.withOperation {owner->
            val selectedOwners=selectedFonts+selectedTypography.map{it.owner}
            // Preflight under same actual owner before changing/detaching any journal.
            // The installer/typed CAS repeats proof immediately at publication.
            try{
                checkpoint()
                if(selectedFonts.isNotEmpty()) {
                    check(ProtectedAppearanceRestore.verifyPrepared(checkNotNull(choices.plan),
                        appCtx.externalFiles.canonicalFile,checkNotNull(choices.stage),currentAppearance(),checkpoint))
                    selectedFonts.forEach{owner->
                        val font=choices.fontProofs.getValue(owner)
                        check(!font.blocked&&withContext(Main.immediate){ReadBookConfig.previewProtectedSharedFont(owner)}==font)
                    }
                } else selectedTypography.groupBy{it.owner}.forEach{(name,items)->
                    val first=items.first()
                    check(withContext(Main.immediate){ReadBookConfig.previewProtectedSharedTypography(name,first.source)}==first.preview)
                }
            }catch(e:CancellationException){throw e}
            catch(_:Exception){return@withOperation emptySet<PendingSectionKind>() to (0 to setOf("共享阅读配置本机状态已变化，请重新预览"))}
            val targets=selectedOwners.map{File(appCtx.filesDir.canonicalFile,it)}
            val generation=try{
                val before=currentAppearance().layouts.filterKeys{it in selectedOwners}
                RestoreJournal.beginProtectedAppearance(targets,before)
            }
            catch(e:CancellationException){throw e}
            catch(_:Exception){return@withOperation emptySet<PendingSectionKind>() to (0 to setOf(
                if(RestoreJournal.hasProtectedAppearanceConflict())"旧外观恢复与本机新修改存在冲突，保留本机配置，未写入"
                else "共享阅读配置无法建立恢复日志，未写入"))}
            var marked=false
            try{
                if(selectedFonts.isNotEmpty()){
                    val plan=checkNotNull(choices.plan);val stage=checkNotNull(choices.stage)
                    val result=ProtectedAppearanceInstall.installShared(owner,generation,
                        File(appCtx.filesDir.canonicalFile,ProtectedAppearanceInstall.RECEIPTS_DIRECTORY),
                        appCtx.externalFiles.canonicalFile,stage,plan,selectedFonts,::currentAppearance,
                        {changes->withContext(Main.immediate){
                            ReadBookConfig.applyProtectedSharedAppearance(generation,changes,choices.fontProofs.filterKeys{it in selectedFonts})
                            marked=true // actual verified config + pending marker already committed
                        }},checkpoint)
                    if(result is ProtectedAppearanceInstall.Result.Applied){
                        val verified=ProtectedAppearanceInstall.eligibleSharedFonts(plan).filter{it.target.owner in selectedFonts}
                        check(result.applied==verified.size&&verified.map{it.target.owner}.toSet()==selectedFonts)
                    }else error("共享字体尚未完成")
                }else{
                    val typed=selectedTypography.groupBy{it.owner}.map{(name,items)->
                        checkpoint()
                        val sample=items.first()
                        require(items.all{it.preview==sample.preview&&it.source==sample.source})
                        val fields=items.mapTo(hashSetOf()){it.field.name}
                        val overrides=items.filter{it.field.state==ProtectedSharedStyle.State.CONFLICT}.mapTo(hashSetOf()){it.field.name}
                        ReadBookConfig.ProtectedTypographySelection(name,sample.source,sample.preview,fields,overrides)
                    }
                    withContext(Main.immediate) {
                        check(ReadBookConfig.commitProtectedSharedTypography(generation,typed))
                        marked=true // all owners projected before any actual write
                    }
                }
                val fontReceiptOk=selectedFonts.isEmpty()||ProtectedAppearanceInstall.markJournalPending(owner,generation)
                if(fontReceiptOk)selectedFonts.forEach{name->
                    val rewrite=ProtectedAppearanceInstall.eligibleSharedFonts(checkNotNull(choices.plan)).single{it.target.owner==name}
                    val expectedProof=digestValue(listOf(rewrite.replacementValue,rewrite.destination.bytes,rewrite.destination.sha256))
                    if(markComplete(value.preview.archiveDigest,fontCompletion(name),local,expectedProof)){applied+=fontKind(name);count++}
                    else reasons.add("共享字体安装已写入，完成凭据待核验")
                }
                else reasons.add("共享字体安装已写入，保护凭据待核验")
                selectedTypography.forEach{item->
                    val actual=JsonParser.parseString(sharedJson(item.owner)).asJsonObject.get(item.field.name)
                    val want=JsonParser.parseString(checkNotNull(item.field.sourceValue))
                    if(actual==want&&markComplete(value.preview.archiveDigest,typographyCompletion(item.owner,item.field.name),local,digestValue(actual))){
                        applied+=typographyKind(item.owner);count++
                    }else reasons.add("共享排版写入后完成凭据待核验")
                }
            }catch(e:Throwable){
                if(!marked)withContext(kotlinx.coroutines.NonCancellable){
                    withContext(Main.immediate){RestoreJournal.rollbackNow("共享阅读配置恢复未完成",generation)}
                    // Journal rollback does not itself prove all live+disk references
                    // agree. Retain protected files and receipts rather than guessing.
                    if(selectedFonts.isNotEmpty())ProtectedAppearanceInstall.rollbackAfterConfigRollback(owner,generation){null}
                }
                if(e is CancellationException)throw e
                reasons.add("共享阅读配置未全部完成，请保留原备份；如显示未同步请重启")
            }
            applied to (count to reasons)
        }
    }

    private fun clearOwnedPreview() {
        archiveCipher?.close();archiveCipher=null;compatibilityCipher=null;localKeyProof=null;appearanceChoices=null
        val stage=fetched?.directory ?: prepared?.directory
        fetched=null;prepared=null
        stage?.deleteRecursively()
    }
    private fun plainManaged(file:File):Boolean = runCatching {
        !OsConstants.S_ISLNK(Os.lstat(file.absolutePath).st_mode) && file.canonicalFile==file.absoluteFile
    }.getOrDefault(false)
    private fun inside(root:File,file:File):Boolean =
        plainManaged(file) && (root.canonicalFile==file.canonicalFile ||
            file.canonicalPath.startsWith(root.canonicalPath+File.separator))

    private fun playbackActive():Boolean =
        io.legado.app.service.BaseReadAloudService.isRun || io.legado.app.service.AudioPlayService.isRun

    private fun archiveHash(file:File,checkpoint:()->Unit={}):String {
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buf=ByteArray(64*1024)
            while(true) {checkpoint();val n=input.read(buf);if(n<0)break;digest.update(buf,0,n)}
        }
        return digest.digest().joinToString(""){"%02x".format(it)}
    }

    private fun extractedHash(root:File,checkpoint:()->Unit={}):String {
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        root.walkTopDown().onEnter { directory ->
            require(inside(root,directory))
            true
        }.filter{it.isFile}.sortedBy{it.relativeTo(root).invariantSeparatorsPath}.forEach { file ->
            require(inside(root,file))
            val relative=file.relativeTo(root).invariantSeparatorsPath.toByteArray(Charsets.UTF_8)
            digest.update(java.nio.ByteBuffer.allocate(4).putInt(relative.size).array());digest.update(relative)
            digest.update(java.nio.ByteBuffer.allocate(8).putLong(file.length()).array())
            file.inputStream().buffered().use { input ->
                val buf=ByteArray(64*1024)
                while(true){val n=input.read(buf);if(n<0)break;digest.update(buf,0,n)}
            }
        }
        return digest.digest().joinToString(""){"%02x".format(it)}
    }

    internal suspend fun fetchLocal(context:Context,uri:Uri):FetchedArchive =
        fetchArchive(context,false) { target ->
            val input=if(uri.isContentScheme()) DocumentFile.fromSingleUri(context,uri)?.openInputStream()
                else uri.path?.let { File(it).inputStream() }
            requireNotNull(input) { "无法读取备份" }.use { BackupArchiveExtractor.copyToTemporaryFile(it,target) }
        }

    internal enum class PendingArchiveState { READY, KEY_UNAVAILABLE, INVALID }
    internal data class PendingArchiveInfo(val id:String,val format:CompatibleProtectedBackupZip.Format,
        val bytes:Long,val createdAt:Long,val state:PendingArchiveState)
    internal suspend fun pendingArchives(context:Context):List<PendingArchiveInfo> =
        withContext(kotlinx.coroutines.Dispatchers.IO){mutex.withLock{
            RestorePendingArchives.list(context).map{PendingArchiveInfo(it.id,it.format,it.bytes,it.createdAt,
                PendingArchiveState.valueOf(it.state.name))}
        }}
    internal suspend fun fetchPending(context:Context,id:String):FetchedArchive =
        fetchOwnedArchive(context,false,true){target->
            val job=currentCoroutineContext()
            RestorePendingArchives.reopen(context,id,target){job.ensureActive()}
        }
    internal suspend fun discardPending(context:Context,id:String):Boolean =
        withContext(kotlinx.coroutines.Dispatchers.IO){mutex.withLock{
            if(fetched?.digest==id && fetched?.isContinuation==true)clearOwnedPreview()
            // Serialize owner removal with the actual role-cache activation transaction.
            val discarded=appDb.runInTransaction(java.util.concurrent.Callable{RestorePendingArchives.discard(context,id)})
            if(discarded){
                val local=runCatching{BackupAES()}.getOrNull()
                if(local!=null)RestoreRoleCacheReferences.discardStaged(appDb,File(appCtx.filesDir,"restore-quarantine"),id,
                    local::encryptBase64,local::decryptStr)
            }
            discarded
        }}

    internal suspend fun fetchArchive(context:Context,allowRemoteAssets:Boolean,fetch:suspend(File)->Unit):FetchedArchive =
        fetchOwnedArchive(context,allowRemoteAssets,false,fetch)
    private suspend fun fetchOwnedArchive(context:Context,allowRemoteAssets:Boolean,isContinuation:Boolean,
                                          fetch:suspend(File)->Unit):FetchedArchive =
        withContext(kotlinx.coroutines.Dispatchers.IO) { mutex.withLock {
            clearOwnedPreview()
            val root=File(context.cacheDir.canonicalFile,"restore-preview-v2").apply { check(isDirectory || mkdirs()) }
            require(plainManaged(root))
            root.listFiles()?.filter { it.name.startsWith("preview-") && it.isDirectory &&
                inside(root,it) && it.canonicalFile.parentFile==root.canonicalFile
            }?.forEach { it.deleteRecursively() }
            val token=UUID.randomUUID().toString()
            val stage=File(root,"preview-$token").apply { check(mkdir()) }
            try {
                val archive=File(stage,"archive.zip")
                fetch(archive)
                require(inside(stage,archive) && archive.isFile && archive.length() in 1..BackupArchivePolicy().maxArchiveBytes)
                val job=currentCoroutineContext()
                val hash=archiveHash(archive){job.ensureActive()}
                val format=CompatibleProtectedBackupZip.detect(archive)
                require(format!=CompatibleProtectedBackupZip.Format.InvalidOrUnsupported){"无效或不支持的备份"}
                job.ensureActive()
                FetchedArchive(token,stage,archive,hash,format,allowRemoteAssets,isContinuation).also { fetched=it }
            } catch(e:Throwable){stage.deleteRecursively();throw e}
        } }

    /** Authenticated and parsed only after complete AEAD/ZIP verification. Wrong authentication
     * preserves the exact fetched owner for an explicit retry, not a new download. */
    internal suspend fun prepareFetched(value:FetchedArchive,password:CharArray?=null):PreparedRestore {
        val snapshot=password?.copyOf()
        password?.fill('\u0000')
        try {
            return withContext(kotlinx.coroutines.Dispatchers.IO) { mutex.withLock {
                require(fetched===value && prepared==null) { "恢复选择已失效" }
                val job=currentCoroutineContext()
                val checkpoint={job.ensureActive()}
                val extracted=File(value.directory,"extracted")
                var transfer:ArchiveTransferCipher?=null
                try {
                    require(inside(value.directory,value.archive) && archiveHash(value.archive,checkpoint)==value.digest)
                    val format=value.format
                    // Authorization to fetch an archive is not authorization to fetch external assets.
                    val remote=false
                    val quarantine=File(appCtx.filesDir,"restore-quarantine")
                    if(format==CompatibleProtectedBackupZip.Format.BasicOnly) {
                        require(snapshot==null)
                        val basic=CompatibleProtectedBackupZip.openBasic(value.archive)
                        return@withLock PreparedRestore(value.token,value.directory,value.archive,extracted,"",
                            RestoreSourceApproval.Preview(value.digest,value.digest,emptyList(),emptySet()),false,
                            playbackActive(),RestoreAiPrivateState.Preview(false,true,false,0,""),false,
                            RestoreExecutableRules.Preview(false,true,false,false,true,false,"","","",""),
                            format,java.util.Collections.unmodifiableMap(basic.toMap()),isContinuation=value.isContinuation).also { prepared=it }
                    }
                    if(format==CompatibleProtectedBackupZip.Format.Protected) {
                        if(snapshot==null)throw ArchivePasswordRejected()
                        val opened=try{CompatibleProtectedBackupZip.openVerified(value.archive,value.directory,snapshot,checkpoint)}
                        catch(e:IOException){
                            // Exact fixed error emitted only by the reviewed raw AEAD codec.
                            // Corrupt authentication tags are indistinguishable from a bad key.
                            if(e.message=="Protected backup authentication failed")throw ArchivePasswordRejected()
                            throw e
                        }
                        opened.use {
                            BackupArchiveExtractor.extract(it.file,extracted)
                            val config=File(extracted,"config.xml")
                            require(config.isFile)
                            it.verifyProjectionOf(BackupPreferenceXml.read(config))
                        }
                        transfer=ArchiveTransferCipher.fromPassword(snapshot)
                    } else {
                        require(format==CompatibleProtectedBackupZip.Format.LegacyZip)
                        BackupArchiveExtractor.extract(value.archive,extracted)
                        // No unsealed inner protected archive can enter legacy path.
                        require(!File(extracted,BasicBackupProjection.proofName).exists())
                        if(snapshot!=null)transfer=ArchiveTransferCipher.fromPassword(snapshot)
                    }
                    checkpoint()
                    val local=BackupAES()
                    val decrypt:(String)->String=transfer?.let{cipher->cipher::decrypt}?:local::decryptStr
                    val preview=RestoreSourceApproval.previewWithArchive(appDb,extracted,quarantine,
                        value.digest,appCtx.defaultSharedPreferences.all,decrypt,local::decryptStr)
                    val manifest=extractedHash(extracted,checkpoint)
                    val aiPrivate=RestoreAiPrivateState.preview(extracted,value.digest,decrypt)
                    val executable=RestoreExecutableRules.preview(appDb,extracted,value.digest,appCtx.defaultSharedPreferences.all,
                        decrypt,io.legado.app.help.CacheManager::getFromMemory)
                    val continued=if(value.isContinuation)continuationPreview(extracted,value.digest,local,decrypt,format==CompatibleProtectedBackupZip.Format.Protected,preview.fingerprint,checkpoint) else null
                    val appearance=prepareAppearance(value,extracted,local,checkpoint)
                    checkpoint()
                    PreparedRestore(value.token,value.directory,value.archive,extracted,manifest,preview,remote,playbackActive(),
                        continued?.ai?:aiPrivate,RestoreAiPrivateState.active(appDb),continued?.exec?:executable,format,
                        pendingReview=pendingReview(extracted,format==CompatibleProtectedBackupZip.Format.Protected,decrypt)+
                            (if(!value.isContinuation&&File(extracted,ProtectedBgmAssets.DIRECTORY).exists())
                                setOf("朗读配乐与音效待单独核验，未激活") else emptySet())+
                            continued?.changed.orEmpty()+appearance?.reasons.orEmpty(),
                        isContinuation=value.isContinuation,pendingSections=continued?.sections.orEmpty()+appearance?.sections.orEmpty(),
                        runtimeNeedsExecutableSelection=continued?.let{it.runtimeNeedsDefinitions&&!it.execPreviouslyComplete}==true).also {
                        localKeyProof=keyProof(local);compatibilityCipher=if(transfer==null)local else null
                        archiveCipher=transfer;transfer=null;appearanceChoices=appearance;prepared=it
                    }
                }catch(e:ArchivePasswordRejected){
                    extracted.deleteRecursively()
                    throw e
                }catch(e:Throwable){
                    clearOwnedPreview()
                    throw e
                }finally{transfer?.close()}
            } }
        }finally{snapshot?.fill('\u0000')}
    }

    // Compatibility entry points keep existing legacy behavior, refuse protected files
    // without a real password prompt. D's migrated host uses fetch/prepare separately.
    internal suspend fun prepareLocal(context:Context,uri:Uri):PreparedRestore =
        prepareOwnedCompatibility(fetchLocal(context,uri))
    internal suspend fun prepareArchive(context:Context,allowRemoteAssets:Boolean,fetch:suspend(File)->Unit):PreparedRestore =
        prepareOwnedCompatibility(fetchArchive(context,allowRemoteAssets,fetch))
    private suspend fun prepareOwnedCompatibility(value:FetchedArchive):PreparedRestore =
        try{prepareFetched(value)}catch(e:Throwable){
            withContext(kotlinx.coroutines.NonCancellable){discardFetched(value)}
            throw e
        }

    internal suspend fun discardFetched(value:FetchedArchive) = withContext(kotlinx.coroutines.Dispatchers.IO) {mutex.withLock {
        if(fetched===value)clearOwnedPreview()
    }}
    internal suspend fun discardPrepared(value:PreparedRestore) = withContext(kotlinx.coroutines.Dispatchers.IO) { mutex.withLock {
        if(prepared===value)clearOwnedPreview()
    } }

    internal suspend fun commitPrepared(value:PreparedRestore,approved:Set<String>):Boolean =
        commitPreparedWithOwner(value,approved,RestorePendingArchives.productionStore)

    /** Operation-scoped immutable owner seam for synthetic host tests. No global
     * replacement or fallback; ordinary application callers always use the real
     * AndroidKeyStore-backed productionStore above. */
    internal suspend fun commitPreparedWithOwner(value:PreparedRestore,approved:Set<String>,
        pendingOwner:RestorePendingArchives.Store):Boolean = withContext(kotlinx.coroutines.Dispatchers.IO) { mutex.withLock {
        require(prepared===value) { "恢复预览已失效，请重新选择备份" }
        require(!value.isContinuation){"请使用待恢复资料的分段确认入口"}
        val job=currentCoroutineContext()
        val checkpoint={job.ensureActive()}
        check(inside(value.directory,value.archive) && archiveHash(value.archive,checkpoint)==value.preview.archiveDigest) {"备份已变化，请重新预览"}
        check(!playbackActive()) {"请先结束正在播放或朗读的内容，再恢复备份"}
        if(value.format==CompatibleProtectedBackupZip.Format.BasicOnly) {
            require(approved.isEmpty())
            val projection=CompatibleProtectedBackupZip.openBasic(value.archive)
            require(projection==value.basicProjection)
            checkpoint()
            try {
                val edit=appCtx.defaultSharedPreferences.edit()
                projection.filterKeys{BackupConfig.keyIsNotIgnore(it)}.forEach{(key,v)->putPreferenceValue(edit,key,v)}
                check(edit.commit()){"基础设置未保存"}
                // Never run general restore, touch database, credentials, cloud or full clock.
                true
            } finally {clearOwnedPreview()}
            return@withLock true
        }
        check(!RestoreAiPrivateState.active(appDb)) {"请先结束正在进行的 AI 任务，再恢复备份"}
        check(extractedHash(value.extracted,checkpoint)==value.extractedHash) {"备份内容已变化，请重新预览"}
        val local=BackupAES()
        check(localKeyProof==keyProof(local)){"本机恢复密钥已变化，请重新预览"}
        val decrypt:(String)->String=archiveCipher?.let{it::decrypt}?:checkNotNull(compatibilityCipher)::decryptStr
        require(value.format!=CompatibleProtectedBackupZip.Format.Protected || archiveCipher!=null)
        val current=RestoreSourceApproval.previewWithArchive(appDb,value.extracted,File(appCtx.filesDir,"restore-quarantine"),
            value.preview.archiveDigest,appCtx.defaultSharedPreferences.all,decrypt,local::decryptStr)
        check(current.fingerprint==value.preview.fingerprint) {"恢复目标已变化，请重新预览"}
        val eligible=current.rows.filter{it.state==RestoreSourceApproval.State.APPROVAL}.mapTo(hashSetOf()){it.token}
        val aiCurrent=RestoreAiPrivateState.preview(value.extracted,value.preview.archiveDigest,decrypt)
        check(aiCurrent==value.aiPrivate) {"私人AI备份资料已变化，请重新预览"}
        val aiEligible=aiCurrent.present && aiCurrent.valid
        val executable=RestoreExecutableRules.preview(appDb,value.extracted,value.preview.archiveDigest,
            appCtx.defaultSharedPreferences.all,decrypt,io.legado.app.help.CacheManager::getFromMemory)
        check(executable==value.executable){"脚本或源运行期恢复目标已变化，请重新预览"}
        val execEligible=executable.executablePresent&&executable.executableValid
        val runtimeEligible=executable.runtimePresent&&executable.runtimeValid
        check(approved.all { it in eligible || aiEligible && it==aiCurrent.token ||
            execEligible&&it==executable.executableToken || runtimeEligible&&it==executable.runtimeToken })
        val aiApproved=aiEligible && aiCurrent.token in approved
        val execApproved=execEligible&&executable.executableToken in approved
        val runtimeApproved=runtimeEligible&&executable.runtimeToken in approved
        check(!RestoreAiPrivateState.active(appDb) && !playbackActive()) {"请结束正在进行的 AI 或朗读任务"}
        checkpoint()
        // Retain exact encrypted original before any journal/Room/preferences mutation.
        // Initial replay of an existing partially attempted archive is not authorized.
        val retained=pendingOwner.retain(appCtx,value.archive,value.preview.archiveDigest,value.format,checkpoint)
        check(retained.created){"本备份已有待恢复资料，请从待恢复入口分段继续"}
        try {
            val complete=restoreLockedInside(value.extracted.absolutePath,value.allowRemoteAssets,value.preview,
                approved.intersect(eligible),aiApproved,execApproved,runtimeApproved,executable,
                decrypt,local,value.format==CompatibleProtectedBackupZip.Format.Protected)
            if(complete) {
                LocalConfig.lastBackup=System.currentTimeMillis()
                // Only a newly owned provisional task may be cleaned up on genuine full success.
                runCatching{pendingOwner.discard(appCtx,retained.id)}.onFailure{
                    AppLog.put("已恢复；待恢复暂存尚未清理")
                }
            }
            complete
        } finally {clearOwnedPreview()}
    } }

    /** Explicit continuation applies only selected domains against fresh identity
     * and current-state proof. It never invokes generic restore or replays bookmarks,
     * reading progress, ordinary prefs, providers, role rows or rules implicitly. */
    internal suspend fun commitPendingSections(value:PreparedRestore,approved:Set<String>):PendingSectionOutcome =
        withContext(kotlinx.coroutines.Dispatchers.IO){mutex.withLock{
            require(prepared===value&&value.isContinuation&&approved.isNotEmpty()){"待恢复选择已失效或为空"}
            val job=currentCoroutineContext()
            val checkpoint={job.ensureActive()}
            val archive=value.preview.archiveDigest
            check(inside(value.directory,value.archive)&&archiveHash(value.archive,checkpoint)==archive&&
                extractedHash(value.extracted,checkpoint)==value.extractedHash){"待恢复资料已变化"}
            val local=BackupAES();check(localKeyProof==keyProof(local))
            val decrypt:(String)->String=archiveCipher?.let{it::decrypt}?:checkNotNull(compatibilityCipher)::decryptStr
            require(value.format!=CompatibleProtectedBackupZip.Format.Protected||archiveCipher!=null)
            fun busy()=playbackActive()||RestoreAiPrivateState.active(appDb)
            check(!busy()){"请先结束朗读或AI任务"}
            val dir=value.extracted;val q=File(appCtx.filesDir,"restore-quarantine")
            val expected=appCtx.defaultSharedPreferences.all
            val current=RestoreSourceApproval.previewWithArchive(appDb,dir,q,archive,expected,decrypt,local::decryptStr)
            val continued=continuationPreview(dir,archive,local,decrypt,value.format==CompatibleProtectedBackupZip.Format.Protected,current.fingerprint,checkpoint)
            require(current.fingerprint==value.preview.fingerprint&&continued.ai==value.aiPrivate&&
                continued.exec==value.executable&&continued.sections+appearanceChoices?.sections.orEmpty()==value.pendingSections){"恢复目标已变化，请重新预览"}
            val sourceTokens=current.rows.filter{it.state==RestoreSourceApproval.State.APPROVAL}.mapTo(hashSetOf()){it.token}
            val ai=continued.ai.present&&continued.ai.valid&&continued.ai.token in approved
            val exec=continued.exec.executablePresent&&continued.exec.executableValid&&continued.exec.executableToken in approved
            val runtime=continued.exec.runtimePresent&&continued.exec.runtimeValid&&continued.exec.runtimeToken in approved
            val extra=continued.sections.filter{it.available&&it.token in approved}.mapTo(hashSetOf()){it.kind}
            val appearanceSelected=appearanceChoices?.sections.orEmpty().filter{it.available&&it.token in approved}.mapTo(hashSetOf()){it.token}
            require(appearanceSelected.none{it in appearanceChoices?.fonts.orEmpty()}||appearanceSelected.none{it in appearanceChoices?.typography.orEmpty()}){"字体与排版请分开确认"}
            val eligible=sourceTokens+continued.sections.filter{it.available}.map{it.token}+appearanceSelected+
                listOfNotNull(continued.ai.token.takeIf{ai},continued.exec.executableToken.takeIf{exec},continued.exec.runtimeToken.takeIf{runtime})
            require(approved.all{it in eligible}){"选择已失效"}
            // Script runtime authorization is independent of rule creation. An
            // already completed definition may only be mapped read-only.
            require(!runtime||!continued.runtimeNeedsDefinitions||exec||continued.execPreviouslyComplete){
                "脚本运行期还需要明确确认已核验的脚本定义"
            }
            checkpoint()
            val applied=linkedSetOf<PendingSectionKind>()
            val reasons=continued.changed.toMutableSet()
            val selectedSources=approved.intersect(sourceTokens)
            var sourceApplied=0
            var appearanceFieldsApplied=0
            var roleCachesQueued=0
            var bgmTracksApplied=0
            var cloudAccountsApplied=0
            var privateComplete=false;var executableComplete=false;var runtimeComplete=false
            try{
                val source=RestoreSourceApproval.applyWithArchive(appDb,dir,q,current,selectedSources,expected,
                    decrypt,local::encryptBase64,local::decryptStr)
                if(selectedSources.isNotEmpty()){
                    val after=RestoreSourceApproval.previewWithArchive(appDb,dir,q,archive,appCtx.defaultSharedPreferences.all,
                        decrypt,local::decryptStr)
                    sourceApplied=after.rows.count{it.token in selectedSources&&it.state==RestoreSourceApproval.State.MATCHED}
                    if(sourceApplied!=selectedSources.size)reasons.add("部分所选音源尚未核验完成")
                }
                if(source.pending.isNotEmpty())reasons.add("部分音源/书源仍待确认或需主动启用")
                if(PendingSectionKind.BGM_ASSETS in extra){
                    checkpoint()
                    try{
                        val result=ProtectedBgmAssets.apply(appDb,appCtx.filesDir,dir,archive,continued.bgm,
                            {bgmReceipt(archive,local)},::busy,checkpoint)
                        bgmTracksApplied=result.applied
                        if(result.complete)applied+=PendingSectionKind.BGM_ASSETS
                        if(result.pending)reasons.add("配乐与音效已核验资料仅停用保存；启用、冲突或历史播放映射待确认")
                    }catch(e:kotlinx.coroutines.CancellationException){throw e}
                    catch(_:Exception){reasons.add("部分音频文件或本机目录无法核验，保留原备份")}
                }
                val cloudSelected=approved.intersect(continued.cloud.eligible.keys)
                if(cloudSelected.isNotEmpty()){
                    checkpoint()
                    try{
                        val result=applyCloudContinuation(dir,archive,local,decrypt,
                            value.format==CompatibleProtectedBackupZip.Format.Protected,expected,
                            continued.cloud,cloudSelected,::busy,checkpoint)
                        cloudAccountsApplied=result.first;applied+=result.second;reasons+=result.third
                    }catch(e:kotlinx.coroutines.CancellationException){throw e}
                    catch(_:Exception){reasons.add("云账户未能确认保存，请重新审阅；本机启用、默认和同步设置不变")}
                }
                val cat=PendingSectionKind.AI_CATALOGUE in extra
                val routes=PendingSectionKind.AI_ROUTES in extra
                if(cat||routes){
                    checkpoint()
                    val result=RestoreAiProviderConfiguration.apply(appDb,q,archive,BackupPreferenceXml.read(File(dir,"config.xml")),
                        expected,cat,routes,local::encryptBase64,local::decryptStr,{appCtx.defaultSharedPreferences.all},::busy)
                    if(cat){
                        if(result.catalogueComplete&&result.catalogueProof!=null&&markComplete(archive,"catalogue",local,result.catalogueProof))applied+=PendingSectionKind.AI_CATALOGUE
                        else reasons.add("AI供应商存在冲突或待核验资料，本机配置保留")
                    }
                    if(routes){
                        if(result.routesComplete&&result.routesProof!=null&&markComplete(archive,"routes",local,result.routesProof))applied+=PendingSectionKind.AI_ROUTES
                        else reasons.add("AI默认/功能模型存在未核验路线，本机配置保留")
                    }
                }
                val plugins=ExtendedFeatureBackup.PluginIdentityMap() // plugin activation is a different approved domain
                val installed=emptyMap<String,String>()
                val roleCacheSelected=PendingSectionKind.ROLE_CACHE in extra
                if(ai||exec||runtime||roleCacheSelected){
                    val knowledge=RestoreKnowledgeReferences.proveExistingWithArchive(appDb,dir,q,source,plugins,installed,
                        {appCtx.defaultSharedPreferences.all},decrypt,local::encryptBase64,local::decryptStr)
                    if(roleCacheSelected){
                        checkpoint()
                        try{
                            val staged=RestoreRoleCacheReferences.stage(appDb,dir,q,source,knowledge,plugins,installed,decrypt,
                                local::encryptBase64,local::decryptStr,{appCtx.defaultSharedPreferences.all},::busy)
                            roleCachesQueued=staged.queued
                            if(staged.queued+staged.alreadyQueued>0)reasons.add("角色缓存已排队，仅实际当前章节核验后生效")
                            if(staged.pending)reasons.add("部分角色缓存仍缺少实际身份或当前章节证据，原备份保留")
                        }catch(e:kotlinx.coroutines.CancellationException){throw e}
                        catch(_:Exception){reasons.add("角色缓存暂不能排队，保留原备份")}
                    }
                    if(ai){
                        checkpoint()
                        val fresh=appCtx.defaultSharedPreferences.all
                        val state=RestoreAiPrivateState.restoreWithArchive(appDb,dir,q,source,knowledge,plugins,installed,
                            fresh,true,decrypt,local::encryptBase64,local::decryptStr,{appCtx.defaultSharedPreferences.all},
                            AppConfig::commitRestoredAiPrivateState,::busy)
                        val memory=RestoreAiMemoryReferences.restoreWithArchive(appDb,dir,q,source,knowledge,state,true,
                            decrypt,local::encryptBase64,local::decryptStr,{appCtx.defaultSharedPreferences.all},::busy)
                        privateComplete=state.pendingFiles.isEmpty()&&memory.pendingFiles.isEmpty()&&memory.waitingSummaries==0&&
                            markComplete(archive,"private",local)
                        if(!privateComplete)reasons.add("私人AI/记忆或章节摘要仍待身份或内容核验")
                    }
                    if(exec||runtime){
                        checkpoint()
                        val freshPrefs=appCtx.defaultSharedPreferences.all
                        val execFresh=RestoreExecutableRules.preview(appDb,dir,archive,freshPrefs,decrypt,
                            io.legado.app.help.CacheManager::getFromMemory)
                        // Prior private/source/provider actions never authorize changed script/runtime targets.
                        if(execFresh.fingerprint!=continued.exec.fingerprint||execFresh.runtimeFingerprint!=continued.exec.runtimeFingerprint||busy()){
                            reasons.add("脚本或运行期目标已变化，请再次预览")
                        }else{
                            val runtimeCrypto=if(runtime&&!BackupConfig.ignoreSourceRuntime)runtimeCryptoOrNull()else null
                            val runtimeAllowed=runtime&&runtimeCrypto!=null
                            val result=if(exec)RestoreExecutableRules.restoreWithArchive(appDb,dir,q,source,knowledge,true,runtimeAllowed,
                                freshPrefs,decrypt,local::encryptBase64,local::decryptStr,{appCtx.defaultSharedPreferences.all},
                                {e,layout->io.legado.app.ui.book.read.ReadMenuButtonConfig.commitRestoredLayout(appCtx,e,layout)},::busy)
                            else if(continued.runtimeNeedsDefinitions)RestoreExecutableRules.proveExistingWithArchive(appDb,dir,q,archive,decrypt,local::encryptBase64,local::decryptStr)
                            else RestoreExecutableRules.Result(emptySet(),emptyMap(),emptyMap(),0)
                            if(runtime){
                                val input=RestoreExecutableRules.loadRuntime(dir,decrypt)
                                val runtimeOk=if(input.names.isEmpty())input.valid&&runtimeAllowed else
                                    input.valid&&input.snapshot!=null&&!busy()&&
                                    (runtimeCrypto?.let{crypto->
                                        RestoreMappedReferences.restoreRuntime(appDb,input.snapshot,source,
                                            result.paragraphs,result.buttons,crypto::encryptBase64,crypto::decryptStr,
                                            io.legado.app.help.CacheManager::getFromMemory,io.legado.app.help.CacheManager::deleteMemory,
                                            q,local::encryptBase64,local::decryptStr,input.originalNamespaces,execFresh.runtimeFingerprint)
                                    }?:false)
                                runtimeComplete=runtimeOk&&result.pendingFiles.isEmpty()&&markComplete(archive,"runtime",local)
                                if(!runtimeComplete)reasons.add("部分运行期资料仍待核验")
                            }
                            if(exec){
                                executableComplete=result.pendingFiles.isEmpty()&&markComplete(archive,"executable",local)
                                if(!executableComplete)reasons.add("部分脚本/布局仍待单独确认")
                            }
                        }
                    }
                }
                if(appearanceSelected.isNotEmpty()){
                    checkpoint()
                    val result=applyAppearance(value,appearanceSelected,local,checkpoint)
                    applied+=result.first;appearanceFieldsApplied=result.second.first;reasons+=result.second.second
                }
                PendingSectionOutcome(applied,sourceApplied,privateComplete,executableComplete,runtimeComplete,reasons,appearanceFieldsApplied,roleCachesQueued,bgmTracksApplied,cloudAccountsApplied)
            }finally{clearOwnedPreview()} // exact retained archive remains until explicit user discard
        }}

    /** Old callers have no approval for executable definitions. */
    suspend fun restore(context:Context,uri:Uri) {
        val value=prepareLocal(context,uri)
        try { commitPrepared(value,emptySet()) } finally {
            withContext(kotlinx.coroutines.NonCancellable){discardPrepared(value)}
        }
    }

    // Former direct extracted-directory restore entry removed. No production caller
    // remains; actual archive owner/consent/retention must precede restored writes.

    private suspend fun restoreLockedInside(path:String,allowRemoteAssets:Boolean,
        preview:RestoreSourceApproval.Preview?,approved:Set<String>,aiApproved:Boolean,execApproved:Boolean,runtimeApproved:Boolean,
        executablePreview:RestoreExecutableRules.Preview?,archiveDecrypt:(String)->String,local:BackupAES,protectedArchive:Boolean):Boolean =
        AppearanceRestoreOwnership.withOperation {
            val targets=RestoreJournal.buildSnapshotTargets(path).toMutableList()
            // Legacy archives may contain the reader bg directory. Snapshot it
            // only for a local import; ordinary cloud behavior is unchanged.
            if(!allowRemoteAssets && File(path,"bg").isDirectory) targets.add(appCtx.externalFiles.getFile("bg"))
            val journalGeneration = RestoreJournal.begin(targets.distinctBy { it.absolutePath })
            // Restores may replace HTTP source IDs or grouping preferences. Retire
            // session-local undo before writes, then refresh even on rollback.
            io.legado.app.help.readaloud.speech.TtsEngineMetadataStore.onHttpGroupingPreferencesRestored()
            try {
                val complete = restore(path,allowRemoteAssets,preview,approved,aiApproved,execApproved,runtimeApproved,executablePreview,archiveDecrypt,local,protectedArchive)
                RestoreJournal.markPendingValidation(journalGeneration)
                complete
            } catch (e: Throwable) {
                RestoreJournal.rollbackNow(
                    "恢复过程异常（保留原备份与待处理映射）",
                    journalGeneration
                )
                throw e
            } finally {
                io.legado.app.help.readaloud.speech.TtsEngineMetadataStore.onHttpGroupingPreferencesRestored()
            }
        }

    private suspend fun restore(path:String,allowRemoteAssets:Boolean,
        preview:RestoreSourceApproval.Preview?,approved:Set<String>,aiApproved:Boolean,execApproved:Boolean,runtimeApproved:Boolean,
        executablePreview:RestoreExecutableRules.Preview?,archiveDecrypt:(String)->String,local:BackupAES,protectedArchive:Boolean):Boolean {
        val aes = local
        val legacyIssues = linkedSetOf<String>()
        val backupDir = File(path)
        // Parse once before any source/identity writes, no ContextImpl path
        // reflection and no malformed-config fallback to an empty map.
        val rawConfig=BackupPreferenceXml.read(File(backupDir,"config.xml"))
        val rawVideo=BackupPreferenceXml.read(File(backupDir,"videoConfig.xml"))
        val quarantineDir = File(appCtx.filesDir,"restore-quarantine")
        val dependencySections = mutableListOf<ExtendedFeatureBackup.Section>()
        fun defer(name:String, fileName:String) {
            dependencySections += ExtendedFeatureBackup.deferFile(name,File(backupDir,fileName),quarantineDir,
                { aes.encryptBase64(it) },{ aes.decryptStr(it) })
        }
        val localPreferences=appCtx.defaultSharedPreferences.all
        val sourcePreview=preview ?: RestoreSourceApproval.previewWithArchive(appDb,backupDir,quarantineDir,
            extractedHash(backupDir),localPreferences,archiveDecrypt,aes::decryptStr)
        // Consent is checked against fresh DB/metadata state inside the actual
        // Room transaction before any source declaration is inserted.
        if(preview!=null) check(!playbackActive()) {"请先结束正在播放或朗读的内容，再恢复备份"}
        val sourceResult=RestoreSourceApproval.applyWithArchive(appDb,backupDir,quarantineDir,
            sourcePreview,approved,localPreferences,archiveDecrypt,aes::encryptBase64,aes::decryptStr)
        val httpMapping=sourceResult.http
        if(RestoreSourceApproval.Kind.HTTP in sourceResult.pending || !httpMapping.valid) {
            defer("HTTP 音源",RestoreIdentityPlan.HTTP_FILE)
            defer("音源身份资料",RestoreIdentityPlan.EVIDENCE_FILE)
            if(!httpMapping.valid) legacyIssues.add("HTTP 音源身份资料无法核验")
        }
        if(RestoreSourceApproval.Kind.BOOK in sourceResult.pending) defer("书源规则待确认或需启用",RestoreSourceApproval.BOOK_FILE)
        if(RestoreSourceApproval.Kind.RSS in sourceResult.pending) defer("订阅源规则待确认或需启用",RestoreSourceApproval.RSS_FILE)
        // Protect the local catalogue before any old route or runtime key can be read.
        val installedIdentities = runCatching {
            io.legado.app.help.readaloud.plugin.TtsPluginManager.installedTrustIdentities()
        }.getOrElse {
            legacyIssues.add("插件本机签名核验")
            emptyMap()
        }
        val extended = BgmAssetOwnership.withOperation {
            ExtendedFeatureBackup.restoreAllWithArchive(
                db = appDb, backupDir = backupDir, quarantineDir = quarantineDir,
                archiveDecrypt=archiveDecrypt, localEncrypt=aes::encryptBase64, localDecrypt=aes::decryptStr,
                installedIdentities = installedIdentities,
                localPreferences = localPreferences, deferPrivateAi=false, deferExecutable=false
            )
        }
        // No broad refresh: it may load plugins and notify/start a reader.
        if(extended.pluginsChanged || File(path,ExtendedFeatureBackup.TTS_PLUGINS_FILE).isFile) {
            runCatching {
                io.legado.app.help.readaloud.plugin.TtsPluginManager.reconcileRestoredTrust(installedIdentities)
            }.onFailure { legacyIssues.add("插件信任撤销检查失败") }
        }
        // Typed records are restored before book/global routes. Conflicting
        // local settings are never written by the ordinary preference loop.
        val incomingPreferences=rawConfig.filterKeys{BackupConfig.keyIsNotIgnore(it)}
        val typed=RestoreMappedReferences.planPreferences(appDb,incomingPreferences,localPreferences,httpMapping,
            extended.pluginIdentities,installedIdentities,sourceResult.allocatedHttpIds)
        val typedDeferred=typed.deferred.toMutableSet()
        val metadata=typed.updates.filterKeys{it!=PreferKey.ttsEngine}
        val metadataExpected=RestoreMappedReferences.typedKeys.filter{
            it!=PreferKey.ttsEngine && it!=PreferKey.ttsFollowSys
        }.associateWith{localPreferences[it]}
        if(metadata.isNotEmpty()) {
            val stillTargets=appDb.runInTransaction(java.util.concurrent.Callable {
                RestoreMappedReferences.targetProof(appDb,httpMapping,extended.pluginIdentities)==typed.targetProof
            })
            val saved=if(playbackActive() || !stillTargets)false else
                io.legado.app.help.readaloud.speech.TtsEngineMetadataStore.commitRestoredPreferences(metadataExpected,metadata)
            if(!saved) typedDeferred.addAll(metadata.keys)
        }
        typed.updates[PreferKey.ttsEngine]?.let { target ->
            val policy=appCtx.defaultSharedPreferences.all
            val mapped=appDb.runInTransaction(java.util.concurrent.Callable {
                RestoreMappedReferences.mapRoute(appDb,incomingPreferences[PreferKey.ttsEngine] as? String,
                    httpMapping,extended.pluginIdentities,installedIdentities,policy)
            })
            if(playbackActive() || mapped!=target || typedDeferred.any{
                    it==PreferKey.ttsHttpArchivedSources || it==PreferKey.ttsDisabledPluginEngines || it==PreferKey.ttsPluginSpeakerPolicy
                } || !AppConfig.restoreTtsEngineIfUnchanged(localPreferences[PreferKey.ttsEngine],target))
                typedDeferred.add(PreferKey.ttsEngine)
        }
        typed.followSystemSpeed?.let { restored ->
            val prefs=appCtx.defaultSharedPreferences
            // Actual generic setting writer has no shared CAS lock; only fill
            // an absent preference, rechecked immediately before commit.
            if(playbackActive() || prefs.contains(PreferKey.ttsFollowSys) ||
                !prefs.edit().putBoolean(PreferKey.ttsFollowSys,restored).commit())
                typedDeferred.add(PreferKey.ttsFollowSys)
        }
        if(typedDeferred.isNotEmpty()) defer("朗读设置或音源配置待确认","config.xml")
        // Actual book bindings use the same verified map plus final management
        // policy. Never load a plugin or start a synthesis during restore.
        restoreBooks(path,sourceResult,extended.pluginIdentities,installedIdentities,
            onDeferred = { defer("书籍朗读绑定","bookshelf.json") }) {
            legacyIssues.add("书架")
        }
        fileToListT<Bookmark>(path, "bookmark.json") { legacyIssues.add("bookmark.json") }?.let {
            insertRestored(it) { items -> appDb.bookmarkDao.insert(*items) }
        }
        fileToListT<BookGroup>(path, "bookGroup.json") { legacyIssues.add("bookGroup.json") }?.let {
            insertRestored(it) { items -> appDb.bookGroupDao.insert(*items) }
        }
        fileToListT<RssStar>(path, "rssStar.json") { legacyIssues.add("rssStar.json") }?.let { rows ->
            val safe=rows.filter { it.origin !in sourceResult.blockedRssKeys }
            if(safe.size!=rows.size) defer("订阅收藏来源待核验","rssStar.json")
            insertRestored(safe) { items -> appDb.rssStarDao.insert(*items) }
        }
        fileToListT<ReplaceRule>(path, "replaceRule.json") { legacyIssues.add("replaceRule.json") }?.let {
            insertRestored(it) { items -> appDb.replaceRuleDao.insert(*items) }
        }
        fileToListT<SearchKeyword>(path, "searchHistory.json") { legacyIssues.add("searchHistory.json") }?.let {
            insertRestored(it) { items -> appDb.searchKeywordDao.insert(*items) }
        }
        fileToListT<RuleSub>(path, "sourceSub.json") { legacyIssues.add("sourceSub.json") }?.let {
            insertRestored(it) { items -> appDb.ruleSubDao.insert(*items) }
        }
        fileToListT<TxtTocRule>(path, "txtTocRule.json") { legacyIssues.add("txtTocRule.json") }?.let {
            insertRestored(it) { items -> appDb.txtTocRuleDao.insert(*items) }
        }
        fileToListT<DictRule>(path, "dictRule.json") { legacyIssues.add("dictRule.json") }?.let {
            insertRestored(it) { items -> appDb.dictRuleDao.insert(*items) }
        }
        fileToListT<KeyboardAssist>(path, "keyboardAssists.json") { legacyIssues.add("keyboardAssists.json") }?.let {
            appDb.keyboardAssistsDao.deleteAll() //先删除所有,保证和备份数据一样
            insertRestored(it) { items -> appDb.keyboardAssistsDao.insert(*items) }
        }
        defer("定时任务","autoTask.json")
        fileToListT<ReadRecord>(path, "readRecord.json") { legacyIssues.add("readRecord.json") }?.let {
            it.forEach { readRecord ->
                //判断是不是本机记录
                if (readRecord.deviceId != androidId) {
                    appDb.readRecordDao.insert(readRecord)
                } else {
                    val time = appDb.readRecordDao
                        .getReadTime(readRecord.deviceId, readRecord.bookName)
                    if (time == null || time < readRecord.readTime) {
                        appDb.readRecordDao.insert(readRecord)
                    }
                }
            }
        }
        val knowledgeNames=mapOf(Backup.bookCharactersFileName to "角色资料待确认",
            Backup.bookCharacterRelationsFileName to "角色关系待确认",
            Backup.knowledgeRecordsFileName to "知识或撤销历史待确认",
            Backup.knowledgeSpeakerGroupsFileName to "角色音色分组待确认",
            RestoreKnowledgeReferences.GROUP_IDENTITY_FILE to "角色音色组身份待核验",
            "bookshelf.json" to "书籍身份待核验")
        val knowledge=if(playbackActive())
            RestoreKnowledgeReferences.Result(knowledgeNames.keys.filter{File(backupDir,it).isFile}.toSet(),
                emptyMap(),emptyMap(),emptySet(),emptyMap(),0)
            else RestoreKnowledgeReferences.restoreWithArchive(appDb,backupDir,quarantineDir,sourceResult,extended.pluginIdentities,
                installedIdentities,{appCtx.defaultSharedPreferences.all},archiveDecrypt,aes::encryptBase64,aes::decryptStr)
        knowledge.pending.forEach{name->defer(knowledgeNames[name]?:"角色引用待确认",name)}
        val aiPrivate=RestoreAiPrivateState.restoreWithArchive(appDb,backupDir,quarantineDir,sourceResult,knowledge,
            extended.pluginIdentities,installedIdentities,localPreferences,aiApproved,
            archiveDecrypt,aes::encryptBase64,aes::decryptStr,{appCtx.defaultSharedPreferences.all},
            AppConfig::commitRestoredAiPrivateState,{playbackActive()||RestoreAiPrivateState.active(appDb)})
        aiPrivate.pendingFiles.forEach{name->defer("私人AI资料待确认",name)}
        val aiMemory=RestoreAiMemoryReferences.restoreWithArchive(appDb,backupDir,quarantineDir,sourceResult,knowledge,aiPrivate,
            aiApproved,archiveDecrypt,aes::encryptBase64,aes::decryptStr,{appCtx.defaultSharedPreferences.all},
            {playbackActive()||RestoreAiPrivateState.active(appDb)})
        aiMemory.pendingFiles.forEach{name->defer("AI记忆或章节摘要待确认",name)}
        if(aiApproved&&aiPrivate.pendingFiles.isEmpty()&&aiMemory.pendingFiles.isEmpty()&&aiMemory.waitingSummaries==0 &&
            !markComplete(sourceResult.archiveDigest,"private",aes))legacyIssues.add("私人AI完成记录待核验")
        if(aiMemory.waitingSummaries>0)legacyIssues.add("已保存待核验章节摘要 ${aiMemory.waitingSummaries} 项，正常打开对应章节后核验")

        // Expanded group preferences use encrypted old-ID proof, not array
        // position or names. Only new groups inherit old expansion state.
        if(PreferKey.ttsSpeakerGroupExpandedIds in incomingPreferences) {
            val key=PreferKey.ttsSpeakerGroupExpandedIds
            val (mapped,complete)=RestoreKnowledgeReferences.expandedGroups(
                incomingPreferences[key],localPreferences[key],knowledge)
            val saved=mapped==null || (!playbackActive() &&
                io.legado.app.help.readaloud.speech.TtsEngineMetadataStore.commitRestoredPreferences(
                    mapOf(key to localPreferences[key]),mapOf(key to mapped)))
            if(!complete || !saved)defer("角色音色组展开设置待确认","config.xml")
        }
        // Avatar assets remain in the original archive; never overwrite by basename
        // before a verified character map exists.
        if(File(path,Backup.bookCharacterAvatarsDirName).isDirectory) legacyIssues.add("角色头像待身份核验，请保留原备份")
        if(serversNeedReview(backupDir,archiveDecrypt))defer("服务器配置待单独确认","servers.json")
        defer("直链上传规则待单独确认",DirectLinkUpload.ruleFileName)
        defer("封面规则待单独确认",BookCover.configFileName)
        // Protected appearance must await the actual typed installer; preserve本机 until then.
        if(protectedArchive) {
            if(File(path,ProtectedAppearanceAssets.DIRECTORY).exists() || File(path,ThemeConfig.configFileName).isFile ||
                File(path,ReadBookConfig.configFileName).isFile) legacyIssues.add("受保护外观资源待核验安装，请保留原备份")
        } else {
        // Legacy theme arrays also contain image/font paths; do not install raw.
        defer("主题资源待本机核验",ThemeConfig.configFileName)
        if(!allowRemoteAssets) restoreLocalBackgroundAssets(backupDir) {
            legacyIssues.add("背景资源同名冲突或不受支持，保留本机文件及原备份")
        }
        if (!BackupConfig.ignoreReadConfig) {
            File(path,EpubReaderTemplateStore.fileName).takeIf { it.isFile }?.let {
                EpubReaderTemplateStore.restoreJson(it.readText(Charsets.UTF_8))
            }
            if(!allowRemoteAssets) {
                restoreLocalReaderLayouts(backupDir) { fileName ->
                    defer("正文阅读背景待本机核验",fileName)
                }
            } else {
                // Preserve the original explicitly authorized cloud restore path.
                restoreFile(File(path, ReadBookConfig.configFileName), File(ReadBookConfig.configFilePath)) {
                    ReadBookConfig.initConfigs()
                }
                restoreFile(File(path, ReadBookConfig.shareConfigFileName), File(ReadBookConfig.shareConfigFilePath)) {
                    ReadBookConfig.initShareConfig()
                }
                listOf(ReadBookConfig.epubConfigFileName, ReadBookConfig.epubShareConfigFileName).forEach { name ->
                    restoreFile(File(path, name), File(appCtx.filesDir, name))
                }
                ReadBookConfig.initConfigs()
                ReadBookConfig.initShareConfig()
            }
        }
        if(allowRemoteAssets) restoreBackgroundAssets(path)
        restoreThemePackages(path)
        restoreNavigationIcons(path)
        restoreTopBarPackages(path)
        restoreCoverCollections(path)
        restoreVisualResourcePackages(path)
        }
        // Definitions/layout and runtime credentials are independently
        // consented. No runtime data is imported from a stale approval.
        val execCurrent=RestoreExecutableRules.preview(appDb,backupDir,sourceResult.archiveDigest,
            appCtx.defaultSharedPreferences.all,archiveDecrypt,io.legado.app.help.CacheManager::getFromMemory)
        val execUnchanged=executablePreview!=null&&execCurrent==executablePreview
        val runtimeCrypto=if(runtimeApproved&&execUnchanged&&!BackupConfig.ignoreSourceRuntime&&!playbackActive())
            runtimeCryptoOrNull() else null
        val runtimeAllowed=runtimeApproved&&execUnchanged&&runtimeCrypto!=null
        val execResult=RestoreExecutableRules.restoreWithArchive(appDb,backupDir,quarantineDir,sourceResult,knowledge,
            execApproved&&execUnchanged,runtimeAllowed,localPreferences,
            archiveDecrypt,aes::encryptBase64,aes::decryptStr,{appCtx.defaultSharedPreferences.all},
            {expected,layout->io.legado.app.ui.book.read.ReadMenuButtonConfig.commitRestoredLayout(appCtx,expected,layout)},
            {playbackActive()||RestoreAiPrivateState.active(appDb)})
        execResult.pendingFiles.forEach{name->defer("脚本或阅读菜单待确认",name)}
        var initialRuntimeComplete=runtimeAllowed&&!BackupConfig.ignoreSourceRuntime
        if(!BackupConfig.ignoreSourceRuntime) {
            val rt=RestoreExecutableRules.loadRuntime(backupDir,archiveDecrypt)
            if(rt.names.isNotEmpty()){
                val restored=runtimeAllowed&&rt.valid&&rt.snapshot!=null&&!playbackActive()&&
                    (runtimeCrypto?.let{crypto->
                        RestoreMappedReferences.restoreRuntime(appDb,rt.snapshot,sourceResult,
                            execResult.paragraphs,execResult.buttons,crypto::encryptBase64,crypto::decryptStr,
                            io.legado.app.help.CacheManager::getFromMemory,io.legado.app.help.CacheManager::deleteMemory,
                            quarantineDir,{aes.encryptBase64(it)},{aes.decryptStr(it)},rt.originalNamespaces,execCurrent.runtimeFingerprint)
                    }?:false)
                if(!restored)rt.names.forEach{name->defer("源运行期数据待确认",name)}
                initialRuntimeComplete=initialRuntimeComplete&&restored
            }
        }
        if(execApproved&&execUnchanged&&execResult.pendingFiles.isEmpty() &&
            !markComplete(sourceResult.archiveDigest,"executable",aes))legacyIssues.add("脚本完成记录待核验")
        if(initialRuntimeComplete&&execResult.pendingFiles.isEmpty() &&
            !markComplete(sourceResult.archiveDigest,"runtime",aes))legacyIssues.add("运行期完成记录待核验")
        val blockedPackageKeys = linkedSetOf<String>()
        if(File(backupDir,"config.xml").isFile) rawConfig.let { map ->
            val localPrefs = appCtx.defaultSharedPreferences
            val localValues = localPrefs.all
            val edit = localPrefs.edit()
            var dependentPreferenceDeferred = false
            if(!allowRemoteAssets) {
                fun incoming(key:String):String = (map[key].takeIf { BackupConfig.keyIsNotIgnore(key) }
                    ?: localValues[key])?.toString().orEmpty()
                listOf(false,true).forEach { night ->
                    val themeName=if(night) PreferKey.dNThemeName else PreferKey.dThemeName
                    val themeDir=if(night) PreferKey.dNThemeDirName else PreferKey.dThemeDirName
                    if((themeName in map || themeDir in map) &&
                        !ThemePackageManager.canRestoreLocalSelection(night,incoming(themeName),incoming(themeDir))) {
                        blockedPackageKeys.add(themeName);blockedPackageKeys.add(themeDir)
                    }
                    val top=if(night) PreferKey.topBarPackageNight else PreferKey.topBarPackageDay
                    if(top in map && !TopBarConfig.canRestoreLocalSelection(night,incoming(top))) blockedPackageKeys.add(top)
                    val bottom=if(night) PreferKey.navigationBarPackageNight else PreferKey.navigationBarPackageDay
                    if(bottom in map && !NavigationBarIconConfig.canRestoreLocalSelection(night,incoming(bottom))) blockedPackageKeys.add(bottom)
                }
            }

            map.forEach { (key, value) ->
                if (BackupConfig.keyIsNotIgnore(key) &&
                    key != PreferKey.ttsSpeechRatePercent &&
                    key != PreferKey.advancedTitleLottieJson &&
                    key != PreferKey.advancedTitleLottiePath
                ) {
                    if(key in protectedConnectionKeys || key in unverifiedDirectAppearanceKeys || protectedArchive && key in protectedAppearanceKeys) {
                        if(value!=localValues[key])dependentPreferenceDeferred=true
                        return@forEach
                    }
                    if(key in blockedPackageKeys) {
                        dependentPreferenceDeferred=true
                        return@forEach
                    }
                    if(!allowRemoteAssets && key in backgroundAssetDirNames && value is String && value.isNotBlank()) {
                        val available=RestoreIdentityPlan.resolveLocalAsset(value,localValues[key] as? String,
                            appCtx.externalFiles.getFile(key),File(backupDir,key))
                        if(available == null) {
                            dependentPreferenceDeferred = true
                            return@forEach
                        }
                        edit.putString(key,available.absolutePath)
                        return@forEach
                    }
                    if(key in RestoreMappedReferences.typedKeys || key==PreferKey.ttsSpeakerGroupExpandedIds ||
                        key in RestoreAiPrivateState.keys || key==PreferKey.readMenuButtonLayout) return@forEach
                    if(RestoreIdentityPlan.isDeferredPreference(key)) {
                        // Never let generic preference restoration bypass identity
                        // checks or downgrade a user's local trust/policy/layout.
                        if(RestoreIdentityPlan.requiresPendingPreference(key,value,localValues[key],httpMapping))
                            dependentPreferenceDeferred = true
                        return@forEach
                    }
                    putPreferenceValue(edit,key,value)
                }
            }
            // Old backups must clear a newer exact-rate override in the same transaction.
            val exact = io.legado.app.help.readaloud.speech.GlobalSpeechRateScale
                .restoredBackupPercent(map[PreferKey.ttsSpeechRate], map[PreferKey.ttsSpeechRatePercent])
            if (exact != null) {
                edit.putInt(PreferKey.ttsSpeechRatePercent, exact)
                edit.putInt(PreferKey.ttsSpeechRate,
                    io.legado.app.help.readaloud.speech.GlobalSpeechRateScale.legacyRaw(exact))
            } else if (map.containsKey(PreferKey.ttsSpeechRate)) {
                edit.remove(PreferKey.ttsSpeechRatePercent)
            }
            if(dependentPreferenceDeferred) defer("依赖音源、角色、任务或未齐资源的设置","config.xml")
            check(edit.commit()) { "恢复普通设置保存失败" }
        }
        if(!protectedArchive) normalizeBackgroundPrefs(allowRemoteAssets) { legacyIssues.add("背景图片待本机资源核验") }
        // The restored preferences can point at a different font folder, and any cached
        // lookup from before the restore would now be answering for the wrong one.
        io.legado.app.help.AppFont.invalidateFontList()
        ReaderDataRepair.repairAfterRestore()
        if(!BackupConfig.ignoreReadConfig && allowRemoteAssets) restoreReadConfigBackgrounds(allowRemoteAssets) {
            legacyIssues.add("正文背景缺少本机资源，请保留原备份")
        }
        ReaderDataRepair.repairAfterRestore()
        if(!protectedArchive) restoreAppliedUiPackages(allowRemoteAssets,blockedPackageKeys) { legacyIssues.add("外观资源未完整恢复") }
        if(File(backupDir,"videoConfig.xml").isFile) {
            val edit=appCtx.getSharedPreferences(VIDEO_PREF_NAME, Context.MODE_PRIVATE).edit()
            rawVideo.filterKeys{it !in RestoreAiPrivateState.keys && it!=PreferKey.readMenuButtonLayout && it !in protectedConnectionKeys}.forEach{(key,value)->
                putPreferenceValue(edit,key,value)
            }
            check(edit.commit()){"视频设置未保存"}
        }
        // Imported tasks remain inert and this restore does not start their service.
        withContext(Main) {
            delay(100)
            if (!BuildConfig.DEBUG) {
                LauncherIconHelp.changeIcon(appCtx.getPrefString(PreferKey.launcherIcon))
            }
            ThemeConfig.applyDayNight(appCtx)
        }
        val dependencyReport = ExtendedFeatureBackup.Report(dependencySections,false)
        val complete = extended.complete && dependencyReport.complete && legacyIssues.isEmpty()
        if (complete) appCtx.toastOnUi(R.string.restore_success)
        else {
            val details = listOf(extended.summary(),dependencyReport.summary(),legacyIssues.joinToString("、")).filter { it.isNotBlank() }.joinToString("；")
            AppLog.put("恢复部分完成，原备份需保留：$details")
            appCtx.toastOnUi("恢复部分完成，原备份需保留：$details")
        }
        return complete
    }

    internal fun putPreferenceValue(
        edit: SharedPreferences.Editor,
        key: String,
        value: Any?
    ) {
        when (value) {
            is Int -> edit.putInt(key, value)
            is Boolean -> edit.putBoolean(key, value)
            is Long -> edit.putLong(key, value)
            is Float -> edit.putFloat(key, value)
            is String -> edit.putString(key, value)
            is Set<*> -> edit.putStringSet(key, value.mapNotNull { it?.toString() }.toSet())
        }
    }

    private inline fun <reified T> insertRestored(
        items: List<T>,
        insert: (Array<T>) -> Unit
    ) {
        items.chunked(RESTORE_INSERT_BATCH_SIZE).forEach { chunk ->
            insert(chunk.toTypedArray())
        }
    }

    private inline fun <reified T> fileToListT(path: String, fileName: String, onFailure: ()->Unit = {}): List<T>? {
        try {
            val file = File(path, fileName)
            if (file.exists()) {
                LogUtils.d(TAG, "阅读恢复备份 $fileName 文件大小 ${file.length()}")
                FileInputStream(file).use {
                    return GSON.fromJsonArray<T>(it).getOrThrow().also { list ->
                        LogUtils.d(TAG, "阅读恢复备份 $fileName 列表大小 ${list.size}")
                    }
                }
            } else {
                LogUtils.d(TAG, "阅读恢复备份 $fileName 文件不存在")
            }
        } catch (e: Exception) {
            onFailure()
            AppLog.put("$fileName\n读取解析出错\n${e.localizedMessage}", e)
            appCtx.toastOnUi("$fileName\n读取文件出错\n${e.localizedMessage}")
        }
        return null
    }

    private fun restoreBooks(path:String,source:RestoreSourceApproval.Result,
        plugins:ExtendedFeatureBackup.PluginIdentityMap,installed:Map<String,String>,
        onDeferred:()->Unit,onFailure:()->Unit) {
        val mapping=source.http
        fun route(raw:String?):String? = RestoreMappedReferences.mapRoute(appDb,raw,mapping,plugins,installed,
            appCtx.defaultSharedPreferences.all)
        fun provenOrigin(book:Book):Boolean = book.isLocal || source.bookProofs[book.origin]?.let{ proof ->
            appDb.bookSourceDao.getBookSource(book.origin)?.let{RestoreSourceApproval.contract(it)==proof}
        }==true
        val fileName = "bookshelf.json"
        try {
            val file = File(path, fileName)
            if (file.exists()) {
                LogUtils.d(TAG, "阅读恢复备份 $fileName 文件大小 ${file.length()}")
                val pendingNewBooks = ArrayList<Pair<Book,String?>>(RESTORE_INSERT_BATCH_SIZE)
                val ignoreLocalBook = BackupConfig.ignoreLocalBook
                var restoredCount = 0
                var deferred = false
                fun flushNewBooks() {
                    if (pendingNewBooks.isEmpty()) return
                    appDb.runInTransaction {
                        val ready = pendingNewBooks.mapNotNull { (book,original) ->
                            val final=route(original)
                            val valid = !appDb.bookDao.has(book.bookUrl) && provenOrigin(book) &&
                                (original.isNullOrBlank() || final!=null)
                            if(!valid){deferred=true;null}
                            else book.apply{setTtsEngine(final)}
                        }
                        if(ready.isNotEmpty()) appDb.bookDao.insert(*ready.toTypedArray())
                    }
                    pendingNewBooks.clear()
                }
                forEachBookBackup(file, onError = { _, _ -> onFailure() }) { index, book ->
                    book.upType()
                    if (book.isLocal) {
                        book.coverUrl = LocalBook.getCoverPath(book)
                        if (ignoreLocalBook) return@forEachBookBackup
                    }
                    if(book.origin in source.blockedBookKeys) { deferred=true;return@forEachBookBackup }
                    val rawRoute=book.getTtsEngine()
                    val importNew = appDb.runInTransaction(java.util.concurrent.Callable {
                        if(!provenOrigin(book)){deferred=true;return@Callable false}
                        val localBook = appDb.bookDao.getBook(book.bookUrl)
                        val importedRoute = book.getTtsEngine()
                        val mappedRoute = route(importedRoute)
                        if(localBook != null) {
                            // Read local user intent and update inside the same DB transaction.
                            if(localBook.origin!=book.origin){deferred=true;return@Callable false}
                            if(!importedRoute.isNullOrBlank() && (mappedRoute == null ||
                                    mappedRoute != localBook.getTtsEngine())) deferred = true
                            book.setTtsEngine(localBook.getTtsEngine())
                            appDb.bookDao.update(book)
                            false
                        } else if(!importedRoute.isNullOrBlank()) {
                            if(mappedRoute == null) {
                                deferred = true
                                false
                            } else {
                                book.setTtsEngine(mappedRoute)
                                true
                            }
                        } else true
                    })
                    if(importNew) {
                        pendingNewBooks.add(book to rawRoute)
                        if(pendingNewBooks.size >= RESTORE_INSERT_BATCH_SIZE) flushNewBooks()
                    }
                    restoredCount++
                }
                flushNewBooks()
                if(deferred) onDeferred()
                LogUtils.d(TAG, "阅读恢复备份 $fileName 列表大小 $restoredCount")
            } else {
                LogUtils.d(TAG, "阅读恢复备份 $fileName 文件不存在")
            }
        } catch (e: Exception) {
            onFailure()
            AppLog.put("$fileName\n读取解析出错\n${e.localizedMessage}", e)
            appCtx.toastOnUi("$fileName\n读取文件出错\n${e.localizedMessage}")
        }
    }

    internal fun forEachBookBackup(
        file: File,
        onError: (Int, Throwable) -> Unit = { index, error ->
            AppLog.put(
                "bookshelf.json 第${index + 1}项读取失败\n${error.localizedMessage}",
                error
            )
        },
        onBook: (Int, Book) -> Unit
    ) {
        file.reader(Charsets.UTF_8).buffered().use { input ->
            JsonReader(input).use { reader ->
                reader.beginArray()
                var index = 0
                while (reader.hasNext()) {
                    val currentIndex = index++
                    val element = JsonParser.parseReader(reader)
                    val bookJson = element.deepCopy()
                    sanitizeBookJson(bookJson)
                    runCatching {
                        GSON.fromJson(bookJson, Book::class.java)
                    }.onSuccess { book ->
                        if (book != null) onBook(currentIndex, book)
                    }.onFailure { error ->
                        onError(currentIndex, error)
                    }
                }
                reader.endArray()
            }
        }
    }

    private fun sanitizeBookJson(element: JsonElement) {
        if (!element.isJsonObject) {
            return
        }
        val bookJson = element.asJsonObject
        val readConfig = bookJson.get("readConfig") ?: return
        if (!readConfig.isJsonObject) {
            bookJson.remove("readConfig")
            return
        }
        sanitizeReadConfigJson(readConfig.asJsonObject)
    }

    private fun sanitizeReadConfigJson(readConfig: JsonObject) {
        val startDate = readConfig.get("startDate") ?: return
        if (startDate.isJsonPrimitive && startDate.asJsonPrimitive.isString) {
            val legacyStartDate = runCatching {
                JsonParser.parseString(startDate.asString)
            }.getOrNull()
            if (legacyStartDate?.isJsonObject == true && legacyStartDate.asJsonObject.isValidLocalDateJson()) {
                readConfig.add("startDate", legacyStartDate)
            } else {
                readConfig.remove("startDate")
            }
        } else if (startDate.isJsonObject && !startDate.asJsonObject.isValidLocalDateJson()) {
            readConfig.remove("startDate")
        }
    }

    private fun JsonObject.isValidLocalDateJson(): Boolean {
        val year = getIntOrNull("year") ?: return true
        val month = getIntOrNull("month") ?: return true
        val day = getIntOrNull("day") ?: return true
        return year > 0 && month in 1..12 && day in 1..31
    }

    private fun JsonObject.getIntOrNull(name: String): Int? {
        val value = get(name)?.takeIf { it.isJsonPrimitive } ?: return null
        return runCatching { value.asInt }.getOrNull()
    }

    private fun restoreBackgroundAssets(path: String) {
        backgroundAssetDirNames.forEach { dirName ->
            restorePackageDirectory(File(path, dirName), appCtx.externalFiles.getFile(dirName))
        }
    }

    private fun restoreLocalBackgroundAssets(backupDir:File,onConflict:()->Unit) {
        (backgroundAssetDirNames.toList()+"bg").forEach { name ->
            if(!mergeLocalBackgroundDirectory(File(backupDir,name),appCtx.externalFiles.getFile(name))) onConflict()
        }
    }

    /**
     * A local archive must not replace the entire existing background library.
     * Only direct genuine managed files are merged. Verified same bytes are
     * reused; a colliding filename with different contents stays untouched.
     */
    internal fun mergeLocalBackgroundDirectory(sourceDir:File,targetDir:File):Boolean {
        if(!sourceDir.exists() && !java.nio.file.Files.isSymbolicLink(sourceDir.toPath())) return true
        val sourceParent=sourceDir.parentFile?.canonicalFile ?: return false
        val targetParent=targetDir.parentFile?.canonicalFile ?: return false
        val source=sourceDir.canonicalFile
        val target=targetDir.canonicalFile
        if(source.parentFile!=sourceParent || target.parentFile!=targetParent ||
            java.nio.file.Files.isSymbolicLink(sourceDir.toPath()) || java.nio.file.Files.isSymbolicLink(targetDir.toPath()) ||
            !source.isDirectory || (target.exists() && !target.isDirectory)) return false
        if(!target.isDirectory && !target.mkdirs()) return false
        var complete=true
        val entries=source.listFiles() ?: return false
        entries.forEach { asset ->
            val canonical=asset.canonicalFile
            val destination=File(target,asset.name)
            if(java.nio.file.Files.isSymbolicLink(asset.toPath()) || canonical.parentFile!=source || !canonical.isFile ||
                java.nio.file.Files.isSymbolicLink(destination.toPath()) || destination.canonicalFile.parentFile!=target) {
                complete=false
                return@forEach
            }
            if(destination.exists()) {
                if(!RestoreIdentityPlan.sameFileBytes(canonical,destination)) complete=false
                return@forEach
            }
            val stage=File.createTempFile(".restore-bg-",".part",target)
            try {
                canonical.inputStream().use { input ->
                    FileOutputStream(stage).use { output ->
                        input.copyTo(output)
                        output.fd.sync()
                    }
                }
                check(RestoreIdentityPlan.sameFileBytes(canonical,stage)) { "背景资源校验失败" }
                try {
                    // Same directory, no REPLACE_EXISTING: publish complete
                    // verified bytes, never intentionally overwrite a live file.
                    java.nio.file.Files.move(stage.toPath(),destination.toPath())
                } catch(_:java.nio.file.FileAlreadyExistsException) {
                    if(!RestoreIdentityPlan.sameFileBytes(canonical,destination)) complete=false
                    return@forEach
                }
                // If installation itself fails verification, let RestoreJournal
                // roll back instead of reporting a misleading partial success.
                check(RestoreIdentityPlan.sameFileBytes(canonical,destination)) { "背景资源安装校验失败" }
            } finally {stage.delete()}
        }
        return complete
    }

    /**
     * A local archive's reader styles contain paths, not portable asset
     * identities. Project each persisted native/EPUB slot before atomically
     * installing the JSON; never load an unverified URL/path into ReadBookConfig.
     */
    private fun restoreLocalReaderLayouts(backupDir:File,onDeferred:(String)->Unit) {
        val local=ReadBookConfig.backupLayoutFiles()
        val managed=appCtx.externalFiles.getFile("bg")
        val archived=File(backupDir,"bg")
        local.forEach { (name,previousJson) ->
            val source=File(backupDir,name)
            if(!source.exists()) return@forEach
            val projected=try {
                val raw=RestoreIdentityPlan.readBounded(source)
                val incoming=requireNotNull(io.legado.app.utils.GSONStrict.fromJson(raw,JsonElement::class.java))
                val previous=requireNotNull(io.legado.app.utils.GSONStrict.fromJson(previousJson,JsonElement::class.java))
                val shared=name==ReadBookConfig.shareConfigFileName || name==ReadBookConfig.epubShareConfigFileName
                require(if(shared) incoming.isJsonObject && previous.isJsonObject else incoming.isJsonArray && previous.isJsonArray)
                val incomingSlots=if(shared) listOf(incoming.asJsonObject) else incoming.asJsonArray.map { it.asJsonObject }
                val previousSlots=if(shared) listOf(previous.asJsonObject) else previous.asJsonArray.map { it.asJsonObject }
                // The reader requires at least five styles. A malformed/truncated
                // list must not trigger its resetAll fallback after restore.
                require(shared || incomingSlots.size>=5)
                incomingSlots.forEach { requireNotNull(GSON.fromJson(it,ReadBookConfig.Config::class.java)) }
                var deferred=false
                fun safeBackground(type:Int,value:String?,current:String?):String? = when(type) {
                    2 -> value?.let { RestoreIdentityPlan.resolveLocalAsset(it,current,managed,archived)?.absolutePath }
                    1 -> value?.takeIf { it.isNotBlank() && !it.contains("://") && !it.contains("..") &&
                        runCatching { appCtx.assets.open("bg/$it").use { true } }.getOrDefault(false) }
                    0 -> value?.takeIf { runCatching { android.graphics.Color.parseColor(it) }.isSuccess }
                    else -> null
                }
                incomingSlots.forEachIndexed { index,slot ->
                    val old=previousSlots.getOrNull(index)
                    // Legacy raw font paths have no cross-device identity.
                    val font=slot.get("textFont")?.takeUnless{it.isJsonNull}?.asString.orEmpty()
                    val oldFont=old?.get("textFont")?.takeUnless{it.isJsonNull}?.asString.orEmpty()
                    if(font.isNotBlank() && font!=oldFont){
                        deferred=true
                        slot.addProperty("textFont",oldFont)
                    }
                    for((typeKey,valueKey,fallback) in listOf(
                        Triple("bgType","bgStr","#EEEEEE"),
                        Triple("bgTypeNight","bgStrNight","#000000"),
                        Triple("bgTypeEInk","bgStrEInk","#FFFFFF")
                    )) {
                        val type=slot.get(typeKey)?.takeUnless { it.isJsonNull }?.asInt ?: 0
                        val value=slot.get(valueKey)?.takeUnless { it.isJsonNull }?.asString ?: fallback.takeIf { type==0 }
                        val oldType=old?.get(typeKey)?.takeUnless { it.isJsonNull }?.asInt ?: 0
                        val oldValue=old?.get(valueKey)?.takeUnless { it.isJsonNull }?.asString
                        val known=safeBackground(type,value,oldValue.takeIf { oldType==2 })
                        if(known!=null) {
                            // Keep original ordinary color/asset settings; only
                            // external file paths need the canonical projection.
                            if(type==2) slot.addProperty(valueKey,known)
                            continue
                        }
                        deferred=true
                        val safeOld=safeBackground(oldType,oldValue,oldValue)
                        slot.addProperty(typeKey,if(safeOld!=null) oldType else 0)
                        slot.addProperty(valueKey,safeOld ?: fallback)
                    }
                }
                GSON.toJson(incoming) to deferred
            } catch(e:kotlinx.coroutines.CancellationException) { throw e }
            catch(_:Exception) {
                // Invalid source does not replace this local layout.
                onDeferred(name)
                return@forEach
            }
            if(projected.second) onDeferred(name)
            val temporary=File.createTempFile("reader-restore-",".json",appCtx.cacheDir)
            try {
                temporary.writeText(projected.first,Charsets.UTF_8)
                // Install failures propagate to RestoreJournal rather than
                // being misreported as a harmless malformed incoming file.
                restoreFile(temporary,File(appCtx.filesDir,name))
            } finally { temporary.delete() }
        }
        ReadBookConfig.initConfigs()
        ReadBookConfig.initShareConfig()
    }

    private suspend fun restoreReadConfigBackgrounds(allowRemoteAssets:Boolean,onMissing:()->Unit) {
        val names = linkedSetOf<String>()
        fun collect(config: ReadBookConfig.Config) {
            readConfigBgFileName(config.bgType, config.bgStr)?.let(names::add)
            readConfigBgFileName(config.bgTypeNight, config.bgStrNight)?.let(names::add)
            readConfigBgFileName(config.bgTypeEInk, config.bgStrEInk)?.let(names::add)
        }
        ReadBookConfig.allLayoutConfigs().forEach(::collect)
        if (names.isEmpty()) return
        // Local ZIP restoration never lists or downloads an external resource.
        val bgDir=appCtx.externalFiles.getFile("bg")
        val local=names.mapNotNull { name -> bgDir.getFile(name).takeIf { it.isFile }?.let { name to it } }.toMap()
        val restored = if(allowRemoteAssets) local + AppCloudStorage.downBgs(names-local.keys) else local
        if(restored.keys.size < names.size) onMissing()
        if (restored.isEmpty()) return
        var changed = false
        fun normalize(config: ReadBookConfig.Config) {
            if (normalizeReadConfigBg(config, restored)) {
                changed = true
            }
        }
        ReadBookConfig.allLayoutConfigs().forEach(::normalize)
        if (!changed) return
        runCatching {
            ReadBookConfig.saveLayoutFiles()
        }.onFailure {
            AppLog.put("恢复正文背景图片配置出错\n${it.localizedMessage}", it)
        }
    }

    private fun normalizeReadConfigBg(
        config: ReadBookConfig.Config,
        restored: Map<String, File>
    ): Boolean {
        var changed = false
        fun restorePath(bgType: Int, bgStr: String): String? {
            val fileName = readConfigBgFileName(bgType, bgStr) ?: return null
            return restored[fileName]?.absolutePath
        }
        restorePath(config.bgType, config.bgStr)?.let {
            if (config.bgStr != it) {
                config.bgStr = it
                changed = true
            }
        }
        restorePath(config.bgTypeNight, config.bgStrNight)?.let {
            if (config.bgStrNight != it) {
                config.bgStrNight = it
                changed = true
            }
        }
        restorePath(config.bgTypeEInk, config.bgStrEInk)?.let {
            if (config.bgStrEInk != it) {
                config.bgStrEInk = it
                changed = true
            }
        }
        return changed
    }

    private fun readConfigBgFileName(bgType: Int, bgStr: String?): String? {
        if (bgType != 2) return null
        val value = bgStr?.trim().orEmpty()
        if (value.isBlank() || value.startsWith("http", ignoreCase = true)) return null
        return File(value).name.takeIf { it.isNotBlank() }
    }

    private fun restoreThemePackages(path: String) {
        restorePackageDirectory(File(path, "themePackages"), ThemePackageManager.rootDir)
    }

    private fun restoreNavigationIcons(path: String) {
        restorePackageDirectory(File(path, "navigationBarPackages"), NavigationBarIconConfig.rootDir)
    }

    private fun restoreTopBarPackages(path: String) {
        restorePackageDirectory(File(path, "topBarPackages"), TopBarConfig.rootDir)
    }

    private fun restoreVisualResourcePackages(path: String) {
        io.legado.app.help.reader.ReaderAssets.store.restoreFrom(
            File(path, io.legado.app.help.reader.ReaderAssets.BACKUP_DIR)
        )
        io.legado.app.help.book.highlight.HighlightRules.store.restoreFrom(
            File(path, io.legado.app.help.book.highlight.HighlightRules.BACKUP_DIR)
        )
        File(path, Backup.advancedTitlePackagesDirName)
            .takeIf { it.isDirectory }
            ?.let { sourceDir ->
                AdvancedTitlePackageManager.restorePackagesFrom(sourceDir)
            }
        restorePackageDirectory(
            sourceDir = File(path, Backup.bubblePackagesDirName),
            targetDir = BubblePackageManager.rootDir
        ) {
            BubblePackageManager.invalidateCurrentEntry()
        }
    }

    internal fun restorePackageDirectory(
        sourceDir: File,
        targetDir: File,
        afterRestore: () -> Unit = {}
    ) {
        if (!sourceDir.exists()) return
        // Complete and verify the copy before touching the live directory. Propagate any
        // install failure so restoreLocked can roll back the other journaled resources too.
        AdvancedTitleDirectoryRestorer(
            mutationLock = this,
            expectedTargetParent = requireNotNull(targetDir.parentFile),
            verifyInstalledRoot = { AdvancedTitleDirectoryTree.verifyEquivalent(sourceDir, it) },
            invalidateCache = afterRestore
        ).restore(sourceDir, targetDir)
    }

    /** The same non-destructive replacement is used when restoring journal snapshots. */
    internal fun restoreFile(source: File, requestedTarget: File, afterRestore: () -> Unit = {}) {
        if (!source.exists()) return
        require(source.isFile) { "备份配置文件无效：${source.name}" }
        val parent = requireNotNull(requestedTarget.parentFile).canonicalFile
        check(parent.isDirectory || parent.mkdirs()) { "无法创建恢复目录" }
        val target = AdvancedTitleDirectoryTree.resolveDirectChild(requestedTarget, parent)
        require(!target.exists() || target.isFile) { "恢复目标不是文件：${target.name}" }
        AdvancedTitleDirectoryTree.requireDisjoint(source, target)
        val staging = File(parent, ".${target.name}.staging-${UUID.randomUUID()}")
        val backup = File(parent, ".${target.name}.backup-${UUID.randomUUID()}")
        check(staging.createNewFile()) { "无法创建恢复临时文件" }
        try {
            val copied = FileOutputStream(staging).use { output ->
                val count = source.inputStream().use { it.copyTo(output) }
                output.fd.sync()
                count
            }
            check(copied == source.length() && staging.length() == copied) { "备份配置文件复制不完整" }
            BubbleDirectoryTransaction().install(target, staging, backup) { afterRestore() }
            if (!AdvancedTitleDirectoryRestorer.cleanupRestoreArtifacts(target)) {
                runCatching { AppLog.put("无法清理已恢复配置的临时文件：${target.name}") }
            }
        } finally {
            staging.delete()
        }
    }

    private suspend fun restoreAppliedUiPackages(allowRemoteAssets:Boolean,blocked:Set<String>,onFailure: ()->Unit) {
        kotlin.runCatching {
            if(!ThemePackageManager.restoreAppliedThemes(appCtx,allowRemoteAssets,
                skipLight=PreferKey.dThemeName in blocked,skipDark=PreferKey.dNThemeName in blocked)) onFailure()
        }.onFailure {
            onFailure()
            AppLog.put("恢复主题包出错\n${it.localizedMessage}", it)
        }
        listOf(false, true).forEach { isNight ->
            kotlin.runCatching {
                val key=if(isNight) PreferKey.topBarPackageNight else PreferKey.topBarPackageDay
                if(key in blocked || TopBarConfig.restoreApplied(isNight,allowRemoteAssets)==null) onFailure()
            }.onFailure {
                onFailure()
                AppLog.put("恢复顶栏包出错\n${it.localizedMessage}", it)
            }
            kotlin.runCatching {
                val key=if(isNight) PreferKey.navigationBarPackageNight else PreferKey.navigationBarPackageDay
                if(key in blocked || NavigationBarIconConfig.restoreApplied(isNight,allowRemoteAssets)==null) onFailure()
            }.onFailure {
                onFailure()
                AppLog.put("恢复底栏包出错\n${it.localizedMessage}", it)
            }
        }
        postEvent(EventBus.RECREATE, "")
        postEvent(EventBus.TOP_BAR_CHANGED, AppConfig.isNightTheme)
        postEvent(EventBus.NAVIGATION_BAR_CHANGED, AppConfig.isNightTheme)
    }
    private fun restoreCoverCollections(path: String) {
        restorePackageDirectory(File(path, "coverCollections"), CoverCollectionManager.rootDir)
    }

    private fun normalizeBackgroundPrefs(allowRemoteAssets:Boolean,onMissing:()->Unit) {
        val edit = appCtx.defaultSharedPreferences.edit()
        var changed = false
        backgroundAssetDirNames.forEach { key ->
            val current = appCtx.getPrefString(key) ?: return@forEach
            if (current.isBlank()) return@forEach
            if(current.startsWith("http",ignoreCase=true)) {
                // Local restore does not fetch or validate a remote URL.
                if(!allowRemoteAssets) onMissing()
                return@forEach
            }
            if (File(current).isFile) return@forEach
            if(!allowRemoteAssets) { onMissing(); return@forEach }
            val fileName = File(current).name.takeIf { it.isNotBlank() } ?: return@forEach
            val restoredFile = appCtx.externalFiles.getFile(key, fileName)
            if (restoredFile.isFile) {
                edit.putString(key, restoredFile.absolutePath)
                changed = true
            } else if(!allowRemoteAssets) onMissing()
        }
        if (changed) {
            edit.commit()
        }
    }

    private fun normalizeStringPrefs() {
        val stringKeys = setOf(
            PreferKey.language,
            PreferKey.themeMode,
            PreferKey.userAgent,
            PreferKey.customHosts,
            PreferKey.bookGroupStyle,
            PreferKey.bookshelfHiddenTags,
            PreferKey.bookshelfGroupTags,
            PreferKey.ttsEngine,
            PreferKey.prevKeys,
            PreferKey.nextKeys,
            PreferKey.mergedDiscoveryRssTarget,
            PreferKey.modernDiscoverySourceUrl,
            PreferKey.modernRssSourceUrl,
            PreferKey.aiProviderList,
            PreferKey.aiCurrentProviderId,
            PreferKey.aiModelConfigList,
            PreferKey.aiCurrentModelId,
            PreferKey.aiMcpServerList,
            PreferKey.aiChatSessionList,
            PreferKey.aiReadHistoryList,
            PreferKey.themePackageSyncTasks,
            PreferKey.aiCurrentChatSessionId,
            PreferKey.aiChatCompanionList,
            PreferKey.aiCurrentChatCompanionId,
            PreferKey.aiChatAutoSpeakEnabled,
            PreferKey.aiSystemPrompt,
            PreferKey.aiSkillPrompt,
            PreferKey.aiSkillList,
            PreferKey.aiWorldBookList,
            PreferKey.aiTavilyApiKey,
            PreferKey.aiTavilyBaseUrl,
            PreferKey.aiTavilySearchDepth,
            PreferKey.aiTavilyTopic,
            PreferKey.aiBaseUrl,
            PreferKey.aiApiKey,
            PreferKey.aiCurrentModel,
            PreferKey.aiModelList,
            PreferKey.bookshelfLayout,
            PreferKey.bookshelfSort,
            PreferKey.bookshelfReturnToTopAfterRead,
            PreferKey.bookExportFileName,
            PreferKey.bookImportFileName,
            PreferKey.episodeExportFileName,
            PreferKey.fontFolder,
            PreferKey.backupPath,
            PreferKey.webDavUrl,
            PreferKey.webDavAccount,
            PreferKey.webDavPassword,
            PreferKey.webDavDir,
            PreferKey.cloudStorageType,
            PreferKey.s3Endpoint,
            PreferKey.s3Region,
            PreferKey.s3Bucket,
            PreferKey.s3Prefix,
            PreferKey.s3AccessKey,
            PreferKey.s3SecretKey,
            PreferKey.s3SessionToken,
            PreferKey.s3Containers,
            PreferKey.s3ContainerSelections,
            PreferKey.exportType,
            PreferKey.chineseConverterType,
            PreferKey.launcherIcon,
            PreferKey.systemTypefaces,
            PreferKey.uiFontPath,
            PreferKey.uiFontPathN,
            PreferKey.titleFontPath,
            PreferKey.titleFontPathN,
            PreferKey.uiFontColor,
            PreferKey.uiFontColorN,
            PreferKey.titleFontColor,
            PreferKey.titleFontColorN,
            PreferKey.bottomBarEffectMode,
            PreferKey.bottomBarLayoutMode,
            PreferKey.bottomBarSidebarGravity,
            PreferKey.uiCornerScale,
            PreferKey.uiCornerScaleN,
            PreferKey.themeCardColor,
            PreferKey.themeCardColorN,
            PreferKey.themeMutedColor,
            PreferKey.themeMutedColorN,
            PreferKey.themeSearchFieldBackgroundColor,
            PreferKey.themeSearchFieldBackgroundColorN,
            PreferKey.themeTabBackgroundColor,
            PreferKey.themeTabBackgroundColorN,
            PreferKey.themeShelfColor,
            PreferKey.themeShelfColorN,
            PreferKey.uiCornerEffectMode,
            PreferKey.bookCoverShadow,
            PreferKey.defaultCover,
            PreferKey.defaultCoverDark,
            PreferKey.screenOrientation,
            PreferKey.exportCharset,
            PreferKey.mangaFooterConfig,
            PreferKey.mangaColorFilter,
            PreferKey.contentSelectMenuConfig,
            PreferKey.contentSelectDefaultOpen,
            PreferKey.contentSelectSearchEngines,
            PreferKey.contentSelectSearchEngineId,
            PreferKey.advancedTitleConfig,
            PreferKey.advancedTitleLottieJson,
            PreferKey.advancedTitleLottiePath,
            PreferKey.advancedTitlePackage,
            PreferKey.advancedTitleHeightFactor,
            PreferKey.doublePageHorizontal,
            PreferKey.defaultBookTreeUri,
            PreferKey.readRecordComponents,
            PreferKey.readRecordRecentSnapshots,
            PreferKey.readRecordGoalConfig,
            PreferKey.localBookImportSort,
            PreferKey.welcomeImage,
            PreferKey.welcomeImageDark,
            PreferKey.welcomeShowText,
            PreferKey.welcomeShowTextDark,
            PreferKey.progressBarBehavior,
            PreferKey.webDavDeviceName,
            PreferKey.defaultHomePage,
            PreferKey.clickImgWay,
            PreferKey.updateToVariant,
            PreferKey.dThemeName,
            PreferKey.dNThemeName,
            PreferKey.bgImage,
            PreferKey.bookInfoBgImage,
            PreferKey.bgImageN,
            PreferKey.bookInfoBgImageN,
            PreferKey.panelBgImage,
            PreferKey.panelBgImageN,
            PreferKey.navigationBarPackageDay,
            PreferKey.navigationBarPackageNight
        )
        val all = appCtx.defaultSharedPreferences.all
        val edit = appCtx.defaultSharedPreferences.edit()
        var changed = false
        stringKeys.forEach { key ->
            val value = all[key] ?: return@forEach
            if (value !is String) {
                edit.putString(key, value.toString())
                changed = true
            }
        }
        if (changed) {
            edit.commit()
        }
    }

    private fun copyDir(source: File, target: File) {
        if (!target.exists()) {
            target.mkdirs()
        }
        source.listFiles()?.forEach { file ->
            val targetFile = File(target, file.name)
            if (file.isDirectory) {
                copyDir(file, targetFile)
            } else {
                targetFile.parentFile?.mkdirs()
                file.copyTo(targetFile, overwrite = true)
            }
        }
    }

}
