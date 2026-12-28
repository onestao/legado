#!/usr/bin/env python3
"""Separate exact A10/B1 and R1 JVM receipts from one normal compose core run."""
import argparse
import hashlib
import json
import pathlib
import re
import runpy
import shutil
import subprocess
import xml.etree.ElementTree as ET

GATE=runpy.run_path(str(pathlib.Path(__file__).with_name("compose-parallel-gate.py")))
EXPECTED={
    "io.legado.app.ui.book.source.manage.BookSourceBackOwnershipTest": [
        "quietEmptyPageWithParentAllowsNativeBack",
        "everyNonemptyQueryIncludingWhitespaceRemainsAppOwned",
        "focusedSearchImeMenuAndUnknownInsetsRemainAppOwned",
        "missingWindowParentOrPlatformOptInRemainAppOwned"
    ],
    "io.legado.app.ui.main.my.BackupComposeSearchIndexTest": [
        "actualComposeKeysAreSearchableWithExactOwner",
        "composeWinsOnlyForBackupOwnerAndOtherOwnerRoutesArePreserved",
        "settingsSearchNeverActivatesBackupSwitchSecretOrArchiveAction"
    ]
}
R1_EXPECTED={"io.legado.app.help.storage.NativeAutomaticBackupIntentTest":["actualDelayedEntryRejectsSameUrlDifferentAccountBeforeExport","explicitPauseResumeAndDavAbaInvalidateSameRawValues","explicitBackendAndCommonSettingAbaCannotRebindQueuedIntent","malformedBackendAndExplicitEmptyS3CannotCapture","actualGsonRawIdentityAdmissionRejectsMalformedCatalogBeforeCoercion","actualGsonRawSelectorAdmissionRejectsMalformedOrDisabledEffectiveChoice","actualLegacyAbsentCatalogMigratesOnlyExactExistingDefault","backendDirectoryOutputNameOrPathChangeCannotRebindQueuedIntent","simulatedOwnS3AccountingRequiresReceiptAndRejectsLaterOwnerEdit"]}
R1_TEST_PATH=pathlib.Path("app/src/test/java/io/legado/app/help/storage/NativeAutomaticBackupIntentTest.kt")
R1_TEST_BLOB="aff19ef3152bd36f80ef30bce06ce2d17987e655"
COMMON_FILES={"run-identity.json","execution-profile.json","gradle-java.txt"}

def scope_files(expected):
    return {f"TEST-{cls}.xml" for cls in expected}

def git_blob(path):
    require(path.is_file() and not path.is_symlink(),"invalid locked source file")
    return subprocess.check_output(["git","hash-object",str(path)],text=True).strip()

def verify_r1_source():
    require(git_blob(R1_TEST_PATH)==R1_TEST_BLOB,"R1 exact test source changed")
    body=R1_TEST_PATH.read_text()
    require("@Config(sdk=[28],application=Application::class,manifest=Config.NONE)" in body,
            "R1 SDK/manifest declaration changed")
    declared=re.findall(r"@Test\s+fun\s+(\w+)\s*\(",body)
    require(len(declared)==9 and set(declared)==set(R1_EXPECTED[next(iter(R1_EXPECTED))]),
            "R1 exact test methods changed")


def require(condition,message):
    if not condition:
        raise ValueError(message)

def parse_report(raw,cls,methods):
    require(0<len(raw)<=4*1024*1024,"invalid scoped XML size")
    suite=ET.fromstring(raw)
    require(suite.tag=="testsuite" and suite.get("name")==cls,"wrong suite "+cls)
    for key,val in {"tests":str(len(methods)),"failures":"0","errors":"0","skipped":"0"}.items():
        require(suite.get(key)==val,"wrong suite counter "+cls+" "+key)
    cases=list(suite.iter("testcase"))
    require(len(cases)==len(methods) and {x.get("name") for x in cases}==set(methods),
            "missing/duplicate/unexpected method "+cls)
    require(not any(x.tag in {"failure","error","skipped"} for x in suite.iter()),"failed/skipped "+cls)
    require(all(x.get("classname")==cls for x in cases),"wrong class "+cls)
    return {f'{cls}.{x.get("name")}' for x in cases}

def identity():
    return GATE["current_identity"]()

