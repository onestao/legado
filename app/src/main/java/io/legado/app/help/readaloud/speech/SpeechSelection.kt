package io.legado.app.help.readaloud.speech

import io.legado.app.data.AppDatabase
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.HttpTTS
import io.legado.app.data.entities.TtsPluginTrust
import io.legado.app.data.entities.TtsVoicePackEngine
import io.legado.app.data.entities.TtsVoicePackSpeaker
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.help.readaloud.plugin.FileTtsHostAdapter
import io.legado.app.help.readaloud.plugin.file.FileTtsCacheIdentity
import io.legado.app.help.config.AppConfig
import io.legado.app.model.ReadBook
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.Callable
import org.json.JSONObject

/** The Android TTS API expects a package name or null, never serialized SelectItem JSON. */
internal fun resolveSystemSpeechEnginePackage(value:String):String? {
    val raw=value.trim()
    if(raw.isBlank())return null
    // Only fallback to a legacy raw engine package when JSON object parsing fails.
    val parsed=runCatching{JSONObject(raw)}.getOrNull()
    return if(parsed!=null)parsed.optString("value").trim().takeIf{it.isNotBlank()} else raw
}

internal enum class SpeechSelectionScope { CURRENT_BOOK, GLOBAL_DEFAULT, FOLLOW_GLOBAL }

internal data class SpeechSelectionRequest(
    val scope: SpeechSelectionScope, val route: SpeechRoute?, val expectedBookUrl: String?
)

internal data class SpeechSelectionResult(
    val applied: Boolean, val changed: Boolean = false, val effectiveChanged: Boolean = false,
    val bookUrl: String? = null, val message: String = "", val loginSourceId: Long? = null,
    internal val receipt: SpeechSelectionReceipt? = null
)
internal data class SpeechSelectionReceipt(
    val scope: SpeechSelectionScope, val bookUrl: String?, val before: String?, val after: String?
)
internal data class SpeechSelectionPlan(val global: String?, val book: String?) {
    val effective: String? get() = book ?: global
}

/** A deliberate selection only. This class never starts/stops a service, clears another book, or changes character routes. */
internal object SpeechSelection {
    private val mutex = Mutex()
    // ReadBook.saveRead(fullUpdate=true) uses this exact global single-thread executor.
    // Reuse it; do not close the shared executor or race queued full-row progress updates.
    private val writer by lazy { ReadBook.executor.asCoroutineDispatcher() }

    internal fun plan(scope: SpeechSelectionScope, global: String?, book: String?, selected: String?): SpeechSelectionPlan =
        when(scope) {
            SpeechSelectionScope.CURRENT_BOOK -> SpeechSelectionPlan(global, requireNotNull(selected).also { require(it.isNotBlank()) })
            SpeechSelectionScope.GLOBAL_DEFAULT -> SpeechSelectionPlan(requireNotNull(selected).also { require(it.isNotBlank()) }, book)
            SpeechSelectionScope.FOLLOW_GLOBAL -> SpeechSelectionPlan(global, null)
        }

    // System package is SelectItem.value, not its translated label.
    internal fun systemPackage(value:String):String = resolveSystemSpeechEnginePackage(value).orEmpty()
    internal fun identity(raw: String?): List<String> {
        val r = SpeechRoute.fromTtsEngineValue(raw)
        if(r.engineType==SpeechRoute.ENGINE_SYSTEM)return listOf(r.engineType,systemPackage(r.engineValue))
        return listOf(r.engineType,r.engineValue,r.toneID,r.speakerName.takeIf { r.toneID.isBlank() }.orEmpty(),
            r.emotionTag,r.emotionName)
    }

    /** Exact code identity: a router's supportsEngine is not proof that a deleted instance still exists. */
    internal fun hasExactPluginCode(requested:String, canonical:String, rowCode:String?):Boolean =
        requested.isNotBlank() && (requested.equals(canonical,ignoreCase=true) ||
            rowCode?.equals(requested,ignoreCase=true)==true)

