package io.legado.app.help.config

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Legacy ICO container compatibility: extract an embedded PNG, never decode pixels. */
internal object NavigationMenuIconIco {
    private const val MAX_BYTES = 16 * 1024 * 1024
    private val png = byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10)

    fun isContainerHeader(bytes: ByteArray): Boolean = bytes.size>=6 && bytes[0].toInt()==0 &&
        bytes[1].toInt()==0 && bytes[2].toInt()==1 && bytes[3].toInt()==0

    fun extract(input: InputStream): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            require(n>0) { "ICO input stalled" }
            total += n
            require(total <= MAX_BYTES) { "ICO exceeds icon size limit" }
            output.write(buffer,0,n)
        }
        return extract(output.toByteArray())
    }

    fun extract(bytes: ByteArray): ByteArray {
        require(bytes.size in 22..MAX_BYTES) { "Invalid ICO size" }
        fun u16(i: Int) = (bytes[i].toInt() and 255) or ((bytes[i+1].toInt() and 255) shl 8)
        fun u32(i: Int): Long = (0..3).fold(0L) { v,j -> v or ((bytes[i+j].toLong() and 255L) shl (8*j)) }
        val count = u16(4)
        require(u16(0)==0 && u16(2)==1 && count in 1..256 && 6+count*16 <= bytes.size) { "Invalid ICO directory" }
        val tableEnd = 6 + count * 16
        var best: IntRange? = null
        var bestPixels = -1
        repeat(count) { index ->
            val i=6+index*16
            val size=u32(i+8); val start=u32(i+12)
            require(size>0 && start>=tableEnd && start+size<=bytes.size.toLong()) { "Invalid ICO entry" }
            val offset=start.toInt()
            if(size>=png.size && png.indices.all { bytes[offset+it]==png[it] }) {
                val w=(bytes[i].toInt() and 255).let { if(it==0)256 else it }
                val h=(bytes[i+1].toInt() and 255).let { if(it==0)256 else it }
                if(w*h>bestPixels) { bestPixels=w*h; best=offset until (start+size).toInt() }
            }
        }
        val range=best ?: throw IllegalArgumentException("ICO has no embedded PNG")
        return bytes.copyOfRange(range.first,range.last+1)
    }
}


/** AtomicFile's recovery-aware reader; absent and interrupted writes are
 * handled by the platform, not a preflight base-file existence check. */
internal fun readNavigationAtomicText(file: java.io.File): String? = try {
    android.util.AtomicFile(file).openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }
} catch (_: java.io.FileNotFoundException) {
    null
}
