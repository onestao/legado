#!/usr/bin/env python3
"""Exact-method verification for the existing native worker and Phase4 groups.

No test execution occurs here. Input reports come from isolated Gradle Test workers.
Stage2 verification policy is unchanged; Phase4 explicitly pins additional methods.
"""
import argparse
import pathlib
import re
import shutil
import struct
import sys
import xml.etree.ElementTree as ET
import zlib

CONFIG = "io.legado.app.ui.config."
READ = "io.legado.app.ui.book.read."
AUDIO = "io.legado.app.ui.book.audio."
EXPLORE = "io.legado.app.ui.main.explore."
MAIN = "io.legado.app.ui.main."


def methods(cls, *names):
    return tuple(f"{cls}.{name}" for name in names)


GROUPS = {
    "stage4-a": (
        *methods(CONFIG + "NativeAiSettingsNavigationTest",
                 "materialLightActualHierarchyAndRouting", "miuixLightActualHierarchyAndRouting",
                 "materialDarkNarrowActualManagement", "miuixDarkNarrowActualManagement"),
        *methods(EXPLORE + "NativeDiscoveryGlobalSelectTest",
                 "materialLightActualSelectors", "miuixLightActualSelectors",
                 "materialDarkNarrowActualSelectors", "miuixDarkNarrowActualSelectors"),
    ),
    "stage4-b": (
        *methods(READ + "NativeReadAloudChapterBrowseTest",
                 "materialActualDaoPagesRemainIndependentOfPlayback",
                 "miuixActualDaoPagesRemainIndependentOfPlaybackDark"),
        *methods(READ + "NativeSpeechRatePopupInteractionTest",
                 "materialTwoRealChipsAndIndependentNativePopups",
                 "miuixTwoRealChipsAndIndependentNativePopupsDark",
                 "smallScreenLargeFontPopupScrollAndDismiss",
                 "inlinePlayerPopupsShareRootAndDismissWithoutClickThrough",
                 "inlineMiuixPlayerPopupsShareRootAndDismissWithoutClickThrough"),
        *methods(AUDIO + "NativeAudioPlayActivityTest",
                 "realMaterialActivityModeAndCatalogBrowseNoPlayback",
                 "realMiuixActivityModeAndCatalogBrowseNoPlayback"),
        *methods(AUDIO + "NativeAudioPlayerScreenTest",
                 "materialLightActualControlsAndCallbackScopes",
                 "miuixDarkActualControlsAndCallbackScopes"),
    ),
    "stage4-c": (
        *methods(READ + "NativeReadAloudVisualReviewTest",
                 "materialRedLightFullPlayerAndInlineRateModals", "materialRedDarkFullPlayerAndInlineRateModals",
                 "miuixLightFullPlayerAndInlineRateModals", "miuixDarkFullPlayerAndInlineRateModals",
                 "materialActiveFluidDrawProbe"),
        *methods(READ + "NativeReadAloudModePagerTest",
                 "materialModesSwipeAndRepeatScene", "miuixModesSwipeAndRepeatSceneDark",
                 "einkNoSwipeAndUnavailableScene", "compactChromeNarrowMaterialLargeFont",
                 "compactChromeLandscapeMiuix"),
        *methods(READ + "config.NativeAudioResourceHomeTest",
                 "materialNativeDestinations", "miuixNativeDestinationsDark"),
    ),
    # The first D worker has the existing 360s cold-start cap; use actual API35
    # first so a cold instrumented SDK dependency is not a blind later timeout.
    "stage4-d": methods(READ + "NativeReadAloudRetainedLifecycleTest",
                        "actualMenuAndPanelOwnSeparateStoresOnApi35",
                        "actualMenuAndPanelOwnSeparateStoresAndDisposePendingResumeBeforeRemount",
                        "activeAppWideCapsuleRetiresOnPauseAndPlaybackUpdatesCannotRemount",
                        "activeAppWideCapsuleRetiresOnPauseOnApi35",
                        "actualReaderPlayerPhaseContinuesWithoutMountWhileBackgrounded",
                        "actualReaderPlayerPhaseContinuesWithoutMountOnApi35",
                        "actualExpandedPlayerHotSwitchKeepsRetainedStoreAndReadingPosition",
                        "actualExpandedPlayerHotSwitchKeepsRetainedStoreOnApi35"),
}
GROUPS["stage4-e"] = methods(MAIN + "NativeMainChromeInteractionTest",
    "miuixCompactNavigationDispatchesRealMenuIds", "miuixStandardNavigationDispatchesRealMenuIds",
    "materialStandardNavigationDispatchesRealMenuIds", "materialCompactDarkNavigationDispatchesRealMenuIds",
    "materialNarrowLargeFontNavigationDispatchesRealMenuIds", "miuixNarrowLargeFontNavigationDispatchesRealMenuIds",
    "materialFiveFloatingLabelsAndRoutes", "miuixFiveFloatingLabelsAndRoutes",
    "themeRepeatedUpdatesAndEngineSwitchKeepOneLiveSubtree")
