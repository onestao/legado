package io.legado.app.ui.book.read

import io.legado.app.R

/** The legacy normal/night/custom precedence without reading dynamic global
 * state during the asynchronous request. */
internal fun readerMenuIconPath(ref:ReadMenuButtonConfig.ButtonRef,customPath:String?,night:Boolean):String? {
    if(ref.type==ReadMenuButtonConfig.TYPE_BUILTIN&&ref.id==ReadMenuButtonConfig.Builtin.NIGHT_THEME&&night)
        ref.nightIconPath.takeIf{it.isNotBlank()}?.let{return it}
    ref.iconPath.takeIf{it.isNotBlank()}?.let{return it}
    return if(ref.type==ReadMenuButtonConfig.TYPE_CUSTOM)customPath?.takeIf{it.isNotBlank()} else null
}

/** The old AppCompatImageView was not Checkable. These two selector XMLs
 * therefore selected their explicit unchecked vectors. Compose painterResource
 * accepts the vectors, not the selector containers. */
internal fun readerMenuComposeFallbackRes(res:Int):Int=when(res) {
    R.drawable.ic_bottom_ai -> R.drawable.ic_bottom_ai_e
    R.drawable.ic_bottom_person -> R.drawable.ic_bottom_person_e
    else -> res
}

/** Fit the longest actual decoded axis to below twice the requested icon size.
 * Power-of-two sampling keeps the decoder's working output bounded, even for
 * extremely tall/wide inputs; the old min-axis sample could decode huge icons. */
internal fun readerMenuIconSample(width:Int,height:Int,target:Int):Int? {
    if(width<=0||height<=0||target !in 1..512)return null
    var sample=1
    val longest=maxOf(width,height).toLong()
    while(longest/sample>=2L*target&&sample<=Int.MAX_VALUE/2)sample*=2
    return sample
}

/** Logical editor revision participates in the UI request even if the file path is unchanged. */
internal data class ReaderMenuIconRequest(val path:String,val revision:Long=0L)
