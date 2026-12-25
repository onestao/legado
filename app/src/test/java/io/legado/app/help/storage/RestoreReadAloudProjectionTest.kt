package io.legado.app.help.storage

import io.legado.app.data.entities.AiReadAloudRoleCache
import io.legado.app.help.storage.RestoreReadAloudCacheProjection as Projection
import io.legado.app.help.storage.RestoreAssetReferenceProof as Asset
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

class RestoreReadAloudProjectionTest {
    @get:Rule val temp = TemporaryFolder()
    private val paragraphs = listOf("甲😀说话  ", "乙", "  ")
    private val content = Projection.contentProof(paragraphs)!!
    private val uuid = "a".repeat(32)
    private val sourceScope = "source-book"
    private val targetScope = "target-book"
    private val chapter = "https://invalid.example/chapter/2" // text only, never fetched
    private val mode = "full|v1|rules=md5|ctx=2|gap=1|prompt=md5|auto=md5"
    private val facts = Projection.RoleFacts("male", "身份", "", "年龄", "", "", "", "", false, "manual", 1, 1, 1)
    private val factHash = Projection.roleFactsDigest(facts)!!
    private val mapping = Projection.RoleMapping(12, 92, uuid, sourceScope, targetScope,
        Projection.RoleIdentity(12, uuid, sourceScope, "甲", factHash),
        Projection.RoleIdentity(92, uuid, targetScope, "甲", factHash))
    private val current = Projection.Current("actual-owner-1", targetScope, chapter, 2, "当前章", mode, "v1",
        "c".repeat(32), "d".repeat(32), true)
    private fun digest(algorithm: String, bytes: ByteArray) =
        MessageDigest.getInstance(algorithm).digest(bytes).joinToString("") { "%02x".format(it) }
    private fun hashKey(scope: String) = digest("MD5",
        "read-aloud-role-playback|$scope|2|${content.md5}|playback-v1".toByteArray(Charsets.UTF_8))
    private fun payload(start: Int = 0, end: Int = 3, id: Long = 12L, name: String = "甲", confidence: String = "0.5") =
        """{"schemaVersion":4,"preprocessVersion":"v1","contentHash":"${content.md5}","usage":{"elapsedMillis":0,"requestCount":0,"inputTokens":0,"cachedInputTokens":0,"outputTokens":0,"totalTokens":0},"segments":[{"paragraphIndex":0,"start":$start,"end":$end,"roleType":"character","characterName":"$name","characterId":$id,"emotionName":"","emotionTag":"","confidence":$confidence}]}"""
    private fun row(json: String = payload(), created: String = "[12]") = AiReadAloudRoleCache(
        cacheKey = hashKey(sourceScope), bookUrl = sourceScope, chapterKey = chapter, chapterIndex = 2,
        chapterTitle = "旧标题", contentHash = content.md5, mode = mode, paragraphCount = content.paragraphCount,
        characterHash = "a".repeat(32), voiceHash = "b".repeat(32), segmentsJson = json, createdCharacterIdsJson = created,
        createdAt = 1, updatedAt = 2)
    private fun source(row: AiReadAloudRoleCache) = Projection.SourceProof(Projection.rowDigest(row), sourceScope,
        chapter, content, "v1", row.characterHash, row.voiceHash, true)
    private fun project(row: AiReadAloudRoleCache = row(), proof: Projection.SourceProof = source(row),
                        target: Projection.Current = current, text: List<String> = paragraphs,
                        roles: Map<Long, Projection.RoleMapping> = mapOf(12L to mapping),
                        blocked: Boolean = false, scopes: Map<String, String> = mapOf(sourceScope to targetScope)) =
        Projection.project(row, proof, target, text, scopes, roles, blocked)