MAIN_LIFECYCLE = MAIN + "NativeMainChromeInteractionTest.themeRepeatedUpdatesAndEngineSwitchKeepOneLiveSubtree"
GROUP_COUNTS = {"stage4-a": 8, "stage4-b": 11, "stage4-c": 12, "stage4-d": 8, "stage4-e": 9}
# Keep the historical Phase4 GROUPS and CAPTURES unchanged: old diagnostic
# pins consume their exact 66 native/25 core artifacts. Phase6 is separately
# mandatory for new full source runs, not retroactively part of that pin.
PARAGRAPH_EDITOR = READ + "config.NativeParagraphRuleEditComposeTest"
RSS_FAVORITES = "io.legado.app.ui.rss.favorites.NativeRssFavoritesComposeTest"
RSS_FAILURE = "io.legado.app.ui.rss.favorites.NativeRssFavoritesLoadFailureTest"
FILE_MANAGER = "io.legado.app.ui.file.NativeFileManageComposeTest"
BOOKSHELF_MANAGER = "io.legado.app.ui.main.bookshelf.NativeBookshelfManagePhase6Test"
PHASE6_GROUPS = {
    "stage6-a": methods(PARAGRAPH_EDITOR,
        "materialExistingRuleProfessionalFieldsSaveRealRoom",
        "miuixDarkNarrowProfessionalFieldsSaveRealRoom",
        "largeEditorResultAndRecreateKeepExactFieldAndOriginalRoom",
        "pasteInvalidatesStaleSaveAndKeepsIdentityOrder",
        "deletedOrChangedRowCannotBeOverwrittenAndLargeRuleReadOnly",
        "newRuleValidationAndMissingEditorPayloadNeverWriteWrongField"),
    "stage6-b": (
        *methods(RSS_FAVORITES,
            "materialGroupAndExactFavoriteOpenDelete",
            "miuixDarkGroupAndExactFavoriteOpenDelete",
            "groupReorderRemovalRecreationAndRealSwipePreserveIdentity",
            "actualLocalImageRebindToBlankCannotLeakAcrossRows",
            "confirmGroupAndAllCapturedScopeRejectsNewMembership"),
        # This test intentionally closes appDb. The runner launches every
        # method in a fresh Gradle Test worker; never run this with class-wide
        # or another method's filter. Put the closed-Room test last as well.
        *methods(RSS_FAILURE, "actualClosedRoomLoadFailureAndRetryStayExplicit"),
    ),
    "stage6-c": methods(FILE_MANAGER,
        "materialBrowseSearchOpenAndExactConfirmedDelete",
        "miuixDarkFalseDeleteAndDirectoryFailureRetryStayExplicit",
        "samePathReplacementWhileConfirmationOpenCannotDeleteEitherOwner",
        "recreatedBrowserRetainsScopeAndNeverReusesOldConfirmation",
        "staleListingRowAndSymlinkCannotActOutsideCurrentOwner"),
    "stage6-d": methods(BOOKSHELF_MANAGER,
        "materialManageActualRowsSearchSelectionAndGroupWrite",
        "miuixDarkManageActualRowsSearchSelectionAndRecreate",
        "materialStyle1RealPagerAndGroupRailScope",
        "miuixDarkStyle1RealPagerAndGroupRailScope",
        "materialStyle2RealFolderAndBackScope",
        "miuixDarkStyle2RealFolderAndBackScope"),
}
PHASE6_COUNTS = {"stage6-a": 6, "stage6-b": 6, "stage6-c": 5, "stage6-d": 6}
PHASE6_SOURCE_FILES = {
    PARAGRAPH_EDITOR: "app/src/test/java/io/legado/app/ui/book/read/config/NativeParagraphRuleEditComposeTest.kt",
    RSS_FAVORITES: "app/src/test/java/io/legado/app/ui/rss/favorites/NativeRssFavoritesComposeTest.kt",
    RSS_FAILURE: "app/src/test/java/io/legado/app/ui/rss/favorites/NativeRssFavoritesComposeTest.kt",
    FILE_MANAGER: "app/src/test/java/io/legado/app/ui/file/NativeFileManageComposeTest.kt",
    BOOKSHELF_MANAGER: "app/src/test/java/io/legado/app/ui/main/bookshelf/NativeBookshelfManagePhase6Test.kt",
}
PHASE6_CAPTURES = {
    PARAGRAPH_EDITOR + ".materialExistingRuleProfessionalFieldsSaveRealRoom": {
        "paragraph-editor-actual-MATERIAL_EXPRESSIVE-390.png": (390, 820),
    },
    PARAGRAPH_EDITOR + ".miuixDarkNarrowProfessionalFieldsSaveRealRoom": {
        "paragraph-editor-actual-MIUIX-320.png": (320, 640),
    },
    PARAGRAPH_EDITOR + ".largeEditorResultAndRecreateKeepExactFieldAndOriginalRoom": {
        "paragraph-editor-large-return.png": (390, 820),
    },
    RSS_FAVORITES + ".materialGroupAndExactFavoriteOpenDelete": {
        "actual-rss-favorites-MATERIAL_EXPRESSIVE-390.png": (390, 820),
        "actual-rss-favorites-after-group-MATERIAL_EXPRESSIVE-390.png": (390, 820),
    },
    RSS_FAVORITES + ".miuixDarkGroupAndExactFavoriteOpenDelete": {
        "actual-rss-favorites-MIUIX-320.png": (320, 640),
        "actual-rss-favorites-after-group-MIUIX-320.png": (320, 640),
    },
    FILE_MANAGER + ".materialBrowseSearchOpenAndExactConfirmedDelete": {
        "file-manager-search-MATERIAL_EXPRESSIVE-390.png": (390, 820),
    },
    FILE_MANAGER + ".miuixDarkFalseDeleteAndDirectoryFailureRetryStayExplicit": {
        "file-manager-delete-failed-MIUIX-320.png": (320, 640),
        "file-manager-retry-MIUIX-320.png": (320, 640),
    },
    BOOKSHELF_MANAGER + ".materialManageActualRowsSearchSelectionAndGroupWrite": {
        "bookshelf-manage-MATERIAL_EXPRESSIVE-390.png": (390, 820),
    },
    BOOKSHELF_MANAGER + ".miuixDarkManageActualRowsSearchSelectionAndRecreate": {
        "bookshelf-manage-MIUIX-320.png": (320, 640),
    },
    BOOKSHELF_MANAGER + ".materialStyle1RealPagerAndGroupRailScope": {
        "bookshelf-style1-MATERIAL_EXPRESSIVE-390.png": (390, 820),
    },
    BOOKSHELF_MANAGER + ".miuixDarkStyle1RealPagerAndGroupRailScope": {
        "bookshelf-style1-MIUIX-390.png": (390, 820),
    },
    BOOKSHELF_MANAGER + ".materialStyle2RealFolderAndBackScope": {
        "bookshelf-style2-MATERIAL_EXPRESSIVE-390.png": (390, 820),
    },
    BOOKSHELF_MANAGER + ".miuixDarkStyle2RealFolderAndBackScope": {
        "bookshelf-style2-MIUIX-390.png": (390, 820),
    },
}
# Exact semantics/Room/lifecycle tests only. These methods have no authored
# preview captures; XML verifies actual execution but not visual appearance.
# Never grant a class-wide exception, and never promote these to visual proof.
PHASE6_XML_ONLY = {
    *methods(PARAGRAPH_EDITOR,
        "pasteInvalidatesStaleSaveAndKeepsIdentityOrder",
        "deletedOrChangedRowCannotBeOverwrittenAndLargeRuleReadOnly",
        "newRuleValidationAndMissingEditorPayloadNeverWriteWrongField"),
    *methods(RSS_FAVORITES,
        "groupReorderRemovalRecreationAndRealSwipePreserveIdentity",
        "actualLocalImageRebindToBlankCannotLeakAcrossRows",
        "confirmGroupAndAllCapturedScopeRejectsNewMembership"),
    *methods(RSS_FAILURE, "actualClosedRoomLoadFailureAndRetryStayExplicit"),
    *methods(FILE_MANAGER,
        "samePathReplacementWhileConfirmationOpenCannotDeleteEitherOwner",
        "recreatedBrowserRetainsScopeAndNeverReusesOldConfirmation",
        "staleListingRowAndSymlinkCannotActOutsideCurrentOwner"),
}


