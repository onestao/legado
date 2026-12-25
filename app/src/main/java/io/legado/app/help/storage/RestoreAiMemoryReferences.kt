package io.legado.app.help.storage

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import io.legado.app.constant.PreferKey
import io.legado.app.data.AppDatabase
import io.legado.app.data.entities.AiMemoryFragment
import io.legado.app.data.entities.AiMemoryItem
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookAiChapterSummary
import io.legado.app.help.ai.AiChapterSummaryService
import io.legado.app.help.ai.AiMemoryStore
import io.legado.app.help.book.BookIdentity
import io.legado.app.help.book.isLocal
import io.legado.app.help.config.AtomicByteFileStore
import io.legado.app.ui.book.read.ReadAiBookHistory
import io.legado.app.ui.main.ai.AiChatSession
import io.legado.app.utils.GSON
import io.legado.app.utils.GSONStrict
import io.legado.app.utils.MD5Utils
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Callable

/** Data restore only. Never generates a summary, reads a book, or calls an AI/source. */
internal object RestoreAiMemoryReferences {
    const val MEMORY_V1="restoreAiMemoryV1.json"
    const val SUMMARY_V1="restoreAiChapterSummariesV1.json"
    private const val MAX_PLAIN=11L*1024*1024
    private const val MAX_ROWS=20_000
    private const val QUEUE_CAP=1024
    private const val QUEUE_BYTES=96L*1024*1024
    private val md5=Regex("[0-9a-f]{32}")
    private data class Envelope(val version:Int=1,val family:String,val data:JsonElement)
    private data class Domain(val names:Set<String>,val value:JsonElement?,val legacy:Boolean,val valid:Boolean)
    data class Preview(val present:Boolean,val valid:Boolean,val legacy:Boolean,val sections:Int)
    data class Result(val pendingFiles:Set<String>,val applied:Int,val waitingSummaries:Int)
    private data class PendingSummary(val version:Int=1,val archive:String,val originalKey:String,
        val origin:String,val originProof:String,val workKey:String,val value:BookAiChapterSummary)
    private fun hash(raw:String)=MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        .joinToString(""){"%02x".format(it)}
    private fun proof(value:Any)=hash(GSON.toJson(value))
    private fun sumKey(url:String,index:Int,key:String,contentHash:String)=MD5Utils.md5Encode("chapter-summary|$url|$index|$key|$contentHash")
    internal fun fingerprint(item:AiMemoryItem)=MD5Utils.md5Encode(listOf(item.scope,item.bookKey,item.sessionId,item.type,
        item.subject,item.predicate,item.objectValue,item.content).joinToString("|"))
    internal fun contentHash(item:AiMemoryFragment)=MD5Utils.md5Encode(listOf(item.scope,item.bookKey,item.sessionId,
        item.sourceType,item.title,item.content,item.chapterIndex.toString()).joinToString("|"))

