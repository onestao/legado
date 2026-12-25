package io.legado.app.help.storage

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import io.legado.app.constant.PreferKey
import io.legado.app.data.AppDatabase
import io.legado.app.data.entities.BookCharacter
import io.legado.app.help.config.AppConfig
import io.legado.app.ui.book.read.ReadAiBookHistory
import io.legado.app.ui.book.read.ReadAiMessage
import io.legado.app.ui.book.read.ReadAiSession
import io.legado.app.ui.main.ai.AiChatCompanionConfig
import io.legado.app.ui.main.ai.AiChatMessage
import io.legado.app.ui.main.ai.AiChatSession
import io.legado.app.ui.main.ai.AiPersonaConfig
import io.legado.app.ui.main.ai.AiSkillConfig
import io.legado.app.ui.main.ai.AiWorldBookBinding
import io.legado.app.ui.main.ai.AiWorldBookConfig
import io.legado.app.utils.GSON
import io.legado.app.utils.GSONStrict
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Callable

/** Private saved data, not an execution checkpoint. Restore never starts an AI or speech request. */
internal object RestoreAiPrivateState {
    private val profiles=setOf(PreferKey.aiChatCompanionList,PreferKey.aiCurrentChatCompanionId,
        PreferKey.aiChatAutoSpeakEnabled,PreferKey.aiWorldBookList,PreferKey.aiSystemPrompt,
        PreferKey.aiSkillPrompt,PreferKey.aiSkillList,PreferKey.aiPersonaList,PreferKey.aiCurrentPersonaId,
        PreferKey.aiReadAloudRolePrompt,PreferKey.aiReadAloudBgmPrompt,PreferKey.aiReadAloudSoundEffectPrompt,
        PreferKey.aiReadAloudAutoCreateCharacterPrompt)
    private val chat=setOf(PreferKey.aiChatSessionList,PreferKey.aiCurrentChatSessionId)
    private val read=setOf(PreferKey.aiReadHistoryList)
    private val families=linkedMapOf("restoreAiProfilesV1.json" to profiles,
        "restoreAiChatV1.json" to chat,"restoreAiReadV1.json" to read)
    val keys:Set<String> = profiles+chat+read
    val files:Set<String> get()=families.keys
    private const val MAX_PLAIN=11*1024*1024
    private data class Envelope(val version:Int=1,val family:String,val values:Map<String,JsonElement>)
    private data class Input(val values:Map<String,Any?>,val archiveFiles:Set<String>,val legacy:Boolean,val valid:Boolean)
    data class Preview(val present:Boolean,val valid:Boolean,val legacy:Boolean,val sections:Int,val token:String)
    data class Result(val pendingFiles:Set<String>,val companions:Map<String,String>,val sessions:Map<String,String>,
        val readSessions:Map<String,String>,val applied:Int)
    private fun hash(value:Any):String=MessageDigest.getInstance("SHA-256").digest(GSON.toJson(value).toByteArray(Charsets.UTF_8))
        .joinToString(""){"%02x".format(it)}
    internal fun proof(values:Map<String,*>):String=hash(keys.sorted().associateWith{ key->
        listOf(key in values,values[key]?.let(::hash))
    })
    fun active(db:AppDatabase):Boolean {
        // Existing activeCount calls markExpiredRunningJobs, which is a write.
        // Use only actual in-process task state and raw read-only DAO projection.
        return io.legado.app.help.ai.AiTaskKeepAlive.hasActiveTasksForRestore() ||
            db.aiAgentDao.activeJobs().any{job->
                job.status in setOf(io.legado.app.data.entities.AiAgentJob.STATUS_PENDING,
                    io.legado.app.data.entities.AiAgentJob.STATUS_RUNNING) && job.leaseUntil>System.currentTimeMillis()
            }
    }
    fun export(dir:File,preferences:Map<String,*>,encrypt:(String)->String,decrypt:(String)->String) {
        families.forEach{(name,allowed)->
            val values=linkedMapOf<String,JsonElement>()
            preferences.forEach{(key,value)->
                if(key in allowed && BackupConfig.keyIsNotIgnore(key)) {
                    require(if(key==PreferKey.aiChatAutoSpeakEnabled)value is Boolean else value is String)
                    values[key]=GSON.toJsonTree(value)
                }
            }
            if(values.isNotEmpty()) {
                val raw=GSON.toJson(Envelope(family=name,values=values))
                require(raw.toByteArray(Charsets.UTF_8).size<=MAX_PLAIN) {"私人AI资料超限，未生成新备份"}
                File(dir,name).writeText(ExtendedFeatureBackup.encryptVerified(raw,encrypt,decrypt),Charsets.UTF_8)
            }
        }
    }