# E/F are a distinct additive receipt. Keep A-D manifests and historical
# Phase4/legacy consumers exact; an A-D pass alone is not E/F evidence.
CACHE_SCREENS = "io.legado.app.ui.book.cache.NativeCacheScreensPhase6Test"
READER_ASSET_PREVIEW = READ + "config.NativeReaderAssetPreviewComposeTest"
PHASE6_EF_GROUPS = {
    "stage6-e": methods(CACHE_SCREENS,
        "materialOfflineCachePickerRecreationAndExactCancellation",
        "miuixDarkOfflineCacheRejectsWrongPickerToken",
        "materialCacheManageFilteredBatchCancelAndDeleteExactLocalOwner",
        "miuixDarkCacheManageModeSearchAndRecreateKeepExactScope",
        "sameIdentityAfterModeRoundtripAndChangedRouteCannotReuseConfirmation"),
    "stage6-f": methods(READER_ASSET_PREVIEW,
        "materialImagePreviewExactLocalResourceAndRecreateReleasesOldRenderer",
        "miuixDarkNarrowFontPreviewKeepsNativeSampleAndSafeLocalWebView",
        "missingAssetFinishesWithoutNativeRendererOrStoreMutation"),
}
PHASE6_EF_COUNTS = {"stage6-e": 5, "stage6-f": 3}
PHASE6_EF_SOURCE_FILES = {
    CACHE_SCREENS: "app/src/test/java/io/legado/app/ui/book/cache/NativeCacheScreensPhase6Test.kt",
    READER_ASSET_PREVIEW: "app/src/test/java/io/legado/app/ui/book/read/config/NativeReaderAssetPreviewComposeTest.kt",
}
PHASE6_EF_CAPTURES = {
    CACHE_SCREENS + ".materialOfflineCachePickerRecreationAndExactCancellation": {
        "offline-cache-MATERIAL_EXPRESSIVE-390.png": (390, 820),
    },
    CACHE_SCREENS + ".miuixDarkOfflineCacheRejectsWrongPickerToken": {
        "offline-cache-MIUIX-320.png": (320, 640),
    },
    CACHE_SCREENS + ".materialCacheManageFilteredBatchCancelAndDeleteExactLocalOwner": {
        "cache-manage-MATERIAL_EXPRESSIVE-390.png": (390, 820),
    },
    CACHE_SCREENS + ".miuixDarkCacheManageModeSearchAndRecreateKeepExactScope": {
        "cache-manage-MIUIX-320.png": (320, 640),
    },
    READER_ASSET_PREVIEW + ".materialImagePreviewExactLocalResourceAndRecreateReleasesOldRenderer": {
        "reader-asset-preview-material-image.png": (390, 820),
    },
    READER_ASSET_PREVIEW + ".miuixDarkNarrowFontPreviewKeepsNativeSampleAndSafeLocalWebView": {
        "reader-asset-preview-miuix-font.png": (320, 640),
    },
}
PHASE6_EF_XML_ONLY = {
    CACHE_SCREENS + ".sameIdentityAfterModeRoundtripAndChangedRouteCannotReuseConfirmation",
    READER_ASSET_PREVIEW + ".missingAssetFinishesWithoutNativeRendererOrStoreMutation",
}
PHASE6_NATIVE_GROUPS = {**PHASE6_GROUPS, **PHASE6_EF_GROUPS}
PHASE6_NATIVE_CAPTURES = {**PHASE6_CAPTURES, **PHASE6_EF_CAPTURES}
PHASE6_NATIVE_XML_ONLY = PHASE6_XML_ONLY | PHASE6_EF_XML_ONLY
# Additive regression contract: do not reinterpret any previous receipt.
READER_GLASS_PLAN = READ + "ReaderMenuGlassPlanTest"
READER_GLASS_CONTROLLER = READ + "ReaderMenuGlassControllerTest"
READER_GLASS_CHROME = READ + "NativeReaderFloatingChromeTest"
READER_GLASS_GROUPS = {"reader-glass": (
    *methods(READER_GLASS_PLAN, "measuredHighDensitySharedBudget",
        "deterministicPriorityAndFailClosedGeometry", "tintProtectsActualLightAndDarkInkWithoutOpaqueFake"),
    *methods(READER_GLASS_CONTROLLER, "releasesBeforeReallocatingAndRejectsOversizeWithoutChangingDefault"),
    *methods(READER_GLASS_CHROME, "actualFloatingSurfaceAndActions",
        "narrowShortLargeTextAllConfiguredActionsReachable", "actualGlassLayerSoftwareFallbackPreservesActions"),
)}
READER_GLASS_SOURCE_FILES = {cls: "app/src/test/java/" + cls.replace(".", "/") + ".kt"
                             for cls in (READER_GLASS_PLAN, READER_GLASS_CONTROLLER, READER_GLASS_CHROME)}
