package io.legado.app.ui.book.read

import org.junit.Assert.*
import io.legado.app.ui.widget.compose.menuicon.MenuIconLocalAsset
import org.junit.Test

class ReaderMenuCoilMigrationPolicyTest {
    private val layout = ReadMenuButtonConfig.defaultLayout()
    private val search = layout.firstRow.first()

    @Test fun samePathRevisionAndActualResetGenerationAreBothRequestIdentity() {
        val previous = ReaderMenuIconRequest("/legacy.svg", 1, 100)
        assertEquals(previous, ReaderMenuIconRequest("/legacy.svg", 1, 100))
        assertNotEquals(previous, ReaderMenuIconRequest("/legacy.svg", 2, 100))
        assertNotEquals(previous, ReaderMenuIconRequest("/legacy.svg", 1, 101))
        assertNotEquals(previous, ReaderMenuIconRequest("/managed-new.svg", 1, 100))
    }

    @Test fun historicalDefaultMigrationPreservesIconAndTitleOverrides() {
        val night = layout.firstRow.first { it.id == ReadMenuButtonConfig.Builtin.NIGHT_THEME }
        val bubble = layout.firstRow.first { it.id == ReadMenuButtonConfig.Builtin.BUBBLE }
        val oldRows = layout.copy(
            firstRow = layout.firstRow.filterNot { it == bubble }.map {
                if (it == night) it.copy(titleOverride = "Night custom", iconPath = "/day.png",
                    nightIconPath = "/night.svg") else it
            },
        )
        val migrated = ReadMenuButtonConfig.normalized(oldRows)
        assertEquals(layout.firstRow.map { it.id }, migrated.firstRow.map { it.id })
        val retained = migrated.firstRow.first { it.id == night.id }
        assertEquals("Night custom", retained.titleOverride)
        assertEquals("/day.png", readerMenuIconPath(retained, null, false))
        assertEquals("/night.svg", readerMenuIconPath(retained, null, true))
    }

    @Test fun commitOnlyExactTargetRowAndPreserveLatestOtherRow() {
        val editedOther = layout.secondRow.toMutableList().apply { this[0] = this[0].copy(iconPath = "/other.svg") }
        val actual = layout.copy(secondRow = editedOther)
        val nextRef = search.copy(iconPath = "/menu-icon-content.svg")
        val proposed = ReadMenuButtonConfig.proposeIconReplacement(actual, 0, layout.firstRow, search, nextRef)!!
        assertEquals(nextRef, proposed.firstRow.first())
        assertEquals(editedOther, proposed.secondRow)
        assertNull(ReadMenuButtonConfig.proposeIconReplacement(proposed, 0, layout.firstRow, search, nextRef))
        assertNull(ReadMenuButtonConfig.proposeIconReplacement(actual, 0, layout.firstRow, search,
            nextRef.copy(id = ReadMenuButtonConfig.Builtin.CATALOG)))
        val cleared = ReadMenuButtonConfig.proposeIconReplacement(proposed, 0, proposed.firstRow, nextRef, search)!!
        assertEquals(search, cleared.firstRow.first())
        assertEquals(editedOther, cleared.secondRow)
    }


    @Test fun failedPreferenceCommitRestoresExactPriorMemoryAndRawValue() {
        // Android SharedPreferences immediately updates its memory map even
        // when the subsequent disk commit returns false.
        for (prior in listOf<String?>(null, "", "{  \"old\": true }")) {
            var memory = prior
            val writes = mutableListOf<String?>()
            val result = ReadMenuButtonConfig.persistIconValue(prior, "new layout") { value ->
                writes += value
                memory = value
                writes.size == 2
            }
            assertEquals(ReadMenuButtonConfig.IconCommit.FAILED, result)
            assertEquals(listOf("new layout", prior), writes)
            assertEquals(prior, memory)
        }
    }

    @Test fun failedRollbackIsExplicitlyUncertainAndNeverReportedSuccessful() {
        val prior = "original"
        var memory: String? = prior
        var writes = 0
        val uncertain = ReadMenuButtonConfig.persistIconValue(prior, "proposed") {
            writes++
            memory = it
            false // both commits fail after changing the map
        }
        assertEquals(ReadMenuButtonConfig.IconCommit.FAILED_ROLLBACK_UNCERTAIN, uncertain)
        assertEquals(2, writes)
        assertEquals(prior, memory)
        val committed = ReadMenuButtonConfig.persistIconValue(prior, "proposed") {
            memory = it
            true
        }
        assertEquals(ReadMenuButtonConfig.IconCommit.COMMITTED, committed)
        assertEquals("proposed", memory)
    }

    @Test fun exactManagedReceiptSurvivesReopenButNotResetOrLegacyMutation() {
        val digest = "a".repeat(64)
        val directory = "/app/readMenuIcons"
        val path = "$directory/menu-icon-$digest.png"
        val asset = MenuIconLocalAsset(path, "sha256:$digest:100:20")
        val owner = ReaderMenuIconReceiptOwner().apply { reset(7) }
        val current = ReaderMenuIconRequest(path, 1, 7)
        assertNull(owner.receipt(current))
        assertEquals(digest, readerMenuManagedHash(directory, path))
        assertNull(readerMenuManagedHash("/other", path))
        assertNull(readerMenuManagedHash(directory, "$directory/icon_123.png"))
        owner.update(current, ReaderMenuAssetResolution(asset, verifiedManaged = true))
        // Another real mount with the exact generation and content address
        // can start the shared loader at the retained identity before IO.
        assertEquals(asset, owner.receipt(current.copy()))
        assertNull(owner.receipt(current.copy(revision = 2)))
        assertNull(owner.receipt(current.copy(path = "$directory/other.png")))
        owner.update(current, null) // active revalidation discovers missing/corrupt address
        assertNull(owner.receipt(current))
        val legacyPath = "$directory/icon_123.png"
        val legacyAsset = MenuIconLocalAsset(legacyPath, "sha256:$digest:100:20")
        val legacy = ReaderMenuIconRequest(legacyPath, 1, 7)
        owner.update(legacy, ReaderMenuAssetResolution(legacyAsset, verifiedManaged = false))
        assertNull(owner.receipt(legacy))
        owner.update(current, ReaderMenuAssetResolution(asset, verifiedManaged = true))
        owner.reset(8)
        owner.update(current, ReaderMenuAssetResolution(asset, verifiedManaged = true)) // late old result
        assertFalse(owner.isCurrent(current))
        assertNull(owner.receipt(current))
        assertNull(owner.receipt(current.copy(generation = 8)))
    }
}