    private data class RouteSnapshot(
        val catalogVersion:Long, val metadataVersion:Long, val http:HttpTTS?=null,
        val pluginOwner:String?=null, val pluginTrust:TtsPluginTrust?=null,
        val pluginEngine:TtsVoicePackEngine?=null,
        val pluginSpeakers:List<TtsVoicePackSpeaker> = emptyList(),
        val fileIdentity: FileTtsCacheIdentity? = null,
        val fileEpoch: Long? = null
    )

    // Called before any Room transaction. Plugin code may hold its own runtime lock.
    // Never call SDK/factory/pack validation while holding the Room write lock.
    private fun captureRoute(route:SpeechRoute):RouteSnapshot {
        val catalog=TtsPluginManager.catalogVersion.value
        val metadata=TtsEngineMetadataStore.version.value
        return when(route.engineType) {
            SpeechRoute.ENGINE_HTTP -> RouteSnapshot(catalog,metadata,
                http=route.engineValue.toLongOrNull()?.let{appDb.httpTTSDao.get(it)})
            SpeechRoute.ENGINE_PLUGIN -> {
                if (TtsPluginManager.isFileEngineCode(route.engineValue)) {
                    val entry = FileTtsHostAdapter.entry(route.engineValue)?.takeIf { it.ready }
                        ?: error("对应文件插件不可用")
                    require(FileTtsHostAdapter.containsSpeaker(route.engineValue, route.toneID)) { "文件插件音色不可用" }
                    return RouteSnapshot(catalog, metadata, fileIdentity = entry.record.cacheIdentity, fileEpoch = entry.epoch)
                }
                val loaded=TtsPluginManager.resolveLoadedEngine(route.engineValue)
                    ?:error("对应插件未安装或未启用")
                val row=appDb.ttsPluginDao.getEngine(route.engineValue)
                require(hasExactPluginCode(route.engineValue,loaded.canonicalEngineCode,row?.engineCode)) {
                    "该插件实例或语音包已不存在"
                }
                val owner=loaded.ownerPackage
                val trust=appDb.ttsPluginDao.getTrust(owner)
                require(trust?.enabled==true && trust.pinnedCertSha256.isNotBlank()){"对应插件未启用或没有有效信任记录"}
                RouteSnapshot(catalog,metadata,pluginOwner=owner,pluginTrust=trust,
                    pluginEngine=row,pluginSpeakers=appDb.ttsPluginDao.speakersByEngine(route.engineValue))
            }
            else -> RouteSnapshot(catalog,metadata)
        }
    }

    // Only database/published generation reads inside the same transaction as reference mutation.
    // Backend destructive operations acquire the same Room write transaction before checking references.
    private fun unchangedAtCommit(route:SpeechRoute,snapshot:RouteSnapshot):Boolean {
        if(TtsPluginManager.catalogVersion.value!=snapshot.catalogVersion ||
            TtsEngineMetadataStore.version.value!=snapshot.metadataVersion) return false
        if(SpeechVoiceGroupRepository.isBlockedRoute(route))return false
        return when(route.engineType) {
            SpeechRoute.ENGINE_HTTP -> snapshot.http!=null &&
                appDb.httpTTSDao.get(snapshot.http.id)==snapshot.http
            SpeechRoute.ENGINE_PLUGIN -> if (TtsPluginManager.isFileEngineCode(route.engineValue)) {
                snapshot.fileIdentity != null && snapshot.fileEpoch != null &&
                    TtsPluginManager.isFileCacheIdentityCurrent(route.engineValue, snapshot.fileIdentity, snapshot.fileEpoch) &&
                    FileTtsHostAdapter.containsSpeaker(route.engineValue, route.toneID)
            } else snapshot.pluginOwner!=null &&
                appDb.ttsPluginDao.getTrust(snapshot.pluginOwner)==snapshot.pluginTrust &&
                pluginRowsUnchangedAtCommit(appDb,route.engineValue,snapshot.pluginEngine,snapshot.pluginSpeakers)
            else -> true
        }
    }

    internal fun pluginRowsUnchangedAtCommit(
        db:AppDatabase, code:String, engine:TtsVoicePackEngine?, speakers:List<TtsVoicePackSpeaker>
    ):Boolean = db.ttsPluginDao.getEngine(code)==engine && db.ttsPluginDao.speakersByEngine(code)==speakers