    fun export(dir:File,name:String,data:JsonElement,encrypt:(String)->String,decrypt:(String)->String) {
        require(name in setOf(MEMORY_V1,SUMMARY_V1))
        val raw=GSON.toJson(Envelope(family=name,data=data))
        require(raw.toByteArray(Charsets.UTF_8).size<=MAX_PLAIN){"私人AI记忆/摘要超限，未生成新备份"}
        val cipher=ExtendedFeatureBackup.encryptVerified(raw,encrypt,decrypt)
        AtomicByteFileStore(File(dir,name)).writeVerified(cipher.toByteArray(Charsets.UTF_8)){
            decrypt(RestoreIdentityPlan.readBounded(it,24L*1024*1024))==raw
        }
        // Backup staging may be reused after interruption. Never emit both generations.
        val legacy=File(dir,if(name==MEMORY_V1)ExtendedFeatureBackup.AI_MEMORY_FILE else ExtendedFeatureBackup.AI_CHAPTER_SUMMARY_FILE)
        check(!legacy.exists()||legacy.delete())
    }
    private fun load(dir:File,name:String,old:String,decrypt:(String)->String):Domain {
        val names=setOf(name,old).filter{File(dir,it).exists()}.toSet()
        if(names.isEmpty())return Domain(emptySet(),null,false,true)
        return try {
            require(names.size==1)
            val legacy=old in names
            val data=if(legacy)requireNotNull(GSONStrict.fromJson(RestoreIdentityPlan.readBounded(File(dir,old),MAX_PLAIN),JsonElement::class.java))
            else {
                val raw=decrypt(RestoreIdentityPlan.readBounded(File(dir,name),24L*1024*1024))
                require(raw.toByteArray(Charsets.UTF_8).size<=MAX_PLAIN)
                val envelope=requireNotNull(GSONStrict.fromJson(raw,Envelope::class.java))
                require(envelope.version==1 && envelope.family==name)
                envelope.data
            }
            if(name==MEMORY_V1) validateMemory(data) else summaries(data)
            Domain(names,data,legacy,true)
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){Domain(names,null,old in names,false)}
    }
    fun preview(dir:File,decrypt:(String)->String):Preview {
        val memory=load(dir,MEMORY_V1,ExtendedFeatureBackup.AI_MEMORY_FILE,decrypt)
        val summaries=load(dir,SUMMARY_V1,ExtendedFeatureBackup.AI_CHAPTER_SUMMARY_FILE,decrypt)
        return Preview(memory.names.isNotEmpty()||summaries.names.isNotEmpty(),memory.valid&&summaries.valid,
            memory.legacy||summaries.legacy,listOf(memory,summaries).count{it.names.isNotEmpty()&&it.valid})
    }
    private fun <T> rows(data:JsonElement,type:Class<T>,id:String):List<T> {
        val array=data.asJsonArray
        require(array.size()<=MAX_ROWS)
        val ids=array.map{node->
            val obj=node.asJsonObject
            val fields=type.declaredFields.filterNot{java.lang.reflect.Modifier.isStatic(it.modifiers)}.associateBy{it.name}
            // Exact known primitive field types, no unknown or absent values lost to Gson defaults/coercions.
            require(obj.keySet()==fields.keys && obj.entrySet().all{(name,value)->
                if(!value.isJsonPrimitive)false else when(fields.getValue(name).type){
                    String::class.java->value.asJsonPrimitive.isString
                    Int::class.javaPrimitiveType->value.asJsonPrimitive.isNumber && value.asString.toIntOrNull()!=null
                    Long::class.javaPrimitiveType->value.asJsonPrimitive.isNumber && value.asString.toLongOrNull()!=null
                    else->false
                }
            })
            val key=obj.get(id)
            require(key.asJsonPrimitive.isString && key.asString.isNotBlank() && key.asString==key.asString.trim())
            key.asString
        }
        require(ids.distinct().size==ids.size)
        return array.map{requireNotNull(GSON.fromJson(it,type))}
    }
    private fun validateMemory(data:JsonElement):ExtendedFeatureBackup.AiMemoryBackupSnapshot {
        val obj=data.asJsonObject
        require(obj.keySet()==setOf("items","fragments"))
        return ExtendedFeatureBackup.AiMemoryBackupSnapshot(rows(obj.get("items"),AiMemoryItem::class.java,"memoryId"),
            rows(obj.get("fragments"),AiMemoryFragment::class.java,"fragmentId"))
    }
    private fun summaries(data:JsonElement)=rows(data,BookAiChapterSummary::class.java,"cacheKey")
    private fun originalBooks(dir:File):List<Book> {
        val file=File(dir,"bookshelf.json")
        if(!file.exists())return emptyList()
        val array=requireNotNull(GSONStrict.fromJson(RestoreIdentityPlan.readBounded(file),JsonElement::class.java)).asJsonArray
        require(array.size()<=25_000)
        return array.map{requireNotNull(GSON.fromJson(it,Book::class.java))}
    }