    @Test fun exactCommittedCurrentRewritesOnlyProvenIdsAndFutureCasInputs() {
        val original = row()
        val result = project(original) as Projection.Result.Candidate
        assertEquals(hashKey(targetScope), result.row.cacheKey)
        assertEquals(targetScope, result.row.bookUrl)
        assertEquals("当前章", result.row.chapterTitle)
        assertTrue(result.row.segmentsJson.contains("\"characterId\":92"))
        assertTrue(original.segmentsJson.contains("\"characterId\":12"))
        assertEquals("[92]", result.row.createdCharacterIdsJson)
        assertEquals(current.characterHash, result.row.characterHash)
        assertEquals(current.voiceHash, result.row.voiceHash)
        assertEquals(current.ownerToken, result.expectedOwnerToken)
        assertEquals(content, result.expectedContent)
        assertEquals(listOf(mapping), result.expectedRoleMappings)
        assertEquals(1, facts.voiceBindingPolicy)
        assertEquals(1, facts.roleLevelSource)
    }

    @Test fun localEntryOrPriorReceiptAlwaysWinsWithoutReplacingAnything() {
        assertEquals(Projection.Result.LocalWins, project(blocked = true))
        assertEquals(Projection.Result.LocalWins, project(row(json = "invalid"), blocked = true))
    }

    @Test fun staleOrUnprovenChapterContentModeAndNextStayPending() {
        assertTrue(project(proof = source(row()).copy(committedCurrent = false)) is Projection.Result.Pending)
        assertTrue(project( target = current.copy(isCurrent = false)) is Projection.Result.Pending)
        assertTrue(project(target = current.copy(ownerToken = "")) is Projection.Result.Pending)
        assertTrue(project(target = current.copy(chapterUrl = "other")) is Projection.Result.Pending)
        assertTrue(project(target = current.copy(chapterIndex = 3)) is Projection.Result.Pending)
        assertTrue(project(target = current.copy(mode = "other")) is Projection.Result.Pending)
        assertTrue(project(target = current.copy(preprocessVersion = "old")) is Projection.Result.Pending)
        assertTrue(project(text = listOf("甲😀说别的", "乙")) is Projection.Result.Pending)
        assertTrue(project(scopes = emptyMap()) is Projection.Result.Pending)
        assertTrue(project(row = row().copy(status = AiReadAloudRoleCache.STATUS_FALLBACK)) is Projection.Result.Pending)
        val one = Projection.contentProof(listOf("a\nb"))!!
        val two = Projection.contentProof(listOf("a", "b"))!!
        assertEquals(one.md5, two.md5)
        assertNotEquals(one.sha256, two.sha256)
    }

    @Test fun roleIdentityDoesNotGuessByNameOrOverwriteManualChoice() {
        assertTrue(project(roles = emptyMap()) is Projection.Result.Pending)
        assertTrue(project(row = row(json = payload(id = 0L))) is Projection.Result.Pending)
        assertTrue(project(roles = mapOf(12L to mapping.copy(target = mapping.target.copy(uuid = "b".repeat(32))))) is Projection.Result.Pending)
        assertTrue(project(roles = mapOf(12L to mapping.copy(target = mapping.target.copy(scope = "other")))) is Projection.Result.Pending)
        val changed = Projection.roleFactsDigest(facts.copy(voiceBindingPolicy = 0, speechRouteJson = "manual-route"))!!
        assertTrue(project(roles = mapOf(12L to mapping.copy(target = mapping.target.copy(factsDigest = changed)))) is Projection.Result.Pending)
        assertNull(Projection.roleFactsDigest(facts.copy(speechRouteJson = "inconsistent")))
        assertTrue(project(row = row(created = "[12,12]")) is Projection.Result.Pending)
        assertTrue(project(row = row(created = "[13]")) is Projection.Result.Pending)
    }