    /** Read private legacy keys through the same bounded pure parser as restore. */
    private fun legacy(file:File):Map<String,Any?> = BackupPreferenceXml.read(file,keys).also{values->
        values.forEach{(key,value)->
            require(if(key==PreferKey.aiChatAutoSpeakEnabled)value is Boolean else value is String)
            if(value is String)require(value.toByteArray(Charsets.UTF_8).size<=MAX_PLAIN)
        }
    }
    fun verifyNoPlainPrivate(dir:File) { require(legacy(File(dir,"config.xml")).isEmpty()) }

    private fun load(dir:File,decrypt:(String)->String):Input {
        val encrypted=files.filter{File(dir,it).exists()}.toSet()
        var foundLegacy=false
        return try {
            val old=legacy(File(dir,"config.xml"))
            foundLegacy=old.isNotEmpty()
            if(encrypted.isEmpty())Input(old,if(foundLegacy)setOf("config.xml")else emptySet(),foundLegacy,true)
            else {
                // No mixed format or fallback even when one encrypted shard is damaged.
                require(old.isEmpty())
                val values=linkedMapOf<String,Any?>()
                encrypted.forEach{name->
                    val raw=decrypt(RestoreIdentityPlan.readBounded(File(dir,name),24L*1024*1024))
                    require(raw.toByteArray(Charsets.UTF_8).size<=MAX_PLAIN)
                    val value=requireNotNull(GSONStrict.fromJson(raw,Envelope::class.java))
                    require(value.version==1 && value.family==name && families.getValue(name).containsAll(value.values.keys))
                    value.values.forEach{(key,node)->
                        require(key !in values && node.isJsonPrimitive)
                        values[key]=if(key==PreferKey.aiChatAutoSpeakEnabled) {
                            require(node.asJsonPrimitive.isBoolean);node.asBoolean
                        } else {
                            require(node.asJsonPrimitive.isString);node.asString
                        }
                    }
                }
                Input(values,encrypted,false,true)
            }
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){Input(emptyMap(),encrypted+setOf("config.xml").filter{File(dir,it).exists()},foundLegacy,false)}
    }
    fun preview(dir:File,archive:String,decrypt:(String)->String):Preview {
        val input=load(dir,decrypt)
        val memory=RestoreAiMemoryReferences.preview(dir,decrypt)
        return Preview(input.archiveFiles.isNotEmpty()||memory.present,input.valid&&memory.valid,input.legacy||memory.legacy,
            (if(input.valid)families.values.count{family->family.any{it in input.values}}else 0)+memory.sections,
            "private-ai-"+hash(listOf(archive,"private-ai-v1")))
    }
    private class Mapper(val db:AppDatabase,val source:RestoreSourceApproval.Result,
        val knowledge:RestoreKnowledgeReferences.Result,val plugins:ExtendedFeatureBackup.PluginIdentityMap,
        val installed:Map<String,String>,val local:Map<String,*>,val policy:Map<String,*>,val input:Input,val receipts:RestoreIdentityReceipt) {
        val updates=linkedMapOf<String,Any?>()
        val companions=linkedMapOf<String,String>()
        val sessions=linkedMapOf<String,String>()
        val readSessions=linkedMapOf<String,String>()
        val pending=linkedSetOf<String>()
        private val newReceipts=mutableListOf<Triple<String,String,Pair<String,String>>>()
        var applied=0
        private fun mark(key:String) {
            pending.add(if(input.legacy)"config.xml" else families.entries.first{key in it.value}.key)
        }
        private fun <T> rows(values:Map<String,*>,key:String,type:Class<T>,limit:Int,idField:String="id"):List<T> {
            val raw=values[key]?:return emptyList()
            require(raw is String && raw.toByteArray(Charsets.UTF_8).size<=MAX_PLAIN)
            if(raw.isBlank())return emptyList()
            val array=requireNotNull(GSONStrict.fromJson(raw,JsonElement::class.java)).asJsonArray
            require(array.size()<=limit)
            val ids=array.map{node->
                val obj=node.asJsonObject
                val id=obj.get(idField)
                require(id?.isJsonPrimitive==true && id.asJsonPrimitive.isString && id.asString.isNotBlank())
                // Refuse unknown fields instead of discarding private data.
                require(obj.keySet().all{keyName->type.declaredFields.any{it.name==keyName && !java.lang.reflect.Modifier.isStatic(it.modifiers)}})
                id.asString
            }
            require(ids.distinct().size==ids.size)
            return array.map{requireNotNull(GSON.fromJson(it,type))}
        }
        private fun equal(a:Any,b:Any)=GSON.toJsonTree(a)==GSON.toJsonTree(b)
        private fun allows(kind:String,key:String,id:String?,value:Any?):Boolean=
            receipts.allows(kind,key,id?.let { hash(listOf("target",it)) },value?.let(::hash))
        private fun add(kind:String,key:String,id:String,value:Any) {
            newReceipts.add(Triple(kind,key,hash(listOf("target",id)) to hash(value)));applied++
        }
        private fun saveList(key:String,old:List<*>,output:List<*>) {
            if(output!=old)updates[key]=GSON.toJson(output)
        }
        private fun route(raw:String):String?=if(raw.isBlank())"" else
            RestoreMappedReferences.mapRoute(db,raw,source.http,plugins,installed,policy)
        private fun companionContract(value:AiChatCompanionConfig)=value.copy(order=0,updatedAt=0)
        private fun worldContract(value:AiWorldBookConfig)=value.copy(order=0)
        private fun personaId(value:AiPersonaConfig)=value.id
        private val companionKey=PreferKey.aiChatCompanionList
        private val worldKey=PreferKey.aiWorldBookList
        private val sessionKey=PreferKey.aiChatSessionList
        private val historyKey=PreferKey.aiReadHistoryList
        private val defaultId=AiChatCompanionConfig.DEFAULT_COMPANION_ID

        /** Companion ID is a typed role reference, not a numeric string guess. */
        private fun mapCompanion(old:AiChatCompanionConfig):AiChatCompanionConfig? {
            if(old.name.isBlank() || old.name!=old.name.trim() || old.id!=old.id.trim() ||
                old.worldBookIds.any{it.isBlank()} || old.worldBookIds.distinct().size!=old.worldBookIds.size)return null
            val mappedRoute=route(old.ttsRouteJson)?:return null
            if(old.type==AiChatCompanionConfig.TYPE_CHARACTER) {
                val ref=old.characterId.toLongOrNull()?.let(knowledge.roles::get)?:return null
                if(old.id!="character_${ref.sourceId}" || old.bookKey!=ref.sourceScope)return null
                val role=db.bookCharacterDao.getCharacter(ref.targetId)?:return null
                if(role.entityUuid!=ref.entityUuid || role.bookUrl!=ref.targetScope)return null
                return old.copy(id="character_${ref.targetId}",characterId=ref.targetId.toString(),
                    bookKey=ref.targetScope,ttsRouteJson=mappedRoute,avatar="")
            }
            if(old.type!=AiChatCompanionConfig.TYPE_DEFAULT || old.characterId.isNotBlank() || old.bookKey.isNotBlank())return null
            return old.copy(ttsRouteJson=mappedRoute,avatar="")
        }
        private fun mapWorld(old:AiWorldBookConfig,ids:Map<String,String>):AiWorldBookConfig? {
            if(old.type!=AiWorldBookConfig.TYPE_LOREBOOK || old.version<=0 || old.name.isBlank() ||
                old.scope!=AiWorldBookConfig.SCOPE_GLOBAL || old.bookKey.isNotBlank() || old.maxEntries !in 1..40)return null
            if(old.entries.size>1000 || old.entries.any{it.id.isBlank() || it.content.isBlank() ||
                    it.name.isBlank() && it.title.isBlank()} || old.entries.map{it.id}.distinct().size!=old.entries.size)return null
            // Only global/companion have actual active-binding consumers.
            val bindings=if(old.bindingVersion<=0 && old.bindings.isEmpty())
                listOf(AiWorldBookBinding(id=java.util.UUID.nameUUIDFromBytes((old.id+"|global").toByteArray()).toString()))
                else old.bindings
            val mapped=bindings.map{binding->
                if(binding.id.isBlank())return null
                when(binding.targetType){
                    AiWorldBookBinding.TARGET_GLOBAL->if(binding.targetKey.isBlank())binding else return null
                    AiWorldBookBinding.TARGET_COMPANION->binding.copy(targetKey=ids[binding.targetKey]?:return null)
                    else->return null
                }
            }
            if(mapped.map{it.targetType to it.targetKey}.distinct().size!=mapped.size)return null
            return old.copy(bindingVersion=1,bindings=mapped)
        }
        fun profiles() {
            val original=rows(input.values,companionKey,AiChatCompanionConfig::class.java,10_000)
            val sourceWorld=rows(input.values,worldKey,AiWorldBookConfig::class.java,10_000)
            val target=rows(local,companionKey,AiChatCompanionConfig::class.java,10_000)
            val worlds=rows(local,worldKey,AiWorldBookConfig::class.java,10_000)
            val targetById=target.associateBy{it.id}
            val worldsById=worlds.associateBy{it.id}
            val virtualSourceDefault=original.none{it.id==defaultId}
            val sourceDefault=AppConfig.defaultAiCompanionForRestore(input.values[PreferKey.aiSystemPrompt] as? String)
            val virtualTargetDefault=target.none{it.id==defaultId}
            val targetDefault=AppConfig.defaultAiCompanionForRestore(local[PreferKey.aiSystemPrompt] as? String)
            val needsDefault= sessionKey in input.values || sourceWorld.any{world->world.bindings.any{it.targetType==AiWorldBookBinding.TARGET_COMPANION && it.targetKey==defaultId}} || input.values[PreferKey.aiCurrentChatCompanionId]==defaultId
            val sourceProfiles=if(virtualSourceDefault && needsDefault)original+sourceDefault else original
            val allSourceWorldIds=sourceWorld.mapTo(hashSetOf()){it.id}
            val candidates=sourceProfiles.mapNotNull{old->
                val mapped=mapCompanion(old)
                if(mapped==null){mark(companionKey);null}else old to mapped
            }.toMap().toMutableMap()
            // A new character/default assistant must not hijack orphan sessions or
            // existing worldbook bindings. Full profile equality, not label, proves reuse.
            val existingChat=rows(local,sessionKey,AiChatSession::class.java,100)
            val dangling=existingChat.map{it.companionId}.toSet()+
                worlds.flatMap{it.bindings}.filter{it.targetType==AiWorldBookBinding.TARGET_COMPANION}.map{it.targetKey}
            val collisions=candidates.values.groupingBy{it.id}.eachCount()
            candidates.entries.removeAll{(old,mapped)->
                val existing=targetById[mapped.id]
                val actual=existing?:targetDefault.takeIf{mapped.id==defaultId}
                val virtualDefault=virtualTargetDefault && mapped.id==defaultId
                val compatible=if(actual==null)mapped.id !in dangling else
                    equal(companionContract(actual),companionContract(mapped.copy(avatar=actual.avatar)))
                val allowNewDefault=virtualDefault && local[PreferKey.aiSystemPrompt]==null &&
                    defaultId !in dangling && (input.values[PreferKey.aiSystemPrompt] as? String)?.isNotBlank()==true
                val valid=collisions[mapped.id]==1 && mapped.worldBookIds.all{it in allSourceWorldIds} &&
                    (compatible || allowNewDefault) &&
                    allows("companion",old.id,existing?.id,existing)
                if(!valid)mark(companionKey)
                !valid
            }
            // Build mutual dependency graph, repeatedly dropping invalid
            // nodes until companion/worldbook references are all established.
            val mappedWorlds=linkedMapOf<String,AiWorldBookConfig>()
            var changed:Boolean
            do {
                changed=false
                val ids=candidates.entries.associate{it.key.id to it.value.id}
                mappedWorlds.clear()
                sourceWorld.forEach{old->
                    val mapped=mapWorld(old,ids)
                    val existing=worldsById[old.id]
                    val danglingWorld=target.any{old.id in it.worldBookIds}
                    if(mapped!=null && (existing==null && !danglingWorld || existing!=null &&
                            equal(worldContract(existing),worldContract(mapped))) &&
                        allows("worldbook",old.id,existing?.id,existing)) {
                        mappedWorlds[old.id]=mapped
                    }
                }
                if(candidates.entries.removeAll{(_,mapped)->mapped.worldBookIds.any{it !in mappedWorlds}})changed=true
            }while(changed)
            val targetCompanions=target.toMutableList()
            val targetWorlds=worlds.toMutableList()
            candidates.forEach{(old,mapped)->
                companions[old.id]=mapped.id
                val existing=targetById[mapped.id]
                if(existing==null && !(mapped.id==defaultId && virtualSourceDefault)) {
                    val saved=mapped.copy(order=targetCompanions.size)
                    // If a default row already implicitly existed with same
                    // contract, materializing it is safe only on user consent.
                    targetCompanions.add(saved);add("companion",old.id,saved.id,saved)
                }
                if(old.avatar.isNotBlank() && existing?.avatar!=old.avatar)mark(companionKey)
            }
            if(candidates.size!=sourceProfiles.size && companionKey in input.values)mark(companionKey)
            sourceWorld.forEach{old->
                val mapped=mappedWorlds[old.id]
                if(mapped==null){mark(worldKey);return@forEach}
                if(old.id !in worldsById) {
                    val saved=mapped.copy(order=targetWorlds.size)
                    targetWorlds.add(saved);add("worldbook",old.id,saved.id,saved)
                }
            }
            saveList(companionKey,target,targetCompanions)
            saveList(worldKey,worlds,targetWorlds)
        }

        private val reservedSessions by lazy {
            val result=hashSetOf<String>()
            // Actual ID namespace: execution job/agent session and memory
            // session IDs only, never character IDs or message IDs.
            for(sql in listOf("SELECT sessionId FROM ai_agent_sessions",
                "SELECT DISTINCT sessionId FROM ai_memory_items",
                "SELECT DISTINCT sessionId FROM ai_memory_fragments")) {
                db.query(sql,emptyArray()).use { cursor -> while(cursor.moveToNext()) {
                    val id=cursor.getString(0).orEmpty()
                    if(id.isNotBlank())result.add(id)
                    require(result.size<=100_000)
                }}
            }
            result
        }
        private fun mapChat(old:AiChatSession):AiChatSession? {
            if(old.id!=old.id.trim() || old.title.isBlank() || old.messages.isEmpty() ||
                old.messages.size>10_000 || old.messages.any{it.id.isBlank()||it.content.isBlank()} ||
                old.messages.map{it.id}.distinct().size!=old.messages.size)return null
            val companion=companions[old.companionId.ifBlank{defaultId}]?:return null
            val variants=old.messages.filter{!it.variantGroupId.isNullOrBlank()}.groupBy{it.variantGroupId}
            if(variants.values.any{group->group.count{it.variantSelected}!=1 ||
                    group.map{it.variantIndex}.distinct().size!=group.size})return null
            val originalSummary=old.contextSummary
            var summary=originalSummary
            if(originalSummary!=null) {
                val index=old.messages.indexOfFirst{it.id==originalSummary.lastMessageId}
                if(index<0 || originalSummary.sourceMessageCount!=index+1 ||
                    (originalSummary.lastMessageCreatedAt>0 && old.messages[index].createdAt!=originalSummary.lastMessageCreatedAt)) {
                    summary=null;mark(sessionKey)
                }
            }
            if(old.messages.any{it.pending})mark(sessionKey)
            return old.copy(companionId=companion,messages=old.messages.map{it.copy(pending=false)},
                contextSummary=summary)
        }
        fun chatAndRead() {
            val oldChat=rows(input.values,sessionKey,AiChatSession::class.java,100)
            val localChat=rows(local,sessionKey,AiChatSession::class.java,100)
            val oldRead=rows(input.values,historyKey,ReadAiBookHistory::class.java,200,"bookUrl")
            val localRead=rows(local,historyKey,ReadAiBookHistory::class.java,200,"bookUrl")
            val chatById=localChat.associateBy{it.id}
            val allLocalReadIds=localRead.flatMap{it.sessions}.mapTo(hashSetOf()){it.id}
            val oldReadIds=oldRead.flatMap{it.sessions}.groupingBy{it.id}.eachCount()
            val outChat=localChat.toMutableList()
            oldChat.forEach{old->
                val mapped=mapChat(old)
                val existing=chatById[old.id]
                if(mapped==null || old.id in allLocalReadIds || old.id in oldReadIds ||
                    !allows("chat",old.id,existing?.id,existing) ||
                    existing!=null && !equal(existing,mapped) ||
                    existing==null && (old.id in reservedSessions || outChat.size>=100)) {
                    mark(sessionKey);return@forEach
                }
                sessions[old.id]=mapped.id
                if(existing==null){outChat.add(mapped);add("chat",old.id,mapped.id,mapped)}
            }
            saveList(sessionKey,localChat,outChat)
            val outRead=localRead.toMutableList()
            val localBookByUrl=localRead.associateBy{it.bookUrl}
            val currentReadIds=localRead.flatMap{it.sessions}.mapTo(hashSetOf()){it.id}
            oldRead.forEach{oldBook->
                val targetUrl=knowledge.provenScopes[oldBook.bookUrl]
                if(targetUrl==null || db.bookDao.getBook(targetUrl)==null ||
                    oldBook.sessions.size>20 || oldBook.sessions.isEmpty()) {
                    mark(historyKey);return@forEach
                }
                val existing=localBookByUrl[targetUrl]
                val existingSessions=existing?.sessions.orEmpty()
                val byId=existingSessions.associateBy{it.id}
                val out=existingSessions.toMutableList()
                oldBook.sessions.forEach session@{old->
                    val previous=byId[old.id]
                    val mapped=old.copy(messages=old.messages.map{it.copy(pending=false)})
                    if(old.id.isBlank()||old.id!=old.id.trim()||old.messages.isEmpty()||old.messages.size>80 ||
                        old.messages.any{it.id.isBlank()||it.content.isBlank()} ||
                        old.messages.map{it.id}.distinct().size!=old.messages.size ||
                        oldReadIds[old.id]!=1 || old.id in chatById || old.id in sessions ||
                        !allows("read-session",old.id,previous?.id,previous) ||
                        previous!=null && !equal(previous,mapped) ||
                        previous==null && (old.id in currentReadIds || old.id in reservedSessions || out.size>=20 ||
                            existing==null && outRead.size>=200)) {
                        mark(historyKey);return@session
                    }
                    if(old.messages.any{it.pending})mark(historyKey)
                    readSessions[old.id]=mapped.id
                    if(previous==null){out.add(mapped);currentReadIds.add(mapped.id);add("read-session",old.id,mapped.id,mapped)}
                }
                if(out!=existingSessions) {
                    val saved=existing?.copy(sessions=out)?:oldBook.copy(bookUrl=targetUrl,
                        currentSessionId=readSessions[oldBook.currentSessionId]?.takeIf{id->out.any{it.id==id}}?:out.first().id,
                        sessions=out)
                    if(existing==null)outRead.add(saved) else outRead[outRead.indexOf(existing)]=saved
                }
            }
            saveList(historyKey,localRead,outRead)
        }

        private fun <T> mergeData(key:String,type:Class<T>,id:(T)->String,limit:Int=1000) {
            val old=rows(input.values,key,type,limit)
            val current=rows(local,key,type,limit)
            val out=current.toMutableList()
            val byId=current.associateBy(id)
            old.forEach{item->
                val itemId=id(item);val existing=byId[itemId]
                if(!allows(key,itemId,existing?.let(id),existing) || existing!=null && !equal(existing as Any,item as Any) ||
                    existing==null && out.size>=limit)mark(key)
                else if(existing==null) {
                    out.add(item);add(key,itemId,itemId,item as Any)
                }
            }
            saveList(key,current,out)
        }
        fun remaining() {
            mergeData(PreferKey.aiSkillList,AiSkillConfig::class.java,{it.id})
            val personas=rows(input.values,PreferKey.aiPersonaList,AiPersonaConfig::class.java,1000)
            val existingPersonas=rows(local,PreferKey.aiPersonaList,AiPersonaConfig::class.java,1000)
            val savedPersonas=existingPersonas.toMutableList()
            personas.forEach{old->
                val prior=existingPersonas.firstOrNull{it.id==old.id}
                val mapped=old.copy(current=false)
                if(old.name.isBlank() || old.prompt.isBlank() ||
                    !allows(PreferKey.aiPersonaList,old.id,prior?.id,prior) ||
                    prior!=null && !equal(prior,mapped.copy(current=prior.current)) ||
                    prior==null && savedPersonas.size>=1000)mark(PreferKey.aiPersonaList)
                else if(prior==null){savedPersonas.add(mapped);add(PreferKey.aiPersonaList,old.id,mapped.id,mapped)}
                if(old.current && prior?.current!=true)mark(PreferKey.aiPersonaList)
            }
            saveList(PreferKey.aiPersonaList,existingPersonas,savedPersonas)
            // Preserve explicit local current selection; no activity is opened.
            val selectors=mapOf(PreferKey.aiCurrentChatCompanionId to companions,
                PreferKey.aiCurrentChatSessionId to sessions)
            selectors.forEach{(key,mapping)->
                val old=input.values[key] as? String?:return@forEach
                if(old.isBlank())return@forEach
                val target=mapping[old]
                val prior=local[key] as? String
                if(target==null || prior!=null && prior!=target || !allows(key,key,prior,prior))mark(key)
                else if(prior==null){updates[key]=target;add(key,key,target,target)}
            }
            val currentPersona=input.values[PreferKey.aiCurrentPersonaId] as? String
            if(!currentPersona.isNullOrBlank() && currentPersona!=local[PreferKey.aiCurrentPersonaId])
                mark(PreferKey.aiCurrentPersonaId)
            // Never turn auto-speak on as a side effect of importing data.
            val speak=input.values[PreferKey.aiChatAutoSpeakEnabled] as? Boolean
            if(speak!=null && speak!=(local[PreferKey.aiChatAutoSpeakEnabled]?:false))mark(PreferKey.aiChatAutoSpeakEnabled)
            val handled=setOf(companionKey,worldKey,sessionKey,historyKey,PreferKey.aiCurrentChatCompanionId,
                PreferKey.aiCurrentChatSessionId,PreferKey.aiCurrentPersonaId,PreferKey.aiChatAutoSpeakEnabled,
                PreferKey.aiSkillList,PreferKey.aiPersonaList)
            input.values.filterKeys{it !in handled}.forEach{(key,value)->
                val incoming=value as? String
                val current=local[key] as? String
                if(incoming==null ||
                    key in setOf(PreferKey.aiReadAloudRolePrompt,PreferKey.aiReadAloudAutoCreateCharacterPrompt,
                        PreferKey.aiReadAloudBgmPrompt,PreferKey.aiReadAloudSoundEffectPrompt) && incoming.length>4000 ||
                    current!=null && current!=incoming || !allows(key,key,current?.let{key},current))mark(key)
                else if(current==null && incoming.isNotBlank()){
                    updates[key]=incoming;add(key,key,key,incoming)
                }
            }
        }
        fun stageReceipts() {
            newReceipts.forEach{(kind,key,value)->receipts.record(kind,key,value.first,value.second)}
        }
    }

