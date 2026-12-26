#!/usr/bin/env python3
"""Independent acceptance of exact same-run, same-source native/core reports."""
import argparse
import csv
import hashlib
import json
import os
from pathlib import Path
import re
import runpy
import subprocess
import sys

HERE = Path(__file__).resolve().parent
QA = runpy.run_path(str(HERE / "compose-qa-verify.py"))
OLD_PREFIX = "io.legado.app.ui.book.read.config."
OLD_METHODS = (
    "NativeBgmManagementMigrationTest.materialActualBgmRoomAndScope",
    "NativeBgmManagementMigrationTest.miuixActualBgmRoomAndScope",
    "NativeHighlightRuleManageComposeTest.materialManagement",
    "NativeHighlightRuleManageComposeTest.miuixManagement",
    "NativeHighlightRuleManageComposeTest.narrowMaterialManagement",
    "NativeHighlightRuleManageComposeTest.narrowMiuixManagement",
    "NativeHighlightRuleManageComposeTest.materialFilteredDrag",
    "NativeHighlightRuleManageComposeTest.miuixFilteredDrag",
    "NativeHighlightRuleManageComposeTest.materialRecreatedQuery",
    "NativeParagraphRuleManageComposeTest.materialWideGestureAndBookOrder",
    "NativeParagraphRuleManageComposeTest.miuixWideGestureAndBookOrder",
    "NativeParagraphRuleManageComposeTest.materialCompactLoginInMore",
    "NativeParagraphRuleManageComposeTest.miuixCompactLoginInMore",
    "NativeParagraphRuleManageComposeTest.materialRecreateKeepsBookScope",
    "io.legado.app.ui.config.NativeAiProviderDefaultManagementTest.materialActualDefaultAndOrder",
    "io.legado.app.ui.config.NativeAiProviderDefaultManagementTest.materialActualMultiModelChoice",
    "io.legado.app.ui.config.NativeAiProviderDefaultManagementTest.miuixActualDefaultAndOrder",
    "io.legado.app.help.storage.NativeAiProviderBackupRoundTripTest.actualZipRestoresOrderDefaultAndExplicitFollowOverTargetOverride",
)
GROUPS = {"stage2": OLD_METHODS, **QA["GROUPS"]}
AI_CORE = {
    "io.legado.app.help.ai.AiProviderDefaultRoutingTest": {
        "actualPreferencesDefaultOrderAndSceneIsolation",
        "deletionPreviewNamesInheritedAndExplicitRoutesWithoutMutatingPreferences",
        "realHttpCompletionUsesExactProviderAndNeverLeaksStaleOverride",
    },
    "io.legado.app.help.ai.AiMemoryFts4RetrievalTest": {
        "generatedDaoAndRetrieverFindRareHitBeyondFirst80",
        "boundedHanLiteralFindsSubstringInsideContinuousChineseText",
        "literalOperatorsAndBlankInputDoNotInjectFtsSyntax",
        "transactionUpdatesReplacementsAndDeletesKeepActualIndexInSync",
        "failedScopedWriteRollsBackSupersededIndexCleanup",
        "lookupErrorIsObservableWithoutSensitiveContentAndCancellationPropagates",
    },
}

TIMER_CORE = {
    "io.legado.app.service.PlaybackSleepTimerTest": {
        "disabledTimerDoesNotScheduleAndNotificationCycleNormalizesLegacyValues",
        "activeCountdownExpiresOnlyFromOneAndPausedTicksPreserveRemaining",
        "replacementAndOffRejectLateCanceledTick",
        "reentrantOffAtExpiryPreventsStaleStop",
    },
}

