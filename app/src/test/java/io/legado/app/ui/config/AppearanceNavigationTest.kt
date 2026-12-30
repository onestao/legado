package io.legado.app.ui.config

import org.junit.Assert.*
import org.junit.Test

class AppearanceNavigationTest {
    @Test fun everyGroupUsesActualSingleParentStack() {
        val overview = AppearanceNavigation.initial(null)
        assertEquals(listOf(AppearanceNavRoute.OVERVIEW), overview)
        for (section in AppearanceSection.entries) {
            val pushed = AppearanceNavigation.push(overview, section)
            assertEquals(2, pushed.size)
            assertEquals(section, pushed.last().section)
            assertSame(pushed, AppearanceNavigation.push(pushed, section))
            assertEquals(overview, AppearanceNavigation.pop(pushed))
            // Preview/cancel does not invoke pop: the committed stack remains intact.
            assertEquals(section, pushed.last().section)
        }
    }

    @Test fun directSearchRootKeepsExternalReturnAndRestoresExactChild() {
        for (section in AppearanceSection.entries) {
            val direct = AppearanceNavigation.initial(section)
            assertSame(direct, AppearanceNavigation.pop(direct))
            assertEquals(section, direct.single().section)
            val overviewChild = AppearanceNavigation.push(AppearanceNavigation.initial(null), section)
            assertEquals(overviewChild,
                AppearanceNavigation.restore(overviewChild.map { it.name }, direct))
            assertEquals(direct, AppearanceNavigation.restore(listOf("invalid"), direct))
            assertEquals(direct, AppearanceNavigation.restore(emptyList(), direct))
            assertEquals(direct, AppearanceNavigation.restore(listOf("THEMES","FONTS"), direct))
        }
    }
    @Test fun aCategorySearchIsFulfilledByItsExactDestinationNotASettingAction() {
        assertTrue(AppearanceNavigation.isDestinationTarget(AppearanceNavRoute.OVERVIEW, AppearanceSettingsRoutes.OVERVIEW_KEY))
        assertFalse(AppearanceNavigation.isDestinationTarget(AppearanceNavRoute.OVERVIEW, AppearanceSettingsRoutes.KIT_MANAGE))
        for (section in AppearanceSection.entries) {
            val route = AppearanceNavRoute.forSection(section)
            assertTrue(AppearanceNavigation.isDestinationTarget(route, " ${section.routeKey} "))
            assertFalse(AppearanceNavigation.isDestinationTarget(route, AppearanceSettingsRoutes.OVERVIEW_KEY))
            assertFalse(AppearanceNavigation.isDestinationTarget(route, AppearanceSettingsRoutes.KIT_MANAGE))
            assertFalse(AppearanceNavigation.isDestinationTarget(route, null))
        }
    }
}
