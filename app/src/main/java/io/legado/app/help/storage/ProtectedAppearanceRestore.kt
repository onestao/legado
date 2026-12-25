package io.legado.app.help.storage

import android.os.Build
import androidx.annotation.DoNotInline
import androidx.annotation.RequiresApi
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import io.legado.app.help.reader.ReaderAssetFormat
import java.io.File
import java.io.FileOutputStream
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

/** Planner only. Caller passes authenticated, already-extracted inner archive and fresh local
 * snapshot under its operation owner. No live asset creation, reference mutation or rollback
 * deletion here. Actual publish/commit must hold the shared config/cleanup lock+durable journal. */
internal object ProtectedAppearanceRestore {
    const val PREPARED_DIRECTORY = "preparedAppearanceAssetsV1"
    private const val MAX_REFS = 2048
    private const val MAX_BYTES = 512L * 1024 * 1024
    private const val MAX_JSON = 8 * 1024 * 1024
    private const val RESERVE = 256L * 1024 * 1024
    private val digestRegex = Regex("[0-9a-f]{64}")
    private val layoutOwners = linkedMapOf("readConfig.json" to true, "shareReadConfig.json" to false,
        "epubReadConfig.json" to true, "epubShareReadConfig.json" to false)
    private val backgrounds = listOf("backgroundImage", "bookInfoBackgroundImage", "panelBackgroundImage")
    private val fontKeys = listOf("ui_font_path", "ui_font_path_night", "title_font_path", "title_font_path_night")
    private val bgKeys = backgrounds.flatMap { listOf(it, it + "Night") }
    private val bgFields = linkedMapOf("bgStr" to ("bgType" to "#EEEEEE"),
        "bgStrNight" to ("bgTypeNight" to "#000000"), "bgStrEInk" to ("bgTypeEInk" to "#FFFFFF"))

    data class Snapshot(val layouts: Map<String, String>, val themes: String, val preferences: Map<String, *>)
    data class TargetIdentity(val owner: String, val index: Int, val snapshotSha256: String, val rowSha256: String)
    /** For array styles/themes ONLY, actual explicit-approval mapping from caller; never select
     * by filename, array index or matching title automatically. Identity is from fresh local view. */
    data class Selection(val source: ProtectedAppearanceAssets.Reference, val target: TargetIdentity)
    enum class PendingReason { SOURCE_PENDING, TARGET_UNMAPPED, LOCAL_CONFLICT, TARGET_PATH_CONFLICT, RENDERER_UNSUPPORTED }
    data class Pending(val source: ProtectedAppearanceAssets.Reference, val reason: PendingReason,
                       val exportReason: ProtectedAppearanceAssets.Reason? = null)
    data class Destination(val root: String, val fileName: String, val sha256: String, val bytes: Long,
                           val reused: Boolean)
    data class Rewrite(val source: ProtectedAppearanceAssets.Reference, val target: TargetIdentity,
                       val field: String, val expectedValueSha256: String, val typeField: String?,
                       val expectedType: Int?, val replacementType: Int?, val replacementValue: String,
                       val destination: Destination)
    data class Satisfied(val source: ProtectedAppearanceAssets.Reference, val target: TargetIdentity,
                         val localValueSha256: String, val sha256: String, val bytes: Long)
    sealed interface Result {
        /** No file/manifest access or live modifications on unsupported platforms. */
        data object UnsupportedPlatform : Result
        class Prepared internal constructor(
            val manifestSha256: String, val localSnapshotSha256: Map<String, String>,
            val rewrites: List<Rewrite>, val satisfied: List<Satisfied>, val pending: List<Pending>,
            val stagedSha256: Set<String>, val stageRoot: String, val managedRoot: String
        ) : Result
    }

    fun targetIdentity(snapshot: Snapshot, owner: String, index: Int): TargetIdentity =
        View(snapshot).identity(owner, index)

    fun prepare(authenticatedInner: File, ownerStage: File, managedRoot: File,
                source: Snapshot, current: Snapshot, selections: List<Selection> = emptyList(),
                checkCancelled: () -> Unit = {}): Result =
        prepareForSdk(Build.VERSION.SDK_INT, authenticatedInner, ownerStage, managedRoot,
            source, current, selections, checkCancelled)

