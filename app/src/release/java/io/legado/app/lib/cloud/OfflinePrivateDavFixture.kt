package io.legado.app.lib.cloud

import io.legado.app.lib.webdav.DefaultWebDavAuthority
import okhttp3.Request

/** Production release has no lease, setter, preference or enabling API. */
internal object OfflinePrivateDavFixture {
    fun isActive():Boolean=false

    @Suppress("UNUSED_PARAMETER")
    fun note(captured:DefaultWebDavAuthority.Snapshot,point:OfflineDavTracePoint,first:Long?=null,
        second:Long?=null,error:Throwable?=null)=Unit

    @Suppress("UNUSED_PARAMETER")
    fun transport(request:Request,point:OfflineDavTracePoint,value:Long?=null,error:Throwable?=null)=Unit

    @Suppress("UNUSED_PARAMETER")
    fun current(type:CloudStorageType):DefaultWebDavAuthority.Snapshot? = null

    @Suppress("UNUSED_PARAMETER")
    fun requireCurrent(captured:DefaultWebDavAuthority.Snapshot):Unit =
        error("Offline fixture unavailable")
}