READER_GLASS_CAPTURES = {
    READER_GLASS_CHROME + ".actualFloatingSurfaceAndActions": {"reader-floating-chrome-360-640.png": (360, 640)},
    READER_GLASS_CHROME + ".narrowShortLargeTextAllConfiguredActionsReachable": {"reader-floating-chrome-280-320.png": (280, 320)},
    READER_GLASS_CHROME + ".actualGlassLayerSoftwareFallbackPreservesActions": {"reader-menu-glass-software-fallback.png": (360, 640)},
}
READER_GLASS_XML_ONLY = set(READER_GLASS_GROUPS["reader-glass"]) - set(READER_GLASS_CAPTURES)
EXACT_NATIVE_GROUPS = {**PHASE6_NATIVE_GROUPS, **READER_GLASS_GROUPS}
EXACT_NATIVE_CAPTURES = {**PHASE6_NATIVE_CAPTURES, **READER_GLASS_CAPTURES}
EXACT_NATIVE_XML_ONLY = PHASE6_NATIVE_XML_ONLY | READER_GLASS_XML_ONLY
ALL_GROUPS = {**GROUPS, **EXACT_NATIVE_GROUPS}

BACKUP_XML_ONLY = ("io.legado.app.help.storage.NativeAiProviderBackupRoundTripTest."
                   "actualZipRestoresOrderDefaultAndExplicitFollowOverTargetOverride")

