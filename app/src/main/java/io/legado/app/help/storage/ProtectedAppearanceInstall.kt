package io.legado.app.help.storage

import android.os.Build
import android.graphics.Typeface
import androidx.annotation.DoNotInline
import androidx.annotation.RequiresApi
import kotlinx.coroutines.sync.Mutex
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

/** One coroutine-owner lock for real restore, startup journal recovery and destructive bg
 * cleanup. Cleanup is synchronous/nonblocking: skip when a restore owns the Mutex. Never hold
 * a Java monitor over a suspend, or wait for this gate from a UI cleanup callback. */
internal object AppearanceRestoreOwnership {
    private val mutex = Mutex()
    suspend fun <T> withOperation(block: suspend (Operation) -> T): T {
        val token = Any()
        mutex.lock(token)
        try { return block(Operation(token)) } finally { mutex.unlock(token) }
    }
    /** Main startup must never wait for a concurrent protected operation. */
    fun <T> tryStartupOperation(block: (Operation) -> T): T? {
        val token = Any()
        if (!mutex.tryLock(token)) return null
        try { return block(Operation(token)) } finally { mutex.unlock(token) }
    }
    fun cleanup(receiptsRoot: File, block: (ProtectedAppearanceInstall.Protection) -> Unit) {
        if (!mutex.tryLock()) return
        try { block(ProtectedAppearanceInstall.protection(receiptsRoot)) } finally { mutex.unlock() }
    }
    internal class Operation internal constructor(private val token: Any) {
        internal val attempts = hashMapOf<String, ProtectedAppearanceInstall.Attempt>()
        internal fun checkOwner() = check(mutex.holdsLock(token)) { "Appearance operation no longer owns gate" }
    }
}

/** actual CREATE_NEW publication and durable receipt, selected shared reader references only.
 * Caller A holds the same operation across actual RestoreJournal.begin / typed CAS / pending
 * validation or rollback. No direct app config writes in this file, no generic path import. */
internal object ProtectedAppearanceInstall {
    const val RECEIPTS_DIRECTORY = "protected_appearance_receipts"
    private const val MAX_RECEIPTS = 256
    private const val MAX_ENTRIES = 8 // receipt format remains compatible with older v1 intents
    private const val MAX_RECEIPT_BYTES = 8 * 1024L
    private const val MAX_ENTRY = 64 * 1024 * 1024L
    private const val RESERVE = 256L * 1024 * 1024
    private val roots = setOf("bg", "font", "backgroundImage", "backgroundImageNight",
        "bookInfoBackgroundImage", "bookInfoBackgroundImageNight", "panelBackgroundImage", "panelBackgroundImageNight")
    private val sha = Regex("[0-9a-f]{64}")
    private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private val shared = setOf("shareReadConfig.json", "epubShareReadConfig.json")
    /** Only shared font is consumed by actual shared reader configuration. Reader page
     * backgrounds/body colors come from selected durConfig array style, not shareConfig. */
    fun eligibleSharedFonts(plan:ProtectedAppearanceRestore.Result.Prepared) =
        plan.rewrites.filter { it.target.owner in shared && it.field=="textFont" &&
            it.source.root=="font" && it.destination.root=="font" }

    data class Asset(val root: String, val name: String, val sha256: String, val size: Long)
    sealed interface Protection {
        fun protects(root: String, name: String): Boolean
        data object Uncertain : Protection { override fun protects(root: String, name: String)=true }
        data class Known(val assets: Set<Pair<String,String>>) : Protection {
            override fun protects(root: String, name: String)=root to name in assets
        }
    }
    sealed interface Result {
        data object UnsupportedPlatform : Result
        data class Pending(val count: Int) : Result
        data class Applied(val applied: Int, val pending: Int, val generation: String) : Result
    }
    internal class Attempt internal constructor(val generation: String, val receiptDir: File, val managed: File,
                                                 val assets: List<Asset>) {
        internal val created = linkedMapOf<Asset, Owned>()
        internal val neverCreated = hashSetOf<Asset>()
        internal var typedCommitted = false
    }
    // Runtime identity only. A process death deliberately loses this proof; restart never
    // assumes ownership from receipt filename/hash and never deletes ambiguous new assets.
    internal class Owned(val identity: Any, val identityDigest: String, val verified: Boolean)

