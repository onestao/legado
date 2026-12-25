package io.legado.app.help.storage

import io.legado.app.constant.PreferKey
import io.legado.app.data.AppDatabase
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.Cache
import io.legado.app.data.entities.HttpTTS
import io.legado.app.data.entities.RssSource
import io.legado.app.help.config.AtomicByteFileStore
import io.legado.app.utils.GSON
import io.legado.app.utils.GSONStrict
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Callable

/** Executable source approval is archive-bound and never based on a label/old ID. */
internal object RestoreSourceApproval {
    enum class Kind { HTTP, BOOK, RSS }
    enum class State { MATCHED, APPROVAL, BLOCKED }
    data class Row(val token:String,val kind:Kind,val title:String,val host:String,val state:State,val collision:Boolean,val oldHttpId:String?=null)
    data class Preview(val archiveDigest:String,val fingerprint:String,val rows:List<Row>,val invalidSections:Set<Kind>)
    data class Result(val http:RestoreIdentityPlan.HttpMapping,val verifiedBookKeys:Set<String>,val verifiedRssKeys:Set<String>,
                      val blockedBookKeys:Set<String>,val blockedRssKeys:Set<String>,val pending:Set<Kind>,
                      val bookProofs:Map<String,String>,val rssProofs:Map<String,String>,val allocatedHttpIds:Set<Long>,val completeReferenceScan:Boolean,val archiveDigest:String)
    private data class Input(val kind:Kind,val key:String,val title:String,val url:String,val contract:String,
        val http:HttpTTS?=null,val book:BookSource?=null,val rss:RssSource?=null)
    private data class Allocation(val token:String,val kind:Kind,val sourceKey:String,val contract:String,val target:String)
    private data class Ledger(val version:Int=3,val archiveDigest:String,val allocations:List<Allocation>)
    private data class Receipt(val version:Int=3,val archiveDigest:String,val targets:Map<String,String>)
    private data class Plan(val preview:Preview,val items:Map<String,Input>,val http:RestoreIdentityPlan.HttpMapping,
        val matchedBooks:Set<String>,val matchedRss:Set<String>,val ledger:Ledger?,val receipts:Receipt?,
        val reserved:Set<Long>,val ledgerBlocked:Boolean,val reservedValid:Boolean)

    private const val OLD_MAP_FILE="restore-source-map-v2.pending"
    private const val OLD_RECEIPT_KEY="restore.identity.source.v2"
    private const val RECEIPT_PREFIX="restore.identity.source.v3."
    private val digestPattern=Regex("[0-9a-f]{64}")
    private val mapPattern=Regex("restore-source-map-v3\\.([0-9a-f]{64})\\.pending")
    internal fun mapFile(archive:String)="restore-source-map-v3.$archive.pending"
    internal fun receiptKey(archive:String)=RECEIPT_PREFIX+archive
    const val BOOK_FILE="bookSource.json"
    const val RSS_FILE="rssSources.json"