CORE = {
    EXPLORE + "DiscoverGroupingPolicyTest": {"globalSelectorsRemainIndependentOfOrdinaryGroups"},
    MAIN + "MainChromeGesturePolicyTest": {
        "actualRectOwnsRtlHitAndDisabledNotSelected",
        "requireHorizontalSlopAndSingleChangedDestination",
        "missingOrAmbiguousGeometryFailsClosed",
    },
    AUDIO + "AudioPlayerSeekPolicyTest": {
        "mediaMillisNeverCueIndexAndBoundsAreSafe",
        "rangeUsesOneBasedInputAndActualBookBoundary",
    },
    READ + "ReadAloudPlayerDisplayPolicyTest": {
        "scalesBodyNotItsDefaultAndProtectsLineHeight",
        "boundedPagesCoverEveryIndexExactlyOnce",
        "genuineIndexGapsVolumeAndOrderArePreserved",
        "rejectsStaleBookDuplicateAndOutsidePage",
    },
    READ + "config.SpeechRatePopupPolicyTest": {
        "compositorGateUsesRealWindowCapabilityNotMotionOrHeap",
        "popupLeavesMarginsInSmallAndWideWindows",
        "lightAndDarkGlassAreVisibleAndProtectAllRolesOnExtremeBackdrops",
        "disabledOrImpossibleGlassUsesOpaqueReadableFallback",
        "customColorsArePairedWithoutDependingOnBehindWindowContent",
        "localizedRedAccentRemainsVisibleAndPairedWithoutChangingGlass",
    },
}

# The new real-view capture tests must persist all three independently drawn frames.
# Other Phase4 visual methods retain their original real PNG requirements.
CAPTURES = {}
for engine, night, chapter_method, activity_method in (
    ("MATERIAL_EXPRESSIVE", "false", "materialActualDaoPagesRemainIndependentOfPlayback",
     "realMaterialActivityModeAndCatalogBrowseNoPlayback"),
    ("MIUIX", "true", "miuixActualDaoPagesRemainIndependentOfPlaybackDark",
     "realMiuixActivityModeAndCatalogBrowseNoPlayback"),
):
    CAPTURES[READ + "NativeReadAloudChapterBrowseTest." + chapter_method] = {
        f"native-chapter-browse-{engine}-{night}-{part}.png"
        for part in ("initial", "next-page", "reopened-book")
    }
    CAPTURES[AUDIO + "NativeAudioPlayActivityTest." + activity_method] = {
        f"native-audio-activity-{engine}-{night}-{part}.png"
        for part in ("player", "catalog", "returned")
    }

