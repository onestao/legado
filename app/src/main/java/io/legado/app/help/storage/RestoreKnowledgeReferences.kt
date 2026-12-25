package io.legado.app.help.storage

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import io.legado.app.constant.PreferKey
import io.legado.app.data.AppDatabase
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.BookCharacterRelation
import io.legado.app.data.entities.HttpTTS
import io.legado.app.data.entities.KnowledgeRecord
import io.legado.app.help.book.BookIdentity
import io.legado.app.help.book.isLocal
import io.legado.app.help.knowledge.KnowledgeStore
import io.legado.app.help.knowledge.KnowledgeVoiceCatalog
import io.legado.app.help.knowledge.KnowledgeVoiceHint
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechVoiceCatalogParser
import io.legado.app.help.readaloud.speech.SpeechVoiceGroupRepository
import io.legado.app.utils.GSON
import io.legado.app.utils.GSONStrict
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Callable

/** Portable data-only role/relationship/knowledge mapping. No AI, plugin or playback callbacks. */
internal object RestoreKnowledgeReferences {
    const val GROUP_IDENTITY_FILE="restoreKnowledgeGroupsV1.json"
    private data class GroupProof(val oldId:Long,val snapshotDigest:String)
    private data class GroupEvidence(val version:Int=1,val fileDigest:String,val rows:List<GroupProof>)
    data class RoleRef(val sourceId:Long,val targetId:Long,val entityUuid:String,val sourceScope:String,val targetScope:String)
    data class Result(val pending:Set<String>,val roles:Map<Long,RoleRef>,val groups:Map<Long,Long>,
        val newGroupIds:Set<Long>,val provenScopes:Map<String,String>,val applied:Int)
    private fun digest(raw:String)=MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        .joinToString(""){"%02x".format(it)}
    private fun fields(raw:String):JsonObject=requireNotNull(GSONStrict.fromJson(raw,JsonElement::class.java)).asJsonObject
    private fun <T> read(file:File,type:Class<T>,limit:Int):List<T> {
        if(!file.exists())return emptyList()
        val array=requireNotNull(GSONStrict.fromJson(RestoreIdentityPlan.readBounded(file),JsonElement::class.java)).asJsonArray
        require(array.size()<=limit)
        return array.map{requireNotNull(GSON.fromJson(it,type))}
    }
    private fun snapshotDigest(value:KnowledgeStore.VoiceGroupSnapshot)=digest(KnowledgeStore.groupJson(value))

    fun exportGroupIdentity(dir:File,rows:List<Pair<Long,KnowledgeStore.VoiceGroupSnapshot>>,
        encrypt:(String)->String,decrypt:(String)->String) {
        if(rows.isEmpty())return
        require(rows.all{it.first>0} && rows.map{it.first}.distinct().size==rows.size)
        val file=File(dir,Backup.knowledgeSpeakerGroupsFileName)
        val raw=RestoreIdentityPlan.readBounded(file)
        val actual=read(file,KnowledgeStore.VoiceGroupSnapshot::class.java,1000)
        require(actual.map(::snapshotDigest)==rows.map{snapshotDigest(it.second)})
        val proof=GroupEvidence(fileDigest=digest(raw),rows=rows.map{GroupProof(it.first,snapshotDigest(it.second))})
        File(dir,GROUP_IDENTITY_FILE).writeText(ExtendedFeatureBackup.encryptVerified(GSON.toJson(proof),encrypt,decrypt))
    }

    private fun readGroupIdentity(dir:File,groups:List<KnowledgeStore.VoiceGroupSnapshot>,
        decrypt:(String)->String):List<Long>? {
        val proofFile=File(dir,GROUP_IDENTITY_FILE)
        if(!proofFile.exists())return null
        val raw=RestoreIdentityPlan.readBounded(File(dir,Backup.knowledgeSpeakerGroupsFileName))
        val evidence=requireNotNull(GSON.fromJson(decrypt(RestoreIdentityPlan.readBounded(proofFile,24L*1024*1024)),GroupEvidence::class.java))
        require(evidence.version==1 && evidence.fileDigest==digest(raw) && evidence.rows.size==groups.size)
        require(evidence.rows.all{it.oldId>0} && evidence.rows.map{it.oldId}.distinct().size==groups.size)
        require(evidence.rows.map{it.snapshotDigest}==groups.map(::snapshotDigest))
        return evidence.rows.map{it.oldId}
    }

    private fun proof(value:Any)=ExtendedFeatureBackup.identityProof(value)

    private class Allocator(private var sequence:Long,private val reserved:Set<Long>) {
        fun next():Long? {
            while(sequence<Long.MAX_VALUE) {
                sequence++
                if(sequence>0 && sequence !in reserved)return sequence
            }
            return null
        }
    }
    private fun nextSequence(db:AppDatabase,table:String,maxLocal:Long):Long =
        db.query("SELECT seq FROM sqlite_sequence WHERE name=?",arrayOf(table)).use{
            if(it.moveToFirst())maxOf(maxLocal,it.getLong(0))else maxLocal
        }

