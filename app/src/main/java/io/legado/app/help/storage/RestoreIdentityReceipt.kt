package io.legado.app.help.storage

import io.legado.app.data.AppDatabase
import io.legado.app.utils.GSON
import java.io.File
import java.security.MessageDigest

    private data class Receipt(val kind:String,val target:String,val proof:String)
    private data class ReceiptLedger(val version:Int=1,val archiveDigest:String,val entries:Map<String,Receipt>)
    /** Deadline-zero Cache rows are committed with the actual Room inserts.
     * A separate encrypted marker is written before commit, so a missing DB
     * receipt after interruption/cache loss never authorizes resurrection. */
internal class RestoreIdentityReceipt(val db:AppDatabase,val q:File,val archive:String,
        val encrypt:(String)->String,val decrypt:(String)->String,val domain:String="knowledge") {
        private val prefix="restore.identity.$domain.v1.$archive."
        private val file=File(q,"restore-$domain-map-v1.$archive.pending")
        private val prior:Map<String,Receipt>
        private val planned:Map<String,Receipt>
        private val added=linkedMapOf<String,Receipt>()
        init {
            require(archive.matches(Regex("[0-9a-f]{64}")) && domain in setOf("knowledge","ai-state","ai-memory","ai-summary","executable","executable-layout","source-runtime","ai-provider","section-complete","role-cache","bgm-assets","cloud-accounts"))
            val marker=file.takeIf{it.isFile}?:File(q,".${file.name}.backup").takeIf{it.isFile}
            planned=if(marker==null)emptyMap()else {
                val ledger=requireNotNull(GSON.fromJson(decrypt(RestoreIdentityPlan.readBounded(marker,24L*1024*1024)),ReceiptLedger::class.java))
                require(ledger.version==1 && ledger.archiveDigest==archive && ledger.entries.size<=30_000)
                ledger.entries
            }
            val cache=db.cacheDao.restoreKnowledgeReceipts(prefix)
            require(cache.size<=30_000)
            prior=cache.associate{row->
                val key=row.key.removePrefix(prefix)
                val receipt=requireNotNull(GSON.fromJson(row.value,Receipt::class.java))
                require(row.deadline==0L && key.matches(Regex("[0-9a-f]{64}")) && planned[key]==receipt)
                key to receipt
            }
        }
        private fun token(kind:String,source:String)=MessageDigest.getInstance("SHA-256")
            .digest(GSON.toJson(listOf(kind,source)).toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}
        fun hasMarker(kind:String,source:String)=token(kind,source) in planned
        fun allows(kind:String,source:String,target:String?,proof:String?):Boolean {
            val key=token(kind,source)
            val marker=planned[key]?:return true
            // A durable marker plus missing receipt is ambiguous after crash
            // or DB receipt loss; no guess based on a now-vacant target.
            val row=prior[key]?:return false
            return row==marker && row.kind==kind && row.target==target && row.proof==proof
        }
        fun record(kind:String,source:String,target:String,proof:String) {
            val key=token(kind,source)
            require(key !in prior && key !in planned && key !in added)
            require(planned.size+added.size<30_000)
            added[key]=Receipt(kind,target,proof)
        }
        /** Marker-only evidence can identify a formerly applied row to fail
         * closed; it never grants authority without allows(). */
        fun intentProof(kind:String,source:String,target:String):String?=
            planned[token(kind,source)]?.takeIf{it.kind==kind&&it.target==target}?.proof
        /** Caller owns Room transaction; durable marker is retained. */
        fun invalidate(kind:String,source:String){
            val key=token(kind,source)
            if(key in prior)db.cacheDao.delete(prefix+key)
        }
        private var markerPrepared=false
        fun prepareMarker() {
            if(added.isEmpty()){markerPrepared=true;return}
            require(q.isDirectory || q.mkdirs())
            val markerCount=q.listFiles()?.count{it.name.matches(Regex("restore-$domain-map-v1\\.[0-9a-f]{64}\\.pending"))}?:0
            require(file.exists() || markerCount<64)
            val ledger=ReceiptLedger(archiveDigest=archive,entries=planned+added)
            val raw=GSON.toJson(ledger)
            val bytes=ExtendedFeatureBackup.encryptVerified(raw,encrypt,decrypt).toByteArray(Charsets.UTF_8)
            require(bytes.size<=24*1024*1024 && q.usableSpace-bytes.size>32L*1024*1024)
            require((q.listFiles()?.sumOf{it.length()}?:0L)-file.length()+bytes.size<=96L*1024*1024)
            io.legado.app.help.config.AtomicByteFileStore(file).writeVerified(bytes){candidate->
                runCatching{decrypt(RestoreIdentityPlan.readBounded(candidate,24L*1024*1024))==raw}.getOrDefault(false)
            }
            markerPrepared=true
        }
        /** Caller must arrange actual target verification and a Room transaction. */
        fun commitRows() {
            check(markerPrepared)
            added.forEach{(key,receipt)->
                db.cacheDao.insertRestoredRuntime(io.legado.app.data.entities.Cache(prefix+key,GSON.toJson(receipt),0L))
            }
        }
        /** After marker publication, a caller verifies actual target state
         * inside its own Room transaction and confirms only matching receipts.
         * Unverified additions remain durable marker-only, never retry authority. */
        fun commitRowsSelected(verified:Set<Pair<String,String>>) {
            check(markerPrepared)
            val keys=verified.mapTo(hashSetOf()){(kind,source)->token(kind,source)}
            require(keys.all{it in added})
            keys.forEach{key->
                val receipt=added.getValue(key)
                db.cacheDao.insertRestoredRuntime(io.legado.app.data.entities.Cache(prefix+key,GSON.toJson(receipt),0L))
            }
        }
        fun finish(){prepareMarker();commitRows()}
    }