    /** Selected owner IDs come only from A's real explicit user scope approval.
     * Fresh snapshot callback must read actual current state. Commit callback must perform
     * exact synchronous typed CAS under ReadBookConfig monitor on Main, with journal active.
     * No file copy on Main; the supplied callbacks control required dispatch. */
    suspend fun installShared(op: AppearanceRestoreOwnership.Operation, generation: String,
                              receiptsRoot: File, managed: File, stage: File,
                              plan: ProtectedAppearanceRestore.Result.Prepared,
                              approvedSharedOwners: Set<String>,
                              fresh: suspend () -> ProtectedAppearanceRestore.Snapshot,
                              commitTyped: suspend (List<ProtectedAppearanceRestore.Rewrite>) -> Unit,
                              checkCancelled: () -> Unit = {}): Result =
        installForSdk(Build.VERSION.SDK_INT,op,generation,receiptsRoot,managed,stage,plan,
            approvedSharedOwners,fresh,commitTyped,checkCancelled,::nativeRenderable)

    internal suspend fun installForSdk(sdk: Int, op: AppearanceRestoreOwnership.Operation,
        generation: String, receiptsRoot: File, managed: File, stage: File,
        plan: ProtectedAppearanceRestore.Result.Prepared, approved: Set<String>,
        fresh: suspend () -> ProtectedAppearanceRestore.Snapshot,
        commitTyped: suspend (List<ProtectedAppearanceRestore.Rewrite>) -> Unit,
        checkCancelled: () -> Unit = {}, verifyRenderable: (File,Asset)->Boolean,
        reserve: Long = RESERVE): Result {
        op.checkOwner()
        if (sdk<26) return Result.UnsupportedPlatform
        require(approved.all { it in shared } && uuid.matches(generation))
        val selected=eligibleSharedFonts(plan).filter { it.target.owner in approved }
        val pending=plan.pending.size + plan.rewrites.size - selected.size
        if(selected.isEmpty()) return Result.Pending(pending)
        require(selected.all { rewrite ->
            rewrite.source.owner==rewrite.target.owner && rewrite.source.field=="textFont" &&
                rewrite.target.index==0 && rewrite.field=="textFont" && rewrite.source.root=="font" &&
                rewrite.destination.root=="font" && rewrite.typeField==null &&
                rewrite.expectedType==null && rewrite.replacementType==null
        })
        checkCancelled()
        check(ProtectedAppearanceRestore.verifyPreparedForSdk(sdk,plan,managed,stage,fresh(),checkCancelled))
        val attempt=Api26.publish(op,generation,receiptsRoot,managed,stage,selected,checkCancelled,reserve)
        // New paths now exist, so use actual published/reused proof rather than the planner's
        // pre-publish absent-target predicate. Typed CAS compares fresh selected slots again.
        Api26.verifyPublished(attempt,selected,checkCancelled)
        for(d in selected.map { it.destination }.distinct()) {
            checkCancelled()
            require(verifyRenderable(File(File(managed,d.root),d.fileName),asset(d))) {
                "Appearance asset native renderer could not open file"
            }
        }
        checkCancelled()
        commitTyped(selected)
        attempt.typedCommitted=true
        Api26.event(attempt.receiptDir,"typed-committed","typed-committed\n")
        return Result.Applied(selected.size,pending,generation)
    }

    // Real caller always uses this Android proof on its IO worker. The internal SDK seam
    // takes an explicit probe only so file-backed JVM tests can distinguish native unrun.
    private fun nativeRenderable(file:File, asset:Asset):Boolean = try {
        asset.root=="font" && Typeface.createFromFile(file)!=null
    } catch(_:Exception) { false }

    /** A calls only after actual same RestoreJournal generation reached pending validation.
     * Protection remains until positive later stable journal confirmation. */
    fun markJournalPending(op: AppearanceRestoreOwnership.Operation,generation:String):Boolean =
        markPendingForSdk(Build.VERSION.SDK_INT,op,generation)
    internal fun markPendingForSdk(sdk:Int,op:AppearanceRestoreOwnership.Operation,generation:String):Boolean {
        op.checkOwner()
        if(sdk<26) return false
        val attempt=op.attempts[generation] ?: return true
        check(attempt.typedCommitted)
        // Actual RestoreJournal already committed. A marker failure retains protection and
        // explicitly returns pending; never ask A to rollback a journal already pending.
        return try { Api26.event(attempt.receiptDir,"journal-pending","journal-pending\n");true }
            catch(_:Exception) {false}
    }
    internal fun confirmedStableGeneration(eligibleBeforeRecovery:String?, actuallyCleared:String?):String? =
        eligibleBeforeRecovery?.takeIf { uuid.matches(it) && it==actuallyCleared }

