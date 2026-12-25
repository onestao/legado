package io.legado.app.help.storage

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import io.legado.app.constant.PreferKey
import io.legado.app.data.AppDatabase
import io.legado.app.data.entities.Cache
import io.legado.app.help.readaloud.speech.SpeechVoiceCatalogParser
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import io.legado.app.utils.GSON
import io.legado.app.utils.GSONStrict
import java.io.File
import java.util.concurrent.Callable

/** Data-only remapping of exact catalogue identities. Never loads a plugin or invokes a source. */
internal object RestoreMappedReferences {
    val typedKeys = setOf(PreferKey.ttsEngine, PreferKey.ttsFollowSys,
        PreferKey.ttsHttpCustomGroups, PreferKey.ttsHttpGroupMembership, PreferKey.ttsHttpProbeStates,
        PreferKey.ttsHttpArchivedSources, PreferKey.ttsHttpGatewayProfiles, PreferKey.ttsVoiceSpeedCorrections,
        PreferKey.ttsDisabledPluginEngines, PreferKey.ttsPluginSpeakerPolicy, PreferKey.ttsKnownPluginEngines)

    fun preferenceSnapshot(values: Map<String,*>): Map<String,Any?> =
        (typedKeys + setOf(PreferKey.ttsSpeakerGroupExpandedIds,PreferKey.readAloudSpeakerLoudnessStats))
            .sorted().associateWith { values[it] } + ("private-ai-proof" to RestoreAiPrivateState.proof(values))

    private fun parse(raw:Any?):JsonElement? {
        if(raw==null || raw is String && raw.isBlank()) return null
        require(raw is String && raw.length<=16*1024*1024)
        return requireNotNull(GSONStrict.fromJson(raw,JsonElement::class.java))
    }

    private fun JsonObject.string(key:String):String {
        val value=get(key) ?: return ""
        require(value.isJsonPrimitive && value.asJsonPrimitive.isString)
        return value.asString
    }
    private fun httpTarget(db:AppDatabase,raw:String,source:RestoreIdentityPlan.HttpMapping):String? =
        RestoreIdentityPlan.mapDirectHttp(raw,source)?.takeIf {RestoreIdentityPlan.stillExactTarget(db,it,source)}

    private fun httpVoice(db:AppDatabase,target:String,tone:String,emotion:String=""):Boolean {
        val row=target.toLongOrNull()?.let(db.httpTTSDao::get) ?: return false
        return (tone.isBlank() || SpeechVoiceCatalogParser.flattenSpeakers(row.speakersJson).count{it.toneID==tone}==1) &&
            (emotion.isBlank() || SpeechVoiceCatalogParser.flattenEmotions(row.emotionsJson).count{it.emotionTag==emotion}==1)
    }

    private fun pluginTarget(db:AppDatabase,old:String,plugins:ExtendedFeatureBackup.PluginIdentityMap,
        tone:String,installed:Map<String,String>):String? {
        val target=plugins.engineCodes[old.trim().lowercase()] ?: return null
        val engine=db.ttsPluginDao.getEngine(target) ?: return null
        if(plugins.engineProofs[target]!=ExtendedFeatureBackup.identityProof(engine)) return null
        val trust=db.ttsPluginDao.getTrust(engine.sourcePluginId) ?: return null
        if(!trust.enabled || !installed[engine.sourcePluginId].equals(trust.pinnedCertSha256,ignoreCase=true) || engine.isOffline)
            return null
        if(tone.isNotBlank()) {
            val speaker=db.ttsPluginDao.getSpeaker(target,tone)?:return null
            if(speaker.id !in plugins.speakerIds.values ||
                plugins.speakerProofs[speaker.id]!=ExtendedFeatureBackup.identityProof(speaker)) return null
        }
        return target
    }