    /** Actual fixed shared-font-only continuation: verify all authenticated refs/blobs,
     * but never stage unrelated or inactive shared background assets. */
    fun prepareSharedFonts(authenticatedInner: File, ownerStage: File, managedRoot: File,
                           source: Snapshot, current: Snapshot, selectedOwners: Set<String>,
                           checkCancelled: () -> Unit = {}): Result =
        prepareForSdk(Build.VERSION.SDK_INT, authenticatedInner, ownerStage, managedRoot,
            source, current, checkCancelled=checkCancelled, sharedFontOwners=selectedOwners)

    internal fun prepareForSdk(sdk: Int, authenticatedInner: File, ownerStage: File, managedRoot: File,
                               source: Snapshot, current: Snapshot, selections: List<Selection> = emptyList(),
                               checkCancelled: () -> Unit = {}, reserve: Long = RESERVE,
                               sharedFontOwners: Set<String>? = null): Result {
        checkCancelled()
        if (sdk < 26) return Result.UnsupportedPlatform
        require(reserve >= 0)
        require(sharedFontOwners == null || (selections.isEmpty() &&
            sharedFontOwners.all { layoutOwners[it] == false }))
        return Api26.prepare(authenticatedInner, ownerStage, managedRoot, View(source), View(current),
            selections, checkCancelled, reserve, sharedFontOwners?.toSet())
    }

    /** Read-only final gate to call under the real operation/config/cleanup lock. A must hold it
     * continuously through no-overwrite publication, typed CAS and durable receipt. This is not
     * a lock, permission, durable receipt, or proof of journal commit; never activate on false. */
    fun verifyPrepared(plan: Result.Prepared, managedRoot: File, ownerStage: File, fresh: Snapshot,
                       checkCancelled: () -> Unit = {}): Boolean =
        verifyPreparedForSdk(Build.VERSION.SDK_INT, plan, managedRoot, ownerStage, fresh, checkCancelled)

    internal fun verifyPreparedForSdk(sdk: Int, plan: Result.Prepared, managedRoot: File, ownerStage: File,
                                      fresh: Snapshot, checkCancelled: () -> Unit = {}): Boolean {
        checkCancelled()
        if (sdk < 26) return false
        return Api26.verify(plan, managedRoot, ownerStage, View(fresh), checkCancelled)
    }