    /** Local dangling character references can otherwise be resurrected by a
     * new Room row. Query existing columns only, never guess a character. */
    private fun roleAllocator(db:AppDatabase,oldIds:Set<Long>,prefs:Map<String,*>):Allocator? = runCatching {
        val reserved=oldIds.toMutableSet();var inspected=0L
        fun charge(raw:String) {
            inspected+=raw.length
            require(raw.length<=256*1024 && inspected<=32L*1024*1024)
        }
        fun id(raw:String?) {
            if(raw.isNullOrBlank())return
            val value=raw.toLongOrNull()?:error("unknown character identifier")
            if(value>0)reserved.add(value)
            require(value>=0 && reserved.size<=200_000)
        }
        fun companion(raw:String?) {
            if(raw.isNullOrBlank())return
            // Actual AiChatActivity.character companion ID spelling, not
            // arbitrary numbers in book keys, session UUIDs, prompts or memory.
            if(raw.startsWith("character_"))id(raw.removePrefix("character_"))
        }
        fun parse(raw:String):JsonElement {
            charge(raw)
            return requireNotNull(GSONStrict.fromJson(raw,JsonElement::class.java))
        }
        fun string(obj:JsonObject,key:String):String? =
            obj[key]?.takeUnless{it.isJsonNull}?.let{require(it.isJsonPrimitive);it.asString}
        fun rows(key:String,read:(JsonObject)->Unit) {
            val value=prefs[key]?:return
            require(value is String)
            if(value.isNotBlank())parse(value).asJsonArray.forEach{read(it.asJsonObject)}
        }
        // Actual local persisted character/companion keys; sessionId remains a
        // separate namespace and must not be parsed as a character ID.
        rows(PreferKey.aiChatCompanionList){obj->id(string(obj,"characterId"));companion(string(obj,"id"))}
        rows(PreferKey.aiChatSessionList){obj->companion(string(obj,"companionId"))}
        val current=prefs[PreferKey.aiCurrentChatCompanionId]
        require(current==null || current is String);companion(current as? String)
        fun inspect(sql:String,read:(String)->Unit) {
            db.query(sql,emptyArray()).use{cursor->while(cursor.moveToNext()){
                require(!cursor.isNull(0));val raw=cursor.getString(0)
                if(raw.isNotBlank())read(raw)
            }}
        }
        inspect("SELECT CAST(characterId AS TEXT) FROM ai_generated_images",::id)
        inspect("SELECT CASE WHEN length(CAST(createdCharacterIdsJson AS BLOB))<=262144 THEN createdCharacterIdsJson ELSE NULL END FROM ai_read_aloud_role_caches"){raw->
            parse(raw).asJsonArray.forEach{id(it.asString)}
        }
        inspect("SELECT CASE WHEN length(CAST(segmentsJson AS BLOB))<=262144 THEN segmentsJson ELSE NULL END FROM ai_read_aloud_role_caches"){raw->
            val node=parse(raw)
            val segments=if(node.isJsonArray)node.asJsonArray else node.asJsonObject.getAsJsonArray("segments")
            requireNotNull(segments).forEach{id(string(it.asJsonObject,"characterId"))}
        }
        // Undo snapshots contain portable UUIDs/zero numeric IDs today.
        // Older nested records with explicit character FK fields still reserve
        // those IDs. Unknown kind or malformed schema stops allocation.
        fun visit(value:JsonElement,depth:Int) {
            require(depth<=32)
            when {
                value.isJsonArray->value.asJsonArray.forEach{visit(it,depth+1)}
                value.isJsonObject->value.asJsonObject.entrySet().forEach{(key,v)->
                    when(key) {
                        "characterId","fromCharacterId","toCharacterId"->if(!v.isJsonNull)id(v.asString)
                        "createdCharacterIds"->if(!v.isJsonNull)v.asJsonArray.forEach{id(it.asString)}
                        "before","after","payload"->if(v.isJsonPrimitive && v.asJsonPrimitive.isString &&
                            v.asString.trimStart().let{it.startsWith("{")||it.startsWith("[")})visit(parse(v.asString),depth+1)
                        else->visit(v,depth+1)
                    }
                }
            }
        }
        inspect("SELECT CASE WHEN kind IN ('batch','role_meta','relation_meta','voice_review','voice_tags','mapping','condition','group_hint') AND length(CAST(payload AS BLOB))<=262144 THEN payload ELSE NULL END FROM knowledge_records"){raw->
            visit(parse(raw),0)
        }
        val maxLocal=db.bookCharacterDao.allCharacters().maxOfOrNull{it.id}?:0L
        Allocator(nextSequence(db,"book_characters",maxLocal),reserved)
    }.getOrNull()

    private fun groupAllocator(db:AppDatabase,oldIds:List<Long>?,prefs:Map<String,*>):Allocator?=runCatching {
        val reserved=oldIds.orEmpty().toMutableSet()
        val raw=prefs[PreferKey.ttsSpeakerGroupExpandedIds]
        if(raw!=null) {
            require(raw is String && raw.length<=256*1024)
            if(raw.isNotBlank()) {
                val array=requireNotNull(GSONStrict.fromJson(raw,JsonElement::class.java)).asJsonArray
                require(array.size()<=100_000)
                array.forEach{reserved.add(it.asString.toLong().also{value->require(value>0)})}
            }
        }
        val maxLocal=db.readAloudSpeakerGroupDao.groups().maxOfOrNull{it.id}?:0L
        Allocator(nextSequence(db,"read_aloud_speaker_groups",maxLocal),reserved)
    }.getOrNull()

