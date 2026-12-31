package io.legado.app.help.readaloud.plugin.file.android

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import com.google.gson.stream.JsonWriter
import io.legado.app.help.readaloud.plugin.file.BlobMissingException
import io.legado.app.help.readaloud.plugin.file.ConfirmedCorruptionException
import io.legado.app.help.readaloud.plugin.file.DefaultFileTtsStoragePort
import io.legado.app.help.readaloud.plugin.file.FileTtsIdentity
import io.legado.app.help.readaloud.plugin.file.FileTtsPluginException
import io.legado.app.help.readaloud.plugin.file.FileTtsSecretStore
import io.legado.app.help.readaloud.plugin.file.FileTtsStoragePort
import io.legado.app.help.readaloud.plugin.file.StrictJsonParser
import io.legado.app.help.readaloud.plugin.file.StrictJsonValue
import io.legado.app.help.readaloud.plugin.file.TransientReadException
import io.legado.app.help.readaloud.plugin.file.freezeMap
import io.legado.app.help.readaloud.plugin.file.freezeSet
import java.io.File
import java.io.StringWriter
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.GeneralSecurityException
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Replaceable key source for [EncryptedFileTtsSecretStore].
 *
 * Production uses [AndroidKeystoreSecretKeyProvider] backed by Android Keystore with its own
 * dedicated alias. JVM tests supply an independent in-memory AES-256 [SecretKey] so real
 * AES/GCM/NoPadding encryption, IV generation, AAD binding, truncation, and invalidation paths
 * are exercised end-to-end without plaintext fallback.
 */
interface FileTtsSecretKeyProvider {
    fun getKey(createIfMissing: Boolean): SecretKey
    fun recreateKeyAfterInvalidation(): SecretKey
}

/**
 * Android Keystore AES-256 GCM key provider dedicated exclusively to declarative file TTS secrets.
 * Deliberately uses its own alias and never touches backup or relay keystores.
 */
class AndroidKeystoreSecretKeyProvider(
    private val alias: String = DEFAULT_KEY_ALIAS
) : FileTtsSecretKeyProvider {

    private val lock = Any()

    override fun getKey(createIfMissing: Boolean): SecretKey = synchronized(lock) {
        val store = try {
            KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        } catch (_: Throwable) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_KEY_UNAVAILABLE,
                "Android Keystore 暂不可用",
                retryable = true
            )
        }
        val existing = try {
            store.getKey(alias, null)
        } catch (_: KeyPermanentlyInvalidatedException) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_KEY_INVALIDATED,
                "凭据加密密钥已永久失效，需重新配置凭据"
            )
        } catch (_: UnrecoverableKeyException) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_KEY_UNAVAILABLE,
                "读取凭据加密密钥暂时失败",
                retryable = true
            )
        } catch (_: Throwable) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_KEY_UNAVAILABLE,
                "读取凭据加密密钥失败",
                retryable = true
            )
        }
        if (existing is SecretKey) {
            return existing
        }
        if (!createIfMissing || existing != null) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_KEY_UNAVAILABLE,
                "凭据加密密钥缺失，拒绝在读取路径自动创建新密钥"
            )
        }
        generateKey()
    }

    override fun recreateKeyAfterInvalidation(): SecretKey = synchronized(lock) {
        try {
            val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (store.containsAlias(alias)) {
                store.deleteEntry(alias)
            }
        } catch (_: Throwable) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_KEY_UNAVAILABLE,
                "重置失效凭据密钥失败",
                retryable = true
            )
        }
        generateKey()
    }

    private fun generateKey(): SecretKey = try {
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setKeySize(KEY_SIZE_BITS)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build()
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
            init(spec)
            generateKey()
        }
    } catch (_: Throwable) {
        throw FileTtsAdapterException(
            FileTtsAdapterErrorCode.SECRET_KEY_UNAVAILABLE,
            "生成凭据加密密钥失败",
            retryable = true
        )
    }

    companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val DEFAULT_KEY_ALIAS = "legado_file_tts_secrets_v1_aes_gcm"
        private const val KEY_SIZE_BITS = 256
    }
}