    private fun sha(text:String):String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    internal fun contract(value:Any):String {
        val obj=GSON.toJsonTree(value).asJsonObject
        // Enabled/ordering/timing are local management state, not rule identity.
        // Names, URLs, header, JS and every actual serialized rule remain covered.
        listOf("enabled","enabledExplore","preload","customOrder","lastUpdateTime","respondTime","weight").forEach(obj::remove)
        return sha(GSON.toJson(obj))
    }
    private fun label(name:String,fallback:String):String {
        val raw=name.trim()
        return raw.takeIf { it.isNotBlank() && !it.contains("://") &&
            !Regex("(?i)(api.?key|token|authorization|sk-[a-z0-9])").containsMatchIn(it) }
            ?.take(100).orEmpty().ifBlank { fallback }
    }
    private fun host(url:String):String = runCatching { java.net.URI(url).host.orEmpty() }.getOrDefault("").take(120)
    private fun token(input:Input,index:Int):String = sha(GSON.toJson(listOf(input.kind.name,input.key,input.contract,index)))
    private fun parseObjects(file:File):List<JsonObject> {
        if(!file.exists()) return emptyList()
        return requireNotNull(GSONStrict.fromJson(RestoreIdentityPlan.readBounded(file),JsonElement::class.java))
            .asJsonArray.map { it.asJsonObject }.also { require(it.size<=10_000) }
    }
    private fun inputs(dir:File,decrypt:(String)->String):Pair<List<Input>,Set<Kind>> {
        val all=mutableListOf<Input>(); val invalid=linkedSetOf<Kind>()
        fun section(kind:Kind,read:()->List<Input>) {
            try { all.addAll(read()) }
            catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(_:Exception){invalid.add(kind)}
        }
        section(Kind.HTTP) { RestoreIdentityPlan.readVerifiedHttp(dir,decrypt).also {require(it.size<=10_000)}.map {
            Input(Kind.HTTP,it.id.toString(),label(it.name,"HTTP #${it.id}"),it.url,RestoreIdentityPlan.contract(it),http=it)
        } }
        section(Kind.BOOK) { parseObjects(File(dir,BOOK_FILE)).map { obj ->
            require(obj.has("bookSourceUrl") && obj.keySet().all { key -> BookSource::class.java.declaredFields.any { it.name==key && !java.lang.reflect.Modifier.isStatic(it.modifiers) } })
            val row=requireNotNull(GSON.fromJson(obj,BookSource::class.java))
            require(row.bookSourceUrl.isNotBlank())
            Input(Kind.BOOK,row.bookSourceUrl,label(row.bookSourceName,"Book source"),row.bookSourceUrl,contract(row),book=row)
        } }
        section(Kind.RSS) { parseObjects(File(dir,RSS_FILE)).map { obj ->
            require(obj.has("sourceUrl") && obj.keySet().all { key -> RssSource::class.java.declaredFields.any { it.name==key && !java.lang.reflect.Modifier.isStatic(it.modifiers) } })
            val row=requireNotNull(GSON.fromJson(obj,RssSource::class.java))
            require(row.sourceUrl.isNotBlank())
            Input(Kind.RSS,row.sourceUrl,label(row.sourceName,"RSS source"),row.sourceUrl,contract(row),rss=row)
        } }
        return all to invalid
    }