    private class Mapping(val db:AppDatabase,val source:RestoreSourceApproval.Result,
        val knowledge:RestoreKnowledgeReferences.Result,val privateState:RestoreAiPrivateState.Result,
        oldBooks:List<Book>,current:Map<String,*>) {
        val oldByUrl=oldBooks.groupBy{it.bookUrl}
        val targetByUrl=db.bookDao.all.groupBy{it.bookUrl}
        val oldKey=oldBooks.groupBy{AiMemoryStore.bookKey(it.name,it.author)}
        val targetKey=targetByUrl.values.flatten().groupBy{AiMemoryStore.bookKey(it.name,it.author)}
        val readHistory=(current[PreferKey.aiReadHistoryList] as? String)?.takeIf{it.isNotBlank()}?.let{raw->
            require(raw.toByteArray(Charsets.UTF_8).size<=MAX_PLAIN)
            requireNotNull(GSONStrict.fromJson(raw,JsonElement::class.java)).asJsonArray.map{
                requireNotNull(GSON.fromJson(it,ReadAiBookHistory::class.java))
            }
        }.orEmpty()
        private val chatSessions=(current[PreferKey.aiChatSessionList] as? String)?.takeIf{it.isNotBlank()}?.let{raw->
            require(raw.toByteArray(Charsets.UTF_8).size<=MAX_PLAIN)
            requireNotNull(GSONStrict.fromJson(raw,JsonElement::class.java)).asJsonArray.map{
                requireNotNull(GSON.fromJson(it,AiChatSession::class.java))
            }
        }.orEmpty()
        fun book(url:String):Pair<Book,Book>? {
            val old=oldByUrl[url]?.singleOrNull()?:return null
            val newUrl=knowledge.provenScopes[url]?:return null
            val target=targetByUrl[newUrl]?.singleOrNull()?:return null
            if(old.isLocal || target.isLocal || old.origin!=target.origin || BookIdentity.key(old)!=BookIdentity.key(target))return null
            val sourceProof=source.bookProofs[old.origin]?:return null
            if(db.bookSourceDao.getBookSource(target.origin)?.let{RestoreSourceApproval.contract(it)}!=sourceProof)return null
            return old to target
        }
        fun bookKey(key:String):Pair<String,String>? {
            val old=oldKey[key]?.singleOrNull()?:return null
            val target=book(old.bookUrl)?.second?:return null
            val newKey=AiMemoryStore.bookKey(target.name,target.author)
            if(newKey.isBlank()||targetKey[newKey]?.singleOrNull()?.bookUrl!=target.bookUrl)return null
            return newKey to target.bookUrl
        }
        fun session(id:String,bookUrl:String?):String? {
            if(id.isBlank())return ""
            val chat=privateState.sessions[id]
            val read=privateState.readSessions[id]
            if(chat!=null&&read!=null)return null
            if(bookUrl!=null) {
                val mapped=read?:return null
                if(readHistory.count{h->h.bookUrl==bookUrl && h.sessions.any{it.id==mapped}}!=1)return null
                return mapped
            }
            if(chat!=null)return chat.takeIf{target->chatSessions.count{it.id==target}==1}
            return read?.takeIf{target->readHistory.sumOf{h->h.sessions.count{it.id==target}}==1}
        }
        fun item(old:AiMemoryItem):AiMemoryItem? {
            if(old.fingerprint!=fingerprint(old)||old.content.isBlank()||old.confidence !in 0..100||old.importance !in 0..100||
                old.type !in setOf(AiMemoryItem.TYPE_NOTE,AiMemoryItem.TYPE_USER_PREFERENCE,AiMemoryItem.TYPE_PLOT_FACT,
                    AiMemoryItem.TYPE_CHARACTER_FACT,AiMemoryItem.TYPE_RELATION_STATE,AiMemoryItem.TYPE_WORLD_STATE))return null
            val book=when(old.scope){
                AiMemoryItem.SCOPE_GLOBAL->if(old.bookKey.isBlank())"" to "" else return null
                AiMemoryItem.SCOPE_BOOK->bookKey(old.bookKey)?:return null
                else->return null
            }
            val sid=session(old.sessionId,book.second.ifBlank{null})?:return null
            val ids=if(old.sourceIds.isBlank())"" else {
                val json=requireNotNull(GSONStrict.fromJson(old.sourceIds,JsonObject::class.java))
                if(json.keySet()!=setOf("sessionId")||!json.get("sessionId").isJsonPrimitive||
                    !json.get("sessionId").asJsonPrimitive.isString||json.get("sessionId").asString!=old.sessionId)return null
                GSON.toJson(mapOf("sessionId" to sid))
            }
            val mapped=old.copy(bookKey=book.first,sessionId=sid,sourceIds=ids)
            return mapped.copy(fingerprint=fingerprint(mapped))
        }
        fun fragment(old:AiMemoryFragment):AiMemoryFragment? {
            if(old.contentHash!=contentHash(old)||old.content.isBlank()||old.importance !in 0..100)return null
            val book=when(old.scope){
                AiMemoryItem.SCOPE_GLOBAL->if(old.sourceType==AiMemoryFragment.SOURCE_CHAT&&old.bookKey.isBlank())"" to "" else return null
                AiMemoryItem.SCOPE_BOOK->if(old.sourceType==AiMemoryFragment.SOURCE_READ_AI)bookKey(old.bookKey)?:return null else return null
                else->return null
            }
            val sid=if(old.scope==AiMemoryItem.SCOPE_GLOBAL && old.sessionId.isNotBlank())
                session(old.sessionId,null)?.takeIf{it==privateState.sessions[old.sessionId]}?:return null
            else session(old.sessionId,book.second.ifBlank{null})?:return null
            val mapped=old.copy(bookKey=book.first,sessionId=sid)
            return mapped.copy(contentHash=contentHash(mapped))
        }
    }