    /** No live deletion on restart. Only actual validated generation may release COMMITTED
     * receipt protection; this removes no asset and cannot be called for an expired/rolled journal. */
    fun releaseStable(op:AppearanceRestoreOwnership.Operation,root:File,generation:String) {
        releaseStableForSdk(Build.VERSION.SDK_INT,op,root,generation)
    }
    internal fun releaseStableForSdk(sdk:Int,op:AppearanceRestoreOwnership.Operation,root:File,generation:String) {
        op.checkOwner()
        if(sdk<26 || !uuid.matches(generation)) return
        Api26.releaseStable(root,generation)
    }
    /** A calls only AFTER successful actual config rollback. False means positively proven
     * unreferenced across fresh live AND disk refs; null is unknown. No startup deletion.
     * If actual rollback cannot prove reference state, retain receipt and files. */
    fun rollbackAfterConfigRollback(op: AppearanceRestoreOwnership.Operation,generation:String,
                                    referenced: (Asset)->Boolean?): Boolean =
        rollbackForSdk(Build.VERSION.SDK_INT,op,generation,referenced)
    internal fun rollbackForSdk(sdk:Int,op:AppearanceRestoreOwnership.Operation,generation:String,
                                referenced:(Asset)->Boolean?):Boolean {
        op.checkOwner()
        if(sdk<26) return false
        val attempt=op.attempts[generation] ?: return false
        return Api26.rollback(attempt,referenced)
    }

