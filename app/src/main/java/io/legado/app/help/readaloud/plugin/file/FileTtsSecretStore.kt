package io.legado.app.help.readaloud.plugin.file

/**
 * Host-injected credential boundary for declarative file TTS plugins.
 *
 * Credentials are stored in immutable, write-once slots addressed by opaque non-secret `slotRef`
 * identifiers referenced from the committed plugin index. Re-authorizations and reinstalls allocate
 * fresh empty slots so old credentials can never be reused under a new authorization.
 *
 * Secret values must never be written into plugin indexes, ledgers, copied packages, logs, error
 * messages, or cache keys. Production Android storage adapters belong to G3B.
 */
interface FileTtsSecretStore {
    fun readSlot(slotRef: String): Map<String, String>
    fun writeSlot(slotRef: String, secrets: Map<String, String>)
    fun deleteSlot(slotRef: String)
    fun listSlotRefs(): Set<String>
}

/**
 * Thread-safe in-memory fake implementation of [FileTtsSecretStore] for JVM verification.
 * Enforces write-once immutability per slot and never reveals secret values in [toString].
 */
class InMemoryFileTtsSecretStore : FileTtsSecretStore {
    private val lock = Any()
    private val slots = LinkedHashMap<String, Map<String, String>>()

    override fun readSlot(slotRef: String): Map<String, String> {
        val ref = validateSlotRef(slotRef)
        return synchronized(lock) {
            slots[ref] ?: emptyMap()
        }
    }

    override fun writeSlot(slotRef: String, secrets: Map<String, String>) {
        val ref = validateSlotRef(slotRef)
        val sanitized = LinkedHashMap<String, String>(secrets.size)
        for ((k, v) in secrets) {
            val trimmedKey = k.trim()
            if (trimmedKey.isEmpty()) {
                throw FileTtsPluginException("凭据配置键不能为空")
            }
            if (v.isBlank()) {
                throw FileTtsPluginException("凭据配置值不能为空白")
            }
            sanitized[trimmedKey] = v
        }
        val frozen = freezeMap(sanitized)
        synchronized(lock) {
            if (slots.containsKey(ref)) {
                throw FileTtsPluginException("凭据槽 '$ref' 已存在，禁止覆盖不可变凭据槽")
            }
            slots[ref] = frozen
        }
    }

    override fun deleteSlot(slotRef: String) {
        val ref = slotRef.trim()
        if (ref.isEmpty()) return
        synchronized(lock) {
            slots.remove(ref)
        }
    }

    override fun listSlotRefs(): Set<String> = synchronized(lock) {
        freezeSet(slots.keys)
    }

    private fun validateSlotRef(slotRef: String): String {
        val ref = slotRef.trim()
        if (ref.isEmpty()) {
            throw FileTtsPluginException("凭据槽引用不能为空")
        }
        return ref
    }

    override fun toString(): String = synchronized(lock) {
        "InMemoryFileTtsSecretStore(slotCount=${slots.size}, keyCount=${slots.values.sumOf { it.size }})"
    }
}
