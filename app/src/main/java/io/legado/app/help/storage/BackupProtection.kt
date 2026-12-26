package io.legado.app.help.storage

import java.io.Closeable

/** Explicit writer authorization, independent from old archive read/password policy. */
internal sealed class BackupProtection : Closeable {
    class Full private constructor(private var password:CharArray?):BackupProtection() {
        companion object {
            fun authorized(password:CharArray):Full {
                val snapshot=password.copyOf()
                if(!eligible(snapshot)){
                    snapshot.fill('\u0000')
                    throw BackupProtectionRequired()
                }
                return Full(snapshot)
            }
        }
        @Synchronized fun takePassword():CharArray {
            val value=checkNotNull(password) {"Backup protection already consumed"}
            password=null
            return value
        }
        @Synchronized override fun close(){password?.fill('\u0000');password=null}
    }
    /** Must arise from explicit user choice, not a failure fallback. */
    object BasicExplicit:BackupProtection() { override fun close()=Unit }
    companion object {
        const val MIN_CODE_POINTS=15
        private const val GENERATED_ALPHABET="0123456789ABCDEFGHJKMNPQRSTVWXYZ"
        /** 12 independent uniform Base32 symbols (60 bits), grouped to ease transcription.
         * Separators are part of the exact passphrase; no normalization on restore. */
        fun generatePassphrase():CharArray {
            val random=java.security.SecureRandom()
            return CharArray(15){ index->
                if(index==3||index==7||index==11)'-'
                else GENERATED_ALPHABET[random.nextInt(GENERATED_ALPHABET.length)]
            }
        }
        fun eligible(password:CharArray):Boolean {
            if(password.isEmpty()||password.size>4096 ||
                !Charsets.UTF_8.newEncoder().canEncode(java.nio.CharBuffer.wrap(password)))return false
            if(Character.codePointCount(password,0,password.size)<MIN_CODE_POINTS)return false
            val first=Character.codePointAt(password,0,password.size)
            var allSame=true;var allSpace=true;var offset=0
            while(offset<password.size){
                val cp=Character.codePointAt(password,offset,password.size)
                if(cp!=first)allSame=false
                if(!Character.isWhitespace(cp)&&!Character.isSpaceChar(cp))allSpace=false
                offset+=Character.charCount(cp)
            }
            return !allSame&&!allSpace
        }
    }
}

/** Safe messages for old UI callers before explicit mode selection is wired. */
internal class BackupProtectionRequired:Exception("完整备份已暂停，请设置至少15个字符的备份口令，或明确选择仅基础设置备份")
internal class BackupAssetsPending(audio:Boolean=false):Exception(
    if(audio) "完整备份未完成：朗读配乐或音效资源待核验，已保留此前完整备份"
    else "完整备份未完成：外观资源待核验，已保留此前完整备份")
/** Bounded diagnostic codes only. Never attach the incoming exception/cause, message,
 * raw class name, archive name or any sensitive value. */
internal enum class BackupGenerationStage {
    WORKSPACE, ARCHIVE_CIPHER, SNAPSHOT, BOOKS_AND_SOURCES, KNOWLEDGE, EXTENDED,
    TASKS_AND_VISUALS, SERVER_CONFIG, LAYOUTS, RUNTIME, PREFERENCES, APPEARANCE,
    INNER_ZIP, INNER_VERIFY, OUTER_SEAL, PRIVATE_CLEANUP, BASIC_PROJECTION,
    LOCAL_PUBLISH, CLOUD_ACK, CLOCK
}
internal enum class BackupFailureCategory {
    IO, INVALID_VALUE, INVALID_STATE, SECURITY, REJECTED, OTHER;
    companion object {
        fun of(error:Exception):BackupFailureCategory=when(error) {
            is java.io.IOException -> IO
            is IllegalArgumentException -> INVALID_VALUE
            is IllegalStateException -> INVALID_STATE
            is SecurityException -> SECURITY
            else -> OTHER
        }
    }
}
internal class BackupGenerationFailed(
    stage:BackupGenerationStage=BackupGenerationStage.WORKSPACE,
    category:BackupFailureCategory=BackupFailureCategory.OTHER
):Exception("备份未全部完成，请查看本地备份结果 [${stage.name}/${category.name}]")