WAKE_CORE = {
    "io.legado.app.service.ReadAloudWakeLockControllerTest": {
        "disabledAndInitialIdleNeverCreatePlatformLocks",
        "enabledPlayPauseAndDirectResumeReconcileActualHeldStateOnce",
        "preferenceChangesRespectPreviouslyRequestedPlaybackNotIdle",
        "staleOwnerStopAndDestroyNeverRetainOrReacquireLocks",
        "unavailableSiblingDoesNotPreventCpuRelease",
    },
}
PLAYBACK_CORE = {**TIMER_CORE, **WAKE_CORE}
PREDICTIVE_CORE = QA["PREDICTIVE_CORE"]
CHAPTER_CORE = {
    "io.legado.app.help.character.CharacterRolePresentationTest": {
        "actualChapterRowsExcludeUnspokenAndDoNotRemapStaleIdentity",
        "voicePresentationDoesNotTreatManualDefaultAsUnboundOrBrokenAsUsable",
        "librarySearchAndScopeKeepStableRoleIds",
    },
    "io.legado.app.help.readaloud.speech.NextAudioPrefetchAdmissionTest": {
        "queueOwnerRejectsBookSourceSessionAndGenerationReplacement",
        "sameOwnerResumeAdoptsReadyFirstAndNeverRedispatchesAmbiguousKey",
        "finitePlanCannotExpandReorderOrRearmAfterTerminal",
        "fileWarmRetainsOriginalDistinctChapterBudgetButStreamStillCapped",
    },
    "io.legado.app.help.readaloud.NextRoleHandoffLeaseTest": {
        "exactNaturalEntryTransfersOriginalDispatchedJobAcrossTransition",
        "unreadyWrongOwnerOrReplacementCannotBeHandedOff",
        "cancellationBeforeDispatchCanRearmOnceButAfterDispatchNeverDoes",
        "originalDeferredCompletionAndDeadlineNeverStartSecondWork",
        "invalidationDuringEntryPreventsLateCompletionFromActing",
    },
    "io.legado.app.help.readaloud.speech.ReadAloudAudioQueuePolicyTest": {
        "configuredNarratorAndUnassignedRoutesAgreeBetweenNextAndActive",
        "committedAssignmentsAreFreshAndNeverLockedToProvisionalIdentity",
        "prefetchPrefixPrioritizesFirstUniqueKeysAndHasFixedBudget",
        "exactCachedFirstCueCanQueueBeforeLaterAndDoesNotRepeatSameFile",
    },
}


def require(condition, message):
    if not condition:
        raise ValueError(message)

def current_identity():
    def git(*args):
        return subprocess.check_output(["git", *args], text=True).strip()
    head, tree = git("rev-parse", "HEAD"), git("rev-parse", "HEAD^{tree}")
    name, code = os.environ["R2_VERSION_NAME"], os.environ["R2_VERSION_CODE"]
    run, attempt = os.environ["GITHUB_RUN_ID"], os.environ["GITHUB_RUN_ATTEMPT"]
    require(head == os.environ["GITHUB_SHA"], "source HEAD mismatch")
    require(bool(re.fullmatch(r"[0-9a-f]{40}", tree)), "invalid source tree")
    require(bool(re.fullmatch(r"3\.[0-9]{2}\.[0-9]{8}", name)), "invalid version name")
    require(code.isdecimal() and int(code) > 29968910, "invalid Compose version code")
    require(run.isdecimal() and attempt.isdecimal() and int(attempt) >= 1, "invalid run/attempt")
    return {"head": head, "tree": tree, "run": run, "attempt": attempt,
            "version_name": name + "debug", "version_code": code, "abi": "arm64-v8a"}

def save(path, value):
    with path.open("x", encoding="utf-8") as stream:
        json.dump(value, stream, sort_keys=True)
        stream.write("\n")

def actual_identity(path, expected):
    require(json.loads(path.read_text()) == expected, f"mismatched provenance: {path}")

def apk_entry(directory):
    files = list(directory.rglob("*.apk"))
    require(len(files) == 1, f"exactly one APK required: {directory}")
    file = files[0]
    with file.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    return {"name": file.name, "size": file.stat().st_size, "sha256": digest}

def build_proof(path, app, inst):
    save(path, {"identity": current_identity(), "app": apk_entry(app), "instrumentation": apk_entry(inst)})

