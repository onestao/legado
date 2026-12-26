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
APPEARANCE_UI = MAIN + "NativeBVisualPagesTest"
APPEARANCE_ROUTE = MAIN + "NativeMyExploreInteractionTest"
APPEARANCE_PACKAGE = "io.legado.app.help.config.NativeAppearancePackageCompatibilityTest"
APPEARANCE_PREF = CONFIG + "UiDesignSettingsRoundTripTest"
GLASS_SURFACE_PREF = CONFIG + "UiGlassSurfacePreferencesTest"
APPEARANCE_CONTRACT = CONFIG + "compose.FullPageSettingsContractTest"
OPACITY_BACKUP = "io.legado.app.help.storage.ReaderOpacityBackupTest"
OPACITY_POLICY = "io.legado.app.ui.widget.compose.LegadoBackdropPolicyTest"
OPACITY_RATE = READ + "config.ReaderSpeechRateOpacityTest"
AI_BATCH_CORE = "io.legado.app.help.ai.AiProviderDefaultRoutingTest"
AI_BATCH_UI = CONFIG + "NativeAiBatchDeleteTest"
APPEARANCE_GROUPS = {
    "appearance-ui": (
        # First worker receives existing cold-start allowance; load real SDK35
        # before the rest rather than risk a blind dependency timeout.
        *methods(APPEARANCE_UI,"materialActualAppearanceFragmentApi35","miuixActualAppearanceFragmentApi35",
          "materialAppearanceSearchRoutesToEffectsWithoutToggling",
          "miuixAppearanceSearchRoutesToEffectsWithoutToggling", "actualReaderOpacityPickerCommitsOnlyConfirmAndResetsDefault",
          "materialActualAppearanceHost","miuixActualAppearanceHost","materialActualAppearanceDark","miuixActualAppearanceLight"),
        *methods(APPEARANCE_ROUTE,"materialUnifiedAppearancePageAndRoutes","miuixUnifiedAppearancePageAndRoutes"),
        *methods(APPEARANCE_PACKAGE,"legacyDayAndNightPackagesKeepOriginalFieldsAssetsAndIndependentReaderGlass",
          "legacyRedGzipStillMapsBothThemesAndEncryptedPrivateFormatStaysRejected"),
    ),
    "appearance-policy": (
        *methods(READER_GLASS_PLAN,"explicitOpacityKeepsLegacyAndNeverReducesRequestedMinimum"),
        *methods(OPACITY_BACKUP,"readerOpacityFollowsThemeIgnoreAndTypedPrivatePreferencePath"),
        *methods(APPEARANCE_PREF,"readerOpacityIsIndependentTypedAndLegacyAbsent"),
        *methods(GLASS_SURFACE_PREF,"defaultsLegacyFallbackAndCorruptTypes",
          "readerLinkPreservesVisibleValuesAndIndependentWrites",
          "differentSurfacesResetDoNotChangeExistingPreferences"),
        *methods(OPACITY_POLICY,"explicitReaderOpacityIsMinimumAndLegacySolverUnchangedAcrossTheRange",
          "explicitReaderOpacityChecksActualTextAndControlColorsAgainstEverySourceCorner"),
        *methods(OPACITY_RATE,"explicitReaderPopupOpacityKeepsContrastAndDoesNotClampHighValuesToLegacy"),
        *methods(APPEARANCE_CONTRACT,"appearanceOldFieldsResolveOneCanonicalDestinationAndQuickControlsStayOnOverview"),
        *methods(AI_BATCH_CORE,"batchDeleteRefusesCurrentAndSceneReferencesAndRechecksBeforeCommit",
         "batchProviderCommitRejectsChangedMembershipAndPreservesUnrelatedEdit",
         "batchModelCommitRejectsChangedOwnerAndIgnoresMatchingForeignLabel"),
    ),
    "ai-batch-ui": methods(AI_BATCH_UI,
        "materialProviderBatchSelectionAndExactDelete","miuixProviderBatchSelectionAndExactDelete",
        "materialModelBatchSelectionAndScopedDelete","miuixModelBatchSelectionAndScopedDelete"),
}
APPEARANCE_SOURCE_FILES = {cls: "app/src/test/java/" + cls.replace(".","/") + ".kt"
    for cls in {m.rsplit(".",1)[0] for group in APPEARANCE_GROUPS.values() for m in group}}