# Every actual native navigation method writes both measured before/after frames.
MAIN_CAPTURE_DIMS = {}
for method, stem, size in (
    ("miuixCompactNavigationDispatchesRealMenuIds", "MIUIX-compact-light-360dp", (360,63)),
    ("miuixStandardNavigationDispatchesRealMenuIds", "MIUIX-standard-light-360dp", (360,66)),
    ("materialStandardNavigationDispatchesRealMenuIds", "MATERIAL_EXPRESSIVE-standard-light-360dp", (360,80)),
    ("materialCompactDarkNavigationDispatchesRealMenuIds", "MATERIAL_EXPRESSIVE-compact-dark-360dp", (360,63)),
    ("materialNarrowLargeFontNavigationDispatchesRealMenuIds", "MATERIAL_EXPRESSIVE-compact-dark-320dp", (320,63)),
    ("miuixNarrowLargeFontNavigationDispatchesRealMenuIds", "MIUIX-compact-light-320dp", (320,63)),
    ("materialFiveFloatingLabelsAndRoutes", "MATERIAL_EXPRESSIVE-compact-light-390dp", (390,63)),
    ("miuixFiveFloatingLabelsAndRoutes", "MIUIX-compact-dark-390dp", (390,63)),
):
    key = MAIN + "NativeMainChromeInteractionTest." + method
    CAPTURES[key] = {"chrome-" + stem + suffix + ".png" for suffix in ("", "-before")}
    # Actual source fixture uses mdpi and measured 63/66/80px chrome height.
    # Permit only this exact method + filename + source-measured size, not a
    # generic relaxation of the 64px minimum for unrelated UI/device evidence.
    MAIN_CAPTURE_DIMS[key] = {name: size for name in CAPTURES[key]}


def validate_manifest():
    for group, names in GROUPS.items():
        if len(names) != GROUP_COUNTS[group] or len(set(names)) != len(names):
            raise ValueError(f"unexpected exact method count or duplicate in {group}")
    flattened = [name for names in GROUPS.values() for name in names]
    if len(flattened) != len(set(flattened)):
        raise ValueError("duplicate methods across groups")
    if sum(map(len, CORE.values())) != 16 or len(CAPTURES) != 12 or len(MAIN_CAPTURE_DIMS) != 8:
        raise ValueError("unexpected core/capture count")
    if set(MAIN_CAPTURE_DIMS) != set(GROUPS["stage4-e"]) - {MAIN_LIFECYCLE}:
        raise ValueError("unexpected exact Main capture methods")
    if not set(CAPTURES).issubset(GROUPS["stage4-b"] + GROUPS["stage4-e"]):
        raise ValueError("capture belongs to a different group")
    phase6 = [name for names in PHASE6_GROUPS.values() for name in names]
    if ({k: len(v) for k, v in PHASE6_GROUPS.items()} != PHASE6_COUNTS
            or len(phase6) != 23 or len(set(phase6)) != 23 or set(phase6) & set(flattened)):
        raise ValueError("wrong exact Phase6 group/method count or overlap")
    if (set(PHASE6_CAPTURES) & PHASE6_XML_ONLY
            or set(PHASE6_CAPTURES) | PHASE6_XML_ONLY != set(phase6)
            or len(PHASE6_CAPTURES) != 13 or len(PHASE6_XML_ONLY) != 10
            or sum(map(len, PHASE6_CAPTURES.values())) != 16):
        raise ValueError("wrong exact Phase6 visual/XML-only partition")
    if PHASE6_GROUPS["stage6-b"][-1] != RSS_FAILURE + ".actualClosedRoomLoadFailureAndRetryStayExplicit":
        raise ValueError("closed-Room fixture must be its own final worker")

    phase6_ef = [name for names in PHASE6_EF_GROUPS.values() for name in names]
    if ({k: len(v) for k, v in PHASE6_EF_GROUPS.items()} != PHASE6_EF_COUNTS
            or len(phase6_ef) != 8 or len(set(phase6_ef)) != 8
            or set(phase6_ef) & (set(phase6) | set(flattened))):
        raise ValueError("wrong exact Phase6 E/F group/method count or overlap")
    if (set(PHASE6_EF_CAPTURES) & PHASE6_EF_XML_ONLY
            or set(PHASE6_EF_CAPTURES) | PHASE6_EF_XML_ONLY != set(phase6_ef)
            or len(PHASE6_EF_CAPTURES) != 6 or len(PHASE6_EF_XML_ONLY) != 2
            or sum(map(len, PHASE6_EF_CAPTURES.values())) != 6):
        raise ValueError("wrong exact Phase6 E/F visual/XML-only partition")
    if set(PHASE6_EF_SOURCE_FILES) != {name.rsplit(".", 1)[0] for name in phase6_ef}:
        raise ValueError("wrong Phase6 E/F exact source class scope")
    reader_glass = list(READER_GLASS_GROUPS["reader-glass"])
    if (len(reader_glass) != 7 or len(set(reader_glass)) != 7
            or set(reader_glass) & (set(flattened) | set(phase6) | set(phase6_ef))):
        raise ValueError("wrong reader glass regression scope")
    if (set(READER_GLASS_CAPTURES) & READER_GLASS_XML_ONLY
            or set(READER_GLASS_CAPTURES) | READER_GLASS_XML_ONLY != set(reader_glass)
            or len(READER_GLASS_CAPTURES) != 3 or len(READER_GLASS_XML_ONLY) != 4
            or set(READER_GLASS_SOURCE_FILES) != {m.rsplit(".", 1)[0] for m in reader_glass}):
        raise ValueError("wrong reader glass visual/XML contract")