    /** Unknown or malformed identifiers do not fall back to system/default. */
    fun mapRoute(db:AppDatabase,raw:String?,http:RestoreIdentityPlan.HttpMapping,
        plugins:ExtendedFeatureBackup.PluginIdentityMap,installed:Map<String,String>,policy:Map<String,*>):String? {
        if(raw.isNullOrBlank()) return raw
        fun archived(id:String) = parse(policy[PreferKey.ttsHttpArchivedSources])?.asJsonObject?.has(id)==true
        if(raw.toLongOrNull()!=null) return runCatching {
            httpTarget(db,raw,http)?.takeIf { !archived(it) }
        }.getOrNull()
        return runCatching {
            val obj=parse(raw)?.asJsonObject ?: return@runCatching null
            require(obj.keySet().all {it in setOf("engineType","engineValue","speakerName","toneID","toneId",
                "emotionName","emotionTag","groupId","groupName","source")})
            val old=obj.string("engineValue")
            val canonicalTone=obj.string("toneID");val legacyTone=obj.string("toneId")
            if(canonicalTone.isNotBlank() && legacyTone.isNotBlank() && canonicalTone!=legacyTone) return@runCatching null
            val tone=canonicalTone.ifBlank{legacyTone}
            val emotion=obj.string("emotionTag")
            if((tone.isBlank() && obj.string("speakerName").isNotBlank()) ||
                (emotion.isBlank() && obj.string("emotionName").isNotBlank())) return@runCatching null
            val target=when(obj.string("engineType")) {
                "http" -> httpTarget(db,old,http)?.takeIf{
                    httpVoice(db,it,tone,emotion) && !archived(it)
                }
                "plugin" -> tone.takeIf{it.isNotBlank()}?.let{pluginTarget(db,old,plugins,it,installed)}?.takeIf {
                    val speaker=db.ttsPluginDao.getSpeaker(it,tone) ?: return@takeIf false
                    val group=obj.string("groupName")
                    val groupId=obj.string("groupId")
                    val styleOk=emotion.isBlank() || parse(speaker.stylesJson)?.asJsonArray?.count{
                        style->style.asJsonObject.string("code")==emotion
                    }==1
                    val mode=if(speaker.isOnline)"online" else "offline"
                    val displayGroup=speaker.groupName.ifBlank{if(speaker.isOnline)"在线" else "离线"}
                    styleOk && (groupId.isBlank() || groupId==mode) &&
                        (group.isBlank() || group==displayGroup) &&
                        db.ttsPluginDao.getEngine(it)?.let { engine ->
                        val disabled=parse(policy[PreferKey.ttsDisabledPluginEngines])?.asJsonArray
                        disabled?.none{v->v.asString==TtsEngineMetadataStore.pluginSubEngineKey(engine.sourcePluginId,it)} != false
                    }==true && (tone.isBlank() ||
                        parse(policy[PreferKey.ttsPluginSpeakerPolicy])?.asJsonObject?.get(it.lowercase())
                            ?.asJsonObject?.get(tone)?.asString.let {status->status==null || status=="ENABLED"})
                }
                // Device-specific Android TTS engines cannot be proven by an old package spelling.
                else -> null
            } ?: return@runCatching null
            // Group display fields are catalogue labels, not a substitute for
            // a verified speaker. Validate HTTP group identity when present.
            if(obj.string("engineType")=="http" && obj.string("groupId").isNotBlank()) {
                val row=db.httpTTSDao.get(target.toLong())?:return@runCatching null
                if(tone.isBlank() || SpeechVoiceCatalogParser.flattenSpeakers(row.speakersJson)
                    .none{it.toneID==tone && it.groupId==obj.string("groupId")}) return@runCatching null
            }
            obj.addProperty("engineValue",target)
            GSON.toJson(obj)
        }.getOrNull()
    }

