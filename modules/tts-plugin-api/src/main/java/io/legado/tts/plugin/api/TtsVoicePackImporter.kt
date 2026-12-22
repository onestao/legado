package io.legado.tts.plugin.api

import java.io.File

/**
 * Optional voice pack archive parser contributed by a plugin.
 */
interface TtsVoicePackImporter {
    val importerId: String
    val displayName: String

    fun canImport(archiveFile: File, entryNames: Set<String>): Boolean

    fun importPack(archiveFile: File, targetRootDir: File): List<TtsVoicePackData>
}