APPEARANCE_CAPTURES = {
    APPEARANCE_UI+".materialAppearanceSearchRoutesToEffectsWithoutToggling": {"actual-appearance-effects-MATERIAL_EXPRESSIVE.png":(390,820)},
    APPEARANCE_UI+".miuixAppearanceSearchRoutesToEffectsWithoutToggling": {"actual-appearance-effects-MIUIX.png":(390,820)},
    APPEARANCE_UI+".actualReaderOpacityPickerCommitsOnlyConfirmAndResetsDefault": {
        "actual-reader-opacity-picker-high-MIUIX.png":(390,820),"actual-reader-opacity-default-MIUIX.png":(390,820)},
    APPEARANCE_UI+".materialActualAppearanceHost":{"actual-appearance-MATERIAL_EXPRESSIVE-light.png":(390,820)},
    APPEARANCE_UI+".miuixActualAppearanceHost":{"actual-appearance-MIUIX-dark.png":(390,820)},
    APPEARANCE_UI+".materialActualAppearanceDark":{"actual-appearance-MATERIAL_EXPRESSIVE-dark.png":(390,820)},
    APPEARANCE_UI+".miuixActualAppearanceLight":{"actual-appearance-MIUIX-light.png":(390,820)},
    APPEARANCE_ROUTE+".materialUnifiedAppearancePageAndRoutes":{"appearance-MATERIAL_EXPRESSIVE-top.png":(420,820)},
    APPEARANCE_ROUTE+".miuixUnifiedAppearancePageAndRoutes":{"appearance-MIUIX-top.png":(420,820)},
}
for engine,method in (("MATERIAL_EXPRESSIVE","materialActualAppearanceFragmentApi35"),("MIUIX","miuixActualAppearanceFragmentApi35")):
    required={f"actual-appearance-fragment-{engine}-api35.png":(390,820)}
    required.update({f"actual-appearance-fragment-{engine}-{mode}-api35.png":(390,820)
                     for mode in ("SYSTEM","EXISTING","SEED")})
    if engine=="MIUIX":required[f"actual-appearance-fragment-dynamic-switch-{engine}-api35.png"]=(390,820)
    APPEARANCE_CAPTURES[APPEARANCE_UI+"."+method]=required
for engine, prefix in (("MATERIAL_EXPRESSIVE","material"),("MIUIX","miuix")):
    for scope,method in (("provider","ProviderBatchSelectionAndExactDelete"),("model","ModelBatchSelectionAndScopedDelete")):
        APPEARANCE_CAPTURES[AI_BATCH_UI+"."+prefix+method] = {
            f"ai-batch-{scope}-{state}-{engine}.png":(390,844) for state in ("selection","confirmation")}