    /** A dangling local route is still user intent. Unknown old JSON/content
     * is conservative protection, not a guessed identity or an engine call. */
    fun localPluginReference(db:AppDatabase,code:String,preferences:Map<String,*>,tone:String?=null):Boolean {
        fun match(raw:String?):Boolean {
            if(raw.isNullOrBlank())return false
            return raw.contains(code,ignoreCase=true) && (tone==null || raw.contains(tone) ||
                // Engine-level/no explicit tone can implicitly choose a new voice.
                !raw.contains("toneID",ignoreCase=true))
        }
        if(db.bookDao.restoreRouteSnapshot().any{match(it.readConfig?.ttsEngine)} ||
            db.bookCharacterDao.allCharacters().any{match(it.speechRouteJson)} ||
            db.readAloudSpeakerGroupDao.items().any{it.engineType=="plugin" &&
                it.engineValue.equals(code,true) && (tone==null || it.toneID.isBlank() || it.toneID==tone)} ||
            listOf(PreferKey.ttsEngine,PreferKey.aiChatCompanionList,PreferKey.aiChatSessionList,
                PreferKey.ttsPluginSpeakerPolicy,PreferKey.ttsDisabledPluginEngines,
                PreferKey.ttsVoiceSpeedCorrections).any{match(preferences[it] as? String)}) return true
        var inspected=0L
        for(sql in listOf(
            "SELECT CASE WHEN length(CAST(payload AS BLOB))<=262144 THEN payload ELSE NULL END FROM knowledge_records",
            "SELECT CASE WHEN length(CAST(segmentsJson AS BLOB))<=262144 THEN segmentsJson ELSE NULL END FROM ai_read_aloud_role_caches")) {
            db.query(sql,emptyArray()).use { cursor ->
                while(cursor.moveToNext()) {
                    if(cursor.isNull(0))return true
                    val raw=cursor.getString(0)
                    inspected+=raw.length
                    if(inspected>32L*1024*1024 || match(raw))return true
                }
            }
        }
        return false
    }

    data class PreferencePlan(val handled:Set<String>,val updates:Map<String,String>,val deferred:Set<String>,
        val followSystemSpeed:Boolean?,val targetProof:String)

    /** Exact in-memory digest of live target contracts when planning/writing
     * typed metadata; no plaintext credentials in a receipt or log. */
    fun targetProof(db:AppDatabase,http:RestoreIdentityPlan.HttpMapping,plugins:ExtendedFeatureBackup.PluginIdentityMap):String =
        ExtendedFeatureBackup.identityProof(listOf(
            db.httpTTSDao.all.filter{it.id in http.targetProofs}.sortedBy{it.id},
            db.ttsPluginDao.allEngines().filter{it.engineCode in plugins.engineProofs}.sortedBy{it.engineCode},
            db.ttsPluginDao.allSpeakers().filter{it.id in plugins.speakerProofs}.sortedBy{it.id},
            db.ttsPluginDao.allTrust()))

