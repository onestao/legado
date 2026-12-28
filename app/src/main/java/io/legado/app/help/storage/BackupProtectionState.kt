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
    private const val SELECTED="automatic_preferred_mode"
    private const val LAST_BASIC="last_basic_backup"
    private const val VERSION:Byte=1
    private val aad=ALIAS.toByteArray(Charsets.US_ASCII)
    // Mode/credential edits also revoke pending account publications. Use
    // the same local-only writer monitor; only small settings/Keystore work.
    private val lock=BackupConfigurationOwner.lock
    private var persistenceUncertain=false
    enum class AutomaticMode { PAUSED, FULL, BASIC_ONLY }
    // In-process scheduled jobs live only as coroutines; an explicit change
    // invalidates pending tickets even when the same mode is later restored.
    private var automaticGeneration=0L
    internal data class AutomaticTicket(val mode:AutomaticMode,val generation:Long)
    fun automaticTicket(context:Context):AutomaticTicket=synchronized(lock){
        AutomaticTicket(automaticMode(context),automaticGeneration)
    }
    fun isCurrent(context:Context,ticket:AutomaticTicket):Boolean=synchronized(lock){
        automaticTicket(context)==ticket
    }
    fun <T> withCurrentTicket(context:Context,ticket:AutomaticTicket,block:()->T):T=synchronized(lock){
        check(isCurrent(context,ticket)) {"自动备份设置已变化，请重新开始"}
        block()
    }
    private fun prefs(context:Context):SharedPreferences=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
    fun automaticMode(context:Context):AutomaticMode=synchronized(lock){
        if(persistenceUncertain)return@synchronized AutomaticMode.PAUSED
        val raw=try{prefs(context).getString(MODE,null)}catch(_:Exception){null}
        AutomaticMode.entries.firstOrNull{it.name==raw}?:AutomaticMode.PAUSED
    }

    /** Active mode is authoritative for old installations. Paused selection never enables a job. */
    fun preferredAutomaticMode(context:Context):AutomaticMode=synchronized(lock) {
        val active=automaticMode(context)
        if(active!=AutomaticMode.PAUSED)return@synchronized active
        val selected=try{prefs(context).getString(SELECTED,null)}catch(_:Exception){null}
        AutomaticMode.entries.firstOrNull{it!=AutomaticMode.PAUSED&&it.name==selected}
            ?: if(try{prefs(context).contains(BLOB)}catch(_:Exception){false})AutomaticMode.FULL
            else AutomaticMode.BASIC_ONLY
    }

    fun selectPausedMode(context:Context,mode:AutomaticMode)=synchronized(lock) {
        require(mode!=AutomaticMode.PAUSED)
        check(automaticMode(context)==AutomaticMode.PAUSED)
        automaticGeneration++
        persistenceUncertain=true
        check(prefs(context).edit().putString(MODE,AutomaticMode.PAUSED.name)
            .putString(SELECTED,mode.name).commit()) {"备份设置保存失败"}
        persistenceUncertain=false
    }

    /** A stored credential is only considered ready after actual Keystore verification.
     * This is called on IO; never expose or log decrypted material. */
    fun fullCredentialReady(context:Context):Boolean=synchronized(lock) {
        if(persistenceUncertain)return@synchronized false
        try{storedFull(context).use{};true}catch(_:Exception){false}
    }

    fun resumeAutomaticFull(context:Context,explicitlyConfirmed:Boolean)=synchronized(lock) {
        require(explicitlyConfirmed) {"完整备份需要明确启用"}
        storedFull(context).use{}
        automaticGeneration++
        persistenceUncertain=true
        check(prefs(context).edit().putString(MODE,AutomaticMode.FULL.name)
            .putString(SELECTED,AutomaticMode.FULL.name).commit()) {"备份设置保存失败"}
        persistenceUncertain=false
    }

    fun configureNewPassword(context:Context,password:CharArray,confirmation:CharArray,
        activateAutomatic:Boolean=true)=synchronized(lock){
        val snapshot=password.copyOf()
        val confirmed=confirmation.copyOf()
        try{
            if(!BackupProtection.eligible(snapshot)||!snapshot.contentEquals(confirmed))throw BackupProtectionRequired()
            persist(context,snapshot,activateAutomatic)
        }finally{snapshot.fill('\u0000');confirmed.fill('\u0000')}
    }
    fun configureReuseExistingPassword(context:Context,explicitlyConfirmed:Boolean,
        activateAutomatic:Boolean=true)=synchronized(lock){
        if(!explicitlyConfirmed)throw BackupProtectionRequired()
        val password=LocalConfig.password?.toCharArray()?:throw BackupProtectionRequired()
        try{
            if(!BackupProtection.eligible(password))throw BackupProtectionRequired()
            persist(context,password,activateAutomatic)
        }finally{password.fill('\u0000')}
    }
    fun chooseAutomaticBasic(context:Context,explicitlyConfirmed:Boolean)=synchronized(lock){
        require(explicitlyConfirmed) {"基础设置备份需要明确选择"}
        automaticGeneration++
        persistenceUncertain=true
        check(prefs(context).edit().putString(MODE,AutomaticMode.BASIC_ONLY.name)
            .putString(SELECTED,AutomaticMode.BASIC_ONLY.name).commit()) {"备份设置保存失败"}
        persistenceUncertain=false
    }
    fun pauseAutomatic(context:Context)=synchronized(lock){
        val selected=preferredAutomaticMode(context)
        automaticGeneration++
        persistenceUncertain=true
        check(prefs(context).edit().putString(MODE,AutomaticMode.PAUSED.name)
            .putString(SELECTED,selected.name).commit()) {"备份设置保存失败"}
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
        storedFull(context)
    }

    /** Metadata only; used to warn before overwriting an existing local credential. */
    fun hasSavedCredential(context:Context):Boolean=synchronized(lock){
        // If the existence check itself fails, insist on replacement confirmation.
        try{prefs(context).contains(BLOB)}catch(_:Exception){true}
    }

    /** One use, only after the actual OS-credential result has issued a fresh grant.
     * The caller owns the array and must wipe it even if its view is cancelled. */
    fun readForAuthenticatedReveal(context:Context,grant:BackupRevealRequestGate.Grant):CharArray=synchronized(lock){
        if(!grant.consume()||persistenceUncertain)throw BackupProtectionRequired()
        storedFull(context).use{it.takePassword()}
    }

    private fun storedFull(context:Context):BackupProtection.Full {
        val encoded=try{prefs(context).getString(BLOB,null)}catch(_:Exception){null}
            ?:throw BackupProtectionRequired()
        val password=try{decrypt(encoded)}catch(_:Exception){throw BackupProtectionRequired()}
        return try{BackupProtection.Full.authorized(password)}finally{password.fill('\u0000')}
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
    private fun persist(context:Context,password:CharArray,activateAutomatic:Boolean) {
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
            val wasUncertain=persistenceUncertain
            val previousSelection=preferredAutomaticMode(context)
            automaticGeneration++
            persistenceUncertain=true
            check(prefs(context).edit().putString(BLOB,sealed).apply {
                if(activateAutomatic)putString(MODE,AutomaticMode.FULL.name)
                    .putString(SELECTED,AutomaticMode.FULL.name)
                else {
                    // Save the paused choice before the new credential changes legacy fallback.
                    putString(SELECTED,previousSelection.name)
                    if(wasUncertain)putString(MODE,AutomaticMode.PAUSED.name)
                }
            }.commit())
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