APPEARANCE_XML_ONLY = {m for group in APPEARANCE_GROUPS.values() for m in group} - set(APPEARANCE_CAPTURES)
PROVIDER_PRESET_UI = CONFIG + "NativeAiProviderPresetTest"
PROVIDER_PRESET_POLICY = "io.legado.app.help.ai.AiProviderPresetsTest"
PROVIDER_PRESET_PERSISTENCE = "io.legado.app.help.ai.AiProviderPresetPersistenceTest"
PROVIDER_PRESET_GROUPS = {
    "provider-preset-ui": methods(PROVIDER_PRESET_UI,
        "materialActualPresetSearchCancelAndEditableSave",
        "miuixActualPresetSearchCancelAndEditableSave",
        "actualPresetLocalFetchAndStaleSelectionDoesNotRetarget"),
    "provider-preset-policy": (*methods(PROVIDER_PRESET_POLICY,
        "catalogPresetIdsAreUniqueAndRegionsRemainDistinct",
        "knownAndCustomVersionedEndpointsPreserveConfiguredOriginAndFullEndpoint",
        "workspaceTemplateAndUntrustedHostsNeverBecomeNativeCatalog",
        "listModelsFiltersExplicitNonTextAndPreservesUnknownAcrossPages",
        "workspaceCatalogUsesBoundedSameHostPagesAndExactModelIds",
        "claudeNativeCatalogUsesVersionAndKeyWithoutBearerAndPages",
        "catalogRejectsRedirectAndRedactsErrorsWithoutSecondRequest",
        "catalogRejectsRepeatedCursorAndUnboundedPayload",
        "catalogCancellationStopsWithoutFallbackOrRetry",
        "glmListUnavailableUsesExplicitErrorAndNeverCrossesOrigin"),
        *methods(PROVIDER_PRESET_PERSISTENCE,"exactProviderSaveRejectsStaleRemovalAndRetainsOtherAccount",
          "distinctNamedAccountsAllowedButAmbiguousNewPresetNotMerged",
          "exactModelAppendPreservesExistingDefaultReferencesAndRejectsStaleScope")),
}
PROVIDER_PRESET_CAPTURES = {
    PROVIDER_PRESET_UI + "." + method: {
        f"ai-provider-presets-{engine}.png": (390,820),
        f"ai-provider-preset-edit-{engine}.png": (390,820),
    }
    for engine,method in (
        ("MATERIAL_EXPRESSIVE","materialActualPresetSearchCancelAndEditableSave"),
        ("MIUIX","miuixActualPresetSearchCancelAndEditableSave"),
    )
}
PROVIDER_PRESET_XML_ONLY = {m for group in PROVIDER_PRESET_GROUPS.values() for m in group} - set(PROVIDER_PRESET_CAPTURES)
PROVIDER_PRESET_SOURCE_FILES = {cls: "app/src/test/java/" + cls.replace(".","/") + ".kt"
    for cls in {m.rsplit(".",1)[0] for group in PROVIDER_PRESET_GROUPS.values() for m in group}}
PLAYER_CATALOG_UI = AUDIO + "NativeAudioCatalogStabilityTest"
PLAYER_ACQUISITION_POLICY = READ + "PlayerBackdropAcquisitionTest"
PLAYER_CATALOG_GROUPS = {"player-catalog-ui": (*methods(PLAYER_CATALOG_UI,
    "materialCatalogPagingKeepsFrameAndBackground","miuixCatalogPagingKeepsFrameAndBackground"),
    *methods(PLAYER_ACQUISITION_POLICY,"onlyActualNewGenerationMayRevealAndMissImmediatelyResets"))}
PLAYER_CATALOG_CAPTURES = {
    PLAYER_CATALOG_UI + "." + method: {
        f"audio-catalog-{engine}-{stage}.png":(360,720)
        for stage in ("initial","loading","last-page")
    }
    for engine,method in (
      ("MATERIAL_EXPRESSIVE","materialCatalogPagingKeepsFrameAndBackground"),
      ("MIUIX","miuixCatalogPagingKeepsFrameAndBackground"))
}
PLAYER_CATALOG_SOURCE_FILES = {cls: "app/src/test/java/" + cls.replace(".","/") + ".kt"
    for cls in (PLAYER_CATALOG_UI,PLAYER_ACQUISITION_POLICY)}
PLAYER_CATALOG_XML_ONLY = set(PLAYER_CATALOG_GROUPS["player-catalog-ui"]) - set(PLAYER_CATALOG_CAPTURES)
ENGINE_ARCHIVE_GROUPS = {"engine-archive-ui": methods(APPEARANCE_UI,
    "materialActualEngineArchiveNavigationAndRestore", "miuixActualEngineArchiveNavigationAndRestore")}
