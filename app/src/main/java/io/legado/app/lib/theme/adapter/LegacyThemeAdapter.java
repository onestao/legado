package io.legado.app.lib.theme.adapter;

import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Data-only bridge. No preference writes, resource I/O, provider or renderer ownership. */
public final class LegacyThemeAdapter {
    private LegacyThemeAdapter() {}
    public enum Slot { DAY, NIGHT }
    public enum Palette { EXISTING, SYSTEM, SEED }
    public enum Surface { READER_TOP, READER_BOTTOM, PLAYER_DOCK, PLAYER_SHEET, MAIN_NAV, MAIN_TOP }
    public enum Blur { OFF, LOW, MEDIUM, HIGH }
    public enum Asset { BACKGROUND, BOOK_INFO_BACKGROUND, PANEL_BACKGROUND, BODY_FONT, TITLE_FONT }
    public enum AssetState { ABSENT, VERIFIED_LOCAL, DEFERRED }
    /** Exact explicitly assigned Compose legacy role subset; remaining tonal roles stay owner-generated. */
    public enum ColorRole { PRIMARY, ON_PRIMARY, SURFACE_TINT, BACKGROUND, ON_BACKGROUND, SURFACE,
        ON_SURFACE, SURFACE_VARIANT, ON_SURFACE_VARIANT, SURFACE_CONTAINER, SURFACE_CONTAINER_LOW,
        SURFACE_CONTAINER_HIGH, SURFACE_CONTAINER_HIGHEST, SURFACE_CONTAINER_LOWEST, OUTLINE, OUTLINE_VARIANT }
    /** The caller computes this with the actual existing scheme/color owner, never raw Config strings.
     * A new scheme request requires a fresh snapshot. This value cannot authorize a glass frame. */
    public static final class OwnerPaletteSnapshot {
        public final ThemeAdaptationPlan request;
        public final Map<ColorRole, Integer> roles;
        public OwnerPaletteSnapshot(ThemeAdaptationPlan request, Map<ColorRole, Integer> roles) {
            this.request = Objects.requireNonNull(request);
            EnumMap<ColorRole,Integer> copy = new EnumMap<>(ColorRole.class); copy.putAll(roles);
            for (ColorRole role : ColorRole.values()) Objects.requireNonNull(copy.get(role), "missing color role " + role);
            this.roles = Collections.unmodifiableMap(copy);
        }
    }
    /** Refuse a palette from any prior request even when names/values happen to match. */
    public static Map<ColorRole,Integer> acceptCurrentRoles(ThemeAdaptationPlan request, OwnerPaletteSnapshot candidate) {
        if (candidate.request != request) throw new IllegalArgumentException("stale theme request");
        return candidate.roles;
    }

