package io.legado.app.lib.cloud

import android.content.Context
import android.os.Build
import android.provider.Settings
import io.legado.app.constant.PreferKey
import io.legado.app.lib.webdav.DefaultWebDavAuthority
import io.legado.app.utils.NetworkUtils
import io.legado.app.utils.defaultSharedPreferences
import okhttp3.HttpUrl.Companion.toHttpUrl
import splitties.init.appCtx

/**
 * Debug variant only. The ordinary app never installs this in-memory lease.
 * It does NOT set NetworkUtils online, change the HTTP transport, or authorize
 * any path other than the exact synthetic private DAV authority. Instrumented
 * callers must also run the independent-install fixture on an offline
 * disposable guest with the runner's enforced UID egress fence.
 */
internal object OfflinePrivateDavFixture {
    private var active: DefaultWebDavAuthority.Snapshot? = null

    @Synchronized
    private fun eligible(): Boolean =
        appCtx.packageName == "io.legado.app.tts.test" &&
            appCtx.applicationInfo.uid == android.os.Process.myUid() &&
            (Build.FINGERPRINT.lowercase().contains("generic") ||
                Build.MODEL.lowercase().contains("sdk")) &&
            Settings.Global.getInt(appCtx.contentResolver,Settings.Global.AIRPLANE_MODE_ON,0)==1 &&
            !NetworkUtils.isAvailable()

    @Synchronized
    fun begin(context:Context,run:String,port:Int):AutoCloseable {
        require(context.packageName==appCtx.packageName && context.applicationInfo.uid==appCtx.applicationInfo.uid)
        require(eligible() && active==null && run.matches(Regex("[0-9a-f]{32}")) && port in 1024..65535)
        val root="http://127.0.0.1:$port/dav/$run/"
        val captured=checkNotNull(DefaultWebDavAuthority.current())
        val prefs=appCtx.defaultSharedPreferences.all
        require(captured.root==root.toHttpUrl() && prefs[PreferKey.webDavUrl]==root &&
            prefs[PreferKey.webDavDir]=="" && prefs[PreferKey.cloudStorageType]=="webdav" &&
            captured.account=="fixture-user" && captured.password=="synthetic-fixture-dav")
        active=captured
        return AutoCloseable { synchronized(this) { if(active===captured)active=null } }
    }

    @Synchronized
    fun isActive():Boolean=active!=null

    @Synchronized
    fun current(type:CloudStorageType):DefaultWebDavAuthority.Snapshot? {
        val captured=active?:return null
        return captured.takeIf{type==CloudStorageType.WEBDAV && eligible() &&
            appCtx.defaultSharedPreferences.all[PreferKey.cloudStorageType]=="webdav" &&
            DefaultWebDavAuthority.current()==captured}
    }

    /** Any request using the offline lease must still be bound at dispatch,
     * body consumption and acknowledgement. Losing the lease fails closed. */
    fun requireCurrent(captured:DefaultWebDavAuthority.Snapshot) {
        require(current(CloudStorageType.WEBDAV)==captured){"Offline fixture authority expired"}
    }
}