    @Test fun strictSchemaRejectsCoercionDuplicateUnknownAndInvalidSpans() {
        val invalid = listOf(payload(start = 2), payload(end = 99), payload(confidence = "1.1"), payload(confidence = "NaN"),
            payload().replace("\"schemaVersion\":4", "\"schemaVersion\":4,\"schemaVersion\":4"),
            payload().replace("\"schemaVersion\":4", "\"schemaVersion\":\"4\""),
            payload().replace("\"schemaVersion\":4", "\"schemaVersion\":3"),
            payload().replace("\"characterId\":12", "\"characterId\":12.0"),
            payload().replace("\"roleType\":\"character\"", "\"roleType\":\"unknown\""),
            payload() + " {}", payload().replace("\"schemaVersion\":4", "\"schemaVersion\":4,\"extra\":true"),
            payload().replace("\"start\":0", "\"start\":-1"))
        invalid.forEach { assertTrue(project(row = row(it)) is Projection.Result.Pending) }
        val first = payload().substringAfter("\"segments\":[").dropLast(2)
        val overlap = payload().dropLast(2) + "," + first + "]}"
        assertTrue(project(row = row(overlap)) is Projection.Result.Pending)
        assertTrue(project(proof = source(row()).copy(rowDigest = "0".repeat(64))) is Projection.Result.Pending)
    }

    @Test fun realLocalBytesAndExactReferenceVerifiedWithoutCopying() {
        val root = temp.newFolder("managed").canonicalFile
        val file = File(root, "local.dat")
        val bytes = byteArrayOf(1, 2, 3, 4) // non-media fixture, no protected content
        file.writeBytes(bytes)
        val hash = digest("SHA-256", bytes)
        val identity = "a".repeat(64)
        val ref = Asset.Reference(Asset.Kind.MENU_ICON, "source", identity, "old-name.dat", bytes.size.toLong(), hash)
        val target = Asset.Target(Asset.Kind.MENU_ICON, "source", "local", identity, identity, "local.dat")
        assertTrue(Asset.verifyLocalReferenceForSdk(26, root, ref, target) is Asset.Result.Proven)
        val before = root.list()!!.toList()
        assertEquals(Asset.Result.Pending, Asset.verifyLocalReferenceForSdk(26, root, ref, target.copy(kind = Asset.Kind.BGM)))
        assertEquals(Asset.Result.Pending, Asset.verifyLocalReferenceForSdk(26, root, ref, target.copy(localIdentityDigest = "b".repeat(64))))
        assertEquals(Asset.Result.Pending, Asset.verifyLocalReferenceForSdk(26, root, ref, target, 3))
        assertEquals(Asset.Result.Pending, Asset.verifyLocalReferenceForSdk(26, root, ref.copy(sha256 = "b".repeat(64)), target))
        file.writeBytes(byteArrayOf(8, 7, 6, 5))
        assertEquals(Asset.Result.Pending, Asset.verifyLocalReferenceForSdk(26, root, ref, target))
        assertEquals(before, root.list()!!.toList())
    }

    @Test fun api24And25FailClosedEvenForOtherwiseValidActualBytes() {
        val root = temp.newFolder("api-proof").canonicalFile
        val bytes = byteArrayOf(1, 3, 5)
        File(root, "fixture").writeBytes(bytes)
        val id = "a".repeat(64)
        val ref = Asset.Reference(Asset.Kind.MENU_ICON, "src", id, "fixture", bytes.size.toLong(),
            digest("SHA-256", bytes))
        val target = Asset.Target(ref.kind, "src", "local", id, id, "fixture")
        assertEquals(Asset.Result.Pending, Asset.verifyLocalReferenceForSdk(24, root, ref, target))
        assertEquals(Asset.Result.Pending, Asset.verifyLocalReferenceForSdk(25, root, ref, target))
        assertTrue(Asset.verifyLocalReferenceForSdk(26, root, ref, target) is Asset.Result.Proven)
        assertArrayEquals(bytes, File(root, "fixture").readBytes())
    }