def verify_core(directory, expected, identity):
    actual_identity(directory / "run-identity.json", identity)
    reports = sorted(directory.glob("TEST-*.xml"))
    require({p.name for p in reports} == {f"TEST-{cls}.xml" for cls in expected}, f"unexpected core reports: {directory}")
    tests = set()
    for cls, methods in expected.items():
        cases = QA["report_cases"](directory / f"TEST-{cls}.xml", True)
        require(len(cases) == len(methods) and {t.get("name") for t in cases} == methods,
                f"missing or duplicate core method {cls}")
        for t in cases:
            require(t.get("classname") == cls and not QA["case_failed"](t), f"failed/skipped core method {cls}")
            tests.add(f'{cls}.{t.get("name")}')
    return tests

def verify_chapter_core(directory, identity):
    profile={"task":":app:testAppDebugUnitTest","resources":False,"gradle_java":17,
             "test_java":17,"isolation":"existing-core-invocation","identity":identity}
    require(json.loads((directory/"execution-profile.json").read_text())==profile,
            "wrong chapter core execution profile")
    require(re.search(r'version "17([."]|$)',(directory/"gradle-java.txt").read_text()),
            "wrong chapter core Java")
    actual=verify_core(directory,CHAPTER_CORE,identity)
    require(len(actual)==16,"expected exact thirteen chapter plus three role presentation methods")
    return actual

def verify_group(directory, group, methods, identity):
    actual_identity(directory / "run-identity.json", identity)
    expected_old_identity = {"head": identity["head"], "version_name": identity["version_name"],
                             "version_code": identity["version_code"], "abi": identity["abi"], "resources": "true"}
    if group != "stage2":
        expected_old_identity["gate"] = group
    entries = [line.split("=", 1) for line in (directory / "identity.txt").read_text().splitlines()]
    require(len(entries) == len(expected_old_identity) and dict(entries) == expected_old_identity,
            f"old test identity mismatch: {group}")
    with (directory / "matrix.tsv").open(newline="") as stream:
        reader = csv.DictReader(stream, delimiter="\t")
        require(reader.fieldnames == ["method", "gradle_exit", "verification_exit", "wall_seconds", "outcome"],
                f"bad native matrix header: {group}")
        rows = list(reader)
    require(len(rows) == len(methods) and {row["method"] for row in rows} == set(methods),
            f"missing or duplicate matrix rows: {group}")
    require({d.name for d in directory.iterdir() if d.is_dir()} == set(methods),
            f"unexpected native report directory: {group}")
    executed = set()
    for row in rows:
        method = row["method"]
        require(row["gradle_exit"] == row["verification_exit"] == "0" and row["outcome"] == "PASS"
                and bool(re.fullmatch(r"[0-9]+s", row["wall_seconds"])), f"failed/skipped/timed out native row {method}")
        qualified = method if method.startswith("io.legado.app.") else OLD_PREFIX + method
        cls, case = qualified.rsplit(".", 1)
        require((directory / method / "gradle-finished").is_file(), f"unfinished native worker {method}")
        require(QA["verify_native"](directory / method, cls, case, group) == 0, f"native report rejected {method}")
        executed.add(qualified)
    return executed

def verify_phase6_native(root, identity, existing):
    """New source-only A/B/C/D acceptance; legacy diagnostic GROUPS unchanged."""
    phase6 = set()
    for group, methods in QA["PHASE6_GROUPS"].items():
        tests = verify_group(root / f"legado-compose-native-{group}", group, methods, identity)
        require(not phase6 & tests and not existing & tests,
                f"duplicate Phase6 methods across gates: {group}")
        phase6 |= tests
    require(len(phase6) == 23, "expected exact 23 additional distinct Phase6 native methods")
    return phase6