    private fun restoreMemory(db:AppDatabase,q:File,archive:String,data:JsonElement,mapping:Mapping,
        encrypt:(String)->String,decrypt:(String)->String,busy:()->Boolean,unchanged:()->Boolean):Pair<Int,Boolean> =
        db.runInTransaction(Callable {
            check(!busy()&&unchanged())
            val input=validateMemory(data)
            val dao=db.aiMemoryDao
            val receipt=RestoreIdentityReceipt(db,q,archive,encrypt,decrypt,"ai-memory")
            var applied=0;var partial=false
            // One incoming hash must denote one old identity, even if multiple
            // records map to equivalent content. Never merge lineages by MD5.
            val mappedItems=input.items.mapNotNull{old->mapping.item(old)?.let{old to it}}
            val mappedFragments=input.fragments.mapNotNull{old->mapping.fragment(old)?.let{old to it}}
            if(mappedItems.size!=input.items.size||mappedFragments.size!=input.fragments.size)partial=true
            val itemCounts=mappedItems.groupingBy{it.second.fingerprint}.eachCount()
            val fragmentCounts=mappedFragments.groupingBy{it.second.contentHash}.eachCount()
            mappedItems.forEach{(old,row)->
                val existing=dao.item(row.memoryId)
                val hashId=dao.itemIdByFingerprint(row.fingerprint)
                if(itemCounts[row.fingerprint]!=1 || !receipt.allows("item",old.memoryId,existing?.memoryId,existing?.let(::proof)) ||
                    existing!=null && (existing.copy(confidence=row.confidence,importance=row.importance,
                        createdAt=row.createdAt,updatedAt=row.updatedAt,lastUsedAt=row.lastUsedAt)!=row || hashId!=row.memoryId) ||
                    existing==null && hashId!=null)partial=true
                else if(existing==null){check(!busy());dao.upsertItemWithFts(row);receipt.record("item",old.memoryId,row.memoryId,proof(row));applied++}
            }
            mappedFragments.forEach{(old,row)->
                val existing=dao.fragment(row.fragmentId)
                val hashId=dao.fragmentIdByHash(row.contentHash)
                if(fragmentCounts[row.contentHash]!=1 || !receipt.allows("fragment",old.fragmentId,existing?.fragmentId,existing?.let(::proof)) ||
                    existing!=null && (existing.copy(importance=row.importance,createdAt=row.createdAt,
                        updatedAt=row.updatedAt,lastUsedAt=row.lastUsedAt)!=row || hashId!=row.fragmentId) ||
                    existing==null && hashId!=null)partial=true
                else if(existing==null){check(!busy());dao.upsertFragmentWithFts(row);receipt.record("fragment",old.fragmentId,row.fragmentId,proof(row));applied++}
            }
            check(!busy()&&unchanged())
            receipt.finish()
            applied to partial
        })