    private data class Reserved(val ids:Set<Long>,val valid:Boolean,val proof:String)
    private fun reservedIds(db:AppDatabase,preferences:Map<String,*>):Reserved {
        val reserved=linkedSetOf<Long>()
        var valid=true
        val snapshot=MessageDigest.getInstance("SHA-256")
        var inspected=0L
        fun hash(raw:String?) {
            val bytes=raw?.toByteArray(Charsets.UTF_8)
            snapshot.update(java.nio.ByteBuffer.allocate(4).putInt(bytes?.size?:-1).array())
            if(bytes!=null) snapshot.update(bytes)
        }
        fun id(raw:String?) { raw?.toLongOrNull()?.takeIf { it>0 }?.let(reserved::add) }
        fun route(raw:String?) {
            if(raw.isNullOrBlank()) return
            id(raw)
            // Old serialized routes may omit engineType; allocation protection
            // must reserve numbers even when the route itself is not mappable.
            if(raw.length>256*1024){valid=false;return}
            Regex("[0-9]+").findAll(raw).forEach{id(it.value)}
            if(raw.trimStart().startsWith("{")) runCatching {
                val obj=GSONStrict.fromJson(raw,JsonObject::class.java)
                val value=obj?.get("engineValue")?.takeUnless{it.isJsonNull}?.asString
                id(value)
                if(obj?.get("engineType")?.asString=="http" && value?.toLongOrNull()==null) valid=false
            }.onFailure { valid=false }
        }
        db.httpTTSDao.all.forEach { id(it.id.toString()) }
        db.bookDao.restoreRouteSnapshot().forEach { route(it.readConfig?.ttsEngine) }
        db.bookCharacterDao.allCharacters().forEach { route(it.speechRouteJson);hash(GSON.toJson(it)) }
        db.readAloudSpeakerGroupDao.groups().forEach{hash(GSON.toJson(it))}
        db.readAloudSpeakerGroupDao.items().forEach {
            if(it.engineType=="http")id(it.engineValue)
            hash(GSON.toJson(it))
        }
        route(preferences[PreferKey.ttsEngine] as? String)
        listOf(PreferKey.ttsHttpGroupMembership,PreferKey.ttsHttpProbeStates,PreferKey.ttsHttpArchivedSources,
            PreferKey.ttsHttpGatewayProfiles,PreferKey.ttsVoiceSpeedCorrections,PreferKey.readAloudSpeakerLoudnessStats).forEach { key ->
            val value=preferences[key] ?: return@forEach
            if(value !is String){valid=false;return@forEach}
            if(value.isBlank()) return@forEach
            runCatching {
                val obj=GSONStrict.fromJson(value,JsonObject::class.java)
                obj?.keySet()?.forEach { raw ->
                    id(raw)
                    Regex("^http:(\\d+)(?:#tone:.*)?$").matchEntire(raw)?.groupValues?.get(1)?.let(::id)
                    Regex("^voice\\|http\\|(\\d+)\\|").find(raw)?.groupValues?.get(1)?.let(::id)
                }
            }.onFailure { valid=false }
        }
        val runtimeKeys=db.cacheDao.restoreRuntimeKeys()
        if(runtimeKeys.size>100_000) valid=false
        runtimeKeys.forEach { key ->
            Regex("httpTts:(\\d+)(?:_|$)").find(key)?.groupValues?.get(1)?.let(::id)
        }
        // These payloads include nested serialized route/undo snapshots. Reserve
        // every positive decimal token (not just known field spellings); the
        // scanner is allocation protection, never a mapping proof. Oversized
        // or uninspectable old state blocks new source IDs.
        fun reserveText(raw:String) {
            inspected+=raw.length
            if(raw.length>256*1024 || inspected>32L*1024*1024 || reserved.size>200_000) {valid=false;return}
            hash(raw)
            for(match in Regex("[0-9]+").findAll(raw)) {
                id(match.value)
                if(reserved.size>200_000){valid=false;break}
            }
        }
        fun reservePayload(raw:String?) {
            if(raw.isNullOrBlank()) return
            fun inspectValue(value:JsonElement,depth:Int) {
                if(depth>32 || !valid){valid=false;return}
                when {
                    value.isJsonObject -> value.asJsonObject.entrySet().forEach { (name,item) ->
                        reserveText(name);inspectValue(item,depth+1)
                    }
                    value.isJsonArray -> value.asJsonArray.forEach{inspectValue(it,depth+1)}
                    value.isJsonPrimitive -> {
                        val decoded=value.asString
                        reserveText(decoded)
                        // Undo before/after values are actual serialized JSON
                        // strings. Decode escapes instead of trusting raw digits.
                        if(value.asJsonPrimitive.isString && decoded.trimStart().let{it.startsWith("{")||it.startsWith("[")})
                            inspectValue(requireNotNull(GSONStrict.fromJson(decoded,JsonElement::class.java)),depth+1)
                    }
                }
            }
            reserveText(raw)
            if(!valid)return
            try {inspectValue(requireNotNull(GSONStrict.fromJson(raw,JsonElement::class.java)),0)}
            catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(_:Exception){valid=false}
        }
        // Bounded, streaming column projections; no materialized cache/history
        // objects or per-book queries. Opaque oversize rows stop new allocation.
        fun inspect(sql:String,scan:Boolean) {
            db.query(sql,emptyArray()).use{cursor->
                while(cursor.moveToNext()) {
                    hash(cursor.getString(0))
                    if(cursor.isNull(1)) {valid=false;break}
                    val raw=cursor.getString(1)
                    if(cursor.columnCount>2) reserveText(cursor.getString(2).orEmpty())
                    if(scan) reservePayload(raw) else {
                        inspected+=raw.length
                        if(inspected>32L*1024*1024){valid=false;break}
                        hash(raw)
                    }
                    if(!valid) break
                }
            }
        }
        inspect("SELECT id, CASE WHEN kind IN ('batch','role_meta','relation_meta','voice_review','voice_tags','mapping','condition','group_hint') AND length(CAST(payload AS BLOB))+length(CAST(scope AS BLOB))<=262144 THEN payload ELSE NULL END, scope FROM knowledge_records ORDER BY id",true)
        inspect("SELECT cacheKey, CASE WHEN length(CAST(segmentsJson AS BLOB))<=262144 THEN segmentsJson ELSE NULL END FROM ai_read_aloud_role_caches ORDER BY cacheKey",true)
        // Cache value changes must invalidate consent without storing plaintext
        // credentials in the ledger or receipt. NULL and deadline participate.
        inspect("SELECT `key`, CASE WHEN length(CAST(value AS BLOB))<=262144 OR value IS NULL THEN CAST(deadline AS TEXT)||':'||CASE WHEN value IS NULL THEN 'null' ELSE 'value:'||value END ELSE NULL END FROM caches WHERE `key` LIKE 'userInfo_%' OR `key` LIKE 'sourceVariable_%' OR `key` LIKE 'v_%' ORDER BY `key`",false)
        listOf(PreferKey.aiChatCompanionList,PreferKey.aiChatSessionList,
            PreferKey.aiReadHistoryList).forEach { key ->
            val value=preferences[key]
            if(value!=null && value !is String) valid=false
            else reservePayload(value as? String)
        }
        return Reserved(reserved,valid,snapshot.digest().joinToString(""){"%02x".format(it)})
    }