def validate_phase6_source(root, groups=PHASE6_GROUPS, sources=PHASE6_SOURCE_FILES):
    """Verify these exact Kotlin test declarations in the checked-out source.
    This is a manifest consistency check only, not Android execution evidence.
    """
    for cls, path in sources.items():
        simple = cls.rsplit(".", 1)[1]
        text = (pathlib.Path(root) / path).read_text()
        # All authored test classes are top-level. Restrict the
        # declaration lookup to that precise class, not the whole shared file.
        starts = list(re.finditer(r"(?m)^class (\w+)\s*[{(:]", text))
        matches = [i for i, match in enumerate(starts) if match.group(1) == simple]
        if len(matches) != 1:
            raise ValueError(f"missing or duplicate Phase6 source class: {cls}")
        i = matches[0]
        part = text[starts[i].start():starts[i + 1].start() if i + 1 < len(starts) else len(text)]
        declared = re.findall(r"(?m)^    @Test(?:[ \t]+@Config\([^)]*\))?\s+fun\s+(\w+)\s*\(", part)
        expected = {m.rsplit(".", 1)[1] for group in groups.values() for m in group
                    if m.rsplit(".", 1)[0] == cls}
        if len(declared) != len(expected) or set(declared) != expected:
            raise ValueError(f"wrong exact Phase6 source method declarations: {cls}")


def validate_phase6_ef_source(root):
    """Separate E/F source declaration manifest; never Android execution proof."""
    validate_phase6_source(root, PHASE6_EF_GROUPS, PHASE6_EF_SOURCE_FILES)


def validate_reader_glass_source(root):
    validate_phase6_source(root, READER_GLASS_GROUPS, READER_GLASS_SOURCE_FILES)


def case_failed(case):
    return any(case.find(tag) is not None for tag in ("failure", "error", "skipped", "assumption"))


def report_cases(report, strict):
    root = ET.parse(report).getroot()
    for key in ("failures", "errors", "skipped"):
        if int(root.attrib.get(key, "0")) != 0:
            raise ValueError(f"{report.name}: {key}={root.attrib[key]}")
    cases = list(root.iter("testcase"))
    if strict and "tests" in root.attrib and int(root.attrib["tests"]) != len(cases):
        raise ValueError(f"{report.name}: XML tests count differs from testcase nodes")
    return cases


def validate_png(image, strict, exact_size=None):
    data = image.read_bytes()
    if not data.startswith(b"\x89PNG\r\n\x1a\n") or len(data) <= 1000:
        raise ValueError(f"invalid screenshot {image.name}")
    # The original Stage2 gate used magic/size; preserve that condition verbatim.
    # Phase4 adds structural validation, not a claim of GPU or real-phone screenshot.
    if not strict:
        return
    pos = 8
    seen_header = seen_pixels = seen_end = False
    while pos + 12 <= len(data):
        length, kind = struct.unpack_from(">I4s", data, pos)
        end = pos + 12 + length
        if end > len(data):
            raise ValueError(f"truncated screenshot chunk {image.name}")
        body = data[pos + 8:pos + 8 + length]
        crc = struct.unpack_from(">I", data, pos + 8 + length)[0]
        if zlib.crc32(kind + body) & 0xffffffff != crc:
            raise ValueError(f"invalid screenshot CRC {image.name}")
        if not seen_header:
            if kind != b"IHDR" or length != 13:
                raise ValueError(f"invalid screenshot header {image.name}")
            width, height = struct.unpack_from(">II", body)
            # This exception is a per-method named, source-derived exact size,
            # not a lower minimum for other captures. Keep all PNG checks.
            if exact_size is not None:
                if (width, height) != exact_size:
                    raise ValueError(f"invalid exact screenshot size {image.name}: {width}x{height}, expected {exact_size[0]}x{exact_size[1]}")
            elif not (64 <= width <= 4096 and 64 <= height <= 4096):
                raise ValueError(f"invalid screenshot size {image.name}: {width}x{height}")
            seen_header = True
        elif kind == b"IHDR":
            raise ValueError(f"repeated screenshot header {image.name}")
        elif kind == b"IDAT":
            seen_pixels = seen_pixels or length > 0
        elif kind == b"IEND":
            if length or end != len(data):
                raise ValueError(f"invalid screenshot end {image.name}")
            seen_end = True
            break
        pos = end
    if not (seen_header and seen_pixels and seen_end):
        raise ValueError(f"incomplete screenshot {image.name}")