ENGINE_ARCHIVE_CAPTURES = {
    APPEARANCE_UI + "." + method: {
        f"actual-engine-available-{engine}.png": (390,820),
        f"actual-engine-archive-{engine}.png": (390,820),
    }
    for engine,method in (
        ("MATERIAL_EXPRESSIVE","materialActualEngineArchiveNavigationAndRestore"),
        ("MIUIX","miuixActualEngineArchiveNavigationAndRestore"),
    )
}
# Predictive Back is additive. These are real AndroidX dispatcher / retained
# UI assertions in software hosts only, not a platform edge-gesture receipt.
PREDICTIVE_BINDING = "io.legado.app.ui.widget.compose.NativePredictiveBackBindingTest"
PREDICTIVE_MAIN = MAIN + "NativeMainRootBackTest"
PREDICTIVE_RATE = READ + "NativeSpeechRatePopupInteractionTest"
PREDICTIVE_SEARCH = "io.legado.app.ui.book.search.NativeSearchBookPreviewBackTest"
PREDICTIVE_PLAYER = READ + "NativePlayerSheetPredictiveBackTest"
PREDICTIVE_GROUPS = {
    "predictive-binding": methods(PREDICTIVE_BINDING,
        "actualDispatchedProgressCancelAndPressUseAttachedOwner",
        "disabledAndDisposedInterceptorsLeaveDispatcherFallback",
        "routeReplacementDuringNativeGestureNeverCommitsNewDestination",
        "detachingAndReattachingMovesOnlyCallbackToNewWindowOwner",
        "motionDisabledAndReentrantCommitDoNotDoubleNavigate",
        "lifecycleStopRollsBackAndDisablesUntilFreshStart",
        "actualComponentDialogOwnsBackWithoutDispatchingBehindActivity",
        "legacyApiOrdinaryPressDoesNotRequireProgress"),
    "predictive-main": methods(PREDICTIVE_MAIN,
        "actualFolderAndTabCancelCommitAndQuietRootRelease",
        "actualSidebarRevealCancelCommitAndStaleTerminalLease",
        "actualSettingRoutesReleaseNativeRootAndRetainWindowOwner",
        "actualQuietOrdinaryRootsAndEinkFallback"),
    "predictive-rate": methods(PREDICTIVE_RATE,
        "materialGlobalRateNativeProgressCancelAndCommit",
        "miuixGlobalRateNativeProgressCancelAndCommit",
        "einkGlobalRateNativeProgressDoesNotAnimate"),
    "predictive-player": methods(PREDICTIVE_PLAYER,
        "actualMaterialTimerSheetReverseCancelCommitAndStaleExpansion",
        "actualMiuixTimerSheetReverseCancelCommitAndStaleExpansion"),
    "predictive-search": methods(PREDICTIVE_SEARCH,
        "materialRealSearchPreviewCancelReverseAndCommit",
        "miuixRealSearchPreviewCancelReverseAndCommit",
        "einkRealSearchPreviewHasNoProgressMotion",
        "replacedRealPreviewSameUrlDoesNotReceiveStaleBack",
        "actualSearchPreviewEmptyRefillConsumesStaleTerminal"),
}
PREDICTIVE_COUNTS = {"predictive-binding":8,"predictive-main":4,"predictive-rate":3,"predictive-player":2,"predictive-search":5}
PREDICTIVE_XML_ONLY = {m for names in PREDICTIVE_GROUPS.values() for m in names}
PREDICTIVE_CORE = {
    "io.legado.app.ui.widget.compose.PredictiveBackGestureSessionTest": {
        "nativeProgressMayReverseAndNeverCommitsBeforeTerminalPress",
        "cancellationAndLifecycleInvalidationNeverNavigate",
        "routeReplacementOrTemporaryDisableCannotCommitNewOwner",
        "reducedMotionKeepsTerminalSemanticsWithoutVisualProgress",
        "malformedProgressAndUnknownEdgeCannotCreateUnsafeVisualState",
        "legacyButtonPressAndDisabledFallthroughRemainIndependent",
    },
    MAIN + "MainRootBackPolicyTest": {
        "realChildRoutesAlwaysPrecedeExitPolicy",
        "defaultDoubleBackAndActivePlaybackPreserveCommittedExitBehavior",
        "onlyQuietKnownRootWithOptOutReleasesNativeSystemBack",
    },
    MAIN + "MainSidebarBackVisualTest": {
        "actualPanelOffsetDeterminesDirectionAndScrimRemainsIndependent",
        "unsettledOrInvalidPanelGeometryDoesNotTakeAnimationOwnership",
        "sharedNativeSessionRejectsReopenedSidebarAndSameNamedReplacementRoute",
    },
}
PREDICTIVE_SOURCE_FILES = {cls: "app/src/test/java/" + cls.replace(".", "/") + ".kt"
    for cls in (PREDICTIVE_BINDING, PREDICTIVE_MAIN, PREDICTIVE_RATE, PREDICTIVE_SEARCH, PREDICTIVE_PLAYER, *PREDICTIVE_CORE)}