    private data class Prior(val ledger:Ledger?,val receipt:Receipt?,val blocked:Boolean,
                             val reserved:Set<Long>,val allReservationsKnown:Boolean)
    private fun readLedger(dir:File,name:String,decrypt:(String)->String,version:Int,expected:String?=null):Ledger? {
        val canonical=dir.canonicalFile
        val main=File(canonical,name)
        // Read old completed/atomic backup generation without mutating preview.
        val file=main.takeIf{it.isFile} ?: File(canonical,".$name.backup").takeIf{it.isFile} ?: return null
        require(file.canonicalFile==file.absoluteFile)
        val ledger=requireNotNull(GSONStrict.fromJson(decrypt(RestoreIdentityPlan.readBounded(file,24L*1024*1024)),Ledger::class.java))
        require(ledger.version==version && digestPattern.matches(ledger.archiveDigest) &&
            (expected==null||ledger.archiveDigest==expected) && ledger.allocations.size<=30_000 &&
            ledger.allocations.map{it.token}.distinct().size==ledger.allocations.size)
        val http=ledger.allocations.filter{it.kind==Kind.HTTP}
        require(http.all{it.target.toLongOrNull()?.let{n->n>0}==true&&it.sourceKey.toLongOrNull()!=null} &&
            http.map{it.target}.distinct().size==http.size)
        require(ledger.allocations.all{digestPattern.matches(it.token)&&digestPattern.matches(it.contract)&&it.sourceKey.isNotBlank()&&it.target.isNotBlank()})
        return ledger
    }
    private fun decodeReceipt(raw:String,version:Int,expected:String?=null):Receipt {
        val value=requireNotNull(GSONStrict.fromJson(raw,Receipt::class.java))
        require(value.version==version&&digestPattern.matches(value.archiveDigest)&&
            (expected==null||expected==value.archiveDigest)&&value.targets.size<=30_000&&
            value.targets.all{digestPattern.matches(it.key)&&digestPattern.matches(it.value)})
        return value
    }
    private fun prior(db:AppDatabase,q:File,archive:String,decrypt:(String)->String):Prior {
        require(digestPattern.matches(archive))
        val reservations=linkedSetOf<Long>()
        val ledgers=linkedMapOf<String,Ledger>()
        var allKnown=true
        var blocked=false
        val names=q.listFiles().orEmpty().map{it.name.removePrefix(".").removeSuffix(".backup")}
            .filter{mapPattern.matches(it)}.distinct()
        val sizes=q.listFiles().orEmpty().filter{f->
            f.name==OLD_MAP_FILE || f.name==".$OLD_MAP_FILE.backup" ||
                mapPattern.matches(f.name.removePrefix(".").removeSuffix(".backup"))
        }.sumOf{it.length()}
        if(names.size>64||sizes>96L*1024*1024)return Prior(null,null,true,emptySet(),false)
        fun reserve(ledger:Ledger){
            ledger.allocations.filter{it.kind==Kind.HTTP}.forEach{reservations.add(it.target.toLong())}
        }
        val old=try{readLedger(q,OLD_MAP_FILE,decrypt,2)}catch(_:Exception){allKnown=false;blocked=true;null}
        old?.let(::reserve)
        names.forEach{name->
            val id=checkNotNull(mapPattern.matchEntire(name)).groupValues[1]
            try{readLedger(q,name,decrypt,3,id)?.let{ledgers[id]=it;reserve(it)}?:error("missing ledger")}
            catch(_:Exception){allKnown=false;if(id==archive)blocked=true}
        }
        val oldReceipt=try{db.cacheDao.get(OLD_RECEIPT_KEY)?.value?.let{decodeReceipt(it,2)}}
            catch(_:Exception){allKnown=false;blocked=true;null}
        if(oldReceipt!=null && old?.archiveDigest!=oldReceipt.archiveDigest){
            allKnown=false;if(oldReceipt.archiveDigest==archive)blocked=true
        }
        val receipts=linkedMapOf<String,Receipt>()
        val rows=db.cacheDao.restoreKnowledgeReceipts(RECEIPT_PREFIX)
        if(rows.size>64)return Prior(null,null,true,reservations,false)
        rows.forEach{row->
            val id=row.key.removePrefix(RECEIPT_PREFIX)
            try{
                require(row.deadline==0L&&digestPattern.matches(id))
                receipts[id]=decodeReceipt(requireNotNull(row.value),3,id)
                require(ledgers.containsKey(id))
            }catch(_:Exception){allKnown=false;if(id==archive)blocked=true}
        }
        val oldHere=old?.takeIf{it.archiveDigest==archive}
        val oldReceiptHere=oldReceipt?.takeIf{it.archiveDigest==archive}
        val newHere=ledgers[archive]
        val newReceipt=receipts[archive]
        // v2 is read-only compatibility. A migrated v3 ledger must include all
        // old allocations verbatim, and receipts cannot shrink/retarget.
        if(oldHere!=null&&newHere!=null&& !newHere.allocations.containsAll(oldHere.allocations))blocked=true
        if(oldReceiptHere!=null&&newReceipt!=null && oldReceiptHere.targets.any{(key,value)->newReceipt.targets[key]!=value})blocked=true
        val ledger=newHere?:oldHere
        val receipt=if(newHere!=null)newReceipt else oldReceiptHere
        if(receipt!=null && ledger==null)blocked=true
        if(ledger!=null && receipt!=null){
            val allocations=ledger.allocations.associateBy{it.token}
            if(receipt.targets.any{(key,proof)->allocations[key]?.let(::targetProof)!=proof})blocked=true
        }
        return Prior(ledger,receipt,blocked,reservations,allKnown)
    }
    private fun targetProof(allocation:Allocation):String = sha(GSON.toJson(listOf(allocation.kind.name,allocation.target,allocation.contract)))
    private fun verified(db:AppDatabase,a:Allocation):Boolean = when(a.kind) {
        Kind.HTTP -> a.target.toLongOrNull()?.let(db.httpTTSDao::get)?.let { RestoreIdentityPlan.contract(it)==a.contract }==true
        Kind.BOOK -> db.bookSourceDao.getBookSource(a.target)?.let { contract(it)==a.contract }==true
        Kind.RSS -> db.rssSourceDao.getByKey(a.target)?.let { contract(it)==a.contract }==true
    }

