package io.legado.app.help.storage

import io.legado.app.constant.PreferKey
import io.legado.app.data.AppDatabase
import io.legado.app.data.entities.HttpTTS
import io.legado.app.utils.GSON
import io.legado.app.utils.GSONStrict
import com.google.gson.JsonElement
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * First stage of dependency-aware restore. Matching is local-only: an HTTP
 * source can contain executable rules, so a numeric ID or a gateway name is
 * never authorization to import it. Unknown sources remain in the original
 * archive and the encrypted pending slot until an explicit reviewed import.
 */
internal object RestoreIdentityPlan {
    const val HTTP_FILE = "httpTTS.json"
    const val EVIDENCE_FILE = "restoreIdentityV1.json"
    private const val MAX_BYTES = 16L * 1024 * 1024

    data class HttpProof(val id: Long, val contract: String)
    data class Evidence(val version: Int = 1, val sourceDigest: String, val http: List<HttpProof>)
    data class HttpMapping(
        val exact: Map<Long, Long> = emptyMap(),
        val unresolvedCount: Int = 0,
        val valid: Boolean = true,
        val targetProofs: Map<Long,String> = emptyMap()
    )

    private val knownFields = setOf(
        "id","name","url","contentType","concurrentRate","synthesisThreadCount",
        "loginUrl","loginUi","header","jsLib","enabledCookieJar","loginCheckJs",
        "speakersJson","emotionsJson","lastUpdateTime"
    )