    private data class Slot(val value: String, val type: Int?, val typeField: String?, val root: String)
    private data class Expected(val reference: ProtectedAppearanceAssets.Reference, val slot: Slot)
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }
    private fun hash(value: String) = hash(value.toByteArray(Charsets.UTF_8))
    private fun safeName(name: String): Boolean = name.isNotBlank() && name.length <= 255 &&
        name != "." && name != ".." && !name.endsWith(' ') && !name.endsWith('.') &&
        name.none { it == '/' || it == '\\' || it == ':' || it.isISOControl() }
    private fun JsonObject.text(name: String): String {
        val v = get(name) ?: return ""
        if (v.isJsonNull) return ""
        require(v.isJsonPrimitive && v.asJsonPrimitive.isString)
        return v.asString
    }
    private fun JsonObject.type(name: String): Int {
        val v = get(name) ?: return 0
        require(v.isJsonPrimitive && v.asJsonPrimitive.isNumber && v.asString in setOf("0", "1", "2"))
        return v.asInt
    }
    private fun JsonObject.night(): Boolean {
        val v = get("isNightTheme")
        require(v != null && v.isJsonPrimitive && v.asJsonPrimitive.isBoolean)
        return v.asBoolean
    }
    /** Strict, duplicate-aware JSON. Bound depth/nodes before creating tree; don't accept
     * Gson reflection's unknown fields or last-wins duplicates. */
    private fun parse(raw: String): JsonElement {
        require(raw.length <= MAX_JSON)
        val reader = JsonReader(StringReader(raw)).apply { strictness = Strictness.STRICT }
        var nodes = 0
        fun next(depth: Int): JsonElement {
            require(depth <= 32 && ++nodes <= 300_000)
            return when (reader.peek()) {
                JsonToken.BEGIN_OBJECT -> JsonObject().apply {
                    reader.beginObject()
                    while (reader.hasNext()) {
                        val key = reader.nextName()
                        require(!has(key) && key.length <= 4096) { "Duplicate/oversized JSON field" }
                        add(key, next(depth + 1))
                    }
                    reader.endObject()
                }
                JsonToken.BEGIN_ARRAY -> JsonArray().apply {
                    reader.beginArray()
                    while (reader.hasNext()) add(next(depth + 1))
                    reader.endArray()
                }
                JsonToken.STRING -> JsonPrimitive(reader.nextString())
                // Parse only the strict reader's bounded numeric token, retaining its lexeme.
                JsonToken.NUMBER -> JsonParser.parseString(reader.nextString().also { require(it.length <= 128) })
                JsonToken.BOOLEAN -> JsonPrimitive(reader.nextBoolean())
                JsonToken.NULL -> { reader.nextNull(); JsonNull.INSTANCE }
                else -> error("Unexpected appearance JSON token")
            }
        }
        return reader.use { next(0).also { require(reader.peek() == JsonToken.END_DOCUMENT) } }
    }

    private class View(snapshot: Snapshot) {
        val rows = linkedMapOf<String, List<JsonObject>>()
        val digests = linkedMapOf<String, String>()
        init {
            require(snapshot.layouts.keys == layoutOwners.keys)
            // Bound aggregate retained JSON trees as well as each document (two views coexist).
            require(snapshot.layouts.values.sumOf { it.length.toLong() } + snapshot.themes.length <= MAX_JSON)
            for ((owner, array) in layoutOwners) {
                val raw = snapshot.layouts.getValue(owner)
                val parsed = parse(raw)
                rows[owner] = if (array) parsed.asJsonArray.also { require(it.size() <= MAX_REFS) }
                    .map { it.asJsonObject } else listOf(parsed.asJsonObject)
                digests[owner] = hash(raw)
            }
            rows["themeConfig.json"] = parse(snapshot.themes).asJsonArray.also { require(it.size() <= MAX_REFS) }
                .map { it.asJsonObject.also { row -> row.night() } }
            digests["themeConfig.json"] = hash(snapshot.themes)
            val prefs = (bgKeys + fontKeys).associateWith {
                val value = snapshot.preferences[it]
                require(value == null || value is String)
                value.orEmpty()
            }.toSortedMap()
            val raw = Gson().toJson(prefs)
            rows["config.xml"] = listOf(parse(raw).asJsonObject)
            digests["config.xml"] = hash(raw)
        }
        fun identity(owner: String, index: Int): TargetIdentity {
            val row = rows.getValue(owner).getOrNull(index) ?: error("Unknown appearance slot")
            return TargetIdentity(owner, index, digests.getValue(owner), hash(Gson().toJson(row)))
        }
        fun slot(owner: String, index: Int, field: String): Slot {
            val row = rows.getValue(owner).getOrNull(index) ?: error("Unknown appearance slot")
            if (owner in layoutOwners) {
                val bg = bgFields[field]
                if (bg != null) return Slot(row.text(field), row.type(bg.first), bg.first, "bg")
                require(field == "textFont")
                return Slot(row.text(field), null, null, "font")
            }
            if (owner == "themeConfig.json") {
                val i = listOf("backgroundImgPath", "bookInfoBackgroundImgPath", "panelBackgroundImgPath").indexOf(field)
                val root = if (i >= 0) backgrounds[i] + if (row.night()) "Night" else "" else {
                    require(field in listOf("uiFontPath", "titleFontPath")); "font"
                }
                return Slot(row.text(field), null, null, root)
            }
            require(owner == "config.xml" && field in bgKeys + fontKeys)
            return Slot(row.text(field), null, null, if (field in fontKeys) "font" else field)
        }
        fun expected(checkCancelled: () -> Unit): Map<ProtectedAppearanceAssets.Reference, Expected> {
            val out = linkedMapOf<ProtectedAppearanceAssets.Reference, Expected>()
            for ((owner, items) in rows) items.forEachIndexed { index, _ ->
                val fields = when {
                    owner in layoutOwners -> bgFields.keys + "textFont"
                    owner == "themeConfig.json" -> listOf("backgroundImgPath", "bookInfoBackgroundImgPath",
                        "panelBackgroundImgPath", "uiFontPath", "titleFontPath")
                    else -> bgKeys + fontKeys
                }
                for (field in fields) {
                    checkCancelled()
                    val slot = slot(owner, index, field)
                    require(slot.value.length <= 4096)
                    if (slot.type != null && slot.type != 2 || slot.type == null && slot.value.isBlank()) continue
                    require(out.size < MAX_REFS)
                    val ref = ProtectedAppearanceAssets.Reference(owner, index, field, digests.getValue(owner),
                        hash(slot.value), slot.root)
                    check(out.put(ref, Expected(ref, slot)) == null)
                }
            }
            return out
        }
    }

    private fun exact(o: JsonObject, vararg keys: String) = require(o.keySet() == keys.toSet())
    private fun number(o: JsonObject, key: String, max: Long): Long {
        val value = o.get(key)
        require(value != null && value.isJsonPrimitive && value.asJsonPrimitive.isNumber &&
            value.asString.matches(Regex("0|[1-9][0-9]{0,18}")))
        return value.asString.toLong().also { require(it in 0..max) }
    }
    private fun digest(o: JsonObject, key: String) = o.text(key).also { require(digestRegex.matches(it)) }
    private fun ref(o: JsonObject): ProtectedAppearanceAssets.Reference {
        exact(o, "owner", "index", "field", "snapshotSha256", "valueSha256", "root")
        return ProtectedAppearanceAssets.Reference(o.text("owner"), number(o,"index",MAX_REFS.toLong()).toInt(),
            o.text("field"), digest(o,"snapshotSha256"), digest(o,"valueSha256"), o.text("root"))
    }
    private fun manifest(raw: String, expected: Map<ProtectedAppearanceAssets.Reference, Expected>): ProtectedAppearanceAssets.Manifest {
        val obj = parse(raw).asJsonObject
        exact(obj, "version", "references", "pending", "uniqueBytes")
        require(number(obj,"version",1) == 1L)
        val seen = hashSetOf<ProtectedAppearanceAssets.Reference>()
        val refs = obj.getAsJsonArray("references")
        val pending = obj.getAsJsonArray("pending")
        require(refs.size() + pending.size() <= MAX_REFS)
        val bounds = refs.map { value ->
            val o = value.asJsonObject
            exact(o,"reference","sha256","bytes","mime","extension","width","height")
            val r = ref(o.getAsJsonObject("reference"))
            require(r in expected && seen.add(r))
            require(sourceForm(expected.getValue(r).slot))
            ProtectedAppearanceAssets.Bound(r,digest(o,"sha256"),number(o,"bytes",ReaderAssetFormat.MAX_FILE_BYTES)
                .also { require(it >= 12) },o.text("mime"),o.text("extension"),
                number(o,"width",32768).toInt(),number(o,"height",32768).toInt())
        }
        val unresolved = pending.map { value ->
            val o = value.asJsonObject
            exact(o,"reference","reason")
            val r = ref(o.getAsJsonObject("reference"))
            require(r in expected && seen.add(r))
            ProtectedAppearanceAssets.Pending(r,ProtectedAppearanceAssets.Reason.valueOf(o.text("reason")))
        }
        require(seen == expected.keys) { "Missing or extra appearance reference" }
        val unique = bounds.groupBy { it.sha256 }.values
        require(unique.all { group -> group.all { it.copy(reference = group.first().reference) == group.first() } })
        val total = unique.sumOf { it.first().bytes }
        require(total <= MAX_BYTES && total == number(obj,"uniqueBytes",MAX_BYTES))
        return ProtectedAppearanceAssets.Manifest(references = bounds, pending = unresolved, uniqueBytes = total)
    }

    /** The archived path is never read. Only conservative exact export form accepted for a
     * proven binding (foreign Android root prefix may differ; archive bytes are keyed by SHA). */
    private fun sourceForm(slot: Slot): Boolean {
        val raw = slot.value
        if (slot.root == "bg" && safeName(raw)) return true
        if (!raw.startsWith("/") || raw.length > 4096) return false
        val segments = raw.removePrefix("/").split("/")
        return segments.size >= 2 && segments.all(::safeName) && segments[segments.lastIndex-1] == slot.root
    }
    private fun defaultSlot(field: String, slot: Slot): Boolean =
        if (slot.type == null) slot.value.isBlank()
        else slot.type == 0 && (slot.value.isBlank() || slot.value.equals(bgFields[field]?.second,true))

    @RequiresApi(26)
    private object Api26 {
        private fun canonical(directory: File) =
            directory.isDirectory && directory.absoluteFile == directory.canonicalFile &&
                !Files.isSymbolicLink(directory.toPath())
        private fun file(folder: File, name: String): File {
            require(safeName(name) && canonical(folder))
            return File(folder, name).also { require(it.canonicalFile == it && !Files.isSymbolicLink(it.toPath())) }
        }
        private fun read(source: File, expected: Long, checkCancelled: () -> Unit): ByteArray {
            val p = source.toPath()
            val first = Files.readAttributes(p,BasicFileAttributes::class.java,LinkOption.NOFOLLOW_LINKS)
            require(source.canonicalFile == source && first.isRegularFile && first.size() == expected &&
                expected in 1..ReaderAssetFormat.MAX_FILE_BYTES)
            val bytes = ByteArray(expected.toInt())
            Files.newInputStream(p,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS).use { stream ->
                var offset=0
                while(offset<bytes.size) {
                    checkCancelled()
                    val n=stream.read(bytes,offset,minOf(64*1024,bytes.size-offset))
                    require(n>0)
                    offset+=n
                }
                require(stream.read()<0)
            }
            val after=Files.readAttributes(p,BasicFileAttributes::class.java,LinkOption.NOFOLLOW_LINKS)
            require(source.canonicalFile == source && after.isRegularFile && after.size()==expected &&
                first.fileKey()==after.fileKey() && first.lastModifiedTime()==after.lastModifiedTime())
            return bytes
        }
        private fun matching(source: File, sha: String, size: Long, checkCancelled: () -> Unit): Boolean {
            if (source.canonicalFile != source || Files.isSymbolicLink(source.toPath()) || !source.isFile ||
                source.length()!=size) return false
            return hash(read(source,size,checkCancelled))==sha
        }
        /** Distinct local proofs bounded independently of archive/staging bytes. Identical
         * repeated refs do not reread the same file for every row. Caller holds the owner. */
        private class Proofs(private val cancel: () -> Unit) {
            private val cache=hashMapOf<Triple<String,String,Long>,Boolean>()
            private var remaining=MAX_BYTES
            fun matches(file: File, sha: String, size: Long): Boolean {
                cancel()
                val key=Triple(file.path,sha,size)
                return cache.getOrPut(key) {
                    if(size>remaining) false else {
                        remaining-=size
                        matching(file,sha,size,cancel)
                    }
                }
            }
        }
        private fun actualRoot(managed: File, rootName: String): File? {
            val root=File(managed,rootName)
            if (root.canonicalFile != root || Files.isSymbolicLink(root.toPath())) return null
            if (root.exists() && !canonical(root)) return null
            return root
        }
        private fun currentFile(root: File, slot: Slot): File? {
            val name=when {
                slot.root=="bg" && safeName(slot.value) -> slot.value
                slot.value.startsWith(root.path+File.separator) -> slot.value.removePrefix(root.path+File.separator)
                else -> return null
            }
            return if(safeName(name)) File(root,name).takeIf { it.canonicalFile==it && !Files.isSymbolicLink(it.toPath()) } else null
        }
        @DoNotInline
        fun prepare(inner: File, stage: File, managed: File, source: View, current: View,
                    selections: List<Selection>, checkCancelled: () -> Unit, reserve: Long,
                    sharedFontOwners: Set<String>?): Result.Prepared {
            require(canonical(inner) && canonical(stage) && canonical(managed) && inner!=stage &&
                !stage.path.startsWith(managed.path+File.separator) && stage!=managed &&
                !inner.path.startsWith(managed.path+File.separator) && inner!=managed &&
                !stage.path.startsWith(inner.path+File.separator) && !inner.path.startsWith(stage.path+File.separator))
            val folder=file(inner,ProtectedAppearanceAssets.DIRECTORY)
            require(canonical(folder) && folder.list()?.toSet()==setOf("manifest.json","blobs"))
            val manifestFile=file(folder,"manifest.json")
            val manifestBytes=read(manifestFile,manifestFile.length().also { require(it in 1..MAX_JSON.toLong()) },checkCancelled)
            val raw=Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(manifestBytes)).toString()
            val expected=source.expected(checkCancelled)
            val manifest=manifest(raw,expected)
            val byHash=manifest.references.groupBy { it.sha256 }
            val blobs=file(folder,"blobs")
            require(canonical(blobs) && blobs.list()?.toSet()==byHash.keys)
            require(selections.size<=MAX_REFS && selections.map { it.source }.toSet().size==selections.size &&
                selections.all { it.source in expected })
            val chosen=selections.associateBy { it.source }
            val pending=manifest.pending.map { Pending(it.reference,PendingReason.SOURCE_PENDING,it.reason) }.toMutableList()
            val rewrites=arrayListOf<Rewrite>()
            val satisfied=arrayListOf<Satisfied>()
            val usedTargets=hashSetOf<Triple<String,Int,String>>()
            val localProofs=Proofs(checkCancelled)
            for (b in manifest.references) {
                checkCancelled()
                val r=b.reference
                if(sharedFontOwners!=null && !(r.owner in sharedFontOwners && r.field=="textFont" && r.root=="font")) {
                    pending+=Pending(r,PendingReason.TARGET_UNMAPPED);continue
                }
                // The actual reader recognizes .9.png by filename. A generic sha.png
                // would change its rendering; preserve pending until true nine-patch proof.
                if(r.root=="bg" && expected.getValue(r).slot.value.endsWith(".9.png",ignoreCase=true)) {
                    pending+=Pending(r,PendingReason.RENDERER_UNSUPPORTED);continue
                }
                val selected=chosen[r]?.target
                val fixed=layoutOwners[r.owner]==false || r.owner=="config.xml"
                val t=if(fixed) current.identity(r.owner,0) else selected
                if(t==null || t.owner!=r.owner || (fixed && selected!=null && selected!=t) ||
                    (!fixed && (t.index !in current.rows.getValue(t.owner).indices ||
                        current.identity(t.owner,t.index)!=t))) {
                    pending+=Pending(r,PendingReason.TARGET_UNMAPPED);continue
                }
                require(usedTargets.add(Triple(t.owner,t.index,r.field))) { "Duplicate restore target" }
                val slot=current.slot(t.owner,t.index,r.field)
                if(slot.root!=r.root) {pending+=Pending(r,PendingReason.TARGET_UNMAPPED);continue}
                val root=actualRoot(managed,r.root)
                if(root==null) {pending+=Pending(r,PendingReason.TARGET_PATH_CONFLICT);continue}
                if(!defaultSlot(r.field,slot)) {
                    val old=currentFile(root,slot)
                    if ((slot.type==null || slot.type==2) && old!=null && localProofs.matches(old,b.sha256,b.bytes))
                        satisfied+=Satisfied(r,t,hash(slot.value),b.sha256,b.bytes)
                    else pending+=Pending(r,PendingReason.LOCAL_CONFLICT)
                    continue
                }
                // Extension is only safe after byte format comparison. Validate lexical set now.
                require(b.extension in if(r.root=="font") setOf("ttf","otf") else setOf("png","gif","jpg","webp"))
                val name=b.sha256+"."+b.extension
                val dest=File(root,name)
                if(dest.canonicalFile!=dest || Files.isSymbolicLink(dest.toPath())) {
                    pending+=Pending(r,PendingReason.TARGET_PATH_CONFLICT);continue
                }
                val exists=dest.exists()
                if(exists && !localProofs.matches(dest,b.sha256,b.bytes)) {
                    pending+=Pending(r,PendingReason.TARGET_PATH_CONFLICT);continue
                }
                rewrites+=Rewrite(r,t,r.field,hash(slot.value),slot.typeField,slot.type,
                    if(slot.type!=null) 2 else null,dest.absolutePath,Destination(r.root,name,b.sha256,b.bytes,exists))
            }
            val output=File(stage,PREPARED_DIRECTORY)
            check(output.mkdir()) { "Appearance restore staging exists or unavailable" }
            try {
                val needed=rewrites.filterNot { it.destination.reused }.map { it.destination.sha256 }.toSet()
                for ((sha, refs) in byHash) {
                    checkCancelled()
                    val b=refs.first()
                    val bytes=read(file(blobs,sha),b.bytes,checkCancelled)
                    require(hash(bytes)==sha) { "Appearance blob digest mismatch" }
                    val format=ReaderAssetFormat.inspect(bytes)
                    require(format.mime==b.mime && format.extension==b.extension && format.width==b.width &&
                        format.height==b.height && refs.all {
                            if(it.reference.root=="font") format.kind=="font" && format.extension in setOf("ttf","otf")
                            else format.kind=="image"
                        })
                    if (sha in needed) {
                        require(output.usableSpace>=reserve && b.bytes<=output.usableSpace-reserve)
                        val prepared=File(output,sha)
                        check(prepared.createNewFile())
                        FileOutputStream(prepared).use { stream ->
                            var offset=0
                            while(offset<bytes.size) {checkCancelled();val n=minOf(64*1024,bytes.size-offset)
                                stream.write(bytes,offset,n);offset+=n}
                            stream.fd.sync()
                        }
                        check(matching(prepared,sha,b.bytes,checkCancelled))
                    }
                }
                checkCancelled()
                return Result.Prepared(hash(manifestBytes),current.digests.toMap(),rewrites.toList(),satisfied.toList(),
                    pending.toList(),needed,stage.path,managed.path)
            } catch(failure: Throwable) {
                try { if(!output.deleteRecursively()) failure.addSuppressed(IllegalStateException("Appearance stage cleanup incomplete")) }
                catch(cleanup: Throwable) {failure.addSuppressed(cleanup)}
                throw failure
            }
        }
        @DoNotInline
        fun verify(plan: Result.Prepared, managed: File, stage: File, fresh: View, checkCancelled: () -> Unit): Boolean {
            if(!canonical(managed) || !canonical(stage) || managed.path!=plan.managedRoot || stage.path!=plan.stageRoot ||
                fresh.digests!=plan.localSnapshotSha256) return false
            val prepared=File(stage,PREPARED_DIRECTORY)
            if(!canonical(prepared) || prepared.list()?.toSet()!=plan.stagedSha256) return false
            val stageProofs=Proofs(checkCancelled)
            val localProofs=Proofs(checkCancelled)
            for(rewrite in plan.rewrites) {
                checkCancelled()
                if(fresh.identity(rewrite.target.owner,rewrite.target.index)!=rewrite.target) return false
                val slot=fresh.slot(rewrite.target.owner,rewrite.target.index,rewrite.field)
                if(hash(slot.value)!=rewrite.expectedValueSha256 || slot.type!=rewrite.expectedType) return false
                val d=rewrite.destination
                val root=actualRoot(managed,d.root) ?: return false
                val dest=File(root,d.fileName)
                if(dest.canonicalFile!=dest || Files.isSymbolicLink(dest.toPath()) ||
                    rewrite.replacementValue!=dest.absolutePath) return false
                if(d.reused) {
                    if(!localProofs.matches(dest,d.sha256,d.bytes)) return false
                } else if(dest.exists() || !stageProofs.matches(File(prepared,d.sha256),d.sha256,d.bytes)) return false
            }
            for(item in plan.satisfied) {
                checkCancelled()
                if(fresh.identity(item.target.owner,item.target.index)!=item.target) return false
                val slot=fresh.slot(item.target.owner,item.target.index,item.source.field)
                if(hash(slot.value)!=item.localValueSha256) return false
                val root=actualRoot(managed,slot.root) ?: return false
                val source=currentFile(root,slot) ?: return false
                if(!localProofs.matches(source,item.sha256,item.bytes)) return false
            }
            return true
        }
    }
}
