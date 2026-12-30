package io.legado.app.lib.theme.adapter;

import java.util.*;
import static io.legado.app.lib.theme.adapter.LegacyThemeAdapter.*;

/** Tests the exact scalar entry called by LegacyThemeRuntimeBridge, not a Compose render. */
public final class LegacyThemeRuntimeFixtures {
    private static int checks;
    private static void eq(Object a,Object b) {
        checks++;
        if (!Objects.equals(a,b)) throw new AssertionError(a+" != "+b);
    }
    public static void main(String[] args) {
        SlotData day=new SlotData(Slot.DAY,"d",new byte[]{1},8,Collections.emptyMap());
        SlotData night=new SlotData(Slot.NIGHT,"n",new byte[]{2},16,Collections.emptyMap());
        for(String engine:new String[]{"MIUIX","MATERIAL_EXPRESSIVE","unknown",null})
        for(String mode:new String[]{"EXISTING","SYSTEM","SEED","unknown",null})
        for(int sdk:new int[]{30,31,32,33,36})
        for(boolean eink:new boolean[]{false,true})
        for(boolean dark:new boolean[]{false,true})
        for(int user:new int[]{-1,0,7,8,12,16,17}) {
            float policy=user==-1?1.25f:user>=8&&user<=16?user/10f:dark&&!eink?1.6f:.8f;
            Map<String,Object> p=new HashMap<>();
            p.put("uiDesignEngine",engine); p.put("uiDesignColorMode",mode);
            p.put("uiDesignFontScale",user);p.put("uiDesignSeedArgb",0x02123456);
            p.put("uiDesignPaletteStyle","VIBRANT");
            boolean effectiveNight=dark&&!eink;
            RuntimePlan runtime=resolveRuntime(effectiveNight,eink,sdk,engine,mode,0x02123456,"VIBRANT",user,policy,policy,1.1f);
            ThemeAdaptationPlan pkg=resolve(new Input(day,night,eink?"3":"0",dark,dark,eink,false,false,sdk,1.25f,policy,1.1f,9L,p));
            eq(pkg.palette,runtime.palette);eq(runtime.palette,resolvePalette(eink,sdk,mode));eq(pkg.legacyStyleIntent,runtime.legacyStyleIntent);
            eq(pkg.paletteStyle,runtime.paletteStyle);eq(pkg.seedArgb,runtime.seedArgb);
            eq(pkg.effectiveFontScale,runtime.effectiveFontScale);eq(pkg.eInk,runtime.eInk);
            eq(effectiveNight,runtime.night);eq(!eink,runtime.smoothRounding);
            eq("MATERIAL_EXPRESSIVE".equals(engine)&&!eink,runtime.expressive);
            eq(eink?Palette.EXISTING:"SYSTEM".equals(mode)&&sdk>=31?Palette.SYSTEM:"SEED".equals(mode)?Palette.SEED:Palette.EXISTING,runtime.palette);
            eq(user==-1||user>=8&&user<=16?policy:1.1f,runtime.effectiveFontScale);
        }
        RuntimePlan mismatch=resolveRuntime(false,false,36,"MIUIX","EXISTING",0,"TONAL_SPOT",0,.8f,1.25f,1.1f);
        eq(.8f,mismatch.effectiveFontScale);
        System.out.println("PASS: "+checks+" runtime scalar assertions; no Android runtime");
    }
}