    /** API24-safe, bounded exact receipt parsing; unresolved/malformed means no deletion. */
    fun protection(root:File):Protection {
        return try {
            if(!root.exists() && root.canonicalFile==root.absoluteFile) return Protection.Known(emptySet())
            require(root.isDirectory && root.canonicalFile==root.absoluteFile)
            val dirs=requireNotNull(root.listFiles())
            require(dirs.size<=MAX_RECEIPTS)
            val protected=hashSetOf<Pair<String,String>>()
            for(dir in dirs) {
                require(uuid.matches(dir.name) && dir.isDirectory && dir.canonicalFile==dir.absoluteFile)
                val assets=readIntent(dir)
                // A durable release marker is written only after complete proven rollback or
                // actual stable validation. Treat corrupt marker as uncertain.
                val release=File(dir,"released")
                if(release.exists()) {
                    require(release.canonicalFile==release.absoluteFile && release.isFile &&
                        release.length() in 1..128 && release.readText() in setOf("stable\n","rollback\n"))
                    continue
                }
                assets.forEach { protected+=it.root to it.name }
            }
            Protection.Known(protected)
        } catch(_:Exception) { Protection.Uncertain }
    }
    private fun readIntent(dir:File):List<Asset> {
        val file=File(dir,"intent")
        require(file.canonicalFile==file.absoluteFile && file.isFile && file.length() in 1..MAX_RECEIPT_BYTES)
        val lines=file.readLines(Charsets.UTF_8)
        require(lines.size in 2..MAX_ENTRIES+2 && lines[0]=="appearance-install-v1" && lines[1]==dir.name)
        val assets=lines.drop(2).map { line ->
            val p=line.split('\t')
            require(p.size==4 && p[0] in roots && sha.matches(p[2]) &&
                p[1].matches(Regex(p[2]+"\\.(png|jpg|gif|webp|ttf|otf)")))
            Asset(p[0],p[1],p[2],p[3].toLong().also { require(it in 12..MAX_ENTRY) })
        }
        require(assets.map { it.root to it.name }.toSet().size==assets.size)
        return assets
    }
    private fun asset(d:ProtectedAppearanceRestore.Destination)=Asset(d.root,d.fileName,d.sha256,d.bytes)
    private fun hash(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString(""){"%02x".format(it)}

    @RequiresApi(26)
    private object Api26 {
        private fun safeDir(dir:File)=dir.isDirectory && dir.absoluteFile==dir.canonicalFile &&
            !Files.isSymbolicLink(dir.toPath())
        private fun syncDir(dir:File) {
            require(safeDir(dir))
            FileChannel.open(dir.toPath(),StandardOpenOption.READ).use { it.force(true) }
        }
        private fun createDir(dir:File) {
            check(dir.mkdir())
            syncDir(requireNotNull(dir.parentFile))
        }
        @DoNotInline
        fun event(dir:File,name:String,value:String) {
            require(safeDir(dir) && name.matches(Regex("[a-z0-9-]{1,100}")))
            val f=File(dir,name)
            val bytes=value.toByteArray(Charsets.UTF_8)
            require(bytes.size<=MAX_RECEIPT_BYTES)
            FileChannel.open(f.toPath(),StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS).use { channel ->
                val b=ByteBuffer.wrap(bytes)
                while(b.hasRemaining()) check(channel.write(b)>0)
                channel.force(true)
            }
            require(f.canonicalFile==f && f.readBytes().contentEquals(bytes))
            syncDir(dir)
        }
        private fun attrs(f:File):BasicFileAttributes {
            require(f.canonicalFile==f && !Files.isSymbolicLink(f.toPath()))
            return Files.readAttributes(f.toPath(),BasicFileAttributes::class.java,LinkOption.NOFOLLOW_LINKS)
                .also { require(it.isRegularFile) }
        }
        private fun digest(f:File,asset:Asset,cancel:()->Unit):Any {
            val before=attrs(f)
            val key=requireNotNull(before.fileKey()){"Filesystem cannot prove asset identity"}
            require(before.size()==asset.size)
            val md=MessageDigest.getInstance("SHA-256")
            var bytes=0L
            Files.newInputStream(f.toPath(),StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS).use { input ->
                val buffer=ByteArray(64*1024)
                while(true) {
                    cancel()
                    val n=input.read(buffer)
                    if(n<0)break
                    require(n>0)
                    bytes+=n
                    require(bytes<=asset.size)
                    md.update(buffer,0,n)
                }
            }
            val after=attrs(f)
            require(bytes==asset.size && md.digest().joinToString(""){"%02x".format(it)}==asset.sha256 &&
                after.fileKey()==key && after.size()==asset.size && before.lastModifiedTime()==after.lastModifiedTime())
            return key
        }
        private fun target(managed:File,a:Asset,createRoot:Boolean):File {
            require(safeDir(managed) && a.root in roots && sha.matches(a.sha256) &&
                a.name.matches(Regex(a.sha256+"\\.(png|jpg|gif|webp|ttf|otf)")) && a.size in 12..MAX_ENTRY)
            val root=File(managed,a.root)
            require(root.canonicalFile==root && !Files.isSymbolicLink(root.toPath()))
            if(!root.exists() && createRoot) createDir(root)
            require(safeDir(root))
            return File(root,a.name).also { require(it.canonicalFile==it && !Files.isSymbolicLink(it.toPath())) }
        }
        @DoNotInline
        fun publish(op:AppearanceRestoreOwnership.Operation,generation:String,receiptsRoot:File,managed:File,
                    stage:File,rewrites:List<ProtectedAppearanceRestore.Rewrite>,cancel:()->Unit,reserve:Long):Attempt {
            require(reserve>=0 && safeDir(managed) && safeDir(stage) &&
                receiptsRoot.canonicalFile==receiptsRoot.absoluteFile && uuid.matches(generation))
            val assets=rewrites.filterNot{it.destination.reused}.map{asset(it.destination)}.distinct()
            // Reused-only commit still gets an empty receipt; reused files are never owned.
            if(!receiptsRoot.exists()) createDir(receiptsRoot)
            require(safeDir(receiptsRoot) && requireNotNull(receiptsRoot.list()).size<MAX_RECEIPTS)
            val dir=File(receiptsRoot,generation)
            createDir(dir)
            val intent=buildString {
                append("appearance-install-v1\n").append(generation).append('\n')
                assets.forEach { append(it.root).append('\t').append(it.name).append('\t')
                    .append(it.sha256).append('\t').append(it.size).append('\n') }
            }
            event(dir,"intent",intent)
            val attempt=Attempt(generation,dir,managed,assets)
            attempt.neverCreated.addAll(assets)
            check(op.attempts.put(generation,attempt)==null)
            val prepared=File(stage,ProtectedAppearanceRestore.PREPARED_DIRECTORY)
            require(safeDir(prepared))
            for((index,a) in assets.withIndex()) {
                cancel()
                val source=File(prepared,a.sha256)
                digest(source,a,cancel)
                val dest=target(managed,a,true)
                require(dest.parentFile!!.usableSpace>=reserve && a.size<=dest.parentFile!!.usableSpace-reserve)
                if(dest.exists()) {attempt.neverCreated+=a;error("Appearance destination already exists")}
                var opened=false
                attempt.neverCreated.remove(a)
                try {
                    FileChannel.open(dest.toPath(),StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,
                        LinkOption.NOFOLLOW_LINKS).use { channel ->
                        opened=true
                        val key=requireNotNull(attrs(dest).fileKey()){"Filesystem cannot prove new asset ownership"}
                        val identityDigest=hash(key.toString().toByteArray(Charsets.UTF_8))
                        attempt.created[a]=Owned(key,identityDigest,false)
                        event(dir,"created-$index",identityDigest+"\n")
                        Files.newInputStream(source.toPath(),StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS).use { input ->
                            val buffer=ByteArray(64*1024)
                            var size=0L
                            while(true) {
                                cancel();val n=input.read(buffer)
                                if(n<0) break
                                require(n>0);size+=n;require(size<=a.size)
                                val b=ByteBuffer.wrap(buffer,0,n)
                                while(b.hasRemaining())check(channel.write(b)>0)
                            }
                            require(size==a.size)
                        }
                        channel.force(true)
                        require(digest(dest,a,cancel)==key)
                        syncDir(requireNotNull(dest.parentFile))
                        event(dir,"verified-$index",identityDigest+"\n")
                        attempt.created[a]=Owned(key,identityDigest,true)
                    }
                } catch(error: Throwable) {
                    // If CREATE_NEW itself failed due to existing destination, it was not ours.
                    // Other errors/opened-but-unproven remain protected by durable intent.
                    if(!opened && error is java.nio.file.FileAlreadyExistsException) attempt.neverCreated+=a
                    throw error
                }
            }
            return attempt
        }
        @DoNotInline
        fun verifyPublished(attempt:Attempt,rewrites:List<ProtectedAppearanceRestore.Rewrite>,cancel:()->Unit) {
            for(d in rewrites.map{it.destination}.distinct()) {
                val a=asset(d)
                val identity=digest(target(attempt.managed,a,false),a,cancel)
                if(!d.reused) {
                    val owner=attempt.created.getValue(a)
                    require(owner.verified && owner.identity==identity)
                }
            }
        }
        @DoNotInline
        fun rollback(attempt:Attempt,referenced:(Asset)->Boolean?):Boolean {
            var complete=true
            for((index,a) in attempt.assets.withIndex()) {
                if(a in attempt.neverCreated) continue
                val owner=attempt.created[a]
                if(owner==null || !owner.verified || referenced(a)!=false) {complete=false;continue}
                try {
                    val f=target(attempt.managed,a,false)
                    require(digest(f,a,{})==owner.identity)
                    Files.delete(f.toPath())
                    syncDir(requireNotNull(f.parentFile))
                    event(attempt.receiptDir,"removed-$index",owner.identityDigest+"\n")
                } catch(_:Exception) {complete=false}
            }
            if(complete) event(attempt.receiptDir,"released","rollback\n")
            return complete
        }
        @DoNotInline
        fun releaseStable(root:File,generation:String) {
            if(!safeDir(root)) return
            val dir=File(root,generation)
            if(!safeDir(dir)) return
            readIntent(dir)
            val marker=File(dir,"journal-pending")
            val typed=File(dir,"typed-committed")
            if(marker.canonicalFile!=marker || !marker.isFile || marker.length()>128 || marker.readText()!="journal-pending\n" ||
                typed.canonicalFile!=typed || !typed.isFile || typed.length()>128 || typed.readText()!="typed-committed\n") return
            val release=File(dir,"released")
            if(!release.exists()) event(dir,"released","stable\n")
        }
    }
}
