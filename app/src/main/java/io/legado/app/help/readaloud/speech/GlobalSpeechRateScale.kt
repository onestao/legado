package io.legado.app.help.readaloud.speech

import io.legado.app.data.appDb
import java.util.Locale
import kotlin.math.roundToInt

/** Percent is the saved request. Legacy scripts still get their old integer tenths contract. */
object GlobalSpeechRateScale {
    const val MIN = 25
    const val MAX = 500
    const val NORMAL = 100
    val main = listOf(50,56,63,71,77,83,87,91,95,100,105,110,115,120,130,140,160,180,200)
    val advancedLow = listOf(25,30,35,40)
    val advancedHigh = listOf(225,250,275,300,350,400,450,500)
    fun normalize(percent: Int) = percent.coerceIn(MIN, MAX)
    fun fromLegacy(raw: Int) = (raw.coerceIn(0,45)+5)*10
    fun legacyRaw(percent: Int) = (normalize(percent)/10f).roundToInt().coerceIn(5,50)-5
    fun httpTenths(percent: Int) = legacyRaw(percent)+5
    fun format(percent: Int) = String.format(Locale.US,"%.2f×",normalize(percent)/100f)
    fun nearestMainIndex(percent: Int) = main.indices.minByOrNull { kotlin.math.abs(main[it]-percent) } ?: 9
    fun step(current: Int, delta: Int): Int {
        if (delta == 0) return normalize(current)
        var v = normalize(current)
        repeat(kotlin.math.abs(delta).coerceAtMost(main.size)) {
            v = if(delta > 0) main.firstOrNull { it > v } ?: v
                else main.lastOrNull { it < v } ?: v
        }
        return v
    }
    /** New advanced choices are capability-gated. Existing legacy settings are never reset. */
    fun advancedAllowed(route: SpeechRoute?, percent: Int): Boolean {
        if (percent in 50..200) return true
        if (percent !in MIN..MAX) return false
        return when(route?.engineType) {
            SpeechRoute.ENGINE_PLUGIN -> percent <= 300
            SpeechRoute.ENGINE_HTTP -> percent > 200 && runCatching {
                val source = route?.engineValue?.toLongOrNull()?.let { appDb.httpTTSDao.get(it) }
                source != null && CueRatePlanner.httpSupport(source)==HttpRateSupport.NATIVE_RAW
            }.getOrDefault(false)
            SpeechRoute.ENGINE_SYSTEM -> percent <= 400
            else -> false
        }
    }
    fun restoredPercent(value: Any?) = (value as? Int)?.takeIf { it in MIN..MAX }
    fun restoredBackupPercent(legacy: Any?, exact: Any?): Int? =
        restoredPercent(exact)?.takeIf { legacy !is Int || legacyRaw(it)==legacy }
    fun readStoredPercent(legacy: Int, exact: Any?): Int =
        restoredPercent(exact)?.takeIf { legacyRaw(it)==legacy } ?: fromLegacy(legacy)
    fun clearPrecisionOnRestore(legacyPresent: Boolean, exact: Any?): Boolean =
        legacyPresent && restoredPercent(exact)==null
}