    private fun plan(db:AppDatabase,dir:File,q:File,archiveDigest:String,preferences:Map<String,*>,
        archiveDecrypt:(String)->String,localDecrypt:(String)->String):Plan {
        val (raw,invalid)=inputs(dir,archiveDecrypt)
        val items=raw.mapIndexed { index,item -> token(item,index) to item }.toMap()
        val counts=raw.groupingBy { it.kind to it.key }.eachCount()
        val prior=prior(db,q,archiveDigest,localDecrypt)
        val ledger=prior.ledger
        val receipt=prior.receipt
        val blocked=prior.blocked
        val validAllocations=if(blocked) emptyList() else ledger?.allocations.orEmpty().filter { a ->
            val item=items[a.token]
            item!=null && item.contract==a.contract && item.key==a.sourceKey &&
                receipt?.targets?.get(a.token)==targetProof(a) && verified(db,a)
        }
        val priorHttp=validAllocations.filter { it.kind==Kind.HTTP }.associate { it.sourceKey.toLong() to it.target.toLong() }
        val ownAllocations=if(blocked) emptyList() else ledger?.allocations.orEmpty()
        val allocationByToken=ownAllocations.associateBy{it.token}
        val provenTokens=validAllocations.mapTo(hashSetOf()){it.token}
        val plannedHttp=ownAllocations.filter{it.kind==Kind.HTTP}
        val plannedSourceIds=plannedHttp.map{it.sourceKey.toLong()}.toSet()
        val plannedTargetIds=plannedHttp.map{it.target.toLong()}.toSet()
        val base=RestoreIdentityPlan.resolveHttp(db,dir,archiveDecrypt)
        val exact=if(blocked)emptyMap() else base.exact.filter { (old,target) -> old !in plannedSourceIds && target !in plannedTargetIds }+priorHttp
        val http=RestoreIdentityPlan.HttpMapping(exact,raw.count { it.kind==Kind.HTTP && it.key.toLongOrNull() !in exact },
            base.valid,exact.values.associateWith { id -> db.httpTTSDao.get(id)?.let(RestoreIdentityPlan::contract).orEmpty() })
        val reservedResult=reservedIds(db,preferences)
        val matchedBooks=linkedSetOf<String>();val matchedRss=linkedSetOf<String>()
        val rows=items.map { (token,item) ->
            val duplicate=counts[item.kind to item.key]!=1
            val target=when(item.kind) {
                Kind.HTTP -> db.httpTTSDao.get(item.key.toLong())
                Kind.BOOK -> db.bookSourceDao.getBookSource(item.key)
                Kind.RSS -> db.rssSourceDao.getByKey(item.key)
            }
            val allocation=allocationByToken[token]
            val proven=token in provenTokens
            // Any prior durable allocation without a matching current receipt+row
            // is ambiguous after deletion or crash. Never recreate its old ID.
            val staleAllocation=allocation!=null && !proven
            val matched=!blocked && !duplicate && !staleAllocation && when(item.kind){
                Kind.HTTP -> item.key.toLong() in exact
                Kind.BOOK -> target!=null && contract(target)==item.contract
                Kind.RSS -> target!=null && contract(target)==item.contract
            }
            if(matched) when(item.kind){Kind.BOOK->matchedBooks.add(item.key);Kind.RSS->matchedRss.add(item.key);else->Unit}
            val state=when {
                matched -> State.MATCHED
                duplicate || blocked || staleAllocation || (item.kind==Kind.HTTP && (item.key.toLong()<0 || (!reservedResult.valid||!prior.allReservationsKnown))) ||
                    (item.kind!=Kind.HTTP && target!=null) -> State.BLOCKED
                else -> State.APPROVAL
            }
            Row(token,item.kind,item.title,host(item.url),state,target!=null && !matched,item.key.takeIf{item.kind==Kind.HTTP})
        }
        val reserved=reservedResult.ids+prior.reserved+raw.filter{it.kind==Kind.HTTP}.mapNotNull{it.key.toLongOrNull()}
        val fingerprint=sha(GSON.toJson(listOf(archiveDigest,
            raw.map { listOf(it.kind.name,it.key,it.contract) },invalid.map{it.name}.sorted(),
            db.httpTTSDao.all.sortedBy{it.id},db.bookSourceDao.all.sortedBy{it.bookSourceUrl},db.rssSourceDao.all.sortedBy{it.sourceUrl},
            reserved.sorted(),reservedResult.valid,prior.allReservationsKnown,ledger,receipt,blocked,
            // Exact local values, never raw proof strings persisted/displayed.
            RestoreMappedReferences.preferenceSnapshot(preferences),
            db.bookDao.restoreRouteSnapshot(),
            db.ttsPluginDao.allTrust(),db.ttsPluginDao.allEngines(),db.ttsPluginDao.allSpeakers(),
            reservedResult.proof)))
        return Plan(Preview(archiveDigest,fingerprint,rows,invalid),items,http,matchedBooks,matchedRss,ledger,receipt,reserved,blocked,reservedResult.valid&&prior.allReservationsKnown)
    }