PLAYER_UNDERLAP_UI = READ + "NativePlayerDockUnderlapTest"
PLAYER_UNDERLAP_GROUPS = {"player-underlap-ui": methods(PLAYER_UNDERLAP_UI,
    "materialLightRealStripGeometryGradientAndTouch",
    "miuixDarkRealStripGeometryGradientAndTouch",
    "underlapPolicyAndAccessibleClearViewportBoundaries")}
PLAYER_UNDERLAP_CAPTURES = {
  PLAYER_UNDERLAP_UI+".materialLightRealStripGeometryGradientAndTouch":{"player-underlap-MATERIAL_EXPRESSIVE-false.png":(360,720)},
  PLAYER_UNDERLAP_UI+".miuixDarkRealStripGeometryGradientAndTouch":{"player-underlap-MIUIX-true.png":(360,720)},
}
PLAYER_UNDERLAP_XML_ONLY = set(PLAYER_UNDERLAP_GROUPS["player-underlap-ui"]) - set(PLAYER_UNDERLAP_CAPTURES)
PLAYER_UNDERLAP_SOURCE_FILES = {PLAYER_UNDERLAP_UI:"app/src/test/java/"+PLAYER_UNDERLAP_UI.replace(".","/")+".kt"}
ROLE_UX_UI = READ + "NativeCharacterRoleUxTest"
ROLE_UX_GROUPS = {"role-popup-ui": methods(ROLE_UX_UI,
    "materialLightChapterPopupAndLibrary",
    "miuixDarkLargeFontChapterPopupAndLibrary",
    "roleReturnLeaseRequiresExactLiveChapterAndIsOneShot")}
