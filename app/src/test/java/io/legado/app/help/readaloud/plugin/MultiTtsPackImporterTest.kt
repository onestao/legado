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
    fun reimportMergesFilesAndOverwritesCollidingEntriesLikeMultiTts() {
        val targetRoot = tempFolder.newFolder("atomic_packs")
        val engineDir = File(targetRoot, "demo_merge").apply { mkdirs() }
        val existingModel = File(engineDir, "demo_merge/voice_a.bin").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2))
        }
        val sharedFile = File(engineDir, "demo_merge/shared.dat").apply { writeBytes(byteArrayOf(9)) }
        assertTrue(existingModel.exists())

        val zipFile = tempFolder.newFile("merge_addon.zip")
        writeZip(
            zipFile,
            mapOf(
                "config.yaml" to """
                    demo_merge:
                    - code: v2
                      name: V2
                      gender: 1
                """.trimIndent().toByteArray(),
                "demo_merge/voice_b.bin" to byteArrayOf(3, 4),
                "demo_merge/shared.dat" to byteArrayOf(7, 8)
            )
        )
        val withMeta = MultiTtsPackImporter().importPackWithMeta(zipFile, targetRoot)
        assertEquals(1, withMeta.size)
        assertFalse(withMeta[0].hasExplicitEngineMeta)
        assertEquals("男声", withMeta[0].pack.speakers[0].groupName)
        assertTrue(withMeta[0].pack.isOfflinePack)
        assertFalse(withMeta[0].pack.speakers[0].isOnline)
        // 原先已导入的 voice_a.bin 完整保留，新增 voice_b.bin，同名 shared.dat 原子更新
        assertTrue(File(engineDir, "demo_merge/voice_a.bin").exists())
        assertTrue(File(engineDir, "demo_merge/voice_b.bin").exists())
        assertEquals(2, sharedFile.readBytes().size)
    }

    @Test
    fun importsNestedConfigYmlIgnoringMacOsJunkAndPreservingMultilineParam() {
        val zipFile = tempFolder.newFile("ms_nested.zip")
        writeZip(
            zipFile,
            mapOf(
                "__MACOSX/pack/._config.yml" to byteArrayOf(0, 1),
                "pack/sub/config.yml" to """
                    microsoft:
                    - !!org.nobody.multitts.tts.speaker.Speaker
                      code: zh-CN-XiaoxiaoNeural
                      name: 晓晓离线
                      gender: 0
                      locale: zh-CN
                      sampleRate: 24000
                      type: 0
                      param: |-
                        Microsoft Server Speech Text to Speech Voice (zh-CN, XiaoxiaoNeural)
                        M${'$'}LICENSE
                """.trimIndent().toByteArray(),
                "pack/sub/microsoft/zh-CN-XiaoxiaoNeural/voice.bin" to byteArrayOf(5, 6, 7)
            )
        )
        val targetRoot = tempFolder.newFolder("nested_packs")
        val importer = MultiTtsPackImporter()
        val entryNames = setOf(
            "__MACOSX/pack/._config.yml",
            "pack/sub/config.yml",
            "pack/sub/microsoft/zh-CN-XiaoxiaoNeural/voice.bin"
        )
        assertTrue(importer.canImport(zipFile, entryNames))
        val packs = importer.importPack(zipFile, targetRoot)
        assertEquals(1, packs.size)
        assertEquals("microsoft", packs[0].engineCode)
        assertTrue(packs[0].isOfflinePack)
        val sp = packs[0].speakers[0]
        assertTrue(sp.param.contains("XiaoxiaoNeural"))
        assertTrue(sp.param.contains("M\$LICENSE"))
        assertTrue(File(packs[0].packDir, "microsoft/zh-CN-XiaoxiaoNeural/voice.bin").exists())
        assertFalse(File(packs[0].packDir, "__MACOSX").exists())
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
    fun parsesSnakeYamlWrappedMultilineQuotedParamAndIndentedBlockScalar() {
        val yaml = """
            sherpa:
            - !!org.nobody.multitts.tts.speaker.Speaker
              code: vits_zh
              name: VITS中文
              param: '{"model": "vits-zh.onnx",
                "tokens": "tokens.txt",
                "dataDir": "espeak-ng-data"}'
              extendUI: |2-
                  [
                    {"code":"sid","name":"说话人","value":"0","candidate":{"0":"默认","1":"女声"}}
                  ]
              type: 0
        """.trimIndent()
        val parsed = MultiTtsYamlParser.parseRootMap(yaml)
        @Suppress("UNCHECKED_CAST")
        val list = parsed["sherpa"] as List<Map<String, Any?>>
        assertEquals(1, list.size)
        val sp = list[0]
        val param = sp["param"].toString()
        assertTrue(param.startsWith("{"))
        assertTrue(param.contains("\"tokens\": \"tokens.txt\""))
        assertTrue(param.endsWith("}"))
        val styles = MultiTtsYamlParser.parseExtendUiStyles(sp["extendUI"]?.toString())
        assertEquals(2, styles.size)
        assertEquals("sid", styles[0].paramKey)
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
