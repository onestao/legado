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
internal class BackupAssetsPending:Exception("完整备份未完成：外观资源待核验，已保留此前完整备份")
internal class BackupGenerationFailed:Exception("备份未全部完成，请查看本地备份结果")
