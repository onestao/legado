package io.legado.app.help.readaloud.plugin

import io.legado.tts.plugin.api.TtsPluginException
import io.legado.tts.plugin.api.TtsSpeakerDescriptor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MultiTtsPackImporterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun importsOnlinePackWithStylesAndAvatars() {
        val zipFile = tempFolder.newFile("online.zip")
        writeZip(
            zipFile,
            mapOf(
                "engines.yaml" to """
                    !!org.nobody.multitts.tts.engine.EngineConfig
                    engines:
                    - code: demo_online
                      name: 示例在线
                      note: ''
                      type: inner
                """.trimIndent().toByteArray(),
                "config.yaml" to """
                    demo_online:
                    - !!org.nobody.multitts.tts.speaker.Speaker
                      avatar: alice.png
                      code: alice_v1
                      desc: 清澈女声
                      gender: 0
                      locale: zh-CN
                      name: 爱丽丝
                      param: '12345'
                      sampleRate: 24000
                      speed: 1.0
                      type: 1
                      volume: 1.0
                      extendUI: |-
                        [
                          {
                            "candidate": {
                              "calm": "平静",
                              "happy": "开心"
                            },
                            "code": "emotion",
                            "name": "情绪",
                            "value": "calm"
                          }
                        ]
                """.trimIndent().toByteArray(),
                "demo_online/avatar/alice.png" to byteArrayOf(1, 2, 3, 4)
            )
        )

        val targetRoot = tempFolder.newFolder("packs")
        val importer = MultiTtsPackImporter()
        assertTrue(importer.canImport(zipFile, setOf("engines.yaml", "config.yaml")))

        val withMeta = importer.importPackWithMeta(zipFile, targetRoot)
        assertEquals(1, withMeta.size)
        assertEquals(mapOf("emotion" to "calm"), withMeta[0].speakerExtendDefaults["alice_v1"])

        val pack = withMeta[0].pack
        assertEquals("demo_online", pack.engineCode)
        assertEquals("示例在线", pack.engineName)
        assertFalse(pack.isOfflinePack)
        assertEquals(1, pack.speakers.size)

        val sp = pack.speakers[0]
        assertEquals("alice_v1", sp.code)
        assertEquals("爱丽丝", sp.name)
        assertEquals("女声", sp.groupName)
        assertEquals("12345", sp.param)
        assertEquals(TtsSpeakerDescriptor.GENDER_FEMALE, sp.gender)
        assertTrue(sp.isOnline)
        assertTrue(sp.avatarPath.endsWith("alice.png"))
        assertTrue(File(sp.avatarPath).exists())
        assertEquals(2, sp.styles.size)
        assertEquals("emotion", sp.styles[0].paramKey)
        assertEquals("calm", sp.styles[0].code)
    }

    @Test
    fun reimportReplacesStaleFilesAtomically() {
        val targetRoot = tempFolder.newFolder("atomic_packs")
        val engineDir = File(targetRoot, "demo_swap").apply { mkdirs() }
        val staleFile = File(engineDir, "stale.bin").apply { writeBytes(byteArrayOf(1)) }
        assertTrue(staleFile.exists())

        val zipFile = tempFolder.newFile("swap.zip")
        writeZip(
            zipFile,
            mapOf(
                "config.yaml" to """
                    demo_swap:
                    - code: v1
                      name: V1
                      gender: 1
                """.trimIndent().toByteArray(),
                "demo_swap/fresh.bin" to byteArrayOf(2, 3)
            )
        )
        val packs = MultiTtsPackImporter().importPack(zipFile, targetRoot)
        assertEquals(1, packs.size)
        assertEquals("男声", packs[0].speakers[0].groupName)
        assertFalse(File(engineDir, "stale.bin").exists())
        assertTrue(File(engineDir, "demo_swap/fresh.bin").exists())
    }

    @Test
    fun importsOfflinePackAndPreservesModelFiles() {
        val zipFile = tempFolder.newFile("offline.zip")
        writeZip(
            zipFile,
            mapOf(
                "engines.yaml" to """
                    !!org.nobody.multitts.tts.engine.EngineConfig
                    engines:
                    - code: demo_offline
                      name: 示例离线
                """.trimIndent().toByteArray(),
                "config.yaml" to """
                    demo_offline:
                    - !!org.nobody.multitts.tts.speaker.Speaker
                      code: local_boy
                      name: 男童离线
                      gender: 1
                      sampleRate: 22050
                      type: 0
                """.trimIndent().toByteArray(),
                "demo_offline/model.onnx" to byteArrayOf(9, 8, 7)
            )
        )
        val targetRoot = tempFolder.newFolder("offline_packs")
        val packs = MultiTtsPackImporter().importPack(zipFile, targetRoot)
        assertEquals(1, packs.size)
        assertTrue(packs[0].isOfflinePack)
        assertEquals(TtsSpeakerDescriptor.GENDER_MALE, packs[0].speakers[0].gender)
        assertFalse(packs[0].speakers[0].isOnline)
        assertTrue(File(packs[0].packDir, "demo_offline/model.onnx").exists())
    }

    @Test
    fun rejectsZipSlipEntry() {
        val zipFile = tempFolder.newFile("evil.zip")
        writeZip(
            zipFile,
            mapOf(
                "config.yaml" to """
                    demo:
                    - code: v1
                      name: V1
                """.trimIndent().toByteArray(),
                "../escape.txt" to "boom".toByteArray()
            )
        )
        val targetRoot = tempFolder.newFolder("safe_packs")
        val error = runCatching {
            MultiTtsPackImporter().importPack(zipFile, targetRoot)
        }.exceptionOrNull()
        assertTrue(error is TtsPluginException)
        assertTrue(error?.message.orEmpty().contains("Zip Slip"))
    }

    private fun writeZip(file: File, entries: Map<String, ByteArray>) {
        ZipOutputStream(FileOutputStream(file)).use { zos ->
            entries.forEach { (name, bytes) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
    }
}