    /** Existing legacy caller: archive and local storage historically used the same cipher. */
    fun preview(db:AppDatabase,dir:File,q:File,archiveDigest:String,preferences:Map<String,*>,decrypt:(String)->String):Preview =
        previewWithArchive(db,dir,q,archiveDigest,preferences,decrypt,decrypt)

    fun previewWithArchive(db:AppDatabase,dir:File,q:File,archiveDigest:String,preferences:Map<String,*>,
        archiveDecrypt:(String)->String,localDecrypt:(String)->String):Preview =
        db.runInTransaction(Callable {plan(db,dir,q,archiveDigest,preferences,archiveDecrypt,localDecrypt).preview})

    private fun writeLedger(q:File,ledger:Ledger,encrypt:(String)->String,decrypt:(String)->String) {
        require(q.isDirectory || q.mkdirs())
        val raw=GSON.toJson(ledger)
        val bytes=ExtendedFeatureBackup.encryptVerified(raw,encrypt,decrypt).toByteArray(Charsets.UTF_8)
        val file=File(q,mapFile(ledger.archiveDigest))
        require(file.exists() || q.listFiles().orEmpty().count{mapPattern.matches(it.name)}<64)
        require((q.listFiles()?.sumOf{it.length()}?.minus(file.length())?.plus(bytes.size)?:bytes.size.toLong()) <= 96L*1024*1024)
        require(q.usableSpace-bytes.size>32L*1024*1024)
        AtomicByteFileStore(file).writeVerified(bytes){ candidate ->
            runCatching {decrypt(RestoreIdentityPlan.readBounded(candidate,24L*1024*1024))==raw}.getOrDefault(false)
        }
    }