def verify_phase6_ef_native(root, identity, existing):
    """E/F receipt is mandatory independently of all original accepted groups."""
    additional = set()
    for group, methods in QA["PHASE6_EF_GROUPS"].items():
        tests = verify_group(root / f"legado-compose-native-{group}", group, methods, identity)
        require(not additional & tests and not existing & tests,
                f"duplicate Phase6 E/F methods across gates: {group}")
        additional |= tests
    require(len(additional) == 8, "expected exact 8 additional distinct Phase6 E/F native methods")
    return additional

def verify_reader_glass(root, identity, existing):
    methods = QA["READER_GLASS_GROUPS"]["reader-glass"]
    tests = verify_group(root / "legado-compose-native-reader-glass", "reader-glass", methods, identity)
    require(len(tests) == 7 and not existing & tests, "wrong or duplicate reader glass regression methods")
    return tests


def verify_appearance(root, identity, existing):
    additional=set()
    for group,methods in QA["APPEARANCE_GROUPS"].items():
        actual=verify_group(root / f"legado-compose-native-{group}", group, methods, identity)
        require(not actual&(existing|additional),"duplicate additive appearance/AI methods")
        additional|=actual
    require(len(additional)==27,"wrong exact additional appearance/AI method count")
    return additional


def verify_provider_presets(root, identity, existing):
    additional=set()
    for group,methods in QA["PROVIDER_PRESET_GROUPS"].items():
        actual=verify_group(root / f"legado-compose-native-{group}", group, methods, identity)
        require(not actual&(existing|additional),"duplicate additive supplier preset methods")
        additional|=actual
    require(len(additional)==16,"wrong exact additional supplier preset method count")
    return additional


def verify_player_catalog(root, identity, existing):
    group="player-catalog-ui"
    actual=verify_group(root / f"legado-compose-native-{group}", group, QA["PLAYER_CATALOG_GROUPS"][group], identity)
    require(len(actual)==3 and not actual&existing,"wrong or duplicate player catalog stability methods")
    return actual


def verify_engine_archive(root, identity, existing):
    group="engine-archive-ui"
    actual=verify_group(root / f"legado-compose-native-{group}", group, QA["ENGINE_ARCHIVE_GROUPS"][group], identity)
    require(len(actual)==2 and not actual&existing,"wrong or duplicate engine archive methods")
    return actual


def verify_player_underlap(root, identity, existing):
    group="player-underlap-ui"
    directory=root/f"legado-compose-native-{group}"
    actual=verify_group(directory,group,QA["PLAYER_UNDERLAP_GROUPS"][group],identity)
    require(len(actual)==3 and not actual&existing,"wrong or duplicate player underlap methods")
    for filename,version in (("gradle-java.txt",17),("test-java.txt",21)):
        require(re.search(r'version "'+str(version)+r'([."]|$)',(directory/filename).read_text()),
                "wrong player underlap Java")
    return actual


def verify_role_ux(root, identity, existing):
    group="role-popup-ui"
    directory=root/f"legado-compose-native-{group}"
    actual=verify_group(directory,group,QA["ROLE_UX_GROUPS"][group],identity)
    require(len(actual)==3 and not actual&existing,"wrong or duplicate role popup methods")
    for filename,version in (("gradle-java.txt",17),("test-java.txt",21)):
        require(re.search(r'version "'+str(version)+r'([."]|$)',(directory/filename).read_text()),
                "wrong role popup Java")
    return actual


def predictive_profile(group, identity):
    require(group in QA["PREDICTIVE_GROUPS"], "unknown predictive native group")
    return {"task":":app:testAppDebugUnitTest","resources":True,"gradle_java":17,"test_java":21,
            "main_shell":group=="predictive-main","abi":"arm64-v8a","build_cache":False,
            "kotlin_incremental":False,"isolation":"fresh-method-worker","group":group,"identity":identity}