    private class Mapper(val db:AppDatabase,val source:RestoreSourceApproval.Result,
        val plugins:ExtendedFeatureBackup.PluginIdentityMap,val installed:Map<String,String>,
        val currentPolicy:()->Map<String,*>,val oldHttp:Map<Long,HttpTTS>,
        val oldBooks:List<Book>,val originals:List<BookCharacter>,val originalRelations:List<BookCharacterRelation>,
        val receipts:RestoreIdentityReceipt) {
        val pending=linkedSetOf<String>()
        val roleRefs=linkedMapOf<Long,RoleRef>()
        val groupRefs=linkedMapOf<Long,Long>()
        val newGroupIds=linkedSetOf<Long>()
        val newRoles=linkedSetOf<String>()
        val newRelations=linkedSetOf<List<Any>>()
        val newRecords=linkedSetOf<String>()
        val newGroups=linkedSetOf<String>()
        val recordIds=linkedMapOf<String,String>()
        val scopeMap=linkedMapOf<String,String>()
        var applied=0
        private val store=KnowledgeStore(db)
        private val oldRoleById=originals.groupBy{it.id}
        private val oldRoleByUuid=originals.filter{BookCharacter.validEntityUuid(it.entityUuid)}.groupBy{it.entityUuid}

        fun scopes() {
            val targets=db.bookDao.all.groupBy{it.bookUrl}
            val byWork=oldBooks.groupBy{BookIdentity.key(it)}
            val targetWorks=targets.values.flatten().groupBy{BookIdentity.key(it)}
            oldBooks.groupBy{it.bookUrl}.forEach{(url,rows)->
                val old=rows.singleOrNull()?:return@forEach
                val target=targets[url]?.singleOrNull()?:return@forEach
                // The actual book and rule origin must have been verified by
                // the earlier restore; work labels alone do not bind another edition.
                val originOk=old.isLocal && target.isLocal || source.bookProofs[old.origin]?.let{proof->
                    db.bookSourceDao.getBookSource(old.origin)?.let{RestoreSourceApproval.contract(it)==proof}
                }==true
                val work=BookIdentity.key(old)
                if(!originOk || old.origin!=target.origin || work.isBlank() || BookIdentity.key(target)!=work)return@forEach
                // A local absolute URL is not portable file identity. Only a
                // unique actual work key may identify local-book role scope.
                if(!old.isLocal)scopeMap[url]=target.bookUrl
                if(byWork[work]?.size==1 && targetWorks[work]?.size==1)scopeMap[work]=work
            }
        }
        private fun mapRoute(raw:String):String? {
            if(raw.isBlank())return ""
            return RestoreMappedReferences.mapRoute(db,raw,source.http,plugins,installed,currentPolicy())
        }
        private fun mapRole(row:BookCharacter,scope:String):BookCharacter? {
            if(!BookCharacter.validEntityUuid(row.entityUuid) || row.name.isBlank() ||
                row.name.length>512 || row.roleLevel !in BookCharacter.ROLE_NORMAL..BookCharacter.ROLE_MAIN ||
                !BookCharacter.validVoiceBindingPolicy(row.voiceBindingPolicy) ||
                !BookCharacter.validRoleLevelSource(row.roleLevelSource) ||
                row.voiceBindingPolicy==BookCharacter.VOICE_BINDING_MANUAL_DEFAULT && row.speechRouteJson.isNotBlank())return null
            val route=mapRoute(row.speechRouteJson)?:return null
            // Avatar path is a device asset, not portable identity. Asset proof
            // will be handled separately; no foreign absolute path activation.
            return row.copy(id=0,bookUrl=scope,speechRouteJson=route,avatar="")
        }
        fun restoreRoles(existingOnly:Boolean=false) {
            val dao=db.bookCharacterDao
            val local=dao.allCharacters()
            val localByUuid=local.groupBy{it.entityUuid}
            val localByName=local.groupBy{it.bookUrl to it.name}.toMutableMap()
            val incomingNames=originals.groupingBy{it.bookUrl to it.name}.eachCount()
            val allocator by lazy {roleAllocator(db,originals.mapTo(hashSetOf()){it.id},currentPolicy())}
            originals.forEach{old->
                val scope=scopeMap[old.bookUrl]
                val uuid=old.entityUuid
                val byUuid=localByUuid[uuid]?.singleOrNull()
                val byName=scope?.let{localByName[it to old.name]?.singleOrNull()}
                if(scope==null || old.id<=0 || oldRoleById[old.id]?.size!=1 ||
                    oldRoleByUuid[uuid]?.size!=1 || incomingNames[old.bookUrl to old.name]!=1 ||
                    !BookCharacter.validEntityUuid(uuid) ||
                    (byUuid!=null && (byUuid.bookUrl!=scope || byName!=null && byName.id!=byUuid.id)) ||
                    (byUuid==null && byName!=null)) {
                    pending.add(Backup.bookCharactersFileName);return@forEach
                }
                if(!receipts.allows("role",uuid,byUuid?.id?.toString(),byUuid?.let(::proof))) {
                    pending.add(Backup.bookCharactersFileName);return@forEach
                }
                val mapped=mapRole(old,scope)
                val localId=if(byUuid!=null) {
                    // Same UUID/scope proves the endpoint; existing user facts,
                    // tier/provenance, route, explicit manual-default and avatar
                    // always win, even if an old archive omitted those fields.
                    if(mapped==null || !KnowledgeStore.equalSnapshot(KnowledgeStore.roleJson(byUuid),
                            KnowledgeStore.roleJson(mapped.copy(avatar=byUuid.avatar))))
                        pending.add(Backup.bookCharactersFileName)
                    byUuid.id
                } else {
                    if(existingOnly || mapped==null){pending.add(Backup.bookCharactersFileName);return@forEach}
                    // C117→118 DAO validates policy and provenance. Legacy missing
                    // fields are 0, never inferred as explicit manual-default.
                    val allocated=allocator?.next()
                    if(allocated==null){pending.add(Backup.bookCharactersFileName);return@forEach}
                    val id=dao.insertKnowledgeCharacter(mapped.copy(id=allocated))
                    check(id==allocated)
                    receipts.record("role",uuid,id.toString(),proof(checkNotNull(dao.getCharacter(id))))
                    localByName[scope to mapped.name]=listOf(mapped.copy(id=id))
                    newRoles.add(uuid);applied++;id
                }
                if(old.avatar.isNotBlank() && byUuid?.avatar!=old.avatar)pending.add(Backup.bookCharactersFileName)
                roleRefs[old.id]=RoleRef(old.id,localId,uuid,old.bookUrl,scope)
            }
        }
        fun restoreRelations() {
            val dao=db.bookCharacterDao
            fun key(r:BookCharacterRelation)=listOf(r.bookUrl,r.fromCharacterId,r.toCharacterId,r.relationName)
            val counts=originalRelations.groupingBy(::key).eachCount()
            originalRelations.forEach{old->
                val from=roleRefs[old.fromCharacterId];val to=roleRefs[old.toCharacterId]
                if(from==null || to==null || from.targetId==to.targetId || from.sourceScope!=old.bookUrl ||
                    to.sourceScope!=old.bookUrl || from.targetScope!=to.targetScope || old.relationName.isBlank() ||
                    counts[key(old)]!=1) {pending.add(Backup.bookCharacterRelationsFileName);return@forEach}
                val mapped=old.copy(id=0,bookUrl=from.targetScope,fromCharacterId=from.targetId,toCharacterId=to.targetId)
                val existing=dao.getRelation(mapped.bookUrl,mapped.fromCharacterId,mapped.toCharacterId,mapped.relationName)
                val identity=GSON.toJson(listOf(old.bookUrl,from.entityUuid,to.entityUuid,old.relationName))
                if(!receipts.allows("relation",identity,existing?.id?.toString(),existing?.let(::proof))) {
                    pending.add(Backup.bookCharacterRelationsFileName);return@forEach
                }
                if(existing==null) {
                    val id=dao.insertKnowledgeRelation(mapped)
                    receipts.record("relation",identity,id.toString(),proof(checkNotNull(dao.getRelation(id))))
                    newRelations.add(listOf(mapped.bookUrl,from.entityUuid,to.entityUuid,mapped.relationName))
                    applied++
                } else if(!KnowledgeStore.equalSnapshot(KnowledgeStore.relationJson(existing),KnowledgeStore.relationJson(mapped)))
                    pending.add(Backup.bookCharacterRelationsFileName)
            }
        }
        private fun mapGroup(snapshot:KnowledgeStore.VoiceGroupSnapshot):KnowledgeStore.VoiceGroupSnapshot? {
            store.validateRestoredGroup(snapshot)
            val mapped=snapshot.items.map{item->
                val route=SpeechRoute(engineType=item.engineType,engineValue=item.engineValue,
                    speakerName=item.speakerName,toneID=item.toneID,groupId=item.sourceGroupId,groupName=item.sourceGroupName)
                val text=mapRoute(route.toJson())?:return null
                if(text.isBlank())return null
                val value=SpeechRoute.fromJson(text)
                if(value.engineType !in setOf(SpeechRoute.ENGINE_HTTP,SpeechRoute.ENGINE_PLUGIN) ||
                    value.engineValue.isBlank())return null
                val name=if(value.engineType==SpeechRoute.ENGINE_HTTP)db.httpTTSDao.get(value.engineValue.toLong())?.name
                    else db.ttsPluginDao.getEngine(value.engineValue)?.name
                item.copy(id=0,groupId=0,engineValue=value.engineValue,engineName=name?:return null)
            }
            if(mapped.map(SpeechVoiceGroupRepository::itemKey).distinct().size!=mapped.size)return null
            return snapshot.copy(items=mapped)
        }
        fun restoreGroups(groups:List<KnowledgeStore.VoiceGroupSnapshot>,ids:List<Long>?) {
            val dao=db.readAloudSpeakerGroupDao
            val groupsByName=dao.groups().groupBy{it.name}
            val members=dao.items().groupBy{it.groupId}
            val incomingCounts=groups.groupingBy{it.group.name}.eachCount()
            val allocator by lazy {groupAllocator(db,ids,currentPolicy())}
            groups.forEachIndexed{index,old->
                val mapped=runCatching{mapGroup(old)}.getOrNull()
                val existing=groupsByName[old.group.name].orEmpty()
                if(mapped==null || incomingCounts[old.group.name]!=1 || existing.size>1 ||
                    (existing.isNotEmpty() && (existing.single().createdAt!=old.group.createdAt || old.group.createdAt<=0))) {
                    pending.add(Backup.knowledgeSpeakerGroupsFileName);return@forEachIndexed
                }
                val identity=ids?.get(index)?.toString()?:snapshotDigest(old)
                val localGroup=existing.singleOrNull()
                val localProof=localGroup?.let{snapshotDigest(KnowledgeStore.VoiceGroupSnapshot(it,members[it.id].orEmpty()))}
                if(!receipts.allows("group",identity,localGroup?.id?.toString(),localProof)) {
                    pending.add(Backup.knowledgeSpeakerGroupsFileName);return@forEachIndexed
                }
                val targetId=if(existing.isEmpty()) {
                    val allocated=allocator?.next()
                    if(allocated==null){pending.add(Backup.knowledgeSpeakerGroupsFileName);return@forEachIndexed}
                    val id=dao.insertRestoredGroup(mapped.group.copy(id=allocated))
                    check(id==allocated)
                    if(mapped.items.isNotEmpty())dao.insertRestoredGroupItems(mapped.items.map{it.copy(id=0,groupId=id)})
                    val inserted=checkNotNull(dao.groups().singleOrNull{it.id==id})
                    receipts.record("group",identity,id.toString(),snapshotDigest(KnowledgeStore.VoiceGroupSnapshot(inserted,dao.itemsByGroup(id))))
                    newGroupIds.add(id);newGroups.add(mapped.group.name);applied++;id
                } else {
                    val group=existing.single()
                    if(!KnowledgeStore.equalSnapshot(KnowledgeStore.groupJson(KnowledgeStore.VoiceGroupSnapshot(group,members[group.id].orEmpty())),
                            KnowledgeStore.groupJson(mapped))) {
                        pending.add(Backup.knowledgeSpeakerGroupsFileName);return@forEachIndexed
                    }
                    group.id
                }
                ids?.get(index)?.let{groupRefs[it]=targetId}
            }
        }

        private data class Voice(val key:String,val hint:KnowledgeVoiceHint)
        private fun mapVoice(key:String,saved:KnowledgeVoiceHint):Voice? {
            val parts=key.split('|',limit=4)
            if(parts.size!=4 || parts[2].isBlank() || parts[3].isNotBlank() || parts[2]!=saved.voiceId ||
                saved.modelVersion.isNotBlank() || saved.modelFingerprint.isNotBlank())return null
            val type=parts[0];val old=parts[1];val tone=parts[2]
            val route=SpeechRoute(engineType=type,engineValue=old,toneID=tone)
            val mapped=mapRoute(route.toJson())?:return null
            val target=SpeechRoute.fromJson(mapped)
            val actual=when(type) {
                "http" -> {
                    val original=old.toLongOrNull()?.let(oldHttp::get)?:return null
                    if(!saved.engine.equals(original.name.ifBlank{"HTTP TTS"},true))return null
                    val current=db.httpTTSDao.get(target.engineValue.toLong())?:return null
                    val sp=SpeechVoiceCatalogParser.flattenSpeakers(current.speakersJson).singleOrNull{it.toneID==tone}?:return null
                    KnowledgeVoiceHint(current.name.ifBlank{"HTTP TTS"},tone,sp.speakerName,sp.groupName,mode="online")
                }
                "plugin" -> {
                    if(!saved.engine.equals(old,true))return null
                    val sp=db.ttsPluginDao.getSpeaker(target.engineValue,tone)?:return null
                    KnowledgeVoiceHint(target.engineValue,tone,sp.name.ifBlank{tone},
                        sp.groupName.ifBlank{if(sp.isOnline)"在线" else "离线"},sp.locale,if(sp.isOnline)"online" else "offline")
                }
                else -> return null
            }
            // Existing matcher requires explicitly supplied mode/language to
            // be compatible. Do not erase a nonempty, unverifiable attribute.
            if(saved.mode.isNotBlank() && saved.mode!=actual.mode ||
                saved.language.isNotBlank() && !saved.language.equals(actual.language,true))return null
            return Voice(SpeechVoiceGroupRepository.routeKey(target),actual)
        }
        private fun ref(uuid:String?,scope:String):RoleRef? {
            val original=oldRoleByUuid[uuid?:return null]?.singleOrNull()?:return null
            return roleRefs[original.id]?.takeIf{it.sourceScope==scope}
        }
        private fun mappedRecord(row:KnowledgeRecord):KnowledgeRecord? {
            if(row.kind==KnowledgeStore.BATCH)return null
            store.validateRestoredRecord(row)
            val global=row.scope==KnowledgeStore.GLOBAL_SCOPE
            val scope=if(global)row.scope else scopeMap[row.scope]?:return null
            var payload=row.payload
            val newId=when(row.kind) {
                KnowledgeStore.CONDITION -> {
                    val mode=listOf("ROLES","RELATIONS","VOICE_REVIEWS","CASTING").singleOrNull{
                        KnowledgeStore.stableRecordId(row.kind,row.scope,it)==row.id
                    }?:return null
                    KnowledgeStore.stableRecordId(row.kind,scope,mode)
                }
                KnowledgeStore.ROLE_META -> {
                    if(global)return null
                    val obj=fields(row.payload)
                    val meta=GSON.fromJson(obj,io.legado.app.help.knowledge.KnowledgeRoleMetadata::class.java)
                    val role=ref(meta.entityUuid,row.scope)?:return null
                    val old=oldRoleById[role.sourceId]?.singleOrNull()?:return null
                    if(meta.bookKey!=row.scope || meta.name!=old.name ||
                        db.bookCharacterDao.getCharacter(role.targetId)?.name!=meta.name ||
                        KnowledgeStore.stableRecordId(row.kind,row.scope,role.entityUuid,meta.sourceName)!=row.id)return null
                    obj.addProperty("bookKey",scope);payload=GSON.toJson(obj)
                    KnowledgeStore.stableRecordId(row.kind,scope,role.entityUuid,meta.sourceName)
                }
                KnowledgeStore.RELATION_META -> {
                    if(global)return null
                    val obj=fields(row.payload)
                    val meta=GSON.fromJson(obj,io.legado.app.help.knowledge.KnowledgeRelationMetadata::class.java)
                    val from=ref(meta.fromEntityUuid,row.scope)?:return null
                    val to=ref(meta.toEntityUuid,row.scope)?:return null
                    if(meta.bookKey!=row.scope || from.targetId==to.targetId ||
                        db.bookCharacterDao.getCharacter(from.targetId)?.name!=meta.fromName ||
                        db.bookCharacterDao.getCharacter(to.targetId)?.name!=meta.toName)return null
                    val relation=originalRelations.singleOrNull{r->r.bookUrl==row.scope &&
                        r.fromCharacterId==from.sourceId && r.toCharacterId==to.sourceId &&
                        KnowledgeStore.stableRecordId(row.kind,row.scope,from.entityUuid,to.entityUuid,r.relationName,meta.sourceName)==row.id
                    }?:return null
                    if(db.bookCharacterDao.getRelation(scope,from.targetId,to.targetId,relation.relationName)==null)return null
                    obj.addProperty("bookKey",scope);payload=GSON.toJson(obj)
                    KnowledgeStore.stableRecordId(row.kind,scope,from.entityUuid,to.entityUuid,relation.relationName,meta.sourceName)
                }
                KnowledgeStore.VOICE_TAGS,KnowledgeStore.VOICE_REVIEW,KnowledgeStore.MAPPING -> {
                    if(!global)return null
                    val obj=fields(row.payload)
                    val oldKey=obj.get("localKey")?.asString?:return null
                    val saved=GSON.fromJson(obj.get("localIdentity"),KnowledgeVoiceHint::class.java)?:return null
                    val voice=mapVoice(oldKey,saved)?:return null
                    fun id(key:String,identity:KnowledgeVoiceHint):String=when(row.kind) {
                        KnowledgeStore.VOICE_TAGS->KnowledgeVoiceCatalog.manualTagId(key,identity)
                        KnowledgeStore.VOICE_REVIEW->{
                            val link=GSON.fromJson(obj,io.legado.app.help.knowledge.KnowledgeVoiceLink::class.java)
                            KnowledgeStore.stableRecordId(row.kind,scope,key,link.sourceName,link.review.voice.engine,
                                link.review.voice.voiceId,link.review.voice.displayName)
                        }
                        else->{
                            val link=GSON.fromJson(obj,io.legado.app.help.knowledge.KnowledgeVoiceWorkflow.Replacement::class.java)
                            KnowledgeStore.stableRecordId(row.kind,scope,link.source,link.externalVoice.engine,
                                link.externalVoice.voiceId,link.externalVoice.displayName,key)
                        }
                    }
                    if(id(oldKey,saved)!=row.id)return null
                    val mappedId=id(voice.key,voice.hint)
                    obj.addProperty("localKey",voice.key);obj.add("localIdentity",GSON.toJsonTree(voice.hint))
                    payload=GSON.toJson(obj);mappedId
                }
                // group_hint has no actual producer/consumer schema on this
                // baseline. Unknown payload never becomes an active record.
                else -> return null
            }
            return row.copy(id=newId,scope=scope,payload=payload).also(store::validateRestoredRecord)
        }

        fun restoreRecords(records:List<KnowledgeRecord>) {
            val counts=records.groupingBy{it.id}.eachCount()
            val mapped=records.filter{it.kind!=KnowledgeStore.BATCH}.mapNotNull{old->
                val row=if(counts[old.id]==1)runCatching{mappedRecord(old)}.getOrNull() else null
                if(row==null){pending.add(Backup.knowledgeRecordsFileName);null}else old to row
            }
            val idCounts=mapped.groupingBy{it.second.id}.eachCount()
            mapped.forEach{(old,row)->
                val local=db.knowledgeDao.get(row.id)
                if(!receipts.allows("record",old.id,local?.id,local?.let(::proof)) ||
                    idCounts[row.id]!=1 || local!=null && !KnowledgeStore.equalSnapshot(GSON.toJson(local),GSON.toJson(row))) {
                    pending.add(Backup.knowledgeRecordsFileName);return@forEach
                }
                if(local==null){
                    db.knowledgeDao.put(row);receipts.record("record",old.id,row.id,proof(checkNotNull(db.knowledgeDao.get(row.id))))
                    newRecords.add(row.id);applied++
                }
                recordIds[old.id]=row.id
            }
            records.filter{it.kind==KnowledgeStore.BATCH}.forEach{old->
                val prepared=if(counts[old.id]==1)runCatching{prepareBatch(old)}.getOrNull()else null
                if(prepared==null){pending.add(Backup.knowledgeRecordsFileName);return@forEach}
                val (saved,allNew)=prepared
                val existing=db.knowledgeDao.get(saved.id)
                if(!receipts.allows("batch",old.id,existing?.id,existing?.let(::proof)) ||
                    existing!=null && !KnowledgeStore.equalSnapshot(GSON.toJson(existing),GSON.toJson(saved)) ||
                    existing==null && !allNew) {
                    pending.add(Backup.knowledgeRecordsFileName);return@forEach
                }
                if(existing==null) {
                    db.knowledgeDao.put(saved)
                    receipts.record("batch",old.id,saved.id,proof(checkNotNull(db.knowledgeDao.get(saved.id))))
                    applied++
                }
            }
        }

        private fun prepareBatch(row:KnowledgeRecord):Pair<KnowledgeRecord,Boolean>? {
            store.validateRestoredRecord(row)
            val original=GSON.fromJson(row.payload,KnowledgeStore.Batch::class.java)
            val scope=if(row.scope==KnowledgeStore.GLOBAL_SCOPE)row.scope else scopeMap[row.scope]?:return null
            var allNew=true
            val incoming=original.changes.map{change->
                val target=change.target
                val targetScope=if(target.scope==KnowledgeStore.GLOBAL_SCOPE)target.scope else scopeMap[target.scope]?:return null
                var mappedTarget=target.copy(scope=targetScope)
                fun snapshot(raw:String?):String? {
                    if(raw==null)return null
                    return when(target.kind) {
                        KnowledgeStore.ROLE->{
                            val role=GSON.fromJson(raw,BookCharacter::class.java)
                            val mapped=mapRole(role,targetScope)?:return null
                            if(role.id!=0L || role.avatar.isNotBlank())null else KnowledgeStore.roleJson(mapped)
                        }
                        KnowledgeStore.RELATION->{
                            val rel=GSON.fromJson(raw,BookCharacterRelation::class.java)
                            KnowledgeStore.relationJson(rel.copy(bookUrl=targetScope))
                        }
                        KnowledgeStore.GROUP->mapGroup(GSON.fromJson(raw,KnowledgeStore.VoiceGroupSnapshot::class.java))
                            ?.let{KnowledgeStore.groupJson(it)}
                        KnowledgeStore.RECORD->mappedRecord(GSON.fromJson(raw,KnowledgeRecord::class.java))?.let{
                            if(it.id!=mappedTarget.name)null else GSON.toJson(it)
                        }
                        else->null
                    }
                }
                when(target.kind) {
                    KnowledgeStore.ROLE->{
                        val role=ref(target.entityUuid,target.scope)?:return null
                        if(role.entityUuid !in newRoles)allNew=false
                    }
                    KnowledgeStore.RELATION->{
                        val from=ref(target.entityUuid,target.scope)?:return null
                        val to=ref(target.toEntityUuid,target.scope)?:return null
                        if(listOf<Any>(targetScope,from.entityUuid,to.entityUuid,target.relationName) !in newRelations)allNew=false
                    }
                    KnowledgeStore.GROUP->if(target.name !in newGroups)allNew=false
                    KnowledgeStore.RECORD->{
                        val id=recordIds[target.name]?:return null
                        if(id !in newRecords)allNew=false
                        mappedTarget=mappedTarget.copy(name=id)
                    }
                    else->return null
                }
                val before=snapshot(change.before);val after=snapshot(change.after)
                if(change.before!=null && before==null || change.after!=null && after==null)return null
                KnowledgeStore.Change(mappedTarget,before,after)
            }
            val mapped=original.copy(scope=scope,changes=incoming)
            val saved=row.copy(scope=scope,payload=GSON.toJson(mapped))
            store.validateRestoredRecord(saved)
            // Active undo must compare exactly against current mapped after
            // state; never grant an imported history authority over existing
            // local rows, even if the independent snapshots happen to match.
            if(store.undoConflicts(mapped).isNotEmpty())return null
            return saved to allNew
        }
    }