    /**
     * Recheck preview under the actual Room transaction; record planned IDs in
     * encrypted fixed storage before ABORT writes. The non-secret receipt is
     * committed in the same Room transaction as the new rows.
     */
    fun apply(db:AppDatabase,dir:File,q:File,preview:Preview,selected:Set<String>,preferences:Map<String,*>,
        encrypt:(String)->String,decrypt:(String)->String):Result =
        applyWithArchive(db,dir,q,preview,selected,preferences,decrypt,encrypt,decrypt)

    fun applyWithArchive(db:AppDatabase,dir:File,q:File,preview:Preview,selected:Set<String>,preferences:Map<String,*>,
        archiveDecrypt:(String)->String,localEncrypt:(String)->String,localDecrypt:(String)->String):Result =
        db.runInTransaction(Callable {
            val actual=plan(db,dir,q,preview.archiveDigest,preferences,archiveDecrypt,localDecrypt)
            require(actual.preview.fingerprint==preview.fingerprint) { "恢复目标已变化，请重新预览" }
            val eligible=actual.preview.rows.filter{it.state==State.APPROVAL}.map{it.token}.toSet()
            require(selected.all { it in eligible }) {"恢复选择已失效，请重新预览"}
            val matched=actual.preview.rows.filter{it.state==State.MATCHED}.map{it.token}.toMutableSet()
            val previous=actual.ledger?.takeIf{it.archiveDigest==preview.archiveDigest}?.allocations.orEmpty()
            val allocations=previous.associateBy{it.token}.toMutableMap()
            val reserved=actual.reserved.toMutableSet()
            val plannedTargets=previous.filter{it.kind==Kind.HTTP}.mapNotNull{it.target.toLongOrNull()}.toSet()
            val receipt=actual.receipts?.takeIf{it.archiveDigest==preview.archiveDigest}?.targets.orEmpty().toMutableMap()
            val newlyInsertedHttp=linkedSetOf<Long>()
            for(token in selected.sorted()) {
                val item=actual.items.getValue(token)
                val old=allocations[token]
                if(old!=null) {
                    require(old.kind==item.kind && old.sourceKey==item.key && old.contract==item.contract)
                    if(receipt[token]==targetProof(old)) {
                        require(verified(db,old)){"此前恢复的音源已改动，请重新预览"}
                        matched.add(token);continue
                    }
                    if(item.kind==Kind.HTTP) require(old.target.toLong() !in reserved && db.httpTTSDao.get(old.target.toLong())==null) {
                        "此前保留的音源标识已被使用，请保留原备份"
                    }
                } else {
                    val target=when(item.kind) {
                        Kind.HTTP -> HttpTTS.nextId { it<=0 || it in reserved || it in plannedTargets || db.httpTTSDao.get(it)!=null }.also(reserved::add).toString()
                        else -> item.key
                    }
                    allocations[token]=Allocation(token,item.kind,item.key,item.contract,target)
                }
            }
            if(selected.isNotEmpty()) {
                check(!actual.ledgerBlocked)
                writeLedger(q,Ledger(archiveDigest=preview.archiveDigest,allocations=allocations.values.sortedBy{it.token}),localEncrypt,localDecrypt)
                selected.sorted().filterNot{it in matched}.forEach { token ->
                    val item=actual.items.getValue(token);val allocation=allocations.getValue(token)
                    when(item.kind) {
                        Kind.HTTP -> {
                            db.httpTTSDao.insertRestoredSource(checkNotNull(item.http).copy(id=allocation.target.toLong()))
                            newlyInsertedHttp.add(allocation.target.toLong())
                        }
                        Kind.BOOK -> db.bookSourceDao.insertRestoredSource(checkNotNull(item.book).copy(enabled=false,enabledExplore=false))
                        Kind.RSS -> db.rssSourceDao.insertRestoredSource(checkNotNull(item.rss).copy(enabled=false,preload=false))
                    }
                    check(verified(db,allocation)){"恢复音源合同核验失败"}
                    receipt[token]=targetProof(allocation);matched.add(token)
                }
                db.cacheDao.insert(Cache(receiptKey(preview.archiveDigest),GSON.toJson(Receipt(archiveDigest=preview.archiveDigest,targets=receipt)),0L))
            }
            val httpExact=actual.http.exact.toMutableMap()
            val books=actual.matchedBooks.toMutableSet()
            val rss=actual.matchedRss.toMutableSet()
            matched.forEach { token ->
                val item=actual.items.getValue(token)
                val a=allocations[token]
                when(item.kind){
                    Kind.HTTP -> if(a!=null && receipt[token]==targetProof(a) && verified(db,a)) httpExact[item.key.toLong()]=a.target.toLong()
                    Kind.BOOK -> books.add(item.key)
                    Kind.RSS -> rss.add(item.key)
                }
            }
            check(httpExact.values.distinct().size==httpExact.size)
            val intentionallyDisabled=actual.items.filter { (token,item) -> token in matched && allocations[token]!=null &&
                (item.book?.enabled==true || item.rss?.enabled==true || item.rss?.preload==true) }.values.map{it.kind}
            val pending=actual.preview.invalidSections+actual.preview.rows.filter { it.token !in matched }.map{it.kind}+intentionallyDisabled
            Result(RestoreIdentityPlan.HttpMapping(httpExact,actual.items.values.count{it.kind==Kind.HTTP && it.key.toLong() !in httpExact},
                actual.http.valid,httpExact.values.associateWith{ id -> db.httpTTSDao.get(id)?.let(RestoreIdentityPlan::contract).orEmpty() }),
                books,rss,actual.items.values.filter{it.kind==Kind.BOOK && it.key !in books}.map{it.key}.toSet(),
                actual.items.values.filter{it.kind==Kind.RSS && it.key !in rss}.map{it.key}.toSet(),pending,
                actual.items.values.filter{it.kind==Kind.BOOK && it.key in books}.associate{it.key to it.contract},
                actual.items.values.filter{it.kind==Kind.RSS && it.key in rss}.associate{it.key to it.contract},
                newlyInsertedHttp,actual.reservedValid,preview.archiveDigest)
        })
}