    private fun validSelection(route: SpeechRoute): SpeechSelectionResult? {
        if (route.engineType !in setOf(SpeechRoute.ENGINE_SYSTEM,SpeechRoute.ENGINE_HTTP,SpeechRoute.ENGINE_PLUGIN) ||
            (!route.isConfigured && route.engineType != SpeechRoute.ENGINE_SYSTEM))
            return SpeechSelectionResult(false,message="请选择有效音源")
        val http = appDb.httpTTSDao.all.associateBy { it.id }
        val availability = SpeechRouteAvailability.evaluate(route,http)
        if (!availability.playable) return SpeechSelectionResult(false,message=availability.detail.ifBlank {"该音色暂不可用"})
        if(route.engineType==SpeechRoute.ENGINE_HTTP) {
            val source=route.engineValue.toLongOrNull()?.let { http[it] } ?: return SpeechSelectionResult(false,message="HTTP 音源不存在")
            if(!source.loginUrl.isNullOrBlank() && source.getLoginInfo().isNullOrBlank())
                return SpeechSelectionResult(false,message="请先登录该音源，再选择音色",loginSourceId=source.id)
        }
        if(route.engineType==SpeechRoute.ENGINE_PLUGIN && TtsPluginManager.isFileEngineCode(route.engineValue)) {
            return if (FileTtsHostAdapter.containsSpeaker(route.engineValue, route.toneID)) null
                else SpeechSelectionResult(false,message="文件插件音色不在当前目录中")
        }
        if(route.engineType==SpeechRoute.ENGINE_PLUGIN && route.toneID.isNotBlank()) {
            val provider=TtsPluginManager.findProvider(route.engineValue)
                ?:return SpeechSelectionResult(false,message="对应插件已不可用")
            val packed=appDb.ttsPluginDao.speakersByEngine(route.engineValue)
            val exists=if(packed.isNotEmpty())packed.any{it.code==route.toneID}
                else runCatching{provider.builtInSpeakers().any{it.code==route.toneID}}.getOrDefault(false)
            if(!exists)return SpeechSelectionResult(false,message="该插件音色不在当前目录中")
        }
        return null
    }

    /** Only explicit changed bindings need a live preflight. Unchanged unavailable references are kept.
     * Capture the plugin/runtime facts outside Room; invoke the returned guard within the write transaction.
     * Never use this helper for historical restore/undo. */
    internal fun requiresPluginReferenceCheck(previous:SpeechRoute?, next:SpeechRoute):Boolean =
        next.engineType==SpeechRoute.ENGINE_PLUGIN &&
            (previous?.engineType!=SpeechRoute.ENGINE_PLUGIN ||
                !previous.engineValue.equals(next.engineValue,ignoreCase=!TtsPluginManager.isFileEngineCode(next.engineValue)) ||
                previous.toneID!=next.toneID || (next.toneID.isBlank() && previous.speakerName!=next.speakerName))

    internal fun preparePluginReferenceWrite(next:SpeechRoute,previous:SpeechRoute?=null):()->Unit {
        if(!requiresPluginReferenceCheck(previous,next))return {}
        return prepareCatalogMemberWrite(next)
    }

    internal fun prepareCatalogMemberWrite(next:SpeechRoute):()->Unit {
        val captured=captureRoute(next)
        if (next.engineType==SpeechRoute.ENGINE_PLUGIN) {
            val failure=validSelection(next)
            require(failure==null){failure?.message ?: "该插件音色暂不可用"}
        } else require(SpeechRouteAvailability.isPlayable(next)) {"音色暂不可用"}
        return { check(unchangedAtCommit(next,captured)){"音色或连接已发生变化，请重新选择。"} }
    }

    /**
     * Serialize a newly selected role reference and plugin-resource deletion on the same Room lock.
     * Also reject a stale UI/AI draft after another operation has changed this character's route.
     */
    internal fun <T> commitCharacterReference(
        previous:io.legado.app.data.entities.BookCharacter?,
        next:io.legado.app.data.entities.BookCharacter,
        write:()->T
    ):T {
        val guard=preparePluginReferenceWrite(
            SpeechRoute.fromJson(next.speechRouteJson),
            previous?.let{SpeechRoute.fromJson(it.speechRouteJson)}
        )
        return appDb.runInTransaction(Callable {
            if(previous!=null && previous.id>0) {
                appDb.bookCharacterDao.requireCurrentCharacter(previous)
            }
            guard()
            write()
        })
    }