    fun restore(db:AppDatabase,dir:File,quarantine:File,source:RestoreSourceApproval.Result,
        plugins:ExtendedFeatureBackup.PluginIdentityMap,installed:Map<String,String>,
        policy:()->Map<String,*>,encrypt:(String)->String,decrypt:(String)->String):Result =
        restoreWithArchive(db,dir,quarantine,source,plugins,installed,policy,decrypt,encrypt,decrypt)

    fun restoreWithArchive(db:AppDatabase,dir:File,quarantine:File,source:RestoreSourceApproval.Result,
        plugins:ExtendedFeatureBackup.PluginIdentityMap,installed:Map<String,String>,
        policy:()->Map<String,*>,archiveDecrypt:(String)->String,
        localEncrypt:(String)->String,localDecrypt:(String)->String):Result {
        val pending=linkedSetOf<String>()
        fun <T> section(name:String,type:Class<T>,limit:Int):List<T> = try{read(File(dir,name),type,limit)}
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){pending.add(name);emptyList()}
        val books=section("bookshelf.json",Book::class.java,25_000)
        val roles=section(Backup.bookCharactersFileName,BookCharacter::class.java,25_000)
        val relations=section(Backup.bookCharacterRelationsFileName,BookCharacterRelation::class.java,100_000)
        val records=section(Backup.knowledgeRecordsFileName,KnowledgeRecord::class.java,25_000)
        val groups=section(Backup.knowledgeSpeakerGroupsFileName,KnowledgeStore.VoiceGroupSnapshot::class.java,1000)
        val groupIds=try{readGroupIdentity(dir,groups,archiveDecrypt)}catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){pending.add(GROUP_IDENTITY_FILE);pending.add(Backup.knowledgeSpeakerGroupsFileName);null}
        val oldHttp=runCatching{RestoreIdentityPlan.readVerifiedHttp(dir,archiveDecrypt).groupBy{it.id}
            .mapNotNull{(id,rows)->rows.singleOrNull()?.let{id to it}}.toMap()}.getOrDefault(emptyMap())
        return try {
            db.runInTransaction(Callable {
                val receipts=RestoreIdentityReceipt(db,quarantine,source.archiveDigest,localEncrypt,localDecrypt)
                val mapper=Mapper(db,source,plugins,installed,policy,oldHttp,books,roles,relations,receipts)
                mapper.scopes();mapper.restoreRoles();mapper.restoreRelations()
                if(Backup.knowledgeSpeakerGroupsFileName !in pending)mapper.restoreGroups(groups,groupIds)
                mapper.restoreRecords(records)
                receipts.finish()
                Result(pending+mapper.pending,mapper.roleRefs,mapper.groupRefs,mapper.newGroupIds,mapper.scopeMap,mapper.applied)
            })
        } catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception) {
            Result(pending+listOf(Backup.bookCharactersFileName,Backup.bookCharacterRelationsFileName,
                Backup.knowledgeSpeakerGroupsFileName,Backup.knowledgeRecordsFileName,GROUP_IDENTITY_FILE).filter{File(dir,it).exists()},
                emptyMap(),emptyMap(),emptySet(),emptyMap(),0)
        }
    }

    /** Read-only identity view for an independently approved AI/private/runtime section.
     * Never insert roles, groups, relations or records as a side-effect of that approval. */
    fun proveExistingWithArchive(db:AppDatabase,dir:File,q:File,source:RestoreSourceApproval.Result,
        plugins:ExtendedFeatureBackup.PluginIdentityMap,installed:Map<String,String>,
        policy:()->Map<String,*>,archiveDecrypt:(String)->String,localEncrypt:(String)->String,
        localDecrypt:(String)->String):Result {
        return try{
            val books=read(File(dir,"bookshelf.json"),Book::class.java,25_000)
            val roles=read(File(dir,Backup.bookCharactersFileName),BookCharacter::class.java,25_000)
            val http=runCatching{RestoreIdentityPlan.readVerifiedHttp(dir,archiveDecrypt).groupBy{it.id}
                .mapNotNull{(id,rows)->rows.singleOrNull()?.let{id to it}}.toMap()}.getOrDefault(emptyMap())
            db.runInTransaction(Callable{
                val receipts=RestoreIdentityReceipt(db,q,source.archiveDigest,localEncrypt,localDecrypt)
                val mapper=Mapper(db,source,plugins,installed,policy,http,books,roles,emptyList(),receipts)
                mapper.scopes();mapper.restoreRoles(existingOnly=true)
                Result(mapper.pending,mapper.roleRefs,emptyMap(),emptySet(),mapper.scopeMap,0)
            })
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){Result(setOf(Backup.bookCharactersFileName),emptyMap(),emptyMap(),emptySet(),emptyMap(),0)}
    }

    /** Old group IDs are never inferred from array ordering or display name. */
    fun expandedGroups(incoming:Any?,local:Any?,result:Result):Pair<String?,Boolean> {
        if(incoming==null)return null to true
        return runCatching {
            val old=requireNotNull(GSONStrict.fromJson(incoming as String,JsonElement::class.java)).asJsonArray
            val values=if(local==null)com.google.gson.JsonArray() else
                requireNotNull(GSONStrict.fromJson(local as String,JsonElement::class.java)).asJsonArray
            var changed=false;var complete=true
            old.forEach{v->
                val target=result.groups[v.asString.toLongOrNull()]
                if(target==null){complete=false;return@forEach}
                val present=values.any{it.asString.toLongOrNull()==target}
                if(!present) {
                    if(target !in result.newGroupIds){complete=false;return@forEach}
                    values.add(target);changed=true
                }
            }
            (if(changed)GSON.toJson(values) else null) to complete
        }.getOrElse{null to false}
    }
}