class FileTtsSecretStoreLimits(
    val maxSlotPlaintextBytes: Int = DEFAULT_MAX_SLOT_PLAINTEXT_BYTES,
    val maxSlotEncryptedBytes: Int = DEFAULT_MAX_SLOT_ENCRYPTED_BYTES,
    val maxKeysPerSlot: Int = DEFAULT_MAX_KEYS_PER_SLOT,
    val maxTotalSlots: Int = DEFAULT_MAX_TOTAL_SLOTS,
    val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES
) {
    init {
        require(maxSlotPlaintextBytes > 0) { "maxSlotPlaintextBytes must be positive" }
        require(maxSlotEncryptedBytes >= maxSlotPlaintextBytes + 64) {
            "maxSlotEncryptedBytes must accommodate envelope overhead"
        }
        require(maxKeysPerSlot > 0) { "maxKeysPerSlot must be positive" }
        require(maxTotalSlots > 0) { "maxTotalSlots must be positive" }
        require(maxTotalBytes > 0L) { "maxTotalBytes must be positive" }
    }

    companion object {
        const val DEFAULT_MAX_SLOT_PLAINTEXT_BYTES = 32 * 1024
        const val DEFAULT_MAX_SLOT_ENCRYPTED_BYTES = 64 * 1024
        const val DEFAULT_MAX_KEYS_PER_SLOT = 32
        const val DEFAULT_MAX_TOTAL_SLOTS = 256
        const val DEFAULT_MAX_TOTAL_BYTES = 4L * 1024 * 1024
    }
}

/**
 * Encrypted, write-once, atomic file-backed implementation of [FileTtsSecretStore].
 *
 * Security invariants:
 * - Strict mapping from `auth-<uuid>/slot-<uuid>` to flat `slot__<authUuid>__<slotUuid>.enc`.
 * - Platform-generated 12-byte GCM IV per write; `AES/GCM/NoPadding` with 128-bit auth tag.
 * - AAD binds envelope format version and full `slotRef`, rejecting cross-slot swaps.
 * - Reads never create a key, never return an empty map on missing/corrupted/unavailable state,
 *   and never delete existing slots.
 * - Writes enforce quotas, reject overwrite, and atomically commit under `writeLock`.
 * - Plaintext byte arrays are wiped in `finally`.
 */
