package io.legado.app.ui.book.read

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import io.legado.app.BuildConfig
import io.legado.app.utils.FileDoc
import java.io.File
import java.io.FileDescriptor
import java.security.MessageDigest

/** Targeted DEBUG-only manual optical test; no preference or public entry point.
 * Host must independently attest the dedicated device, exact installed pair and isolation. */
internal object ReaderManualOpticsGate {
    private const val PACKAGE = "io.legado.app.tts.test"
    private const val BOOK_PATH = "/sdcard/Download/Legado-Test.txt"
    private const val BOOK_SHA = "50c39a168dea4df43025ccf5ce94e3da29f9be268d94a82da174e157ee2648ab"
    internal const val MARKER_NAME = "reader-manual-optics-r13"
    private const val MAX_BOOK_BYTES = 1_048_576L
    enum class Mode(val code:Int) { CONTROL(1), MOVING(2), FAULT(3), PREWARM(4), CONTEXT_ONLY(5), SHARED(6), REGULAR(7), RETAIN(8) }
    data class Result(val mode:Mode?, val code:Int)
    data class Evidence(val debug:Boolean,val packageName:String,val sdk:Int,val density:Int,val sameUid:Boolean,
        val exactBook:Boolean,val offline:Boolean,val markerSafe:Boolean,val hashMatches:Boolean,val servicesIdle:Boolean)
    private val pattern=Regex("LEGADO-R13-MANUAL-V1\\n(control-v1|moving-v1|faults-v1|prewarm-v1|context-v1|shared-v1|regular-v1|retain-v1)\\n[a-f0-9]{48}\\n")
    internal fun parseMarker(bytes:ByteArray?):Mode? {
        if(bytes==null || bytes.size !in 80..81 || bytes.any { (it.toInt() and 0xff)>127 })return null
        val m=pattern.matchEntire(bytes.toString(Charsets.US_ASCII)) ?: return null
        return when(m.groupValues[1]){"control-v1"->Mode.CONTROL;"moving-v1"->Mode.MOVING;"faults-v1"->Mode.FAULT;"prewarm-v1"->Mode.PREWARM;"context-v1"->Mode.CONTEXT_ONLY;"shared-v1"->Mode.SHARED;"regular-v1"->Mode.REGULAR;else->Mode.RETAIN}
    }
    internal fun markerStatSafe(mode:Int,uid:Int,expectedUid:Int,nlink:Long,size:Long):Boolean =
        (mode and 0xf000)==0x8000 && (mode and 0xfff)==0x180 && uid==expectedUid && nlink==1L && size in 80L..81L
    internal fun baseEligible(debug:Boolean,packageName:String,sdk:Int,density:Int,sameUid:Boolean):Boolean =
        debug && packageName==PACKAGE && sdk==35 && density==280 && sameUid
    internal fun decide(e:Evidence,bytes:ByteArray?):Mode? =
        if(baseEligible(e.debug,e.packageName,e.sdk,e.density,e.sameUid)&&e.exactBook&&e.offline&&e.markerSafe&&e.hashMatches&&e.servicesIdle)parseMarker(bytes) else null
    private fun sameStat(a:StructStat,b:StructStat):Boolean = a.st_dev==b.st_dev&&a.st_ino==b.st_ino&&
        a.st_mode==b.st_mode&&a.st_uid==b.st_uid&&a.st_nlink==b.st_nlink&&a.st_size==b.st_size&&a.st_mtim==b.st_mtim&&a.st_ctim==b.st_ctim
    private fun <T> file(path:String,action:(FileDescriptor,StructStat)->T?):T? = runCatching {
        val fd=Os.open(path,OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC or OsConstants.O_NONBLOCK,0)
        try { action(fd,Os.fstat(fd)) } finally { Os.close(fd) }
    }.getOrNull()
    private fun readMarker(context:Context,uid:Int):ByteArray? = file(File(context.applicationInfo.dataDir,MARKER_NAME).path) {fd,st->
        if(!markerStatSafe(st.st_mode,st.st_uid,uid,st.st_nlink,st.st_size))return@file null
        val bytes=ByteArray(st.st_size.toInt());var n=0
        while(n<bytes.size) { val count=Os.read(fd,bytes,n,bytes.size-n);if(count<=0)return@file null;n+=count }
        if(Os.read(fd,ByteArray(1),0,1)!=0||!sameStat(st,Os.fstat(fd)))null else bytes
    }
    private fun hashMatches():Boolean = file(BOOK_PATH) {fd,st->
        if((st.st_mode and 0xf000)!=0x8000||st.st_size !in 1L..MAX_BOOK_BYTES)return@file false
        val digest=MessageDigest.getInstance("SHA-256"); val buf=ByteArray(8192); var n=0L
        while(true) {
            val count=Os.read(fd,buf,0,buf.size)
            if(count<0)return@file false
            if(count==0)break
            n+=count
            if(n>st.st_size||n>MAX_BOOK_BYTES)return@file false
            digest.update(buf,0,count)
        }
        n==st.st_size&&sameStat(st,Os.fstat(fd))&&digest.digest().joinToString(""){ "%02x".format(it.toInt() and 0xff) }==BOOK_SHA
    }==true
    private fun offline(context:Context):Boolean = runCatching {
        val settings=context.contentResolver
        val cm=context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return@runCatching false
        Settings.Global.getInt(settings,"airplane_mode_on",-1)==1&&Settings.Global.getInt(settings,"wifi_on",-1)==0&&
            Settings.Global.getInt(settings,"mobile_data",-1)==0&&cm.activeNetwork==null&&cm.allNetworks.isEmpty()
    }.getOrDefault(false)
    /** null = outside exact test identity/book, marker not inspected.
     * code 0 marker absent/invalid, 1 network, 2 SHA, 3 admitted, 4 policy rejection. */
    fun preflight(context:Context,bookUrl:String?,servicesIdle:Boolean):Result? {
        if(!servicesIdle)return null
        val uid=context.applicationInfo.uid;val sameUid=uid==Process.myUid()&&uid in 10000..19999
        val debug=BuildConfig.DEBUG;val pkg=context.packageName;val sdk=Build.VERSION.SDK_INT;val density=context.resources.displayMetrics.densityDpi
        if(!baseEligible(debug,pkg,sdk,density,sameUid))return null
        val expectedUrl=runCatching { FileDoc.fromUri(Uri.fromFile(File(BOOK_PATH)),false).toString() }.getOrNull() ?: return null
        if(bookUrl!=expectedUrl)return null
        val bytes=readMarker(context,uid)
        if(parseMarker(bytes)==null)return Result(null,0)
        val offlineOk=offline(context)
        if(!offlineOk)return Result(null,1)
        val hashOk=hashMatches()
        if(!hashOk)return Result(null,2)
        val mode=decide(Evidence(debug,pkg,sdk,density,sameUid,bookUrl==expectedUrl,offlineOk,bytes!=null,hashOk,servicesIdle),bytes)
        return Result(mode,if(mode!=null)3 else 4)
    }
}
