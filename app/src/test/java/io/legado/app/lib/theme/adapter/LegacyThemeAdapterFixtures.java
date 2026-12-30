package io.legado.app.lib.theme.adapter;

import java.nio.charset.StandardCharsets;
import java.util.*;
import static io.legado.app.lib.theme.adapter.LegacyThemeAdapter.*;

/** Real standalone JVM tests, also callable by the repository's JUnit wrapper. */
public final class LegacyThemeAdapterFixtures {
    private static int checks;
    private static void eq(Object expected, Object actual) {
        checks++; if (!Objects.equals(expected, actual)) throw new AssertionError(expected + " != " + actual);
    }
    private static void expectFailure(Runnable code) {
        checks++; try { code.run(); } catch (IllegalArgumentException | UnsupportedOperationException expected) { return; }
        throw new AssertionError("missing rejection");
    }
    private static SlotData data(Slot s, int font) {
        return new SlotData(s, s.name()+":package-a", ("{\"themeName\":\"X\",\"future\":{\"a\":null},\"slot\":\""+s+"\"}").getBytes(StandardCharsets.UTF_8), font, Collections.emptyMap());
    }
    private static Input input(String mode, boolean sysNight, boolean ctxNight, int sdk, boolean lowRam, boolean reduced, Map<String,Object> p, float context, float platform) {
        return new Input(data(Slot.DAY,8), data(Slot.NIGHT,16),mode,sysNight,ctxNight,"3".equals(mode),lowRam,reduced,sdk,1.25f,context,platform,7654L,p);
    }
    public static void runAll() {
        checks=0;
        Map<String,Object> p = new LinkedHashMap<>();
        for (String mode : Arrays.asList("0","1","2","3","unknown",null)) for (boolean sys : new boolean[]{false,true}) for (boolean ctx : new boolean[]{false,true}) {
            ThemeAdaptationPlan plan=resolve(input(mode,sys,ctx,36,false,false,p,1.25f,1.25f));
            Slot a="2".equals(mode) || !Arrays.asList("1","2","3").contains(mode)&&sys ? Slot.NIGHT : Slot.DAY;
            Slot f="2".equals(mode) || !Arrays.asList("1","2","3").contains(mode)&&ctx ? Slot.NIGHT : Slot.DAY;
            eq(a,plan.active.slot); eq(a==Slot.DAY?Slot.NIGHT:Slot.DAY,plan.inactive.slot); eq(f,plan.fontPreferenceSlot);
            eq(f==Slot.DAY?.8f:1.6f,plan.effectiveFontScale); eq("3".equals(mode),plan.eInk); eq(!"3".equals(mode),plan.smoothRounding);
        }
        for (String mode : Arrays.asList("0","3")) for (String palette: Arrays.asList("EXISTING","SYSTEM","SEED","bogus")) for(int sdk:new int[]{24,30,31,32,33,36}) for(boolean low:new boolean[]{false,true}) for(boolean enabled:new boolean[]{false,true}) {
            p.clear();p.put("uiDesignColorMode",palette);p.put("uiDesignGlass",enabled);
            ThemeAdaptationPlan plan=resolve(input(mode,false,false,sdk,low,true,p,.8f,.8f));
            Palette expected = "3".equals(mode)?Palette.EXISTING:"SEED".equals(palette)?Palette.SEED:"SYSTEM".equals(palette)&&sdk>=31?Palette.SYSTEM:Palette.EXISTING;
            eq(expected,plan.palette); eq(expected==Palette.SYSTEM?7654L:0L,plan.systemFingerprint);
            eq(sdk>=33&&!low&&enabled&&!"3".equals(mode),plan.glassHardwarePermitted); eq(true,plan.reducedMotion);
        }
        p.clear(); p.put("uiDesignSeedArgb",0x02123456);p.put("uiDesignPaletteStyle","bad");p.put("uiDesignEngine","MATERIAL_EXPRESSIVE");
        ThemeAdaptationPlan plan=resolve(input("0",false,false,36,false,false,p,.8f,1.05f));
        eq(0xff123456,plan.seedArgb);eq("TONAL_SPOT",plan.paletteStyle);eq("MATERIAL_EXPRESSIVE",plan.legacyStyleIntent);eq(1.05f,plan.effectiveFontScale);
        for (int n:new int[]{-1,0,7,8,12,16,17}) {p.put("uiDesignFontScale",n);eq(n==-1?1.25f:n>=8&&n<=16?n/10f:.8f,resolve(input("0",false,false,36,false,false,p,1.25f,1.25f)).effectiveFontScale);}
        p.clear(); p.put("uiReaderGlassOpacityPercent",0);p.put("uiGlassSurface.READER_BOTTOM.opacity",100);p.put("uiGlassSurface.READER_BOTTOM.blur","OFF");
        plan=resolve(input("0",false,false,36,false,false,p,.8f,.8f));eq(Blur.MEDIUM,plan.globalBlur);eq(Blur.LOW,plan.glass.get(Surface.READER_TOP).strength);eq(0,plan.glass.get(Surface.READER_BOTTOM).opacityPercent);eq(true,plan.surfacePreferencePermitsHardware(Surface.READER_BOTTOM));
        p.put("uiReaderGlassLinked",false);plan=resolve(input("0",false,false,36,false,false,p,.8f,.8f));eq(100,plan.glass.get(Surface.READER_BOTTOM).opacityPercent);eq(false,plan.surfacePreferencePermitsHardware(Surface.READER_BOTTOM));eq(39,plan.glass.get(Surface.PLAYER_DOCK).opacityPercent);
        p.put("uiDesignGlassBlurStrength","HIGH");p.put("uiGlassSurface.PLAYER_DOCK.opacity",101);p.put("uiGlassSurface.PLAYER_DOCK.blur","unknown");plan=resolve(input("0",false,false,36,false,false,p,.8f,.8f));eq(Blur.HIGH,plan.glass.get(Surface.PLAYER_DOCK).strength);eq(39,plan.glass.get(Surface.PLAYER_DOCK).opacityPercent);
        p.put("uiDesignGlassBlurStrength","OFF");p.put("uiGlassSurface.PLAYER_DOCK.blur","HIGH");
        plan=resolve(input("0",false,false,36,false,false,p,.8f,.8f));eq(false,plan.globalGlassPolicyPermitted());eq(true,plan.surfacePreferencePermitsHardware(Surface.PLAYER_DOCK));
        p.put("uiDesignGlassBlurStrength","HIGH");
        Input snap=input("0",false,false,36,false,false,p,.8f,.8f);p.clear();eq(Blur.HIGH,resolve(snap).globalBlur);expectFailure(()->snap.preferences.clear());
        byte[] raw=snap.day.originalBytes();raw[0]=0;eq((byte)'{',snap.day.originalBytes()[0]);eq(true,new String(snap.day.originalBytes(),StandardCharsets.UTF_8).contains("\"future\":{\"a\":null}"));
        Map<Asset,Resource> r=new EnumMap<>(Asset.class);r.put(Asset.BODY_FONT,new Resource(Slot.NIGHT,"DAY:package-a",Asset.BODY_FONT,AssetState.DEFERRED,"content://example.invalid/font",null));expectFailure(()->new SlotData(Slot.DAY,"DAY:package-a",new byte[]{1},8,r));
        expectFailure(()->new Resource(Slot.DAY,"DAY:package-a",Asset.BODY_FONT,AssetState.VERIFIED_LOCAL,"font", "not-a-sha"));
        r.put(Asset.BODY_FONT,new Resource(Slot.DAY,"DAY:package-a",Asset.BODY_FONT,AssetState.DEFERRED,"missing",null));SlotData slot=new SlotData(Slot.DAY,"DAY:package-a",new byte[]{1},8,r);r.clear();eq(AssetState.DEFERRED,slot.resources.get(Asset.BODY_FONT).state);expectFailure(()->slot.resources.clear());
        expectFailure(()->new Input(data(Slot.DAY,8),data(Slot.NIGHT,16),"3",false,false,false,false,false,36,1f,1f,1f,0,Collections.emptyMap()));
        ThemeAdaptationPlan request=resolve(snap);
        Map<ColorRole,Integer> roles=new EnumMap<>(ColorRole.class);
        for(ColorRole role:ColorRole.values()) roles.put(role,0xff010203+role.ordinal());
        OwnerPaletteSnapshot owned=new OwnerPaletteSnapshot(request,roles);roles.clear();
        eq(ColorRole.values().length,acceptCurrentRoles(request,owned).size());
        expectFailure(()->acceptCurrentRoles(resolve(snap),owned));expectFailure(()->owned.roles.clear());
        System.out.println("PASS: "+checks+" assertions (pure JVM; no Android runtime)");
    }
    public static void main(String[] args) { runAll(); }
}