ROLE_UX_CAPTURES = {
    ROLE_UX_UI+".materialLightChapterPopupAndLibrary":{
        "role-popup-MATERIAL_EXPRESSIVE-false.png":(390,844),
        "role-library-MATERIAL_EXPRESSIVE-false.png":(390,844)},
    ROLE_UX_UI+".miuixDarkLargeFontChapterPopupAndLibrary":{
        "role-popup-MIUIX-true.png":(390,844),
        "role-library-MIUIX-true.png":(390,844)},
}
ROLE_UX_XML_ONLY=set(ROLE_UX_GROUPS["role-popup-ui"])-set(ROLE_UX_CAPTURES)
ROLE_UX_SOURCE_FILES={ROLE_UX_UI:"app/src/test/java/"+ROLE_UX_UI.replace(".","/")+".kt"}
EXACT_NATIVE_GROUPS = {**ROLE_UX_GROUPS, **PHASE6_NATIVE_GROUPS, **READER_GLASS_GROUPS, **APPEARANCE_GROUPS, **PROVIDER_PRESET_GROUPS, **PLAYER_CATALOG_GROUPS, **ENGINE_ARCHIVE_GROUPS, **PREDICTIVE_GROUPS, **PLAYER_UNDERLAP_GROUPS}
EXACT_NATIVE_CAPTURES = {**ROLE_UX_CAPTURES, **PHASE6_NATIVE_CAPTURES, **READER_GLASS_CAPTURES, **APPEARANCE_CAPTURES, **PROVIDER_PRESET_CAPTURES, **PLAYER_CATALOG_CAPTURES, **ENGINE_ARCHIVE_CAPTURES, **PLAYER_UNDERLAP_CAPTURES}
EXACT_NATIVE_XML_ONLY = ROLE_UX_XML_ONLY | PHASE6_NATIVE_XML_ONLY | READER_GLASS_XML_ONLY | APPEARANCE_XML_ONLY | PROVIDER_PRESET_XML_ONLY | PLAYER_CATALOG_XML_ONLY | PREDICTIVE_XML_ONLY | PLAYER_UNDERLAP_XML_ONLY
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
    appearance=[m for group in APPEARANCE_GROUPS.values() for m in group]
    if ({g:len(v) for g,v in APPEARANCE_GROUPS.items()} != {"appearance-ui":13,"appearance-policy":13,"ai-batch-ui":4}
            or len(set(appearance))!=30 or set(appearance)&(set(flattened)|set(phase6)|set(phase6_ef)|set(reader_glass))):
        raise ValueError("wrong appearance or batch AI exact additive scope")
    if (set(APPEARANCE_CAPTURES)&APPEARANCE_XML_ONLY or set(APPEARANCE_CAPTURES)|APPEARANCE_XML_ONLY!=set(appearance)
          or len(APPEARANCE_CAPTURES)!=15 or len(APPEARANCE_XML_ONLY)!=15):
        raise ValueError("wrong appearance exact visual/XML partition")
    provider=[m for group in PROVIDER_PRESET_GROUPS.values() for m in group]
    if ({g:len(v) for g,v in PROVIDER_PRESET_GROUPS.items()} != {"provider-preset-ui":3,"provider-preset-policy":13}
            or len(set(provider)) != 16 or set(provider)&(set(flattened)|set(phase6)|set(phase6_ef)|set(reader_glass)|set(appearance))):
        raise ValueError("wrong exact additive supplier preset scope")
    if (set(PROVIDER_PRESET_CAPTURES)&PROVIDER_PRESET_XML_ONLY
            or set(PROVIDER_PRESET_CAPTURES)|PROVIDER_PRESET_XML_ONLY!=set(provider)
            or len(PROVIDER_PRESET_CAPTURES)!=2 or len(PROVIDER_PRESET_XML_ONLY)!=14
            or sum(map(len,PROVIDER_PRESET_CAPTURES.values()))!=4):
        raise ValueError("wrong exact supplier preset visual/XML partition")
    catalog=set(PLAYER_CATALOG_GROUPS["player-catalog-ui"])
    if (len(catalog)!=3 or catalog&(set(flattened)|set(phase6)|set(phase6_ef)|set(reader_glass)|set(appearance)|set(provider))
            or set(PLAYER_CATALOG_CAPTURES)&PLAYER_CATALOG_XML_ONLY or set(PLAYER_CATALOG_CAPTURES)|PLAYER_CATALOG_XML_ONLY!=catalog
            or len(PLAYER_CATALOG_CAPTURES)!=2 or len(PLAYER_CATALOG_XML_ONLY)!=1 or sum(map(len,PLAYER_CATALOG_CAPTURES.values()))!=6):
        raise ValueError("wrong exact player catalog scope or capture partition")
    archive=set(ENGINE_ARCHIVE_GROUPS["engine-archive-ui"])
    if (len(archive)!=2 or archive&(set(flattened)|set(phase6)|set(phase6_ef)|set(reader_glass)|set(appearance)|set(provider)|catalog)
            or set(ENGINE_ARCHIVE_CAPTURES)!=archive or sum(map(len,ENGINE_ARCHIVE_CAPTURES.values()))!=4):
        raise ValueError("wrong exact engine archive scope or capture partition")
    prior = set(flattened)|set(phase6)|set(phase6_ef)|set(reader_glass)|set(appearance)|set(provider)|catalog|archive
    predictive = [m for names in PREDICTIVE_GROUPS.values() for m in names]
    core = {f"{cls}.{name}" for cls,names in PREDICTIVE_CORE.items() for name in names}
    if ({g:len(v) for g,v in PREDICTIVE_GROUPS.items()}!=PREDICTIVE_COUNTS
            or len(predictive)!=22 or len(set(predictive))!=22 or set(predictive)&prior
            or set(predictive)!=PREDICTIVE_XML_ONLY or set(predictive)&set(EXACT_NATIVE_CAPTURES)
            or sorted(map(len,PREDICTIVE_CORE.values()))!=[3,3,6] or len(core)!=12
            or core&(prior|set(predictive)|{f"{cls}.{m}" for cls,ms in CORE.items() for m in ms})
            or set(PREDICTIVE_SOURCE_FILES)!={m.rsplit(".",1)[0] for m in set(predictive)|core}):
        raise ValueError("wrong exact predictive native/core scope or XML-only partition")
    underlap=set(PLAYER_UNDERLAP_GROUPS["player-underlap-ui"])
    if (len(underlap)!=3 or underlap&(prior|set(predictive)|core)
            or set(PLAYER_UNDERLAP_CAPTURES)&PLAYER_UNDERLAP_XML_ONLY
            or set(PLAYER_UNDERLAP_CAPTURES)|PLAYER_UNDERLAP_XML_ONLY!=underlap
            or len(PLAYER_UNDERLAP_CAPTURES)!=2 or len(PLAYER_UNDERLAP_XML_ONLY)!=1
            or sum(map(len,PLAYER_UNDERLAP_CAPTURES.values()))!=2):
        raise ValueError("wrong exact player underlap method/capture partition")
    role=set(ROLE_UX_GROUPS["role-popup-ui"])
    if (len(role)!=3 or role&(prior|set(predictive)|core|underlap)
            or set(ROLE_UX_CAPTURES)&ROLE_UX_XML_ONLY
            or set(ROLE_UX_CAPTURES)|ROLE_UX_XML_ONLY!=role
            or len(ROLE_UX_CAPTURES)!=2 or len(ROLE_UX_XML_ONLY)!=1
            or sum(map(len,ROLE_UX_CAPTURES.values()))!=4):
        raise ValueError("wrong exact role popup method/capture partition")