    /** No database/IO under AppConfig writer lock. Durable marker is precommit;
     * preferences then one CAS; DB receipt only after exact read-back. */
    fun restore(db:AppDatabase,dir:File,q:File,source:RestoreSourceApproval.Result,
        knowledge:RestoreKnowledgeReferences.Result,plugins:ExtendedFeatureBackup.PluginIdentityMap,
        installed:Map<String,String>,expected:Map<String,*>,approved:Boolean,
        encrypt:(String)->String,decrypt:(String)->String,
        current:()->Map<String,*>,commit:(Map<String,Any?>,Map<String,Any?>)->Boolean,
        busy:()->Boolean):Result = restoreWithArchive(db,dir,q,source,knowledge,plugins,installed,
            expected,approved,decrypt,encrypt,decrypt,current,commit,busy)

    fun restoreWithArchive(db:AppDatabase,dir:File,q:File,source:RestoreSourceApproval.Result,
        knowledge:RestoreKnowledgeReferences.Result,plugins:ExtendedFeatureBackup.PluginIdentityMap,
        installed:Map<String,String>,expected:Map<String,*>,approved:Boolean,
        archiveDecrypt:(String)->String,localEncrypt:(String)->String,localDecrypt:(String)->String,
        current:()->Map<String,*>,commit:(Map<String,Any?>,Map<String,Any?>)->Boolean,
        busy:()->Boolean):Result {
        val loaded=load(dir,archiveDecrypt)
        val input=loaded.copy(values=loaded.values.filterKeys{BackupConfig.keyIsNotIgnore(it)})
        fun failure()=Result(input.archiveFiles,emptyMap(),emptyMap(),emptyMap(),0)
        if(!input.valid || !approved || busy() || proof(current())!=proof(expected))return failure()
        if(input.values.isEmpty())return Result(emptySet(),emptyMap(),emptyMap(),emptyMap(),0)
        return try {
            val receipts=db.runInTransaction(Callable{RestoreIdentityReceipt(db,q,source.archiveDigest,localEncrypt,localDecrypt,"ai-state")})
            val mapper=Mapper(db,source,knowledge,plugins,installed,expected,current(),input,receipts)
            db.runInTransaction(Callable{
                mapper.profiles();mapper.chatAndRead();mapper.remaining();mapper.stageReceipts()
            })
            if(mapper.updates.isNotEmpty()) {
                if(busy() || proof(current())!=proof(expected))return failure()
                receipts.prepareMarker() // encrypted before any SP mutation
                val original=keys.associateWith{expected[it]}
                if(busy() || !commit(original,mapper.updates))return failure()
                val actual=current()
                if(keys.any{key->actual[key]!=(mapper.updates[key]?:expected[key])})return failure()
                // Refuse to seal a receipt after another user edit; marker
                // stays pending rather than granting new authority.
                db.runInTransaction(Callable{
                    check(proof(current())==proof(actual))
                    receipts.commitRows()
                })
            }
            Result(mapper.pending,mapper.companions,mapper.sessions,mapper.readSessions,mapper.applied)
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){failure()}
    }
}