    fun planPreferences(db:AppDatabase,incoming:Map<String,*>,local:Map<String,*>,
        http:RestoreIdentityPlan.HttpMapping,plugins:ExtendedFeatureBackup.PluginIdentityMap,
        installed:Map<String,String>,allocatedHttpIds:Set<Long>):PreferencePlan = db.runInTransaction(Callable {
        val handled=typedKeys.intersect(incoming.keys)
        val deferred=linkedSetOf<String>();val updates=linkedMapOf<String,String>()
        var followSystemSpeed:Boolean?=null
        fun section(key:String,work:()->Unit) {
            if(key !in handled) return
            try {work()} catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(_:Exception){deferred.add(key);updates.remove(key)}
        }
        fun objectValue(value:Any?):JsonObject = parse(value)?.asJsonObject ?: JsonObject()
        fun arrayValue(value:Any?):JsonArray = parse(value)?.asJsonArray ?: JsonArray()
        fun mergeMap(key:String,mapEntry:(String,JsonElement)->Pair<String,JsonElement>?) = section(key) {
            val target=objectValue(local[key])
            var changed=false
            objectValue(incoming[key]).entrySet().forEach { (old,value) ->
                val mapped=mapEntry(old,value)
                if(mapped==null){deferred.add(key);return@forEach}
                val (id,item)=mapped
                val existing=target[id]
                if(existing==null){target.add(id,item);changed=true}
                else if(existing!=item) deferred.add(key)
            }
            if(changed) updates[key]=GSON.toJson(target)
        }
        fun isArchived(id:String)=objectValue(local[PreferKey.ttsHttpArchivedSources]).has(id)
        val groupIds=linkedMapOf<String,String>()
        section(PreferKey.ttsHttpCustomGroups) {
            val key=PreferKey.ttsHttpCustomGroups
            val rows=arrayValue(local[key])
            val existing=rows.map{it.asJsonObject}.groupBy{it.string("id")}
            val source=arrayValue(incoming[key]).map{it.asJsonObject}.groupBy{it.string("id")}
            var changed=false
            source.forEach { (id,entries) ->
                val row=entries.singleOrNull()
                if(id.isBlank() || row==null || row.string("name").isBlank()) {deferred.add(key);return@forEach}
                val same=existing[id]?.singleOrNull()
                if(same!=null && same.string("name")==row.string("name")) groupIds[id]=id
                else if(id !in existing &&
                    runCatching{java.util.UUID.fromString(id).toString()==id}.getOrDefault(false) &&
                    !objectValue(local[PreferKey.ttsHttpGroupMembership]).entrySet().any{it.value.asString==id} &&
                    !objectValue(local[PreferKey.ttsHttpArchivedSources]).entrySet().any{
                        it.value.asJsonObject.string("previousGroupId")==id
                    } && TtsEngineMetadataStore.validateRestoredGroupName(row.string("name"),rows.map {
                        io.legado.app.help.readaloud.speech.HttpTtsCustomGroup(it.asJsonObject.string("id"),it.asJsonObject.string("name"))
                    })) {
                    rows.add(row);groupIds[id]=id;changed=true
                } else deferred.add(key)
            }
            if(changed) updates[key]=GSON.toJson(rows)
        }
        if(PreferKey.ttsHttpCustomGroups in deferred && PreferKey.ttsHttpCustomGroups !in updates)
            groupIds.clear()
        mergeMap(PreferKey.ttsHttpGroupMembership) { old,value ->
            val id=httpTarget(db,old,http) ?: return@mergeMap null
            val group=value.takeIf{it.isJsonPrimitive && it.asJsonPrimitive.isString}?.asString?.let(groupIds::get)
                ?:return@mergeMap null
            if(isArchived(id) || objectValue(incoming[PreferKey.ttsHttpArchivedSources]).has(old)) return@mergeMap null
            id to com.google.gson.JsonPrimitive(group)
        }
        val locallyReferencedNewIds by lazy {
            val candidates=allocatedHttpIds.mapTo(hashSetOf()){it.toString()}
            val used=hashSetOf<String>()
            fun scan(raw:String?) {
                if(raw.isNullOrBlank())return
                Regex("[0-9]+").findAll(raw).forEach{if(it.value in candidates)used.add(it.value)}
            }
            db.bookDao.restoreRouteSnapshot().forEach{scan(it.readConfig?.ttsEngine)}
            scan(local[PreferKey.ttsEngine] as? String)
            db.bookCharacterDao.allCharacters().forEach{scan(it.speechRouteJson)}
            db.readAloudSpeakerGroupDao.items().filter{it.engineType=="http"}.forEach{scan(it.engineValue)}
            listOf(PreferKey.aiChatCompanionList,PreferKey.aiChatSessionList).forEach{scan(local[it] as? String)}
            // New IDs have passed the exact orphan scan at allocation. A
            // subsequently edited history may reference them; bounded readback.
            var inspected=0L
            for(sql in listOf(
                "SELECT CASE WHEN length(CAST(payload AS BLOB))<=262144 THEN payload ELSE NULL END FROM knowledge_records",
                "SELECT CASE WHEN length(CAST(segmentsJson AS BLOB))<=262144 THEN segmentsJson ELSE NULL END FROM ai_read_aloud_role_caches")) {
                db.query(sql,emptyArray()).use{cursor->
                    while(cursor.moveToNext()) {
                        if(cursor.isNull(0)){used.addAll(candidates);break}
                        val raw=cursor.getString(0)
                        inspected+=raw.length
                        if(inspected>32L*1024*1024){used.addAll(candidates);break}
                        scan(raw)
                    }
                }
            }
            used
        }
        mergeMap(PreferKey.ttsHttpArchivedSources) { old,value ->
            val id=httpTarget(db,old,http) ?:return@mergeMap null
            val record=value.asJsonObject.deepCopy()
            val previous=record.string("previousGroupId")
            if(previous.isNotBlank() && previous !in groupIds) return@mergeMap null
            if(previous.isNotBlank()) record.addProperty("previousGroupId",groupIds.getValue(previous))
            // Only a source allocated for this explicitly confirmed archive may
            // acquire archived state. Existing live sources are never archived
            // because of an old backup, including those referenced by unknown undo history.
            if(!isArchived(id) && (id.toLong() !in allocatedHttpIds || id in locallyReferencedNewIds))
                return@mergeMap null
            id to record
        }
        mergeMap(PreferKey.ttsHttpProbeStates) { old,value ->
            val id=httpTarget(db,old,http) ?:return@mergeMap null
            val record=value.asJsonObject.deepCopy()
            if(!httpVoice(db,id,record.string("toneID"),record.string("emotionTag"))) return@mergeMap null
            // Probe reachability is device/time-specific; never reuse a positive result.
            if(record.string("status") !in setOf("UNCHECKED","AVAILABLE","NEED_AUTH_OR_CONFIG","TRANSIENT_FAILURE","UNAVAILABLE"))
                return@mergeMap null
            record.addProperty("stale",true)
            id to record
        }
        mergeMap(PreferKey.ttsHttpGatewayProfiles) { old,value ->
            val id=httpTarget(db,old,http) ?:return@mergeMap null
            val profile=value.takeIf{it.isJsonPrimitive && it.asJsonPrimitive.isString}?.asString ?:return@mergeMap null
            val config=io.legado.app.help.readaloud.speech.HttpTtsGatewayConfig.fromJson(profile)
                ?:return@mergeMap null
            if(config.voiceListUrl.isNotBlank()) {
                val endpoint=java.net.URI(config.endpoint)
                val list=java.net.URI(config.voiceListUrl)
                fun port(uri:java.net.URI)=if(uri.port!=-1)uri.port else if(uri.scheme=="https")443 else 80
                if(endpoint.host==null || list.host==null || endpoint.userInfo!=null || list.userInfo!=null ||
                    !endpoint.host.equals(list.host,true) || !endpoint.scheme.equals(list.scheme,true) || port(endpoint)!=port(list))
                    return@mergeMap null
            }
            val compiled=io.legado.app.help.readaloud.speech.HttpTtsGatewayCompiler.compile(config,id.toLong())
            val target=db.httpTTSDao.get(id.toLong())?:return@mergeMap null
            // A wizard profile can contain credentials and a voice-list URL.
            // Only accept if the pure compiler recreates the actual source contract.
            if(RestoreIdentityPlan.contract(compiled)!=RestoreIdentityPlan.contract(target)) return@mergeMap null
            id to value
        }
        mergeMap(PreferKey.ttsVoiceSpeedCorrections) { old,value ->
            val pattern=Regex("^http:(-?[0-9]+)(?:#tone:(.+))?$").matchEntire(old)
            val mapped=if(pattern!=null) {
                val id=httpTarget(db,pattern.groupValues[1],http) ?:return@mergeMap null
                val tone=pattern.groupValues[2]
                if(!httpVoice(db,id,tone)) return@mergeMap null
                "http:$id"+if(tone.isBlank()) "" else "#tone:$tone"
            } else {
                val key=old.removePrefix("plugin:")
                if(key==old) return@mergeMap null
                val engine=key.substringBefore("#tone:")
                val owner=engine.substringBefore(":")
                val code=engine.substringAfter(":","")
                val tone=key.substringAfter("#tone:","")
                val target=pluginTarget(db,code,plugins,tone,installed)?:return@mergeMap null
                if(db.ttsPluginDao.getEngine(target)?.sourcePluginId?.lowercase()!=owner.lowercase()) return@mergeMap null
                "plugin:${owner.lowercase()}:${target.lowercase()}"+if(tone.isBlank())"" else "#tone:$tone"
            }
            if(!value.isJsonPrimitive || !value.asJsonPrimitive.isNumber ||
                !value.asDouble.isFinite() || value.asDouble !in 0.5..2.0) return@mergeMap null
            mapped to value
        }
        section(PreferKey.ttsDisabledPluginEngines) {
            val key=PreferKey.ttsDisabledPluginEngines
            val target=arrayValue(local[key]);var changed=false
            arrayValue(incoming[key]).forEach { v ->
                val old=v.asString
                val owner=old.substringBefore("|")
                val code=old.substringAfter("|","")
                val mapped=pluginTarget(db,code,plugins,"",installed)
                if(mapped==null || db.ttsPluginDao.getEngine(mapped)?.sourcePluginId?.lowercase()!=owner.lowercase()) {
                    deferred.add(key);return@forEach
                }
                val value=com.google.gson.JsonPrimitive(TtsEngineMetadataStore.pluginSubEngineKey(owner,mapped))
                if(!target.contains(value)){
                    if(mapped !in plugins.newEngineCodes || localPluginReference(db,mapped,local)) {
                        deferred.add(key);return@forEach
                    }
                    target.add(value);changed=true
                }
            }
            if(changed) updates[key]=GSON.toJson(target)
        }
        section(PreferKey.ttsPluginSpeakerPolicy) {
            val key=PreferKey.ttsPluginSpeakerPolicy
            val target=objectValue(local[key]);var changed=false
            objectValue(incoming[key]).entrySet().forEach { (old,entries) ->
                entries.asJsonObject.entrySet().forEach speaker@{ (tone,status) ->
                    val mapped=pluginTarget(db,old,plugins,tone,installed)
                    if(mapped==null || status.asString !in setOf("DISABLED","REMOVED")) {
                        deferred.add(key);return@speaker
                    }
                    val name=mapped.lowercase()
                    val values=target[name]?.asJsonObject ?: JsonObject().also{target.add(name,it)}
                    val previous=values[tone]?.asString
                    if(previous=="REMOVED" || previous==status.asString) return@speaker
                    val speakerId=db.ttsPluginDao.getSpeaker(mapped,tone)?.id
                    if(mapped !in plugins.newEngineCodes || speakerId !in plugins.newSpeakerIds ||
                        localPluginReference(db,mapped,local,tone)) {
                        deferred.add(key);return@speaker
                    }
                    values.add(tone,status);changed=true
                }
            }
            if(changed) updates[key]=GSON.toJson(target)
        }
        // Known engine catalog is runtime-generated, not portable proof.
        section(PreferKey.ttsKnownPluginEngines) {
            val old=objectValue(incoming[PreferKey.ttsKnownPluginEngines])
            val current=objectValue(local[PreferKey.ttsKnownPluginEngines])
            if(old.size()>0 && (old!=current || old.entrySet().any { (owner,entries) ->
                entries.asJsonArray.any { entry ->
                    val id=pluginTarget(db,entry.asJsonObject.string("code"),plugins,"",installed)
                    id==null || db.ttsPluginDao.getEngine(id)?.sourcePluginId!=owner
                }
            })) deferred.add(PreferKey.ttsKnownPluginEngines)
        }
        // Global selection is one policy; do not erase a local explicit route or
        // silently activate an archived/disabled incoming engine.
        section(PreferKey.ttsEngine) {
            val raw=incoming[PreferKey.ttsEngine] as? String
            if(raw.isNullOrBlank()) {
                if(!incoming[PreferKey.ttsEngine].let {it==null || it is String}) deferred.add(PreferKey.ttsEngine)
                if(!((local[PreferKey.ttsEngine] as? String).isNullOrBlank())) deferred.add(PreferKey.ttsEngine)
                return@section
            }
            val mapped=if(PreferKey.ttsHttpArchivedSources in deferred ||
                PreferKey.ttsDisabledPluginEngines in deferred || PreferKey.ttsPluginSpeakerPolicy in deferred) null
                else mapRoute(db,raw,http,plugins,installed,local+updates)
            val existing=local[PreferKey.ttsEngine] as? String
            if(mapped==null || (local.containsKey(PreferKey.ttsEngine) && existing!=mapped))
                deferred.add(PreferKey.ttsEngine)
            else if(existing!=mapped) updates[PreferKey.ttsEngine]=mapped
        }
        section(PreferKey.ttsFollowSys) {
            // This is follow-system SPEED, not engine choice. The existing
            // generic switch writer does not share an atomic lock. Preserve
            // conflicting local policy, and defer non-identical values.
            val value=incoming[PreferKey.ttsFollowSys] as? Boolean
            if(value==null) deferred.add(PreferKey.ttsFollowSys)
            else if(PreferKey.ttsFollowSys !in local) {
                if(!value) followSystemSpeed=value // true is the real default
            } else if(value!=local[PreferKey.ttsFollowSys]) deferred.add(PreferKey.ttsFollowSys)
        }
        PreferencePlan(handled,updates,deferred,followSystemSpeed,targetProof(db,http,plugins))
    })