    // Preserve the precise functional contract, including null versus empty
    // and catalog/template bytes. Display name and update time aren't identity.
    private fun contractFields(source: HttpTTS): List<String?> = listOf(
        source.url,source.contentType,source.concurrentRate,source.synthesisThreadCount.toString(),
        source.loginUrl,source.loginUi,source.header,source.jsLib,source.enabledCookieJar?.toString(),
        source.loginCheckJs,source.speakersJson,source.emotionsJson
    )

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
    private fun digest(text: String): String = hex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))
    internal fun contract(source: HttpTTS): String {
        val digest = MessageDigest.getInstance("SHA-256")
        contractFields(source).forEach { value ->
            val bytes = value?.toByteArray(Charsets.UTF_8)
            digest.update(ByteBuffer.allocate(4).putInt(bytes?.size ?: -1).array())
            if (bytes != null) digest.update(bytes)
        }
        return hex(digest.digest())
    }

    internal fun readBounded(file: File, max: Long = MAX_BYTES): String {
        require(file.isFile && file.length() in 1..max) { "恢复身份资料为空或超限" }
        return file.readText(Charsets.UTF_8)
    }

    private fun parseHttp(raw: String): List<HttpTTS> {
        val root = requireNotNull(GSONStrict.fromJson(raw, JsonElement::class.java)).asJsonArray
        return root.map { entry ->
            val obj = entry.asJsonObject
            require(obj.keySet().all(knownFields::contains)) { "未知音源合同版本" }
            val id = obj.get("id")
            require(id?.isJsonPrimitive == true && id.asJsonPrimitive.isNumber &&
                id.asString.toLongOrNull()?.let { it != 0L } == true) { "音源 ID 无效" }
            // A legacy file can omit null values, but an unknown shape cannot be
            // treated as an exact functional match to a known local contract.
            require(obj.get("url")?.let { it.isJsonPrimitive && it.asJsonPrimitive.isString && it.asString.isNotBlank() } == true)
            require(obj.entrySet().all { (_, v) -> v.isJsonNull || v.isJsonPrimitive })
            val source = requireNotNull(GSON.fromJson(entry, HttpTTS::class.java))
            require(source.id == id.asLong && source.synthesisThreadCount in 1..8)
            source
        }
    }

    fun exportEvidence(dir: File, encrypt: (String)->String, decrypt: (String)->String) {
        try {
            val raw = readBounded(File(dir, HTTP_FILE))
            val rows = parseHttp(raw)
            require(rows.map { it.id }.distinct().size == rows.size)
            val evidence = Evidence(sourceDigest = digest(raw), http = rows.map { HttpProof(it.id, contract(it)) }.sortedBy { it.id })
            // Contains no URL, raw path, auth token or script. Even the proof hashes
            // remain in the existing verified encrypted envelope.
            File(dir, EVIDENCE_FILE).writeText(ExtendedFeatureBackup.encryptVerified(GSON.toJson(evidence),encrypt,decrypt),Charsets.UTF_8)
        } catch(e:kotlinx.coroutines.CancellationException) { throw e }
        catch(_:Exception) { throw java.io.IOException("音源身份资料生成失败，未创建新备份") }
    }

    internal fun readVerifiedHttp(dir:File,decrypt:(String)->String):List<HttpTTS> {
        val file=File(dir,HTTP_FILE)
        val evidenceFile=File(dir,EVIDENCE_FILE)
        if(!file.exists()) {
            require(!evidenceFile.exists())
            return emptyList()
        }
        val raw=readBounded(file)
        val rows=parseHttp(raw)
        if(evidenceFile.exists()) {
            val proof=requireNotNull(GSON.fromJson(decrypt(readBounded(evidenceFile,24L*1024*1024)),Evidence::class.java))
            require(proof.version==1 && proof.sourceDigest==digest(raw) &&
                proof.http==rows.map { HttpProof(it.id,contract(it)) }.sortedBy { it.id })
        }
        return rows
    }

    fun resolveHttp(db:AppDatabase,dir:File,decrypt:(String)->String):HttpMapping {
        return try {
            val rows=readVerifiedHttp(dir,decrypt)
            db.runInTransaction(java.util.concurrent.Callable {
                val locals = db.httpTTSDao.all
                val byId=locals.associateBy { it.id }
                val exact = linkedMapOf<Long,Long>()
                val targetProofs = linkedMapOf<Long,String>()
                val counts = rows.groupingBy { it.id }.eachCount()
                fun record(source:HttpTTS,target:HttpTTS) {
                    exact[source.id]=target.id
                    targetProofs[target.id]=contract(target)
                }
                // First lock only unambiguous same-ID functional matches.
                rows.forEach { source ->
                    val target=byId[source.id]
                    if(counts[source.id]==1 && target!=null &&
                        contractFields(source)==contractFields(target)) record(source,target)
                }
                // For renumbering, the remaining relation must be unique in
                // BOTH directions. Never let iteration order consume a target.
                val remainingSources=rows.filter { it.id>0 && it.id !in exact }.groupBy(::contract)
                val remainingTargets=locals.filter { it.id>0 && it.id !in targetProofs }.groupBy(::contract)
                remainingSources.forEach { (signature,sources) ->
                    val source=sources.singleOrNull() ?: return@forEach
                    val target=remainingTargets[signature]?.singleOrNull() ?: return@forEach
                    if(counts[source.id]==1 && contractFields(source)==contractFields(target)) record(source,target)
                }
                val unresolved=rows.count { it.id !in exact }
                HttpMapping(exact,unresolved,targetProofs=targetProofs)
            })
        } catch(e:kotlinx.coroutines.CancellationException) { throw e }
        catch(_:Exception) { HttpMapping(valid=false) }
    }

    /**
     * A bare basename from another device isn't proof. Permit an existing exact
     * current configuration or a canonical full path in the managed directory;
     * otherwise require the actual archived asset and byte-identical installed
     * target. No path traversal, symlink escape, remote URL or basename-only guess.
     */
    internal fun resolveLocalAsset(incoming:String,current:String?,managedRoot:File,archiveRoot:File):File? {
        return runCatching {
            if(incoming.isBlank() || incoming.contains("://") || incoming.startsWith("content:",true))
                return@runCatching null
            if(incoming.split('/','\\').any { it==".." }) return@runCatching null
            val root=managedRoot.canonicalFile
            val raw=File(incoming)
            val requested=if(raw.isAbsolute) raw else File(root,incoming)
            if(java.nio.file.Files.isSymbolicLink(requested.toPath())) return@runCatching null
            val target=requested.canonicalFile
            fun existingCurrent():File? {
                val value=current?.takeIf { it.isNotBlank() && !it.contains("://") && !it.startsWith("content:",true) } ?: return null
                val file=File(value)
                return (if(file.isAbsolute) file else File(root,value)).canonicalFile.takeIf { it.isFile }
            }
            if(target.isFile && target==existingCurrent()) return@runCatching target
            // An absolute managed path may be identical across Android devices;
            // it is not portable byte identity. Unless this was already the
            // current exact path, require archive bytes below.
            // Only direct assets in the explicitly managed archive section can
            // establish a cross-device path mapping, and installed bytes must agree.
            if(raw.name.isBlank() || raw.name=="." || raw.name==".." ||
                (!raw.isAbsolute && raw.name!=incoming) ||
                (raw.isAbsolute && raw.parentFile?.name!=root.name)) return@runCatching null
            val archive=archiveRoot.canonicalFile
            val archived=File(archive,raw.name).canonicalFile
            val installed=File(root,raw.name).canonicalFile
            if(archived.parentFile!=archive || installed.parentFile!=root ||
                !archived.isFile || !installed.isFile || archived.length()!=installed.length())
                return@runCatching null
            if(sameFileBytes(archived,installed)) installed else null
        }.getOrNull()
    }

    internal fun sameFileBytes(a:File,b:File):Boolean {
        if(!a.isFile || !b.isFile || a.length()!=b.length()) return false
        a.inputStream().buffered().use { left ->
            b.inputStream().buffered().use { right ->
                val x=ByteArray(8192); val y=ByteArray(8192)
                while(true) {
                    val n=left.read(x)
                    val m=right.read(y)
                    if(n!=m) return false
                    if(n<0) return true
                    for(i in 0 until n) if(x[i]!=y[i]) return false
                }
            }
        }
    }

    /** Explicit dependency list; only these settings are fenced, not UI/reader typography. */
    private val deferredPreferences = setOf(
        PreferKey.ttsEngine, PreferKey.ttsFollowSys, PreferKey.ttsDisabledPluginEngines, PreferKey.ttsPluginSpeakerPolicy,
        PreferKey.ttsKnownPluginEngines, PreferKey.ttsHttpCustomGroups, PreferKey.ttsHttpGroupMembership,
        PreferKey.ttsHttpProbeStates, PreferKey.ttsHttpArchivedSources, PreferKey.ttsSpeakerGroupExpandedIds,
        PreferKey.ttsVoiceSpeedCorrections, PreferKey.ttsHttpGatewayProfiles,
        PreferKey.readAloudSpeakerLoudnessStats, PreferKey.readMenuButtonLayout,
        PreferKey.aiChatSessionList, PreferKey.aiCurrentChatSessionId,
        PreferKey.aiChatCompanionList, PreferKey.aiCurrentChatCompanionId,
        PreferKey.aiReadHistoryList, PreferKey.aiChatAutoSpeakEnabled,
        PreferKey.aiReadAloudRoleEnabled, PreferKey.aiReadAloudBgmEnabled,
        PreferKey.aiReadAloudAutoCreateCharacters, PreferKey.aiReadAloudAutoCreateAvatar,
        PreferKey.autoTaskService
    )
    fun isDeferredPreference(key: String): Boolean = key in deferredPreferences

    /** Raw equality is not identity equality: "123" or a JSON member list
     * may refer to a different resource on this device. */
    fun requiresPendingPreference(key:String,value:Any?,local:Any?,mapping:HttpMapping): Boolean {
        fun noReference(v:Any?):Boolean = v == null ||
            (v is String && (v.isBlank() || v.trim() in setOf("[]","{}","null"))) ||
            (v is Set<*> && v.isEmpty())
        if(noReference(value) && noReference(local)) return false
        if(value != local) return true
        if(key == PreferKey.ttsEngine) {
            val route=value as? String ?: return value != null
            return route.isNotBlank() && mapDirectHttp(route,mapping)!=route
        }
        return when(value) {
            is String -> value.isNotBlank() && value.trim() !in setOf("[]","{}","null")
            is Set<*> -> value.isNotEmpty()
            else -> false
        }
    }

    // Only raw positive/negative numeric HTTP engine IDs with exact local proof.
    // JSON, system/plugin route and old aliases are handled in later mapping stages.
    fun mapDirectHttp(value: String?, mapping: HttpMapping): String? =
        value?.toLongOrNull()?.let { mapping.exact[it]?.toString() }

    /** Called in the same Room write transaction that commits a mapped book. */
    fun stillExactTarget(db: AppDatabase, mapped: String, mapping: HttpMapping): Boolean {
        val id = mapped.toLongOrNull() ?: return false
        val proof = mapping.targetProofs[id] ?: return false
        return db.httpTTSDao.get(id)?.let { contract(it)==proof } == true
    }
}