def validate_role_ux_source(root):
    validate_phase6_source(root,ROLE_UX_GROUPS,ROLE_UX_SOURCE_FILES)


def validate_player_underlap_source(root):
    validate_phase6_source(root,PLAYER_UNDERLAP_GROUPS,PLAYER_UNDERLAP_SOURCE_FILES)


def validate_predictive_source(root):
    """Pin every declaration; shared rate class includes all five historical tests."""
    expected = {cls:set(names) for cls,names in PREDICTIVE_CORE.items()}
    for method in PREDICTIVE_XML_ONLY | {m for m in GROUPS["stage4-b"] if m.startswith(PREDICTIVE_RATE+".")}:
        cls,name = method.rsplit(".",1)
        expected.setdefault(cls,set()).add(name)
    for cls,path in PREDICTIVE_SOURCE_FILES.items():
        text=(pathlib.Path(root)/path).read_text()
        package,simple=cls.rsplit(".",1)
        if len(re.findall(r"(?m)^package "+re.escape(package)+r"\s*$",text))!=1:
            raise ValueError("wrong predictive test package "+cls)
        classes=list(re.finditer(r"(?m)^class (\w+)\s*[{(:]",text))
        matches=[i for i,m in enumerate(classes) if m.group(1)==simple]
        if len(matches)!=1:
            raise ValueError("missing or duplicate predictive source class "+cls)
        i=matches[0]
        part=text[classes[i].start():classes[i+1].start() if i+1<len(classes) else len(text)]
        declared=re.findall(r"(?m)^    @Test(?:\s+@Config\([^)]*\))?\s+fun\s+(\w+)\s*\(",part)
        if len(declared)!=len(expected[cls]) or set(declared)!=expected[cls]:
            raise ValueError("wrong exact predictive source method declarations "+cls)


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
    # One new exact additive plan method is in the same class but executed only
    # by the new policy group, so old seven-worker receipt remains unchanged.
    plan_extra=tuple(n for n in APPEARANCE_GROUPS["appearance-policy"] if n.rsplit(".",1)[0]==READER_GLASS_PLAN)
    validate_phase6_source(root, {"reader-glass": READER_GLASS_GROUPS["reader-glass"]+plan_extra}, READER_GLASS_SOURCE_FILES)