    private val queueLock=Any()
    private fun queue(q:File)=File(q,"chapter-summary-v1")
    private fun pendingFile(q:File,key:String)=File(queue(q),hash(key)+".pending")
    private fun blockedFile(q:File,key:String)=File(queue(q),hash(key)+".superseded")
    private fun blockedKey(key:String)="restore.identity.ai-summary.superseded.v1."+hash(key)
    private fun isSuperseded(db:AppDatabase,q:File,key:String)=blockedFile(q,key).exists()||db.cacheDao.get(blockedKey(key))!=null
    private fun readPending(file:File,decrypt:(String)->String):PendingSummary {
        val raw=decrypt(RestoreIdentityPlan.readBounded(file,24L*1024*1024))
        require(raw.toByteArray(Charsets.UTF_8).size<=MAX_PLAIN)
        val row=requireNotNull(GSONStrict.fromJson(raw,PendingSummary::class.java))
        require(row.version==1 && row.archive.matches(Regex("[0-9a-f]{64}")))
        return row
    }
    private fun stageSummary(db:AppDatabase,q:File,old:BookAiChapterSummary,mapping:Mapping,
        source:RestoreSourceApproval.Result,encrypt:(String)->String,decrypt:(String)->String):Int = synchronized(queueLock) {
        if(old.cacheKey!=sumKey(old.bookUrl,old.chapterIndex,old.chapterKey,old.contentHash)||
            !old.contentHash.matches(md5)||old.chapterIndex<0||old.chapterKey.isBlank()||old.summary.isBlank())return@synchronized -1
        val (original,target)=mapping.book(old.bookUrl)?:return@synchronized -1
        if(old.bookName!=original.name)return@synchronized -1
        val chapters=db.bookChapterDao.getChapterList(target.bookUrl,old.chapterIndex,old.chapterIndex)
        if(chapters.size>1 || chapters.any{it.url.ifBlank{it.title}!=old.chapterKey||it.title!=old.chapterTitle})return@synchronized -1
        val row=old.copy(bookUrl=target.bookUrl,bookName=target.name,
            cacheKey=sumKey(target.bookUrl,old.chapterIndex,old.chapterKey,old.contentHash),modelId="")
        val candidate=PendingSummary(archive=source.archiveDigest,originalKey=old.cacheKey,origin=target.origin,
            originProof=source.bookProofs.getValue(target.origin),workKey=BookIdentity.key(target),value=row)
        val existing=db.bookAiChapterSummaryDao.get(row.cacheKey)
        if(existing!=null)return@synchronized if(existing==row)0 else -1
        val file=pendingFile(q,row.cacheKey)
        if(isSuperseded(db,q,row.cacheKey))return@synchronized -1
        val guard=RestoreIdentityReceipt(db,q,candidate.archive,encrypt,decrypt,"ai-summary")
        if(!guard.allows("summary",candidate.originalKey,null,null))return@synchronized -1
        if(file.isFile)return@synchronized if(readPending(file,decrypt)==candidate)1 else -1
        val dir=queue(q)
        require(dir.isDirectory||dir.mkdirs())
        val children=dir.listFiles()?:return@synchronized -1
        if(children.size>=QUEUE_CAP)return@synchronized -1
        val plain=GSON.toJson(candidate)
        require(plain.toByteArray(Charsets.UTF_8).size<=MAX_PLAIN)
        val bytes=ExtendedFeatureBackup.encryptVerified(plain,encrypt,decrypt).toByteArray(Charsets.UTF_8)
        val otherPending=q.listFiles()?.filter{it.isFile}?.sumOf{it.length()}?:0L
        require(otherPending+children.sumOf{it.length()}+bytes.size<=QUEUE_BYTES&&dir.usableSpace-bytes.size>32L*1024*1024)
        AtomicByteFileStore(file).writeVerified(bytes){readPending(it,decrypt)==candidate}
        1
    }

    fun restore(db:AppDatabase,dir:File,q:File,source:RestoreSourceApproval.Result,
        knowledge:RestoreKnowledgeReferences.Result,privateState:RestoreAiPrivateState.Result,approved:Boolean,
        encrypt:(String)->String,decrypt:(String)->String,current:()->Map<String,*>,busy:()->Boolean):Result =
        restoreWithArchive(db,dir,q,source,knowledge,privateState,approved,decrypt,encrypt,decrypt,current,busy)

    fun restoreWithArchive(db:AppDatabase,dir:File,q:File,source:RestoreSourceApproval.Result,
        knowledge:RestoreKnowledgeReferences.Result,privateState:RestoreAiPrivateState.Result,approved:Boolean,
        archiveDecrypt:(String)->String,localEncrypt:(String)->String,localDecrypt:(String)->String,
        current:()->Map<String,*>,busy:()->Boolean):Result {
        val mem=load(dir,MEMORY_V1,ExtendedFeatureBackup.AI_MEMORY_FILE,archiveDecrypt)
        val sum=load(dir,SUMMARY_V1,ExtendedFeatureBackup.AI_CHAPTER_SUMMARY_FILE,archiveDecrypt)
        val pending=linkedSetOf<String>()
        if(!approved||busy()||!mem.valid||!sum.valid)return Result(mem.names+sum.names,0,0)
        if(mem.names.isEmpty()&&sum.names.isEmpty())return Result(emptySet(),0,0)
        var applied=0;var waiting=0
        try{
            val snapshot=current()
            val mapping=Mapping(db,source,knowledge,privateState,originalBooks(dir),snapshot)
            val stateProof=RestoreAiPrivateState.proof(snapshot)
            mem.value?.let{data->
                val (count,partial)=restoreMemory(db,q,source.archiveDigest,data,mapping,localEncrypt,localDecrypt,busy,
                    {RestoreAiPrivateState.proof(current())==stateProof})
                applied+=count
                if(partial)pending+=mem.names
            }
            sum.value?.let{data->
                summaries(data).forEach{old->
                    if(busy()){pending+=sum.names;return@forEach}
                    when(stageSummary(db,q,old,mapping,source,localEncrypt,localDecrypt)){
                        1->{waiting++;pending+=sum.names}
                        -1->pending+=sum.names
                    }
                }
            }
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){pending+=mem.names+sum.names}
        return Result(pending,applied,waiting)
    }