def verify_predictive_core(directory, identity):
    methods=verify_core(directory,PREDICTIVE_CORE,identity)
    require(len(methods)==12,"wrong exact predictive core method count")
    require(re.search(r'version "17([."]|$)',(directory/"gradle-java.txt").read_text()),
            "wrong predictive core Java execution environment")
    import xml.etree.ElementTree as ET
    for cls,names in PREDICTIVE_CORE.items():
        suite=ET.parse(directory/f"TEST-{cls}.xml").getroot()
        require(suite.tag=="testsuite" and all(suite.get(key)==value for key,value in
                {"tests":str(len(names)),"failures":"0","errors":"0","skipped":"0"}.items()),
                "wrong exact predictive core XML counters")
    expected={"task":":app:testAppDebugUnitTest","resources":False,"gradle_java":17,"test_java":17,
            "isolation":"existing-core-invocation","identity":identity}
    require(json.loads((directory/"execution-profile.json").read_text())==expected,
            "wrong predictive core execution profile")
    return methods


def verify_predictive_native(root, identity, existing):
    additional=set()
    for group,methods in QA["PREDICTIVE_GROUPS"].items():
        directory=root/f"legado-compose-native-{group}"
        actual=verify_group(directory,group,methods,identity)
        require(not actual&(existing|additional),"duplicate additive predictive native methods")
        for file,version in (("gradle-java.txt",17),("test-java.txt",21)):
            require(re.search(r'version "'+str(version)+r'([."]|$)',(directory/file).read_text()),
                    "wrong predictive native Java execution environment")
        require(json.loads((directory/"execution-profile.json").read_text())==predictive_profile(group,identity),
                "wrong predictive native execution profile")
        additional|=actual
    require(len(additional)==22,"wrong exact predictive native method count")
    return additional


STAGE2_DEDUP_METHOD = "io.legado.app.help.storage.NativeAiProviderBackupRoundTripTest.actualZipRestoresOrderDefaultAndExplicitFollowOverTargetOverride"

def verify_stage2_modern(root, identity):
    """Only modern explicit same-run receipt may discharge one old logical
    Stage2 XML-only method. No invented Stage2 XML or old-run artifact reuse."""
    stage2=root/"legado-compose-native-stage2"
    ref=stage2/"stage5-dedup-ref.txt"
    if not ref.exists():
        return verify_group(stage2,"stage2",OLD_METHODS,identity)
    require(ref.read_text()==STAGE2_DEDUP_METHOD+"\n","invalid exact duplicate reference")
    require(STAGE2_DEDUP_METHOD in OLD_METHODS and QA["BACKUP_XML_ONLY"]==STAGE2_DEDUP_METHOD,
            "duplicate lacks historical explicit XML-only contract")
    # Both exact producer configurations must be resource enabled and use the
    # Java 17 Gradle / Java 21 test launcher. Stage5 still runs its original
    # class worker and verifies both authored methods, not a reduced substitute.
    for file,version in (("gradle-java.txt",17),("test-java.txt",21)):
        require(re.search(r'version "'+str(version)+r'([."]|$)',(stage2/file).read_text()),
                "wrong Stage2 Java execution environment")
    stage5=root/"legado-compose-stage5-two"
    profile={"task":":app:testAppDebugUnitTest","resources":True,"gradle_java":17,"test_java":21,
             "abi":"arm64-v8a","build_cache":False,"kotlin_incremental":False,
             "isolation":"fresh-class-worker","identity":identity}
    require(json.loads((stage5/"execution-profile.json").read_text())==profile,
            "unverified Stage5 execution equivalence")
    stage5_gate=runpy.run_path(str(HERE/"compose-stage5-gate.py"))
    stage5_gate["verify"]("two",stage5,identity)
    cls,case=STAGE2_DEDUP_METHOD.rsplit(".",1)
    worker=stage5_gate["workers"]("two")
    require(cls in worker and worker[cls][0]==cls and case in worker[cls][1],
            "exact duplicate method absent from Stage5 verified class worker")
    # Stage5.verify checked all methods, actual XML, no skips/failures, run tree
    # and attempt. The old logical 66 count is preserved without duplicating
    # execution or synthesizing another worker result.
    actual=verify_group(stage2,"stage2",tuple(m for m in OLD_METHODS if m!=STAGE2_DEDUP_METHOD),identity)
    require(len(actual)==17 and STAGE2_DEDUP_METHOD not in actual,"unexpected duplicate Stage2 worker")
    print("PASS same-run Stage2/Stage5 XML-only dedup: 17 native executions + 1 verified shared receipt")
    return actual|{STAGE2_DEDUP_METHOD}