class EncryptedFileTtsSecretStore internal constructor(
    private val secretsDir: File,
    private val keyProvider: FileTtsSecretKeyProvider,
    private val storage: FileTtsStoragePort = DefaultFileTtsStoragePort(),
    private val limits: FileTtsSecretStoreLimits = FileTtsSecretStoreLimits(),
    private val isMainThread: () -> Boolean = { false },
    private val writerGate: FileTtsWriterGate? = null
) : FileTtsSecretStore {

    constructor(
        secretsDir: File,
        keyProvider: FileTtsSecretKeyProvider,
        storage: FileTtsStoragePort = DefaultFileTtsStoragePort(),
        limits: FileTtsSecretStoreLimits = FileTtsSecretStoreLimits(),
        isMainThread: () -> Boolean = { false }
    ) : this(secretsDir, keyProvider, storage, limits, isMainThread, writerGate = null)

    private val writeLock = Any()
    private val keyRecoveryLock = Any()
    private val keyGeneration = AtomicLong(1L)
    @Volatile private var closed = false

    init {
        storage.ensureDir(secretsDir)
    }

    internal fun close() {
        closed = true
    }

    fun currentKeyGeneration(): Long = keyGeneration.get()

    private fun ensureOpen() {
        if (closed) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.CLOSED,
                "凭据存储已关闭"
            )
        }
    }

    private inline fun <T> withWriteFence(operation: String, block: () -> T): T {
        ensureOpen()
        val gate = writerGate
        return if (gate != null) {
            gate.withWriteGuard(operation) {
                ensureOpen()
                block()
            }
        } else {
            block()
        }
    }

    override fun readSlot(slotRef: String): Map<String, String> {
        FileTtsSanitizer.requireOffMainThread(isMainThread, "读取凭据槽")
        val normalized = parseAndValidateSlotRef(slotRef)
        val file = slotFileFor(normalized)
        val envelope = try {
            storage.readBytes(file, limits.maxSlotEncryptedBytes)
        } catch (_: BlobMissingException) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_SLOT_MISSING,
                "凭据槽不存在，需重新配置凭据"
            )
        } catch (_: ConfirmedCorruptionException) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_CIPHERTEXT_CORRUPTED,
                "凭据密文损坏或超出长度上限，需重新配置凭据"
            )
        } catch (_: TransientReadException) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_KEY_UNAVAILABLE,
                "读取凭据文件发生暂时 I/O 错误",
                retryable = true
            )
        } catch (_: Throwable) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_KEY_UNAVAILABLE,
                "读取凭据文件失败",
                retryable = true
            )
        }

        if (envelope.size < MIN_ENVELOPE_BYTES) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_CIPHERTEXT_CORRUPTED,
                "凭据密文被截断或格式非法，需重新配置凭据"
            )
        }
        if (!hasMagicHeader(envelope)) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_CIPHERTEXT_CORRUPTED,
                "凭据密文标识非法，需重新配置凭据"
            )
        }
        val version = envelope[MAGIC_BYTES.size].toInt() and 0xFF
        val ivLen = envelope[MAGIC_BYTES.size + 1].toInt() and 0xFF
        if (version != FORMAT_VERSION.toInt() || ivLen != GCM_IV_BYTES) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_CIPHERTEXT_CORRUPTED,
                "不支持的凭据密文版本或 IV 长度"
            )
        }
        val ivOffset = MAGIC_BYTES.size + 2
        val cipherOffset = ivOffset + ivLen
        if (envelope.size <= cipherOffset + GCM_TAG_BYTES) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_CIPHERTEXT_CORRUPTED,
                "凭据密文载荷不完整，需重新配置凭据"
            )
        }

        val iv = envelope.copyOfRange(ivOffset, cipherOffset)
        val key = keyProvider.getKey(createIfMissing = false)
        val plaintext = decryptBytes(key, iv, envelope, cipherOffset, normalized.canonicalRef)
        return try {
            val json = decodeStrictUtf8(plaintext)
            parseAndValidatePayload(json, normalized.canonicalRef)
        } finally {
            plaintext.fill(0)
            iv.fill(0)
        }
    }

    override fun writeSlot(slotRef: String, secrets: Map<String, String>) {
        FileTtsSanitizer.requireOffMainThread(isMainThread, "写入凭据槽")
        withWriteFence("写入凭据槽") {
            val normalized = parseAndValidateSlotRef(slotRef)
            if (secrets.size > limits.maxKeysPerSlot) {
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.SECRET_QUOTA_EXCEEDED,
                    "单个凭据槽键数量超过上限 (${limits.maxKeysPerSlot})"
                )
            }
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

            val plaintext = serializePayload(normalized.canonicalRef, sanitized).toByteArray(Charsets.UTF_8)
            if (plaintext.size > limits.maxSlotPlaintextBytes) {
                plaintext.fill(0)
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.SECRET_QUOTA_EXCEEDED,
                    "单个凭据槽大小超过上限 (${limits.maxSlotPlaintextBytes} bytes)"
                )
            }

            val envelope = try {
                val key = keyProvider.getKey(createIfMissing = true)
                encryptBytes(key, plaintext, normalized.canonicalRef)
            } finally {
                plaintext.fill(0)
            }
            if (envelope.size > limits.maxSlotEncryptedBytes) {
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.SECRET_QUOTA_EXCEEDED,
                    "加密后凭据槽超过上限 (${limits.maxSlotEncryptedBytes} bytes)"
                )
            }
            val envelopeSha = FileTtsIdentity.sha256Hex(envelope)

            synchronized(writeLock) {
                ensureOpen()
                storage.ensureDir(secretsDir)
                val target = slotFileFor(normalized)
                if (target.exists()) {
                    throw FileTtsAdapterException(
                        FileTtsAdapterErrorCode.SECRET_SLOT_ALREADY_EXISTS,
                        "凭据槽已存在，禁止覆盖不可变凭据槽"
                    )
                }
                val ownedFiles = listOwnedFilesInternal()
                if (ownedFiles.size + 1 > limits.maxTotalSlots) {
                    throw FileTtsAdapterException(
                        FileTtsAdapterErrorCode.SECRET_QUOTA_EXCEEDED,
                        "凭据槽总数达到上限 (${limits.maxTotalSlots})"
                    )
                }
                val existingBytes = ownedFiles.sumOf { if (it.isFile) it.length() else 0L }
                // Reserve steady size + temp write peak.
                if (existingBytes + envelope.size.toLong() * 2L > limits.maxTotalBytes) {
                    throw FileTtsAdapterException(
                        FileTtsAdapterErrorCode.SECRET_QUOTA_EXCEEDED,
                        "凭据存储总容量超过上限 (${limits.maxTotalBytes} bytes)"
                    )
                }
                storage.writeAtomic(target, envelope, envelopeSha)
            }
        }
    }

    override fun deleteSlot(slotRef: String) {
        FileTtsSanitizer.requireOffMainThread(isMainThread, "删除凭据槽")
        val trimmed = slotRef.trim()
        if (trimmed.isEmpty()) return
        val normalized = parseSlotRefOrNull(trimmed) ?: return
        withWriteFence("删除凭据槽") {
            synchronized(writeLock) {
                ensureOpen()
                storage.deleteIfExists(slotFileFor(normalized))
            }
        }
    }

    override fun listSlotRefs(): Set<String> {
        FileTtsSanitizer.requireOffMainThread(isMainThread, "枚举凭据槽")
        val ownedFiles = listOwnedFilesInternal()
        val result = LinkedHashSet<String>(ownedFiles.size)
        for (file in ownedFiles) {
            val ref = decodeFileNameToSlotRef(file.name)
            if (ref != null) {
                result.add(ref)
            }
        }
        return freezeSet(result)
    }

    /**
     * Checks live shared-key usability without creating a new key.
     * Returns `true` ONLY when the platform explicitly reports permanent key invalidation.
     * Throws [FileTtsAdapterErrorCode.SECRET_KEY_UNAVAILABLE] on transient unavailability.
     */
    fun probeKeyInvalidated(): Boolean {
        FileTtsSanitizer.requireOffMainThread(isMainThread, "检查凭据密钥状态")
        ensureOpen()
        val key = try {
            keyProvider.getKey(createIfMissing = false)
        } catch (e: FileTtsAdapterException) {
            if (e.errorCode == FileTtsAdapterErrorCode.SECRET_KEY_INVALIDATED) return true
            throw e
        }
        return try {
            Cipher.getInstance(CIPHER_TRANSFORMATION).init(Cipher.ENCRYPT_MODE, key)
            false
        } catch (_: KeyPermanentlyInvalidatedException) {
            true
        } catch (_: InvalidKeyException) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_KEY_UNAVAILABLE,
                "凭据加密密钥暂时不可用",
                retryable = true
            )
        } catch (_: GeneralSecurityException) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_KEY_UNAVAILABLE,
                "检查凭据加密密钥失败",
                retryable = true
            )
        }
    }

    /**
     * Serialized, generation-checked recovery entry for G4 after [FileTtsAdapterErrorCode.SECRET_KEY_INVALIDATED].
     * Rejects stale tokens and refuses to destroy a currently healthy shared key.
     */
    fun resetInvalidatedKey(token: FileTtsKeyResetToken) {
        FileTtsSanitizer.requireOffMainThread(isMainThread, "重置失效凭据密钥")
        withWriteFence("重置失效凭据密钥") {
            synchronized(keyRecoveryLock) {
                synchronized(writeLock) {
                    ensureOpen()
                    if (token.keyGeneration != keyGeneration.get()) {
                        throw FileTtsAdapterException(
                            FileTtsAdapterErrorCode.STALE_KEY_RESET,
                            "过时的密钥重置令牌，共享密钥已变更或已恢复"
                        )
                    }
                    val invalidated = probeKeyInvalidated()
                    if (!invalidated) {
                        throw FileTtsAdapterException(
                            FileTtsAdapterErrorCode.KEY_NOT_INVALIDATED,
                            "当前共享凭据密钥处于健康状态，拒绝重置"
                        )
                    }
                    keyProvider.recreateKeyAfterInvalidation()
                    keyGeneration.incrementAndGet()
                }
            }
        }
    }

    private fun encryptBytes(key: SecretKey, plaintext: ByteArray, canonicalRef: String): ByteArray {
        val cipher = try {
            Cipher.getInstance(CIPHER_TRANSFORMATION).apply {
                init(Cipher.ENCRYPT_MODE, key)
                updateAAD(buildAad(canonicalRef))
            }
        } catch (_: KeyPermanentlyInvalidatedException) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_KEY_INVALIDATED,
                "凭据加密密钥已永久失效，需重置密钥并重新配置凭据"
            )
        } catch (_: InvalidKeyException) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_KEY_UNAVAILABLE,
                "凭据加密密钥不可用",
                retryable = false
            )
        } catch (_: GeneralSecurityException) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_KEY_UNAVAILABLE,
                "初始化凭据加密失败"
            )
        }
        val iv = cipher.iv
        if (iv == null || iv.size != GCM_IV_BYTES) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_KEY_UNAVAILABLE,
                "平台生成的 GCM IV 长度非法"
            )
        }
        val cipherBytes = try {
            cipher.doFinal(plaintext)
        } catch (_: GeneralSecurityException) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_KEY_UNAVAILABLE,
                "凭据加密执行失败"
            )
        }
        val envelope = ByteArray(MAGIC_BYTES.size + 2 + iv.size + cipherBytes.size)
        System.arraycopy(MAGIC_BYTES, 0, envelope, 0, MAGIC_BYTES.size)
        envelope[MAGIC_BYTES.size] = FORMAT_VERSION
        envelope[MAGIC_BYTES.size + 1] = iv.size.toByte()
        System.arraycopy(iv, 0, envelope, MAGIC_BYTES.size + 2, iv.size)
        System.arraycopy(cipherBytes, 0, envelope, MAGIC_BYTES.size + 2 + iv.size, cipherBytes.size)
        return envelope
    }

    private fun decryptBytes(
        key: SecretKey,
        iv: ByteArray,
        envelope: ByteArray,
        cipherOffset: Int,
        canonicalRef: String
    ): ByteArray {
        val cipherLen = envelope.size - cipherOffset
        return try {
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(buildAad(canonicalRef))
            cipher.doFinal(envelope, cipherOffset, cipherLen)
        } catch (_: KeyPermanentlyInvalidatedException) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_KEY_INVALIDATED,
                "凭据加密密钥已永久失效，需重新配置凭据"
            )
        } catch (_: InvalidKeyException) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_KEY_UNAVAILABLE,
                "凭据解密密钥暂时不可用，需稍后重试或检查密钥状态",
                retryable = true
            )
        } catch (_: AEADBadTagException) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_CIPHERTEXT_CORRUPTED,
                "凭据密文认证校验失败（可能已损坏或槽位不匹配）"
            )
        } catch (_: GeneralSecurityException) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_CIPHERTEXT_CORRUPTED,
                "凭据解密失败，需重新配置凭据"
            )
        }
    }

    private fun serializePayload(canonicalRef: String, secrets: Map<String, String>): String {
        val sw = StringWriter()
        JsonWriter(sw).use { w ->
            w.beginObject()
            w.name("formatVersion").value(FORMAT_VERSION.toLong())
            w.name("slotRef").value(canonicalRef)
            w.name("secrets").beginObject()
            for ((k, v) in secrets) {
                w.name(k).value(v)
            }
            w.endObject()
            w.endObject()
        }
        return sw.toString()
    }

    private fun parseAndValidatePayload(json: String, expectedSlotRef: String): Map<String, String> {
        val root = try {
            StrictJsonParser.parse(json) as? StrictJsonValue.ObjectValue
        } catch (_: Throwable) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_CIPHERTEXT_CORRUPTED,
                "凭据载荷格式非法"
            )
        } ?: throw FileTtsAdapterException(
            FileTtsAdapterErrorCode.SECRET_CIPHERTEXT_CORRUPTED,
            "凭据载荷顶层必须为对象"
        )
        val versionRaw = (root.entries["formatVersion"] as? StrictJsonValue.NumberValue)?.raw
        if (versionRaw != FORMAT_VERSION.toString()) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_CIPHERTEXT_CORRUPTED,
                "凭据载荷版本不匹配"
            )
        }
        val embeddedRef = (root.entries["slotRef"] as? StrictJsonValue.StringValue)?.value
        if (embeddedRef != expectedSlotRef) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_CIPHERTEXT_CORRUPTED,
                "凭据载荷槽身份不匹配"
            )
        }
        val secretsObj = root.entries["secrets"] as? StrictJsonValue.ObjectValue
            ?: throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_CIPHERTEXT_CORRUPTED,
                "凭据载荷缺少 secrets 对象"
            )
        if (secretsObj.entries.size > limits.maxKeysPerSlot) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_CIPHERTEXT_CORRUPTED,
                "凭据载荷键数量异常"
            )
        }
        val result = LinkedHashMap<String, String>(secretsObj.entries.size)
        for ((k, v) in secretsObj.entries) {
            val str = (v as? StrictJsonValue.StringValue)?.value
                ?: throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.SECRET_CIPHERTEXT_CORRUPTED,
                    "凭据载荷存在非字符串值"
                )
            if (k.isBlank() || str.isBlank()) {
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.SECRET_CIPHERTEXT_CORRUPTED,
                    "凭据载荷存在空键或空值"
                )
            }
            result[k] = str
        }
        return freezeMap(result)
    }

    private fun listOwnedFilesInternal(): List<File> =
        storage.listFiles(secretsDir).filter { it.isFile && FILENAME_REGEX.matches(it.name) }

    private fun slotFileFor(parsed: ParsedSlotRef): File =
        File(secretsDir, "slot__${parsed.authUuid}__${parsed.slotUuid}.enc")

    private fun buildAad(canonicalRef: String): ByteArray =
        "legado-tts-secret-v$FORMAT_VERSION\n$canonicalRef".toByteArray(Charsets.UTF_8)

    private fun hasMagicHeader(bytes: ByteArray): Boolean {
        for (i in MAGIC_BYTES.indices) {
            if (bytes[i] != MAGIC_BYTES[i]) return false
        }
        return true
    }

    private fun decodeStrictUtf8(bytes: ByteArray): String {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.SECRET_CIPHERTEXT_CORRUPTED,
                "凭据载荷不是有效 UTF-8 编码"
            )
        }
    }

    private fun parseAndValidateSlotRef(raw: String): ParsedSlotRef =
        parseSlotRefOrNull(raw.trim())
            ?: throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.INVALID_SLOT_REF,
                "凭据槽引用格式非法"
            )

    private fun parseSlotRefOrNull(trimmed: String): ParsedSlotRef? {
        val match = SLOT_REF_REGEX.matchEntire(trimmed) ?: return null
        val authUuid = match.groupValues[1]
        val slotUuid = match.groupValues[2]
        return ParsedSlotRef(authUuid, slotUuid, "auth-$authUuid/slot-$slotUuid")
    }

    private fun decodeFileNameToSlotRef(fileName: String): String? {
        val match = FILENAME_REGEX.matchEntire(fileName) ?: return null
        return "auth-${match.groupValues[1]}/slot-${match.groupValues[2]}"
    }

    override fun toString(): String = "EncryptedFileTtsSecretStore(version=$FORMAT_VERSION)"

    private data class ParsedSlotRef(
        val authUuid: String,
        val slotUuid: String,
        val canonicalRef: String
    )

    companion object {
        private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
        private val MAGIC_BYTES = byteArrayOf('L'.code.toByte(), 'T'.code.toByte(), 'T'.code.toByte(), 'S'.code.toByte())
        private const val FORMAT_VERSION: Byte = 1
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
        private const val GCM_TAG_BYTES = 16
        private const val MIN_ENVELOPE_BYTES = 4 + 1 + 1 + GCM_IV_BYTES + GCM_TAG_BYTES + 1

        private const val UUID_PATTERN = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
        private val SLOT_REF_REGEX = Regex("^auth-($UUID_PATTERN)/slot-($UUID_PATTERN)$")
        private val FILENAME_REGEX = Regex("^slot__($UUID_PATTERN)__($UUID_PATTERN)\\.enc$")
    }
}
