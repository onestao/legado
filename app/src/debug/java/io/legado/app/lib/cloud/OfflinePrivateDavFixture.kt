package io.legado.app.lib.cloud

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.system.ErrnoException
import android.system.OsConstants
import io.legado.app.constant.PreferKey
import io.legado.app.lib.webdav.DefaultWebDavAuthority
import io.legado.app.utils.NetworkUtils
import io.legado.app.utils.defaultSharedPreferences
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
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
    private val trace=ArrayList<String>()
    private enum class Failure {
        TIMEOUT, PROTOCOL, EOF, INTERRUPTED, SSL, SOCKET, FILE_NOT_FOUND, HTTP_STATUS,
        SPACE, BROKEN_PIPE, RESET, REFUSED, NETWORK_UNREACHABLE, ACCESS, CANCELLED, IO,
        INVALID_VALUE, INVALID_STATE, SECURITY, OTHER
    }
    private enum class Method { PROPFIND, PUT, GET }
    private val expectedName=Regex("backup[0-9]{4}-[0-9]{2}-[0-9]{2}-independent-fixture\\.zip")

    // Fixed enum only; inspect typed causes/errno without ever printing a
    // remote message, URL, credential, stack trace or arbitrary class name.
    private fun classify(error:Throwable):Failure {
        val chain=generateSequence(error){it.cause}.take(8).toList()
        chain.filterIsInstance<ErrnoException>().firstOrNull()?.let{errno->
            when(errno.errno){
                OsConstants.ENOSPC->return Failure.SPACE
                OsConstants.EPIPE->return Failure.BROKEN_PIPE
                OsConstants.ECONNRESET->return Failure.RESET
                OsConstants.ECONNREFUSED->return Failure.REFUSED
                OsConstants.ENETUNREACH,OsConstants.EHOSTUNREACH->return Failure.NETWORK_UNREACHABLE
                OsConstants.EACCES,OsConstants.EPERM->return Failure.ACCESS
                OsConstants.ETIMEDOUT->return Failure.TIMEOUT
            }
        }
        return when{
            chain.any{it is kotlinx.coroutines.CancellationException}->Failure.CANCELLED
            chain.any{it is PrivateBackupHttpException}->Failure.HTTP_STATUS
            chain.any{it is java.net.SocketTimeoutException}->Failure.TIMEOUT
            chain.any{it is java.net.ProtocolException}->Failure.PROTOCOL
            chain.any{it is java.io.EOFException}->Failure.EOF
            chain.any{it is javax.net.ssl.SSLException}->Failure.SSL
            chain.any{it is java.net.SocketException}->Failure.SOCKET
            chain.any{it is java.io.FileNotFoundException}->Failure.FILE_NOT_FOUND
            chain.any{it is java.io.InterruptedIOException}->Failure.INTERRUPTED
            chain.any{it is SecurityException}->Failure.SECURITY
            chain.any{it is IllegalArgumentException}->Failure.INVALID_VALUE
            chain.any{it is IllegalStateException}->Failure.INVALID_STATE
            chain.any{it is java.io.IOException}->Failure.IO
            else->Failure.OTHER
        }
    }
    private fun append(point:OfflineDavTracePoint,method:Method?=null,first:Long?=null,
        second:Long?=null,error:Throwable?=null){
        if(trace.size>=96)return
        trace.add(buildString{
            append(point.name);method?.let{append('/');append(it.name)}
            first?.let{append(':');append(it)};second?.let{append(':');append(it)}
            error?.let{append('/');append(classify(it).name)}
        })
    }
    @Synchronized
    fun note(captured:DefaultWebDavAuthority.Snapshot,point:OfflineDavTracePoint,first:Long?=null,
        second:Long?=null,error:Throwable?=null){
        if(active===captured)append(point,first=first,second=second,error=error)
    }
    @Synchronized
    fun transport(request:Request,point:OfflineDavTracePoint,value:Long?=null,error:Throwable?=null){
        val captured=active?:return
        val root=captured.root;val url=request.url
        val method=when(request.method){
            "PROPFIND"->Method.PROPFIND
            "PUT"->Method.PUT
            "GET"->Method.GET
            else->return
        }
        val prefix=root.pathSegments.dropLast(1)
        val child=url.pathSegments.drop(prefix.size)
        val objectPath=url.scheme==root.scheme&&url.host==root.host&&url.port==root.port&&
            url.username.isEmpty()&&url.password.isEmpty()&&url.query==null&&url.fragment==null&&
            url.pathSegments.take(prefix.size)==prefix&&child.size==1&&expectedName.matches(child.single())
        if((method==Method.PROPFIND&&url==root)||(method!=Method.PROPFIND&&objectPath))
            append(point,method,value,error=error)
    }
    @Synchronized
    fun diagnosticSummary():String=if(active==null)"" else trace.joinToString(",")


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
        trace.clear()
        active=captured
        return AutoCloseable { synchronized(this) { if(active===captured){active=null;trace.clear()} } }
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
