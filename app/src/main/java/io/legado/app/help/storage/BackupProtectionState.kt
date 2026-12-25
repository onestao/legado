package io.legado.app.help.storage

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import io.legado.app.help.config.LocalConfig
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Local-only new backup settings. Explicit setters are for the actual settings UI; there is no
 * implicit reuse of LocalConfig.password. Automatic backup is paused until explicitly configured.
 * The dedicated encrypted secret preferences are excluded from Android cloud/device-transfer.
 */
internal object BackupProtectionState {
    internal const val PREFS="legado_backup_protection"
    private const val ALIAS="legado.backup.password.v1"
    private const val BLOB="password_v1"
    private const val MODE="automatic_mode"
    private const val LAST_BASIC="last_basic_backup"
    private const val VERSION:Byte=1
    private val aad=ALIAS.toByteArray(Charsets.US_ASCII)
    private val lock=Any()
    private var persistenceUncertain=false
    enum class AutomaticMode { PAUSED, FULL, BASIC_ONLY }
    private fun prefs(context:Context):SharedPreferences=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
    fun automaticMode(context:Context):AutomaticMode=synchronized(lock){
        if(persistenceUncertain)return@synchronized AutomaticMode.PAUSED
        val raw=try{prefs(context).getString(MODE,null)}catch(_:Exception){null}
        AutomaticMode.entries.firstOrNull{it.name==raw}?:AutomaticMode.PAUSED
    }

    fun configureNewPassword(context:Context,password:CharArray,confirmation:CharArray)=synchronized(lock){
        val snapshot=password.copyOf()
        val confirmed=confirmation.copyOf()
        try{
            if(!BackupProtection.eligible(snapshot)||!snapshot.contentEquals(confirmed))throw BackupProtectionRequired()
            persist(context,snapshot)
        }finally{snapshot.fill('\u0000');confirmed.fill('\u0000')}
    }
    fun configureReuseExistingPassword(context:Context,explicitlyConfirmed:Boolean)=synchronized(lock){
        if(!explicitlyConfirmed)throw BackupProtectionRequired()
        val password=LocalConfig.password?.toCharArray()?:throw BackupProtectionRequired()
        try{
            if(!BackupProtection.eligible(password))throw BackupProtectionRequired()
            persist(context,password)
        }finally{password.fill('\u0000')}
    }
    fun chooseAutomaticBasic(context:Context,explicitlyConfirmed:Boolean)=synchronized(lock){
        require(explicitlyConfirmed) {"基础设置备份需要明确选择"}
        persistenceUncertain=true
        check(prefs(context).edit().putString(MODE,AutomaticMode.BASIC_ONLY.name).commit()) {"备份设置保存失败"}
        persistenceUncertain=false
    }
    fun pauseAutomatic(context:Context)=synchronized(lock){
        persistenceUncertain=true
        check(prefs(context).edit().putString(MODE,AutomaticMode.PAUSED.name).commit()) {"备份设置保存失败"}
        persistenceUncertain=false
    }
    fun lastBasicBackup(context:Context):Long=synchronized(lock){
        prefs(context).getLong(LAST_BASIC,0)
    }
    fun markBasicBackup(context:Context,time:Long)=synchronized(lock){
        check(prefs(context).edit().putLong(LAST_BASIC,time).commit()) {"基础备份时间保存失败"}
    }

    // Existing generic manual backup callers are never silently downgraded to basic.
    fun configuredFull(context:Context):BackupProtection.Full=synchronized(lock){
        if(automaticMode(context)!=AutomaticMode.FULL)throw BackupProtectionRequired()
        val encoded=try{prefs(context).getString(BLOB,null)}catch(_:Exception){null}
            ?:throw BackupProtectionRequired()
        val password=try{decrypt(encoded)}catch(_:Exception){throw BackupProtectionRequired()}
        try{BackupProtection.Full.authorized(password)}finally{password.fill('\u0000')}
    }

    fun automaticProtection(context:Context,mode:AutomaticMode):BackupProtection=synchronized(lock) {
        // Reject a stale mode decision. The user may change it while the job waited.
        if(automaticMode(context)!=mode)throw BackupProtectionRequired()
        when(mode){
            AutomaticMode.PAUSED->throw BackupProtectionRequired()
            AutomaticMode.FULL->configuredFull(context)
            AutomaticMode.BASIC_ONLY->BackupProtection.BasicExplicit
        }
    }

    private fun key(create:Boolean):SecretKey {
        val store=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        val existing=store.getKey(ALIAS,null)
        if(existing is SecretKey)return existing
        check(create && existing==null) {"Backup password key unavailable"}
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build())
            generateKey()
        }
    }
    private fun persist(context:Context,password:CharArray) {
        try{
            val encoded=Charsets.UTF_8.newEncoder().encode(CharBuffer.wrap(password))
            val bytes=ByteArray(encoded.remaining())
            val blob=try{
                encoded.get(bytes)
                val cipher=Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE,key(create=true))
                cipher.updateAAD(aad)
                val iv=checkNotNull(cipher.iv);require(iv.size==12)
                byteArrayOf(VERSION)+iv+cipher.doFinal(bytes)
            }finally{bytes.fill(0);if(encoded.hasArray())encoded.array().fill(0)}
            val sealed=Base64.encodeToString(blob,Base64.NO_WRAP)
            blob.fill(0)
            val verified=decrypt(sealed)
            try{require(verified.contentEquals(password))}finally{verified.fill('\u0000')}
            // Publish only after actual key use + readback. No plaintext/default SP or LocalConfig writes.
            persistenceUncertain=true
            check(prefs(context).edit().putString(BLOB,sealed).putString(MODE,AutomaticMode.FULL.name).commit())
            check(prefs(context).getString(BLOB,null)==sealed)
            persistenceUncertain=false
        }catch(_:Exception){throw BackupProtectionRequired()}
    }
    private fun decrypt(encoded:String):CharArray {
        require(encoded.length in 40..32768)
        val blob=Base64.decode(encoded,Base64.NO_WRAP)
        require(blob.size>29&&blob[0]==VERSION&&Base64.encodeToString(blob,Base64.NO_WRAP)==encoded)
        val decoded=try{
            val cipher=Cipher.getInstance("AES/GCM/NoPadding")
            // Missing/invalid key must fail closed during automatic use, not regenerate.
            cipher.init(Cipher.DECRYPT_MODE,key(create=false),GCMParameterSpec(128,blob.copyOfRange(1,13)))
            cipher.updateAAD(aad)
            cipher.doFinal(blob,13,blob.size-13)
        }finally{blob.fill(0)}
        try{
            val chars=Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(decoded))
            val password=CharArray(chars.remaining())
            try{chars.get(password);return password}finally{if(chars.hasArray())chars.array().fill('\u0000')}
        }finally{decoded.fill(0)}
    }
}
