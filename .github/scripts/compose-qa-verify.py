#!/usr/bin/env python3
"""Exact-method verification for the existing native worker and Phase4 groups.

No test execution occurs here. Input reports come from isolated Gradle Test workers.
Stage2 verification policy is unchanged; Phase4 explicitly pins additional methods.
"""
import argparse
import pathlib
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
    if strict and key not in GROUPS[group]:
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
                 or (group == "stage4-e" and key == MAIN_LIFECYCLE))
    if not images and not nonvisual:
        raise ValueError("no actual PNG evidence")
    required = CAPTURES.get(key, set())
    if not required.issubset({image.name for image in images}):
        raise ValueError(f"missing exact independently drawn capture(s): {sorted(required - {image.name for image in images})}")
    for image in images:
        validate_png(image, strict, MAIN_CAPTURE_DIMS.get(key, {}).get(image.name) if group=="stage4-e" else None)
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
    listing.add_argument("group", choices=GROUPS)
    native = sub.add_parser("native")
    native.add_argument("folder", type=pathlib.Path)
    native.add_argument("cls")
    native.add_argument("method")
    native.add_argument("group", choices=("stage2", *GROUPS))
    core = sub.add_parser("core")
    core.add_argument("xml_dir", type=pathlib.Path)
    core.add_argument("result", type=pathlib.Path)
    args = parser.parse_args()
    try:
        if args.action == "methods":
            print("\n".join(GROUPS[args.group]))
            return 0
        if args.action == "native":
            return verify_native(args.folder, args.cls, args.method, args.group)
        return verify_core(args.xml_dir, args.result)
    except (OSError, ValueError, ET.ParseError, struct.error) as exc:
        print(f"FAIL: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