    /** Exact consumer input supplied by the normal reading flow. No own content I/O. */
    fun activateSummary(db:AppDatabase,q:File,input:AiChapterSummaryService.SummaryInput,
        encrypt:(String)->String,decrypt:(String)->String):BookAiChapterSummary? = synchronized(queueLock) {
        val file=pendingFile(q,input.cacheKey)
        if(!file.isFile)return@synchronized null
        try {
            if(isSuperseded(db,q,input.cacheKey))return@synchronized null
            val row=readPending(file,decrypt);val value=row.value
            if(value.cacheKey!=input.cacheKey||value.bookUrl!=input.bookUrl||value.chapterIndex!=input.chapterIndex||
                value.chapterKey!=input.chapterKey||value.chapterTitle!=input.chapterTitle||value.contentHash!=input.contentHash||
                input.content.isBlank()||value.summary.isBlank()||input.chapter.bookUrl!=input.bookUrl)return@synchronized null
            db.runInTransaction(Callable {
                val actualBook=db.bookDao.getBook(input.bookUrl)?:return@Callable null
                val chapters=db.bookChapterDao.getChapterList(input.bookUrl,input.chapterIndex,input.chapterIndex)
                if(actualBook.origin!=row.origin||input.book.origin!=row.origin||BookIdentity.key(actualBook)!=row.workKey||
                    BookIdentity.key(input.book)!=row.workKey||
                    db.bookSourceDao.getBookSource(row.origin)?.let{RestoreSourceApproval.contract(it)}!=row.originProof||
                    chapters.size>1||chapters.any{it.url.ifBlank{it.title}!=input.chapterKey||it.title!=input.chapterTitle}||
                    db.bookAiChapterSummaryDao.get(input.cacheKey)!=null)return@Callable null
                val receipt=RestoreIdentityReceipt(db,q,row.archive,encrypt,decrypt,"ai-summary")
                if(!receipt.allows("summary",row.originalKey,null,null))return@Callable null
                db.bookAiChapterSummaryDao.insertRestored(value)
                receipt.record("summary",row.originalKey,value.cacheKey,proof(value))
                receipt.finish()
                value
            })
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){null}
    }

    /** Only successful normal cache writes consume the same pending key.
     * The existing result remains the product's source of truth. */
    fun saveNormalSummary(db:AppDatabase,q:File,summary:BookAiChapterSummary,
        encrypt:(String)->String,decrypt:(String)->String) = synchronized(queueLock) {
        val file=pendingFile(q,summary.cacheKey)
        if(!file.isFile||isSuperseded(db,q,summary.cacheKey)){db.bookAiChapterSummaryDao.upsert(summary);return@synchronized}
        // A malformed pending payload is already non-activatable. Do not let
        // its crypto/receipt failure abort an otherwise valid normal result.
        val existingGuard=try{
            val row=readPending(file,decrypt)
            require(row.value.cacheKey==summary.cacheKey)
            row to RestoreIdentityReceipt(db,q,row.archive,encrypt,decrypt,"ai-summary")
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){null}
        if(existingGuard==null) {
            db.runInTransaction {
                db.bookAiChapterSummaryDao.upsert(summary)
                val key=blockedKey(summary.cacheKey)
                if(db.cacheDao.get(key)==null)
                    db.cacheDao.insertRestoredRuntime(io.legado.app.data.entities.Cache(key,"superseded",0L))
                // Nonsecret marker for the already untrusted exact key. If
                // disk writes fail, the actual DB tombstone still blocks it;
                // the malformed encrypted original remains unresolved.
                runCatching{
                    val marker=blockedFile(q,summary.cacheKey)
                    AtomicByteFileStore(marker).writeVerified("superseded-v1".toByteArray()){it.readText()=="superseded-v1"}
                }
            }
            return@synchronized
        }
        val (row,receipt)=existingGuard
        db.runInTransaction {
            db.bookAiChapterSummaryDao.upsert(summary)
            if(receipt.allows("summary",row.originalKey,null,null)){
                receipt.record("summary",row.originalKey,summary.cacheKey,proof(summary))
                receipt.finish()
            }
        }
    }
}