    @Test fun lowerSdkGateLinksWithoutLoadingApi26Implementation() {
        // JVM linkage probe, not Android ART: explicitly reject every attempted load of the
        // API26 implementation, then exercise the same compiled SDK gate in a fresh loader.
        val prefix = Asset::class.java.name
        var blockedLoads = 0
        val loader = object : ClassLoader(Asset::class.java.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name == "$prefix\$Api26Impl") {
                    blockedLoads++
                    throw ClassNotFoundException(name)
                }
                if (!name.startsWith(prefix)) return super.loadClass(name, resolve)
                synchronized(getClassLoadingLock(name)) {
                    val loaded = findLoadedClass(name) ?: run {
                        val bytes = parent.getResourceAsStream(name.replace('.', '/') + ".class")!!.use { it.readBytes() }
                        defineClass(name, bytes, 0, bytes.size)
                    }
                    if (resolve) resolveClass(loaded)
                    return loaded
                }
            }
        }
        val helper = Class.forName(prefix, true, loader)
        val kind = Class.forName("$prefix\$Kind", true, loader)
        val refClass = Class.forName("$prefix\$Reference", true, loader)
        val targetClass = Class.forName("$prefix\$Target", true, loader)
        val icon = kind.enumConstants.first { it.toString() == "MENU_ICON" }
        val identity = "a".repeat(64)
        val bytes = byteArrayOf(1)
        val ref = refClass.getConstructor(kind, String::class.java, String::class.java, String::class.java,
            java.lang.Long.TYPE, String::class.java).newInstance(icon, "src", identity, "x", 1L, digest("SHA-256", bytes))
        val target = targetClass.getConstructor(kind, String::class.java, String::class.java, String::class.java,
            String::class.java, String::class.java).newInstance(icon, "src", "local", identity, identity, "x")
        val root = temp.newFolder("link-probe").canonicalFile
        File(root, "x").writeBytes(bytes)
        val instance = helper.getField("INSTANCE").get(null)
        val gate = helper.declaredMethods.single { it.name.startsWith("verifyLocalReferenceForSdk") && it.parameterCount == 5 }
        assertEquals("Pending", gate.invoke(instance, 24, root, ref, target, 512L).javaClass.simpleName)
        assertEquals("Pending", gate.invoke(instance, 25, root, ref, target, 512L).javaClass.simpleName)
        assertEquals(0, blockedLoads)
    }

    @Test fun pathsCannotEscapeOrAliasActualManagedRoot() {
        val root = temp.newFolder("safe").canonicalFile
        val outside = temp.newFile("outside")
        outside.writeBytes(byteArrayOf(42))
        Files.createSymbolicLink(File(root, "link").toPath(), outside.toPath())
        val ref = Asset.Reference(Asset.Kind.VOICE_PACK_FILE, "src", "a".repeat(64), "old", 1, digest("SHA-256", outside.readBytes()))
        val target = Asset.Target(ref.kind, "src", "local", ref.sourceIdentityDigest, ref.sourceIdentityDigest, "link")
        assertEquals(Asset.Result.Pending, Asset.verifyLocalReferenceForSdk(26, root, ref, target))
        assertEquals(Asset.Result.Pending, Asset.verifyLocalReferenceForSdk(26, root, ref, target.copy(relativePath = "../outside")))
        assertEquals(Asset.Result.Pending, Asset.verifyLocalReferenceForSdk(26, root, ref.copy(relativePath = "https://wrong"), target))
        assertFalse(Asset.validManifestPaths(listOf("file", "file-other", "file/nested")))
        assertFalse(Asset.validManifestPaths(listOf("A/file", "a/FILE")))
        assertFalse(Asset.validManifestPaths(listOf("A/file", "a/other")))
        assertFalse(Asset.validManifestPaths(listOf("a", "a")))
        assertFalse(Asset.validManifestPaths(listOf("a/../file")))
        assertTrue(Asset.validManifestPaths(listOf("a/model.bin", "a/info.json", "b/file.dat")))
    }
}