    /** Exact raw document bytes are owned by the caller. Preserve, never rewrite from a derived spec. */
    public static final class SlotData {
        public final Slot slot;
        public final String ownerId; // canonical package/slot identity, not display name
        private final byte[] original;
        public final int runtimeFontScale; // actual preference slot, not stored Config nullable field
        public final Map<Asset, Resource> resources;
        public SlotData(Slot slot, String ownerId, byte[] original, int runtimeFontScale,
                        Map<Asset, Resource> resources) {
            this.slot = Objects.requireNonNull(slot); this.ownerId = Objects.requireNonNull(ownerId);
            if (ownerId.trim().isEmpty()) throw new IllegalArgumentException("ownerId");
            this.original = Objects.requireNonNull(original).clone(); this.runtimeFontScale = runtimeFontScale;
            EnumMap<Asset, Resource> copy = new EnumMap<>(Asset.class);
            copy.putAll(Objects.requireNonNull(resources));
            for (Map.Entry<Asset, Resource> e : copy.entrySet()) {
                Resource resource = Objects.requireNonNull(e.getValue());
                if (!ownerId.equals(resource.ownerId) || slot != resource.slot || e.getKey() != resource.role)
                    throw new IllegalArgumentException("wrong resource owner/slot/role");
            }
            this.resources = Collections.unmodifiableMap(copy);
        }
        public byte[] originalBytes() { return original.clone(); }
    }
    /** Caller must independently prove local canonical path ownership and digest before VERIFIED_LOCAL.
     * No path is opened by this adapter. Missing data is deferred, not removed or guessed. */
    public static final class Resource {
        public final Slot slot; public final String ownerId; public final Asset role;
        public final AssetState state; public final String reference, sha256;
        public Resource(Slot slot, String ownerId, Asset role, AssetState state, String reference, String sha256) {
            this.slot = Objects.requireNonNull(slot); this.ownerId = Objects.requireNonNull(ownerId);
            this.role = Objects.requireNonNull(role); this.state = Objects.requireNonNull(state);
            this.reference = reference; this.sha256 = sha256;
            if (state == AssetState.VERIFIED_LOCAL && (reference == null || reference.trim().isEmpty()
                    || sha256 == null || !sha256.matches("[0-9a-f]{64}")))
                throw new IllegalArgumentException("verified asset requires identity and SHA-256");
        }
    }
    public static final class GlassSetting {
        public final Blur strength; public final int opacityPercent;
        private GlassSetting(Blur strength, int opacityPercent) { this.strength = strength; this.opacityPercent = opacityPercent; }
    }
    /** One shared scalar MAIN_TOP policy; package wallpaper and colors are separate data. */
    public static final class MainTopProfile {
        public final GlassSetting setting;
        public final boolean explicit, legacyPackageCompatibility;
        private MainTopProfile(GlassSetting setting, boolean explicit, boolean legacyPackageCompatibility) {
            this.setting = setting; this.explicit = explicit;
            this.legacyPackageCompatibility = legacyPackageCompatibility;
        }
    }
    public static boolean customTopPackageSelected(Object rawSelection) {
        String name = string(rawSelection);
        return name != null && !name.trim().isEmpty() && !"default".equals(name);
    }
    public static MainTopProfile resolveMainTop(boolean customPackageSelected, Object rawBlur, Object rawOpacity) {
        Blur explicitBlur = enumValue(Blur.class, rawBlur, null);
        int explicitOpacity = percent(rawOpacity, -1);
        boolean explicit = explicitBlur != null || explicitOpacity >= 0;
        return new MainTopProfile(new GlassSetting(
                explicitBlur != null ? explicitBlur : customPackageSelected ? Blur.OFF : Blur.LOW,
                explicitOpacity >= 0 ? explicitOpacity : 39), explicit, customPackageSelected && !explicit);
    }
    public static final class Input {
        public final SlotData day, night;
        public final String themeMode;
        public final boolean systemNight, contextNight, eInk, lowRam, reducedMotion;
        public final int sdk;
        public final float systemFontScale, contextFontScale, platformFontScale;
        public final long systemPaletteFingerprint;
        public final Map<String, Object> preferences;
        public Input(SlotData day, SlotData night, String themeMode, boolean systemNight, boolean contextNight,
                     boolean eInk, boolean lowRam, boolean reducedMotion, int sdk, float systemFontScale, float contextFontScale,
                     float platformFontScale, long systemPaletteFingerprint, Map<String, Object> preferences) {
            this.day = Objects.requireNonNull(day); this.night = Objects.requireNonNull(night);
            if (day.slot != Slot.DAY || night.slot != Slot.NIGHT) throw new IllegalArgumentException("slot mismatch");
            if (eInk != "3".equals(themeMode)) throw new IllegalArgumentException("incoherent theme generation");
            this.themeMode = themeMode; this.systemNight = systemNight; this.contextNight = contextNight;
            this.eInk = eInk; this.lowRam = lowRam; this.reducedMotion = reducedMotion; this.sdk = sdk;
            this.systemFontScale = scale(systemFontScale); this.contextFontScale = scale(contextFontScale);
            this.platformFontScale = scale(platformFontScale); this.systemPaletteFingerprint = systemPaletteFingerprint;
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : preferences.entrySet()) {
                Object v = entry.getValue(); // Only known scalar runtime keys; arbitrary JSON remains in raw bytes.
                if (knownRuntimeKey(entry.getKey()) && (v == null || v instanceof String || v instanceof Integer || v instanceof Boolean))
                    copy.put(entry.getKey(), v);
            }
            this.preferences = Collections.unmodifiableMap(copy);
        }
    }
    /** Adaptation plan, not render-ready colors. Not a second theme renderer. Color/contrast roles stay with existing resolved color owner;
     * old engine name is preserved as data/style intent only, never an instruction to mount another shell. */
    public static final class ThemeAdaptationPlan {
        public final SlotData active, inactive;
        public final Slot fontPreferenceSlot;
        public final Palette palette;
        public final String legacyStyleIntent, paletteStyle;
        public final int seedArgb;
        public final long systemFingerprint;
        public final boolean eInk, reducedMotion, smoothRounding, glassHardwarePermitted;
        public final Blur globalBlur;
        public final float effectiveFontScale;
        public final Map<Surface, GlassSetting> glass;
        private ThemeAdaptationPlan(Input in, Slot activeSlot, Slot fontSlot, Palette palette, String style,
                                  String paletteStyle, int seed, boolean eInk, boolean hardware, float font,
                                  Map<Surface, GlassSetting> glass) {
            active = activeSlot == Slot.DAY ? in.day : in.night; inactive = activeSlot == Slot.DAY ? in.night : in.day;
            fontPreferenceSlot = fontSlot; this.palette = palette; legacyStyleIntent = style; this.paletteStyle = paletteStyle;
            seedArgb = seed; systemFingerprint = palette == Palette.SYSTEM ? in.systemPaletteFingerprint : 0L;
            this.eInk = eInk; reducedMotion = eInk || in.reducedMotion; smoothRounding = !eInk;
            glassHardwarePermitted = hardware; effectiveFontScale = font;
            globalBlur = enumValue(Blur.class, in.preferences.get("uiDesignGlassBlurStrength"), Blur.MEDIUM);
            this.glass = Collections.unmodifiableMap(new EnumMap<>(glass));
        }
        /** Primitive hardware permission plus per-surface preference only. Some callers also consult globalBlur;
         * opacity 100 may optically suppress blur. Never a claim of actual glass rendering. */
        public boolean surfacePreferencePermitsHardware(Surface surface) { return glassHardwarePermitted && glass.get(surface).strength != Blur.OFF; }
        public boolean globalGlassPolicyPermitted() { return glassHardwarePermitted && globalBlur != Blur.OFF; }
    }
    /** Small scalar plan for a live Compose root. This never needs package bytes or assets.
     * The owner supplies its observed settings and already-resolved Android font policy. */
    public static final class RuntimePlan {
        public final Palette palette;
        public final String legacyStyleIntent, paletteStyle;
        public final int seedArgb;
        public final boolean night, eInk, expressive, smoothRounding;
        public final float effectiveFontScale;
        private RuntimePlan(Palette palette, String style, String paletteStyle, int seed, boolean night,
                            boolean eInk, float font) {
            this.palette = palette; legacyStyleIntent = style; this.paletteStyle = paletteStyle;
            seedArgb = seed; this.night = night; this.eInk = eInk;
            expressive = "MATERIAL_EXPRESSIVE".equals(style) && !eInk;
            smoothRounding = !eInk; effectiveFontScale = font;
        }
    }

    /** Shared scheme / provider / density policy. The package adapter and live root both use it.
     * Resolved policy font scale is intentionally separate from the observed user override: the
     * existing Android wrapper owns theme-slot and actual system-scale selection. */
    public static RuntimePlan resolveRuntime(boolean night, boolean eInk, int sdk,
            String engine, String colorMode, int seedArgb, String rawStyle, int uiFontScale,
            float resolvedPolicyFontScale, float contextFontScale, float platformFontScale) {
        String style = "MATERIAL_EXPRESSIVE".equals(engine) ? "MATERIAL_EXPRESSIVE" : "MIUIX";
        Palette palette = resolvePalette(eInk, sdk, colorMode);
        String paletteStyle = "NEUTRAL".equals(rawStyle) || "VIBRANT".equals(rawStyle) || "EXPRESSIVE".equals(rawStyle)
                ? rawStyle : "TONAL_SPOT";
        int userScale = uiFontScale == -1 || tenScale(uiFontScale) ? uiFontScale : 0;
        float font = userScale != 0 || Math.abs(contextFontScale - resolvedPolicyFontScale) > .001f
                ? resolvedPolicyFontScale : platformFontScale;
        return new RuntimePlan(palette, style, paletteStyle, seedArgb | 0xff000000, night, eInk, font);
    }

    /** Both legacy View getters and the current Compose plan consume this exact policy. */
    public static Palette resolvePalette(boolean eInk, int sdk, String colorMode) {
        Palette value = eInk ? Palette.EXISTING : enumValue(Palette.class, colorMode, Palette.EXISTING);
        return value == Palette.SYSTEM && sdk < 31 ? Palette.EXISTING : value;
    }

    private static String string(Object value) { return value instanceof String ? (String)value : null; }

    public static ThemeAdaptationPlan resolve(Input in) {
        Slot active = slot(in.themeMode, in.systemNight), fontSlot = slot(in.themeMode, in.contextNight);
        boolean eInk = in.eInk;
        Map<String, Object> p = in.preferences;
        int userScale = integer(p.get("uiDesignFontScale"), 0);
        if (userScale != -1 && !tenScale(userScale)) userScale = 0;
        int themeScale = (fontSlot == Slot.DAY ? in.day : in.night).runtimeFontScale;
        float policy = userScale == -1 ? in.systemFontScale : tenScale(userScale) ? userScale / 10f :
                tenScale(themeScale) ? themeScale / 10f : in.systemFontScale;
        RuntimePlan runtime = resolveRuntime(active == Slot.NIGHT, eInk, in.sdk,
                string(p.get("uiDesignEngine")), string(p.get("uiDesignColorMode")),
                integer(p.get("uiDesignSeedArgb"), 0xff6750a4), string(p.get("uiDesignPaletteStyle")),
                userScale, policy, in.contextFontScale, in.platformFontScale);
        boolean hardware = in.sdk >= 33 && !eInk && !in.lowRam && bool(p.get("uiDesignGlass"), true);
        EnumMap<Surface, GlassSetting> glass = new EnumMap<>(Surface.class);
        for (Surface surface : Surface.values()) {
            if (surface == Surface.MAIN_TOP) {
                Object selection = p.get(active == Slot.NIGHT ? "topBarPackageNight" : "topBarPackageDay");
                glass.put(surface, resolveMainTop(customTopPackageSelected(selection),
                        p.get("uiGlassSurface.MAIN_TOP.blur"), p.get("uiGlassSurface.MAIN_TOP.opacity")).setting);
                continue;
            }
            boolean reader = surface == Surface.READER_TOP || surface == Surface.READER_BOTTOM;
            Surface effective = reader && bool(p.get("uiReaderGlassLinked"), true) ? Surface.READER_TOP : surface;
            String prefix = "uiGlassSurface." + effective.name();
            Blur blur = enumValue(Blur.class, p.get(prefix + ".blur"), enumValue(Blur.class, p.get("uiDesignGlassBlurStrength"), Blur.LOW));
            int opacity = percent(p.get(prefix + ".opacity"), reader ? percent(p.get("uiReaderGlassOpacityPercent"), 39) : 39);
            glass.put(surface, new GlassSetting(blur, opacity));
        }
        return new ThemeAdaptationPlan(in, active, fontSlot, runtime.palette, runtime.legacyStyleIntent,
                runtime.paletteStyle, runtime.seedArgb, runtime.eInk, hardware, runtime.effectiveFontScale, glass);
    }
    private static boolean knownRuntimeKey(String key) {
        if (key == null) return false;
        switch (key) {
            case "uiDesignEngine": case "uiDesignColorMode": case "uiDesignSeedArgb": case "uiDesignPaletteStyle":
            case "uiDesignGlass": case "uiDesignFontScale": case "uiDesignGlassBlurStrength":
            case "uiReaderGlassOpacityPercent": case "uiReaderGlassLinked":
            case "topBarPackageDay": case "topBarPackageNight": return true;
            default: for (Surface s : Surface.values()) {
                String prefix = "uiGlassSurface." + s.name();
                if (key.equals(prefix + ".blur") || key.equals(prefix + ".opacity")) return true;
            } return false;
        }
    }
    private static Slot slot(String mode, boolean systemNight) {
        if ("1".equals(mode) || "3".equals(mode)) return Slot.DAY;
        if ("2".equals(mode)) return Slot.NIGHT;
        return systemNight ? Slot.NIGHT : Slot.DAY;
    }
    private static float scale(float scale) {
        if (Float.isNaN(scale) || Float.isInfinite(scale) || scale <= 0) throw new IllegalArgumentException("invalid font scale snapshot");
        return scale;
    }
    private static boolean tenScale(int n) { return n >= 8 && n <= 16; }
    private static int integer(Object v, int fallback) { return v instanceof Integer ? (Integer)v : fallback; }
    private static boolean bool(Object v, boolean fallback) { return v instanceof Boolean ? (Boolean)v : fallback; }
    private static int percent(Object v, int fallback) { int n = integer(v, -1); return n >= 0 && n <= 100 ? n : fallback; }
    private static <E extends Enum<E>> E enumValue(Class<E> type, Object raw, E fallback) {
        if (!(raw instanceof String)) return fallback;
        try { return Enum.valueOf(type, (String)raw); } catch (IllegalArgumentException e) { return fallback; }
    }
}