def profile(current,r1=False):
    profile={"task":":app:testAppDebugUnitTest","resources":False,"gradle_java":17,"test_java":17,
             "isolation":"existing-core-invocation","identity":current}
    if r1:
        profile.update({"robolectric_sdk_source":28,"robolectric_manifest_source":"Config.NONE",
                        "source_test_blob":R1_TEST_BLOB,"method_process_isolation":"NOT_ESTABLISHED"})
    return profile

def exact_files(directory,expected):
    require(directory.is_dir() and not directory.is_symlink(),"invalid receipt directory")
    require({x.name for x in directory.iterdir()}==expected,"unexpected receipt inventory")
    require(all(x.is_file() and not x.is_symlink() for x in directory.iterdir()),"wrong receipt file type")

def recompute(directory,current,r1=False):
    expected=R1_EXPECTED if r1 else EXPECTED
    if r1:verify_r1_source()
    require(json.loads((directory/"run-identity.json").read_text())==current,"wrong run identity")
    require(json.loads((directory/"execution-profile.json").read_text())==profile(current,r1),"wrong execution profile")
    require(re.search(r'version "17([."]|$)',(directory/"gradle-java.txt").read_text()),"wrong Java runtime")
    actual=set(); hashes={}
    for cls,names in expected.items():
        filename=f"TEST-{cls}.xml"
        raw=(directory/filename).read_bytes()
        methods=parse_report(raw,cls,names)
        require(not actual&methods,"duplicate method across suites")
        actual|=methods
        hashes[filename]=hashlib.sha256(raw).hexdigest()
    count=9 if r1 else 7
    require(len(actual)==count,"wrong exact scoped method count")
    receipt={"scope":"R1_AUTOMATIC_BACKUP_INTENT_SDK28_JVM_ONLY" if r1 else "A10_BOOKSOURCE_OWNERSHIP_B1_BACKUP_SEARCH_JVM_ONLY",
            "identity":current,"methodCount":count,"methods":sorted(actual),"xml_sha256":hashes,
            "deviceAcceptance":"NOT_EVALUATED"}
    if r1:
        receipt.update({"robolectricSdkSource":28,"robolectricManifestSource":"Config.NONE",
                        "realTransportAcceptance":"NOT_EVALUATED","methodProcessIsolation":"NOT_ESTABLISHED"})
    return receipt

def capture(xml_dir,directory,r1=False):
    expected=R1_EXPECTED if r1 else EXPECTED
    reports=scope_files(expected)
    current=identity()
    directory.mkdir()
    for filename in reports:
        source=xml_dir/filename
        require(source.is_file() and not source.is_symlink(),"missing exact XML: "+filename)
        shutil.copy2(source,directory/filename)
    GATE["save"](directory/"run-identity.json",current)
    GATE["save"](directory/"execution-profile.json",profile(current,r1))
    output=subprocess.check_output(["java","-version"],stderr=subprocess.STDOUT)
    (directory/"gradle-java.txt").write_bytes(output)
    exact_files(directory,reports|COMMON_FILES)
    GATE["save"](directory/"receipt.json",recompute(directory,current,r1))
    verify(directory,r1)

def verify(directory,r1=False):
    expected=R1_EXPECTED if r1 else EXPECTED
    exact_files(directory,scope_files(expected)|COMMON_FILES|{"receipt.json"})
    current=identity()
    receipt=recompute(directory,current,r1)
    require(json.loads((directory/"receipt.json").read_text())==receipt,"receipt/provenance/XML digest mismatch")
    if r1:
        print("PASS R1 automatic backup intent 9 exact SDK28-declared Robolectric JVM methods, no failures/skips; no real transport/device or fresh-process claim")
    else:
        print("PASS A10 BookSource ownership 4 + B1 backup search 3 exact JVM methods, no failures/skips; actual devices not evaluated")

def main():
    parser=argparse.ArgumentParser()
    sub=parser.add_subparsers(dest="action",required=True)
    for action in ("capture","capture-r1"):
        cap=sub.add_parser(action)
        cap.add_argument("xml_dir",type=pathlib.Path)
        cap.add_argument("directory",type=pathlib.Path)
    for action in ("verify","verify-r1"):
        check=sub.add_parser(action)
        check.add_argument("directory",type=pathlib.Path)
    args=parser.parse_args()
    if args.action.startswith("capture"):capture(args.xml_dir,args.directory,args.action.endswith("-r1"))
    else:verify(args.directory,args.action.endswith("-r1"))

if __name__=="__main__":
    main()
