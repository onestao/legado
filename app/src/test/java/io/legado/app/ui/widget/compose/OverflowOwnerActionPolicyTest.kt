package io.legado.app.ui.widget.compose

import io.legado.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OverflowOwnerActionPolicyTest {
    @Test
    fun readerAssetsAndAppearanceKitKeepExactTextOnlyOverflowOrderAndLabels() {
        val assets = readerAssetHeaderActions()
        assertEquals(listOf(10, 11, 12), assets.map { it.id })
        assertEquals(R.string.reader_assets_import_folder, assets[0].label)
        assertEquals("刷新", assets[1].literalLabel)
        assertEquals(R.string.help, assets[2].label)
        val appearance = appearanceKitHeaderActions()
        assertEquals(listOf(1, 2, 3, 4), appearance.map { it.id })
        assertEquals(listOf(R.string.appearance_kit_create, R.string.appearance_kit_import,
            R.string.appearance_kit_export, R.string.package_sync_task_title), appearance.map { it.label })
        assertTrue((assets + appearance).all { it.placement == RouteHeaderPlacement.NEVER })
    }

    @Test
    fun dialogItemsRemainTextAndFontDefaultIsOnlyIfRoom() {
        assertEquals(listOf(
            OverflowOwnerAction(R.id.menu_disable_source, R.string.disable_source),
            OverflowOwnerAction(R.id.menu_delete_source, R.string.delete_source),
        ), openUrlHeaderActions())
        assertEquals(listOf(
            OverflowOwnerAction(R.id.menu_default, R.string.default_font,
                placement = RouteHeaderPlacement.IF_ROOM),
            OverflowOwnerAction(R.id.menu_other, R.string.other_folder),
        ), fontHeaderActions())
    }

    @Test
    fun galleryAndCoverCollectionHaveOnlyTheirExistingInlineTextAction() {
        assertEquals(OverflowOwnerAction(0, R.string.cover_collection_import_images,
            placement = RouteHeaderPlacement.ALWAYS), coverDetailHeaderActions().single())
        assertEquals(OverflowOwnerAction(R.id.action_choose_from_gallery, R.string.gallery,
            placement = RouteHeaderPlacement.ALWAYS), qrHeaderActions().single())
    }
}
