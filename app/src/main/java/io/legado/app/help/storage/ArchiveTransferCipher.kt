package io.legado.app.help.storage

import cn.hutool.core.codec.Base64
import cn.hutool.crypto.symmetric.AES
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.security.MessageDigest

/**
 * Legacy-compatible inner-file cipher for a caller-authorized archive password.
 * This is NOT an authentication mechanism. For new archives, the outer authenticated GCM
 * container must be verified before using decrypted inner data. Never use this instance
 * to encrypt or decrypt this device's durable restore receipts/pending/summary queues.
 * The existing BackupAES() remains unchanged for those local stores.
 */
internal class ArchiveTransferCipher private constructor(private var aes:AES?):Closeable {
    companion object {
        fun fromPassword(password:CharArray):ArchiveTransferCipher {
            // Same valid-Unicode UTF-8 -> lowercase ASCII MD5 hex first 16 bytes as BackupAES,
            // without producing a retained String containing the user's supplied password.
            require(password.size<=4096) { "Archive password input exceeds limits" }
            val encoded=Charsets.UTF_8.newEncoder().encode(CharBuffer.wrap(password))
            val bytes=ByteArray(encoded.remaining())
            val digest=try{
                encoded.get(bytes)
                MessageDigest.getInstance("MD5").digest(bytes)
            }finally{
                bytes.fill(0)
                if(encoded.hasArray())encoded.array().fill(0)
            }
            val ascii="0123456789abcdef".toByteArray(Charsets.US_ASCII)
            val key=ByteArray(16)
            for(i in 0..7){
                val x=digest[i].toInt() and 255
                key[2*i]=ascii[x ushr 4]
                key[2*i+1]=ascii[x and 15]
            }
            digest.fill(0)
            return try{ArchiveTransferCipher(AES(key))}finally{key.fill(0)}
        }
    }

    @Synchronized fun encrypt(plain:String):String {
        val cipher=checkNotNull(aes) { "Archive cipher closed" }
        return try{cipher.encryptBase64(plain)}
        catch(_:Exception){throw IOException("Archive inner encryption failed")}
    }

    @Synchronized fun decrypt(encoded:String):String {
        val cipher=checkNotNull(aes) { "Archive cipher closed" }
        try{
            // The new writer always emits canonical Hutool Base64; do not guess hex,
            // plaintext, another password, or another encoding on malformed ciphertext.
            require(encoded.isNotEmpty() && encoded.length%4==0)
            val data=Base64.decode(encoded)
            try{
                require(data.isNotEmpty() && data.size%16==0 && Base64.encode(data)==encoded)
                val plain=cipher.decrypt(data)
                return try{
                    Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(plain)).toString()
                }finally{plain.fill(0)}
            }finally{data.fill(0)}
        }catch(_:Exception){throw IOException("Archive inner decryption failed")}
    }

    @Synchronized override fun close() {
        // Drop the library key reference. Java/JCA/Hutool internal key copies cannot be
        // guaranteed to be zeroed. The caller retains ownership of its supplied CharArray.
        aes=null
    }
}