def verify(root, identity):
    QA["validate_manifest"]()
    proof = json.loads((root / "legado-compose-build-proof/compose-build-proof.json").read_text())
    require(proof == {"identity": identity,
                      "app": apk_entry(root / "legado-debug-apk-arm64-v8a"),
                      "instrumentation": apk_entry(root / "legado-device-tests-arm64-v8a")},
            "exact APK pair/provenance mismatch")
    core3 = verify_core(root / "legado-compose-stage3-core/compose-stage3-core-results", AI_CORE, identity)
    core4 = verify_core(root / "legado-compose-stage4-core/compose-stage4-core-results", QA["CORE"], identity)
    require(len(core3) == 9 and len(core4) == 16 and not core3 & core4, "expected exact distinct 25 core methods")
    playback=verify_core(root / "legado-compose-playback-core", PLAYBACK_CORE, identity)
    require(len(playback)==9 and not playback&(core3|core4),
            "expected four timer and five TTS wake-lock methods")
    all_native = set()
    for group, methods in GROUPS.items():
        tests = (verify_stage2_modern(root,identity) if group=="stage2" else
                 verify_group(root / f"legado-compose-native-{group}", group, methods, identity))
        require(not all_native & tests, f"duplicate native methods across groups: {group}")
        all_native |= tests
    require(len(all_native) == 66 and not all_native & (core3 | core4), "expected exact distinct 66 native methods")
    phase6 = verify_phase6_native(root, identity, all_native | core3 | core4)
    require(len(all_native | phase6) == 89, "wrong complete A-D native method count")
    phase6_ef = verify_phase6_ef_native(root, identity, all_native | core3 | core4 | phase6)
    require(len(all_native | phase6 | phase6_ef) == 97, "wrong complete A-F native method count")
    glass = verify_reader_glass(root, identity, all_native | phase6 | phase6_ef | core3 | core4)
    require(len(all_native | phase6 | phase6_ef | glass) == 104, "wrong additive glass-regression native count")
    appearance=verify_appearance(root, identity, all_native | phase6 | phase6_ef | glass | core3 | core4)
    require(len(all_native | phase6 | phase6_ef | glass | appearance)==131,"wrong additive appearance/AI native count")
    presets=verify_provider_presets(root, identity, all_native | phase6 | phase6_ef | glass | appearance | core3 | core4)
    require(len(all_native | phase6 | phase6_ef | glass | appearance | presets)==147,"wrong additive supplier preset native count")
    catalog=verify_player_catalog(root, identity, all_native | phase6 | phase6_ef | glass | appearance | presets | core3 | core4)
    require(len(all_native | phase6 | phase6_ef | glass | appearance | presets | catalog)==150,"wrong exact player catalog additive count")
    archive=verify_engine_archive(root, identity, all_native | phase6 | phase6_ef | glass | appearance | presets | catalog | core3 | core4)
    require(len(all_native | phase6 | phase6_ef | glass | appearance | presets | catalog | archive)==152,"wrong exact engine archive additive count")
    original_native=all_native|phase6|phase6_ef|glass|appearance|presets|catalog|archive
    predictive_core=verify_predictive_core(root/"legado-compose-predictive-core",identity)
    require(not predictive_core&(core3|core4|playback|original_native),"duplicate predictive core methods")
    chapter_core=verify_chapter_core(root/"legado-compose-chapter-core",identity)
    require(not chapter_core&(core3|core4|playback|original_native|predictive_core),"duplicate chapter core methods")
    predictive_native=verify_predictive_native(root,identity,original_native|core3|core4|playback|predictive_core|chapter_core)
    require(len(original_native|predictive_native)==174,"wrong complete predictive native logical count")
    underlap=verify_player_underlap(root,identity,original_native|predictive_native|core3|core4|playback|predictive_core|chapter_core)
    require(len(original_native|predictive_native|underlap)==177,"wrong complete player underlap logical count")
    role=verify_role_ux(root,identity,original_native|predictive_native|underlap|core3|core4|playback|predictive_core|chapter_core)
    require(len(original_native|predictive_native|underlap|role)==180,"wrong complete role logical count")
    # Keep the established receipt line for old evidence consumers. The extra
    # line is mandatory only for new source runs containing these Phase6 gates.
    print("PASS full same-run acceptance: 25 exact core + 66 native, no failures/skips/timeouts")
    print("PASS same-run playback policies: 4 timer + 5 TTS wake-lock exact JVM methods, no failures/skips")
    print("PASS Phase6 A/B/C/D same-run acceptance: 23 exact additional native methods (13 visual / 10 XML-only; 16 exact captures), no failures/skips/timeouts")
    print("PASS Phase6 E/F same-run acceptance: 8 exact additional native methods (6 visual / 2 XML-only; 6 exact captures), no failures/skips/timeouts")
    print("PASS reader glass source/lifecycle regression: 7 exact additional methods (3 visual software / 4 XML-only), no failures/skips/timeouts; not hardware blur evidence")
    print("PASS appearance/opacity/AI selection regression: 27 exact additional methods (15 visual / 12 XML-only; 27 captures); no failures/skips/timeouts")
    print("PASS provider preset discovery and management: 16 exact additional methods (2 visual / 14 XML-only; 4 captures), no failures/skips/timeouts")
    print("PASS audio catalog paging stability: 3 exact additional methods (2 visual / 1 XML-only), 6 captures, no failures/skips/timeouts; software UI evidence only")
    print("PASS engine archive navigation and restore: 2 exact additional methods, 4 captures, no failures/skips/timeouts; software UI evidence only")
    print("PASS chapter handoff/audio queue 13 + role presentation 3 exact JVM methods, no failures/skips; not actual transition latency")
    print("PASS predictive Back core: 12 exact JVM methods, no failures/skips; original 25+9 unchanged")
    print("PASS predictive Back software hosts: 22 exact XML-only native methods, no failures/skips/timeouts; 174 logical native methods; real OS gesture/device animation not accepted here")
    print("PASS real player underlap: 3 exact native software methods, 2 captures, 177 logical native; not real hardware optical seam proof")
    print("PASS role popup/library: 3 exact native methods, 4 captures, 180 logical native; not actual voice audition/device route proof")
    print(json.dumps(proof, sort_keys=True))

def main():
    p = argparse.ArgumentParser()
    commands = p.add_subparsers(dest="action", required=True)
    i = commands.add_parser("identity")
    i.add_argument("path", type=Path)
    b = commands.add_parser("build-proof")
    for arg in ("path", "app", "inst"):
        b.add_argument(arg, type=Path)
    pp=commands.add_parser("predictive-profile")
    pp.add_argument("path",type=Path)
    pp.add_argument("group",choices=QA["PREDICTIVE_GROUPS"])
    v = commands.add_parser("verify")
    v.add_argument("root", type=Path)
    a = p.parse_args()
    try:
        if a.action == "identity":
            save(a.path, current_identity())
        elif a.action == "build-proof":
            build_proof(a.path, a.app, a.inst)
        elif a.action=="predictive-profile":
            save(a.path,predictive_profile(a.group,current_identity()))
        else:
            verify(a.root, current_identity())
    except (OSError, ValueError, KeyError, subprocess.SubprocessError) as error:
        print(f"FAIL parallel acceptance: {error}", file=sys.stderr)
        return 1
    return 0

if __name__ == "__main__":
    raise SystemExit(main())
