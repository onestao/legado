#!/usr/bin/env python3
"""Verify exact same-build Stage5 migration, device-keystore and local-audio instrumentation."""
import argparse
import json
import os
from pathlib import Path
import re
import runpy

G=runpy.run_path(str(Path(__file__).with_name("compose-parallel-gate.py")))
INDEPENDENT=runpy.run_path(str(Path(__file__).with_name("compose-stage5-independent-dav.py")))
CASES={
    "migration":{
        "io.legado.app.BookCharacterIdentityMigrationTest#migration116To117PreservesRolesRoutesEdgesAndHistory",
        "io.legado.app.BookCharacterIdentityMigrationTest#migration117To118PreservesBindingsTiersIdentityEdgesAndLegacyUnknown",
    },
    "rss-migration":{
        "io.legado.app.RssReadHistoryIdentityMigrationTest#migration118To119PreservesAllFieldsAndIndependentSourceHistoryAndArticleReadState",
        "io.legado.app.RssReadHistoryIdentityMigrationTest#migration117Through119RetainsRolePolicyDefaultsAndLegacyHistory",
    },
    "protection":{"io.legado.app.help.storage.BackupProtectionKeystoreDeviceTest#realIndependentEncryptedCredentialAndMissingKeyFailClosed"},
    "pending":{"io.legado.app.help.storage.PendingArchiveKeystoreDeviceTest#exactLegacyArchiveRetainedEncryptedAndMissingKeyNeverRegenerated"},
    "legacy":{"io.legado.app.help.storage.PendingArchiveKeystoreDeviceTest#actualLegacyRestoreKeepsLocalDataAndRetainsOriginalWithDeviceKey"},
    "bgm":{"io.legado.app.help.storage.ProtectedBgmAssetsDeviceTest#actualProtectedAudioBytesDormantNoAliasAndNoResurrection"},
    "backup-recall":{"io.legado.app.help.storage.BackupRecallCredentialDeviceTest#actualScreenCredentialCancelSuccessAndSecureReveal"},
    "role-back":{"io.legado.app.ui.book.character.CharacterRoleBackDeviceTest#actualRoleRootsQuickPickerDirtyRelationAndCastingEntry"},
    "bgm-integration":{"io.legado.app.help.storage.ProtectedBgmAssetsDeviceTest#actualFullWriterAndExplicitRetainedContinuation"},
}
def require(ok,message):
    if not ok:raise ValueError(message)
def prepare(root):
    proof=json.loads((root/"legado-compose-build-proof/compose-build-proof.json").read_text())
    identity=G["current_identity"]()
    require(proof=={"identity":identity,"app":G["apk_entry"](root/"legado-debug-apk-arm64-v8a"),
                   "instrumentation":G["apk_entry"](root/"legado-device-tests-arm64-v8a")},"same-run APK identity/hash mismatch")
    with Path(os.environ["GITHUB_ENV"]).open("a") as f:
        for k,v in {"EXPECTED_APK_SHA256":proof["app"]["sha256"],"EXPECTED_APK_BYTES":proof["app"]["size"],
                     "EXPECTED_VERSION_CODE":identity["version_code"],"EXPECTED_VERSION_NAME":identity["version_name"],
                     "DEVICE_TEST_ARTIFACT":"legado-device-tests-arm64-v8a",
                     "DEVICE_TEST_APK_SHA256":proof["instrumentation"]["sha256"],
                     "DEVICE_TEST_APK_BYTES":proof["instrumentation"]["size"]}.items():f.write(f"{k}={v}\n")
    # Official device verifier expects these directories; only local verified APKs copied.
    import shutil
    shutil.copytree(root/"legado-debug-apk-arm64-v8a","visual-device-apk")
    shutil.copytree(root/"legado-device-tests-arm64-v8a","visual-device-test-apk")
    Path("visual-device-results").mkdir(exist_ok=True)
    G["save"](Path("visual-device-results/stage5-build-identity.json"),proof)
def verify(root):
    proof=json.loads((root/"stage5-build-identity.json").read_text())
    require(proof["identity"]==G["current_identity"](),"Stage5 device result from different source/run/attempt")
    for kind in ("app","instrumentation"):
        require(re.fullmatch(r"[0-9a-f]{64}",proof[kind]["sha256"]) and proof[kind]["size"]>0,"invalid device proof")
    all_seen=set()
    for group,expected in CASES.items():
        log=root/f"stage5-{group}.txt"
        require((root/f"stage5-{group}.exit").read_text().splitlines()==["0","0"],f"command failure {group}")
        current={};started=[];passed=[]
        text=log.read_text(errors="replace")
        for line in text.splitlines():
            if line.startswith("INSTRUMENTATION_STATUS: "):
                k,_,v=line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
                current[k]=v
            elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
                code=int(line.rsplit(" ",1)[1])
                require(code in (0,1),f"actual Android instrumentation failure/skip {group}: {code}")
                case=current.get("class","")+"#"+current.get("test","")
                (started if code==1 else passed).append(case);current={}
        require(len(started)==len(passed)==len(expected) and set(started)==set(passed)==expected,
                f"missing/duplicate/unexpected Android instrumentation methods {group}")
        require(re.search(rf"^OK \({len(expected)} tests?\)$",text,re.M) and
                re.search(r"^INSTRUMENTATION_CODE: -1$",text,re.M),"missing successful instrumentation completion")
        require(not all_seen&expected,"duplicate Android method");all_seen|=expected
    require(len(all_seen-CASES["rss-migration"]-CASES["backup-recall"]-CASES["role-back"])==7,"expected exact seven original Android methods")
    require(len(CASES["rss-migration"])==2 and len(CASES["backup-recall"])==1 and len(CASES["role-back"])==1 and len(all_seen)==11,"expected exact two RSS migration, one actual recall and one actual role owner method")
    require((root/"stage5-backup-recall-cleanup.txt").read_text().splitlines()==["PASS synthetic credential cleared by verified test"],"missing verified synthetic credential cleanup")
    print("PASS stage5 actual Android migration/keystore/protected audio 7/7 (not Stage4 optical acceptance)")
    print("PASS Phase6 actual Android RSS history schema migration 2/2 (not Stage4 optical acceptance)")
    print("PASS actual OS screen credential cancel/success and secure reveal 1/1 (not synthetic JVM authorization)")
    print("PASS actual role root/modal/dirty/casting-entry/eInk system key 1/1 (not physical edge or cast-operation acceptance)")
    INDEPENDENT["verify_evidence"](root/"independent-install",proof)
if __name__=="__main__":
    p=argparse.ArgumentParser();p.add_argument("action",choices=("prepare","verify"))
    p.add_argument("directory",type=Path);a=p.parse_args()
    (prepare if a.action=="prepare" else verify)(a.directory)