def validate_appearance_source(root):
    # Some existing classes contain unrelated historical methods. Pin each
    # selected method declaration and exact class; do not silently claim other tests.
    for cls,path in APPEARANCE_SOURCE_FILES.items():
        text=(pathlib.Path(root)/path).read_text()
        name=cls.rsplit(".",1)[1]
        if len(re.findall(r"(?m)^class "+re.escape(name)+r"\s*[{(:]",text)) != 1:
            raise ValueError("missing appearance source class "+cls)
        declarations=re.findall(r"(?m)^    @Test(?:[ \t]+@Config\([^)]*\))?\s+fun\s+(\w+)\s*\(",text)
        expected={m.rsplit(".",1)[1] for group in APPEARANCE_GROUPS.values() for m in group if m.rsplit(".",1)[0]==cls}
        if any(declarations.count(m)!=1 for m in expected):
            raise ValueError("wrong appearance exact source method declarations "+cls)
        if cls in (APPEARANCE_PACKAGE, AI_BATCH_UI, OPACITY_BACKUP, OPACITY_RATE, GLASS_SURFACE_PREF) and set(declarations)!=expected:
            raise ValueError("unexpected extra new-class declarations "+cls)


def validate_provider_preset_source(root):
    validate_phase6_source(root, PROVIDER_PRESET_GROUPS, PROVIDER_PRESET_SOURCE_FILES)


def validate_player_catalog_source(root):
    validate_phase6_source(root, PLAYER_CATALOG_GROUPS, PLAYER_CATALOG_SOURCE_FILES)


def validate_engine_archive_source(root):
    # NativeBVisualPagesTest also contains historical methods; require the
    # exact new declarations once, not exclusivity of this shared test class.
    text=(pathlib.Path(root)/APPEARANCE_SOURCE_FILES[APPEARANCE_UI]).read_text()
    simple=APPEARANCE_UI.rsplit(".",1)[1]
    if len(re.findall(r"(?m)^class "+re.escape(simple)+r"\s*[{(:]",text))!=1:
        raise ValueError("missing engine archive source class")
    declarations=re.findall(r"(?m)^    @Test(?:[ \t]+@Config\([^)]*\))?\s+fun\s+(\w+)\s*\(",text)
    for method in ENGINE_ARCHIVE_GROUPS["engine-archive-ui"]:
        if declarations.count(method.rsplit(".",1)[1])!=1:
            raise ValueError("missing/duplicate engine archive method "+method)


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
    if group in PREDICTIVE_GROUPS or group in PLAYER_UNDERLAP_GROUPS or group in ROLE_UX_GROUPS:
        if [p.name for p in reports] != [f"TEST-{cls}.xml"]:
            raise ValueError("wrong exact predictive XML report file")
        suite=ET.parse(reports[0]).getroot()
        if suite.tag!="testsuite" or any(suite.get(key)!=value for key,value in
                {"tests":"1","failures":"0","errors":"0","skipped":"0"}.items()):
            raise ValueError("wrong exact predictive XML counters")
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
