package io.legado.app.lib.theme.adapter;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;
import static io.legado.app.lib.theme.adapter.LegacyThemeAdapter.*;

public final class MainTopGlassProfilePolicyTest {
    @Test public void absentAndExplicitProfilesDoNotCoupleWallpaperOrGlobalDefaults() {
        MainTopProfile builtin = resolveMainTop(false, null, null);
        MainTopProfile legacy = resolveMainTop(true, null, null);
        assertEquals(Blur.LOW, builtin.setting.strength);
        assertEquals(39, builtin.setting.opacityPercent);
        assertFalse(builtin.explicit);
        assertEquals(Blur.OFF, legacy.setting.strength);
        assertTrue(legacy.legacyPackageCompatibility);
        MainTopProfile explicit = resolveMainTop(true, "HIGH", 14);
        assertEquals(Blur.HIGH, explicit.setting.strength);
        assertEquals(14, explicit.setting.opacityPercent);
        assertTrue(explicit.explicit);
        assertFalse(explicit.legacyPackageCompatibility);
        assertTrue(resolveMainTop(true, 4, "broken").legacyPackageCompatibility);
        assertEquals(Blur.OFF, resolveMainTop(true, null, 33).setting.strength);
    }

    @Test public void slotSpecificRawSelectionAndOtherPoliciesStayIndependent() {
        Map<String, Object> prefs = new LinkedHashMap<>();
        prefs.put("topBarPackageDay", "old");
        prefs.put("topBarPackageNight", "default");
        prefs.put("uiDesignGlassBlurStrength", "HIGH");
        prefs.put("uiGlassSurface.MAIN_NAV.opacity", 78);
        prefs.put("uiReaderGlassOpacityPercent", 94);
        assertEquals(Blur.OFF, plan(prefs, false, false).glass.get(Surface.MAIN_TOP).strength);
        ThemeAdaptationPlan night = plan(prefs, true, false);
        assertEquals(Blur.LOW, night.glass.get(Surface.MAIN_TOP).strength);
        assertEquals(39, night.glass.get(Surface.MAIN_TOP).opacityPercent);
        assertEquals(78, night.glass.get(Surface.MAIN_NAV).opacityPercent);
        assertEquals(94, night.glass.get(Surface.READER_TOP).opacityPercent);
        prefs.put("uiGlassSurface.MAIN_TOP.blur", "MEDIUM");
        prefs.put("uiGlassSurface.MAIN_TOP.opacity", 23);
        assertEquals(Blur.MEDIUM, plan(prefs, false, false).glass.get(Surface.MAIN_TOP).strength);
        assertEquals(23, plan(prefs, true, false).glass.get(Surface.MAIN_TOP).opacityPercent);
        assertFalse(plan(prefs, true, true).surfacePreferencePermitsHardware(Surface.MAIN_TOP));
        assertFalse(plan(prefs, false, false).active.resources.containsKey(Asset.BACKGROUND));
    }

    private static ThemeAdaptationPlan plan(Map<String,Object> prefs, boolean night, boolean lowRam) {
        SlotData day = new SlotData(Slot.DAY, "day", new byte[] {1}, 0, Collections.emptyMap());
        SlotData dark = new SlotData(Slot.NIGHT, "night", new byte[] {2}, 0, Collections.emptyMap());
        return resolve(new Input(day, dark, "0", night, night, false, lowRam, false,
            36, 1f, 1f, 1f, 0L, prefs));
    }
}