    internal fun mayResync(resultBookUrl:String?, currentBookUrl:String?, running:Boolean, activeBookUrl:String):Boolean =
        resultBookUrl==currentBookUrl && (!running || (!activeBookUrl.isBlank() && activeBookUrl==resultBookUrl))

    /** Narrow update of a fresh row's config. Other current reading preferences and progress are preserved. */
    private fun persistBookOverrideInTransaction(db:AppDatabase,url:String,value:String?):Boolean {
        val row=db.bookDao.getBook(url) ?: return false
        val config=(row.readConfig ?: Book.ReadConfig()).copy(ttsEngine=value)
        return db.bookDao.updateReadConfigForSpeech(url,config)==1
    }
    internal fun persistBookOverride(db: AppDatabase, url: String, value: String?): Boolean =
        db.runInTransaction(Callable { persistBookOverrideInTransaction(db,url,value) })

    suspend fun apply(scope:SpeechSelectionScope,route:SpeechRoute?,expectedBookUrl:String?=null):SpeechSelectionResult =
        mutex.withLock {
            withContext(Dispatchers.Main.immediate) main@ {
                val target=ReadBook.book
                val scoped=scope!=SpeechSelectionScope.GLOBAL_DEFAULT
                if(scoped && (expectedBookUrl.isNullOrBlank() || target?.bookUrl!=expectedBookUrl))
                    return@main SpeechSelectionResult(false,message="当前书籍已切换，请重新选择")
                if(scope!=SpeechSelectionScope.FOLLOW_GLOBAL && route==null)
                    return@main SpeechSelectionResult(false,message="请选择音色")
                // Make the live shared config exist before queued shallow Book.copy() snapshots can be made.
                // No route or persisted value changes here.
                if(scoped) target?.config
                withContext(NonCancellable+writer) commit@ {
                    var globalMutation:SpeechSelectionReceipt?=null
                    try {
                        if(scoped && ReadBook.book?.bookUrl!=expectedBookUrl)
                            return@commit SpeechSelectionResult(false,message="当前书籍已切换，请重新选择")
                        val oldGlobal=AppConfig.ttsEngine
                        val oldBook=target?.readConfig?.ttsEngine
                        val rawChosen = if(scope==SpeechSelectionScope.FOLLOW_GLOBAL)
                            SpeechRoute.fromTtsEngineValue(oldGlobal) else requireNotNull(route)
                        val chosen=if(rawChosen.engineType==SpeechRoute.ENGINE_SYSTEM && systemPackage(rawChosen.engineValue).isBlank())
                            rawChosen.copy(engineValue="",speakerName="系统默认") else rawChosen
                        val captured=captureRoute(chosen)
                        validSelection(chosen)?.let { return@commit it }
                        // Explicit system default is still a configured book override, not an empty string.
                        val chosenRaw=if(scope==SpeechSelectionScope.FOLLOW_GLOBAL)null
                        else (chosen.copy(speakerName=chosen.speakerName.ifBlank {
                            if(chosen.engineType==SpeechRoute.ENGINE_SYSTEM) "系统默认" else ""
                        }).toJson().takeIf{it.isNotBlank()} ?: return@commit SpeechSelectionResult(false,message="无效音色"))
                        val result=appDb.runInTransaction(Callable txn@ {
                            if(scoped && ReadBook.book?.bookUrl!=expectedBookUrl)
                                return@txn SpeechSelectionResult(false,message="当前书籍已切换，请重新选择")
                            if(!unchangedAtCommit(chosen,captured) || AppConfig.ttsEngine!=oldGlobal ||
                                target?.readConfig?.ttsEngine!=oldBook)
                                return@txn SpeechSelectionResult(false,message="音源或当前配置已变化，请重新选择")
                            val new=plan(scope,oldGlobal,oldBook,chosenRaw)
                            val before=if(scoped)oldBook else oldGlobal
                            val after=if(scoped)new.book else new.global
                            val message=when(scope) {
                                SpeechSelectionScope.CURRENT_BOOK->"已保存本书音色"
                                SpeechSelectionScope.GLOBAL_DEFAULT->"已保存全局默认音色"
                                SpeechSelectionScope.FOLLOW_GLOBAL->"本书已恢复跟随全局"
                            }
                            if(before==after)return@txn SpeechSelectionResult(true,bookUrl=target?.bookUrl,message=message)
                            if(scoped) {
                                val book=target ?: return@txn SpeechSelectionResult(false,message="未找到本书")
                                val row=appDb.bookDao.getBook(book.bookUrl)
                                    ?:return@txn SpeechSelectionResult(false,message="当前书籍未保存，无法写入独立音色")
                                if(row.readConfig?.ttsEngine!=oldBook)
                                    return@txn SpeechSelectionResult(false,message="本书音色已变化，请刷新后重试")
                                if(!persistBookOverrideInTransaction(appDb,book.bookUrl,after))
                                    return@txn SpeechSelectionResult(false,message="本书音色保存失败")
                            } else {
                                // SharedPreferences is outside SQLite, but its synchronous in-process value
                                // becomes visible before the deletion transaction can acquire the Room lock.
                                // No further DB mutation after this write. OS/process failures are not atomic.
                                globalMutation=SpeechSelectionReceipt(scope,target?.bookUrl,before,after)
                                AppConfig.ttsEngine=after
                            }
                            SpeechSelectionResult(true,true,identity(oldBook?:oldGlobal)!=identity(new.effective),
                                target?.bookUrl,message,receipt=SpeechSelectionReceipt(scope,target?.bookUrl,before,after))
                        })
                        if(scoped && result.applied && result.changed)target?.setTtsEngine(result.receipt?.after)
                        result
                    } catch(c:CancellationException) {throw c}
                    catch(e:Exception) {
                        val compensated=globalMutation?.let { rollbackReceipt(it) }
                        val message=if(compensated==false) "保存状态未能确认，请检查全局默认音色" else "无法保存音色：${e.localizedMessage.orEmpty()}"
                        SpeechSelectionResult(false,message=message)
                    }
                }
            }
        }