    /** Insert only absent runtime keys, preserving local session/credential state. */
    // Compatibility helper retained for existing internal callers/tests.
    // The real Restore entry uses the separately approved typed snapshot below.
    fun restoreRuntime(db:AppDatabase,file:File,source:RestoreSourceApproval.Result,
        encrypt:(String)->String,decrypt:(String)->String,
        memoryValue:(String)->Any?,invalidate:(String)->Unit):Boolean {
        if(!file.isFile)return true
        val input=try{requireNotNull(GSONStrict.fromJson(RestoreIdentityPlan.readBounded(file),SourceRuntimeBackup::class.java))}
            catch(_:Exception){return false}
        return restoreRuntime(db,input,source,emptyMap(),emptyMap(),encrypt,decrypt,memoryValue,invalidate,null,null,null)
    }

    fun restoreRuntime(db:AppDatabase,input:SourceRuntimeBackup,source:RestoreSourceApproval.Result,
        paragraphs:Map<Long,RestoreExecutableRules.Ref>,buttons:Map<Long,RestoreExecutableRules.Ref>,
        encrypt:(String)->String,decrypt:(String)->String,
        memoryValue:(String)->Any?,invalidate:(String)->Unit,
        quarantine:File?,backupEncrypt:((String)->String)?,backupDecrypt:((String)->String)?,
        archivedNamespaces:Map<String,Int>?=null,expectedRuntimeFingerprint:String?=null):Boolean {
        if(!source.completeReferenceScan)return false
        val touched=linkedSetOf<String>()
        val complete=try {
            require(input.version in setOf(1,2) && input.items.size<=10_000)
            db.runInTransaction(Callable {
                require(expectedRuntimeFingerprint==null||
                    RestoreExecutableRules.runtimeFingerprint(db,memoryValue)==expectedRuntimeFingerprint)
                var ok=true
                val sourceKeys=(db.bookSourceDao.all.map{it.bookSourceUrl}+db.rssSourceDao.all.map{it.sourceUrl}+
                    db.httpTTSDao.all.map{it.getKey()}+db.paragraphRuleDao.all().map{"paragraph_rule_${it.id}"}+
                    db.readMenuCustomButtonDao.all().map{"read_menu_button_${it.id}"})
                val receipt=if(quarantine!=null&&backupEncrypt!=null&&backupDecrypt!=null)
                    RestoreIdentityReceipt(db,quarantine,source.archiveDigest,backupEncrypt,backupDecrypt,"source-runtime") else null
                val counts=input.items.groupingBy{it.sourceType to it.sourceKey}.eachCount()
                val originalKeys=archivedNamespaces?:input.items.groupingBy{it.sourceKey}.eachCount()
                val targetKeys=sourceKeys.groupingBy{it}.eachCount()
                fun matchingNamespaces(full:String,keys:Map<String,Int>):Int {
                    var count=0
                    var index=full.indexOf('_',2)
                    while(index>=0) {
                        count+=keys[full.substring(2,index)]?:0
                        if(count>1)return count
                        index=full.indexOf('_',index+1)
                    }
                    return count
                }
                // v_<source>_<name> namespaces overlap if a source key is a
                // prefix of another source key followed by underscore.
                data class Operation(val raw:String,val login:Boolean,val identity:String)
                val operations=linkedMapOf<String,Operation>()
                val collided=hashSetOf<String>()
                fun stage(key:String,value:String,identity:String,login:Boolean=false) {
                    val prior=operations[key]
                    if(prior!=null){collided.add(key);ok=false}
                    else operations[key]=Operation(value,login,identity)
                }
                input.items.forEach { item ->
                    val key=when(item.sourceType) {
                        "httpTts" -> item.sourceKey.takeIf{it.startsWith("httpTts:")}?.substringAfter("httpTts:")
                            ?.let{httpTarget(db,it,source.http)}?.let{"httpTts:$it"}
                        "bookSource" -> item.sourceKey.takeIf{ k -> source.bookProofs[k]?.let{ proof ->
                            db.bookSourceDao.getBookSource(k)?.let{RestoreSourceApproval.contract(it)==proof} }==true }
                        "rssSource" -> item.sourceKey.takeIf{ k -> source.rssProofs[k]?.let{ proof ->
                            db.rssSourceDao.getByKey(k)?.let{RestoreSourceApproval.contract(it)==proof} }==true }
                        "paragraphRule" -> if(input.version==2)item.sourceKey.takeIf{it.startsWith("paragraph_rule_")}
                            ?.removePrefix("paragraph_rule_")?.toLongOrNull()?.let(paragraphs::get)?.takeIf{proof->
                                item.sourceKey=="paragraph_rule_${proof.oldId}" &&
                                db.paragraphRuleDao.get(proof.targetId)?.let(RestoreExecutableRules::ruleContract)==proof.contract
                            }?.let{"paragraph_rule_${it.targetId}"}else null
                        "readMenuButton" -> if(input.version==2)item.sourceKey.takeIf{it.startsWith("read_menu_button_")}
                            ?.removePrefix("read_menu_button_")?.toLongOrNull()?.let(buttons::get)?.takeIf{proof->
                                item.sourceKey=="read_menu_button_${proof.oldId}" &&
                                db.readMenuCustomButtonDao.get(proof.targetId)?.let(RestoreExecutableRules::buttonContract)==proof.contract
                            }?.let{"read_menu_button_${it.targetId}"}else null
                        else -> null
                    }
                    if(key==null || counts[item.sourceType to item.sourceKey]!=1 || targetKeys[key]!=1 ||
                        originalKeys[item.sourceKey]!=1) {
                        ok=false;return@forEach
                    }
                    fun origin(field:String)=GSON.toJson(listOf(item.sourceType,item.sourceKey,field))
                    item.loginInfo?.let{stage("userInfo_$key",GSON.toJson(it),origin("login"),true)}
                    item.sourceVariable?.let{
                        if(item.sourceType=="paragraphRule")ok=false
                        else stage("sourceVariable_$key",it,origin("variable"))
                    }
                    item.sourceValues.forEach { (name,value) ->
                        val full="v_${key}_$name"
                        if(matchingNamespaces(full,targetKeys)==1 &&
                            matchingNamespaces("v_${item.sourceKey}_$name",originalKeys)==1) stage(full,value,origin("v_$name"))
                        else ok=false
                    }
                }
                operations.forEach { (key,entry) ->
                    if(key in collided) return@forEach
                    val (raw,login,identity)=entry
                    val cache=db.cacheDao.get(key)
                    val memory=memoryValue(key)
                    fun equalStored(value:String?):Boolean {
                        if(value==null)return false
                        return if(login) runCatching{
                            parse(decrypt(value))==parse(raw)
                        }.getOrDefault(false) else value==raw
                    }
                    val valueProof=java.security.MessageDigest.getInstance("SHA-256")
                        .digest(raw.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}
                    val actualProof=if(cache!=null&&equalStored(cache.value))valueProof else null
                    val targetProof=java.security.MessageDigest.getInstance("SHA-256")
                        .digest(key.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}
                    if(receipt?.allows("runtime",identity,targetProof.takeIf{actualProof!=null},actualProof)==false){ok=false;return@forEach}
                    if(cache!=null || memory!=null) {
                        if((cache!=null && !equalStored(cache.value)) || (memory!=null && (memory !is String || !equalStored(memory)))) ok=false
                        return@forEach
                    }
                    if(login&&receipt!=null) {
                        val target=key.removePrefix("userInfo_")
                        // Do not attach another account to an existing active login context.
                        if(listOf("loginHeader_$target","infoMap_$target").any{db.cacheDao.get(it)!=null||memoryValue(it)!=null}){
                            ok=false;return@forEach
                        }
                    }
                    val encoded=if(login) ExtendedFeatureBackup.encryptVerified(raw,encrypt,decrypt) else raw
                    db.cacheDao.insertRestoredRuntime(Cache(key,encoded,0L))
                    receipt?.record("runtime",identity,targetProof,valueProof)
                    touched.add(key)
                }
                receipt?.finish()
                ok
            })
        } catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){return false}
        touched.forEach(invalidate)
        return complete
    }
}