def verify_native(folder, cls, method, group):
    key = f"{cls}.{method}"
    strict = group != "stage2"
    if strict and key not in ALL_GROUPS[group]:
        raise ValueError(f"method not in exact {group} gate: {key}")
    reports = sorted((folder / "xml").glob("TEST-*.xml"))
    if not reports:
        print("FAIL: no fresh JUnit XML, see actual Gradle log")
        return 3
    tests = []
    for report in reports:
        tests.extend(report_cases(report, strict))
    if len(tests) != 1:
        raise ValueError(f"expected exactly one executed test, actual {len(tests)}")
    test = tests[0]
    if test.get("classname") != cls or test.get("name") != method:
        raise ValueError(f"unexpected testcase {test.attrib}")
    if case_failed(test):
        raise ValueError("failed/error/skipped/assumption")
    images = sorted((folder / "previews").glob("*.png"))
    # No class-wide exception. The existing Stage2 ZIP method, eight exact
    # retained-store methods and one exact Main theme lifecycle stress are XML-only.
    nonvisual = ((group == "stage2" and key == BACKUP_XML_ONLY)
                 or (group == "stage4-d" and key in GROUPS["stage4-d"])
                 or (group == "stage4-e" and key == MAIN_LIFECYCLE)
                 or (group in EXACT_NATIVE_GROUPS and key in EXACT_NATIVE_XML_ONLY))
    if not images and not nonvisual:
        raise ValueError("no actual PNG evidence")
    required = CAPTURES.get(key, set())
    if not required.issubset({image.name for image in images}):
        raise ValueError(f"missing exact independently drawn capture(s): {sorted(required - {image.name for image in images})}")
    if group in EXACT_NATIVE_GROUPS:
        expected_names = set(EXACT_NATIVE_CAPTURES.get(key, {}))
        if {image.name for image in images} != expected_names:
            raise ValueError(f"wrong exact Phase6 capture set: {key}, expected {sorted(expected_names)}")
    for image in images:
        exact_size = (EXACT_NATIVE_CAPTURES.get(key, {}).get(image.name) if group in EXACT_NATIVE_GROUPS
                      else MAIN_CAPTURE_DIMS.get(key, {}).get(image.name) if group == "stage4-e" else None)
        validate_png(image, strict, exact_size)
    print("PASS exact executed method", cls, method, "screenshots", len(images))
    return 0


def verify_core(xml_dir, result):
    if any(result.glob("TEST-*.xml")):
        raise ValueError("refuse stale core verification destination")
    for cls, expected in CORE.items():
        report = xml_dir / f"TEST-{cls}.xml"
        shutil.copy2(report, result)
        cases = report_cases(report, True)
        if (len(cases) != len(expected) or {case.get("name") for case in cases} != expected
                or any(case.get("classname") != cls or case_failed(case) for case in cases)):
            raise ValueError(f"missing, duplicate, skipped or wrong-class core methods: {cls}")
        for case in cases:
            print("PASS exact executed core method", cls, case.get("name"))
    return 0


def main():
    validate_manifest()
    parser = argparse.ArgumentParser()
    sub = parser.add_subparsers(dest="action", required=True)
    listing = sub.add_parser("methods")
    listing.add_argument("group", choices=ALL_GROUPS)
    native = sub.add_parser("native")
    native.add_argument("folder", type=pathlib.Path)
    native.add_argument("cls")
    native.add_argument("method")
    native.add_argument("group", choices=("stage2", *ALL_GROUPS))
    core = sub.add_parser("core")
    core.add_argument("xml_dir", type=pathlib.Path)
    core.add_argument("result", type=pathlib.Path)
    args = parser.parse_args()
    try:
        if args.action == "methods":
            print("\n".join(ALL_GROUPS[args.group]))
            return 0
        if args.action == "native":
            return verify_native(args.folder, args.cls, args.method, args.group)
        return verify_core(args.xml_dir, args.result)
    except (OSError, ValueError, ET.ParseError, struct.error) as exc:
        print(f"FAIL: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
