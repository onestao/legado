package io.legado.app.lib.webdav

import io.legado.app.constant.PreferKey
import io.legado.app.help.storage.BackupConfigurationOwner
import io.legado.app.utils.defaultSharedPreferences
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import splitties.init.appCtx
import java.io.IOException

/** Default WebDAV account only. A credential is bound to the exact configured
 * origin/root and one preference snapshot, never to an arbitrary saved href.
 * This lock serializes known local account editors and conditional 401 clearing;
 * no protocol call is made while the lock is held. */
internal object DefaultWebDavAuthority {
    const val DEFAULT_ROOT = "https://dav.jianguoyun.com/dav/"
    private val keys = listOf(PreferKey.webDavUrl,PreferKey.webDavDir,PreferKey.webDavAccount,PreferKey.webDavPassword)
    private val lock = BackupConfigurationOwner.lock
    private var revision = 0L
    internal data class Snapshot internal constructor(
        private val raw:List<Any?>,internal val revision:Long,
        val root:HttpUrl,val account:String,val password:String
    ){
        val rootUrl:String get()=root.toString()
        override fun toString()="DefaultWebDavAuthority.Snapshot"
        fun isCurrent():Boolean = DefaultWebDavAuthority.current()==this
        fun requireCurrent(){
            if(!isCurrent())throw IOException("WebDAV account or location changed")
        }
        fun requireRequest(url:HttpUrl){
            requireCurrent()
            val prefix=root.pathSegments.dropLast(1)
            val segments=url.pathSegments
            if(url.scheme!=root.scheme||url.host!=root.host||url.port!=root.port||
                url.username.isNotEmpty()||url.password.isNotEmpty()||url.query!=null||url.fragment!=null||
                segments.size<=prefix.size||segments.take(prefix.size)!=prefix||
                !url.encodedPath.startsWith(root.encodedPath)||
                segments.any{it.contains('/')||it.contains('\\')||it.any{c->c.isISOControl()}})
                throw IOException("WebDAV request outside configured account location")
        }
    }

    private fun raw(values:Map<String,*>):List<Any?> = keys.map{values[it]}
    private fun typed(values:List<Any?>,index:Int,default:String=""):String =
        if(values[index]==null)default else requireNotNull(values[index] as? String)
    private fun normalizedRoot(values:List<Any?>):HttpUrl? {
        val base=typed(values,0).trim().ifBlank{DEFAULT_ROOT}
            .replace("davs://","https://").replace("dav://","http://")
        val directory=typed(values,1,"legado").trim()
        val full=(if(base.endsWith('/'))base else "$base/")+(if(directory.isEmpty())"" else "$directory/")
        // Refuse ambiguous raw dot and encoded separators before HttpUrl normalizes.
        val path=full.substringAfter("://","").substringAfter('/',"")
        if(path.split('/').any{segment->
            val dot=segment.replace(Regex("%2e",RegexOption.IGNORE_CASE),".")
            dot=="."||dot==".."||'\\' in segment||Regex("%2f|%5c",RegexOption.IGNORE_CASE).containsMatchIn(segment)
        }) return null
        val url=full.toHttpUrlOrNull()?:return null
        if(url.username.isNotEmpty()||url.password.isNotEmpty()||url.query!=null||url.fragment!=null||
            !url.encodedPath.endsWith('/')||url.pathSegments.dropLast(1).any{
                it.isEmpty()||it.contains('/')||it.contains('\\')||it.any{c->c.isISOControl()}
            })return null
        return url
    }
    private fun currentLocked():Snapshot? { return try{
        val values=raw(appCtx.defaultSharedPreferences.all)
        val root=normalizedRoot(values)?:return null
        val account=typed(values,2).trim();val password=typed(values,3)
        if(account.isBlank()||password.isEmpty())null else Snapshot(values,revision,root,account,password)
    }catch(_:Exception){null} }

    fun current():Snapshot?=synchronized(lock){currentLocked()}
    /** Local result publication only; do not call HTTP while holding this lock. */
    internal fun <T> withAccountWriteLock(block:()->T):T=synchronized(lock){block()}
    fun currentRoot():HttpUrl?=synchronized(lock){
        try{normalizedRoot(raw(appCtx.defaultSharedPreferences.all))}catch(_:Exception){null}
    }

    /** Actual existing account edit. Reads/preferences apply atomically as one
     * local operation; no connection test or directory initialization. */
    fun setAccount(url:String,account:String,password:String)=synchronized(lock){
        revision++
        BackupConfigurationOwner.invalidate()
        appCtx.defaultSharedPreferences.edit().putString(PreferKey.webDavUrl,url.trim())
            .putString(PreferKey.webDavAccount,account.trim()).putString(PreferKey.webDavPassword,password).apply()
    }
    fun setDirectory(directory:String)=synchronized(lock){
        revision++
        BackupConfigurationOwner.invalidate()
        appCtx.defaultSharedPreferences.edit().putString(PreferKey.webDavDir,directory.trim()).apply()
    }
    /** Only the exact rejected active account may lose its password.
     * A late response, including an ABA settings edit, cannot clear the new owner. */
    fun clearPasswordIfCurrent(rejected:Snapshot):Boolean=synchronized(lock){
        if(currentLocked()!=rejected)return@synchronized false
        revision++
        BackupConfigurationOwner.invalidate()
        appCtx.defaultSharedPreferences.edit().remove(PreferKey.webDavPassword).apply()
        true
    }
}