    /** Rollback only if the saved value still owns the selection and its prior source remains valid. */
    private fun rollbackReceipt(receipt:SpeechSelectionReceipt):Boolean = runCatching {
        val globalAtStart=AppConfig.ttsEngine
        val restoreRaw=if(receipt.scope==SpeechSelectionScope.GLOBAL_DEFAULT)receipt.before else receipt.before ?: globalAtStart
        val restoreRoute=SpeechRoute.fromTtsEngineValue(restoreRaw)
        val captured=captureRoute(restoreRoute)
        if(validSelection(restoreRoute)!=null)return@runCatching false
        val restored=appDb.runInTransaction(Callable txn@ {
            if(!unchangedAtCommit(restoreRoute,captured))return@txn false
            if(receipt.scope==SpeechSelectionScope.GLOBAL_DEFAULT) {
                if(AppConfig.ttsEngine!=receipt.after)return@txn false
                AppConfig.ttsEngine=receipt.before
                true
            } else {
                val url=receipt.bookUrl?:return@txn false
                val live=ReadBook.book?.takeIf {it.bookUrl==url}
                if(live!=null && live.readConfig?.ttsEngine!=receipt.after)return@txn false
                if(receipt.before==null && AppConfig.ttsEngine!=globalAtStart)return@txn false
                val row=appDb.bookDao.getBook(url)?:return@txn false
                if(row.readConfig?.ttsEngine!=receipt.after)return@txn false
                persistBookOverrideInTransaction(appDb,url,receipt.before)
            }
        })
        if(restored && receipt.scope!=SpeechSelectionScope.GLOBAL_DEFAULT)
            ReadBook.book?.takeIf{it.bookUrl==receipt.bookUrl}?.setTtsEngine(receipt.before)
        restored
    }.getOrDefault(false)

    suspend fun rollbackIfUnchanged(result:SpeechSelectionResult):Boolean = mutex.withLock {
        val receipt=result.receipt ?: return@withLock false
        withContext(NonCancellable+writer) { rollbackReceipt(receipt) }
    }
}
