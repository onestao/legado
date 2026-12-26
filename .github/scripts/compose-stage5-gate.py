#!/usr/bin/env python3
"""Stage5 exact JVM class-worker and independent protocol fixture gates."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import runpy
import signal
import subprocess
import sys
import time

HERE=Path(__file__).resolve().parent
G=runpy.run_path(str(HERE/"compose-parallel-gate.py"))
QA=G["QA"]
MANIFEST=json.loads((HERE/"compose-stage5-methods.json").read_text())
SHARDS=("one","two","three","four")
METHOD_ISOLATION={
    "io.legado.app.help.storage.NativeProtectedAppearanceJournalTest",
    "io.legado.app.help.storage.NativeProtectedSharedStyleTest",
    "io.legado.app.ui.config.NativeProtectedBackupHostTest",
    "io.legado.app.ui.config.NativeBackupRestorePreviewTest",
}
PROTOCOL={
    "test_real_s3_verified_signature_payload_and_retained_bytes",
    "test_real_webdav_basic_root_collection_and_retained_bytes",
    "test_both_protocols_faults_no_unjustified_commit_and_explicit_ambiguous_store",
    "test_disk_budget_reservation_refuses_extra_and_releases_owned_stage",
    "test_cli_retains_real_bytes_between_two_separate_client_processes",
}
def require(ok,message):
    if not ok:raise ValueError(message)
def validate_manifest():
    require(set(MANIFEST)==set(SHARDS),"wrong shard names")
    union={}
    for group in MANIFEST.values():
        require(not set(union)&set(group),"duplicate test class across shards")
        union.update(group)
    require(len(union)==59 and sum(len(v["methods"]) for v in union.values())==242,"wrong exact Stage5 class/method count")
    require({cls for cls,e in union.items() if e.get("isolation")=="method"}==METHOD_ISOLATION,"wrong exact method isolation")
    for cls,entry in union.items():
        require(set(entry)==({"path","methods","isolation"} if cls in METHOD_ISOLATION else {"path","methods"}),"unexpected manifest fields: "+cls)
        require(len(set(entry["methods"]))==len(entry["methods"]) and entry["methods"],"duplicate/empty methods")
        source=Path(entry["path"]).read_text()
        package=re.search(r"^package ([\w.]+)",source,re.M).group(1)
        require(package+"."+Path(entry["path"]).stem==cls,"wrong exact source path/class")
        actual=re.findall(r"@Test\b[\s\S]*?\bfun\s+(\w+)\s*\(",source)
        require(len(actual)==len(entry["methods"]) and set(actual)==set(entry["methods"]),"test declaration changed: "+cls)
        require("native.qa.preview.dir" not in source and "Bitmap.CompressFormat.PNG" not in source,
                "new authored captures need explicit verification: "+cls)
def workers(shard):
    result={}
    for cls,entry in MANIFEST[shard].items():
        if cls in METHOD_ISOLATION:
            for method in entry["methods"]:result[cls+"#"+method]=(cls,[method])
        else:result[cls]=(cls,entry["methods"])
    require(sum(len(methods) for _,methods in result.values())==sum(len(entry["methods"]) for entry in MANIFEST[shard].values()),"worker coverage mismatch")
    return result

def verify_class(directory,cls,methods):
    reports=list((directory/"xml").glob("TEST-*.xml"))
    require({r.name for r in reports}=={f"TEST-{cls}.xml"},"missing/extra fresh class XML: "+cls)
    cases=QA["report_cases"](reports[0],True)
    require(len(cases)==len(methods) and {c.get("name") for c in cases}==set(methods),
            "missing/duplicate/unexpected actual methods: "+cls)
    require(all(c.get("classname")==cls and not QA["case_failed"](c) for c in cases),"failed/error/skipped: "+cls)
    # No new persisted screenshot contract in the frozen source classes.
    # If actual evidence is produced anyway, validate it, never synthesize it.
    for image in (directory/"previews").glob("*.png"):QA["validate_png"](image,True)
    return len(cases)
def protocol_log(path):
    text=path.read_text()
    actual=re.findall(r"^(test_\w+) \(test_cloud_roundtrip_fixture\.FixtureTest\.\w+\) \.\.\. ok$",text,re.M)
    require(len(actual)==5 and set(actual)==PROTOCOL and re.search(r"^Ran 5 tests in ",text,re.M)
            and re.search(r"^OK$",text,re.M),"missing/skipped/failed synthetic protocol fixture")
def execution_profile():
    # Exact modern duplicate's execution conditions. Do not infer JDK/resource
    # equivalence from test method names or historical artifacts alone.
    def version(home,expected):
        result=subprocess.run([str(Path(os.environ[home])/"bin/java"),"-version"],capture_output=True,text=True,check=True)
        lines=(result.stdout+result.stderr).splitlines()
        require(bool(lines) and re.search(r'version "'+str(expected)+r'([."]|$)',lines[0]),"wrong actual Java "+home)
        return expected
    return {"task":":app:testAppDebugUnitTest","resources":True,"gradle_java":version("JAVA_HOME",17),
            "test_java":version("NATIVE_QA_JAVA_HOME",21),"abi":"arm64-v8a","build_cache":False,
            "kotlin_incremental":False,"isolation":"fresh-class-worker","identity":G["current_identity"]()}

def run(shard,root):
    validate_manifest();root.mkdir();G["save"](root/"run-identity.json",G["current_identity"]())
    G["save"](root/"execution-profile.json",execution_profile())
    protocol_ok=True
    if shard=="one":
        try:
            with (root/"protocol.log").open("x") as log:
                result=subprocess.run([sys.executable,"-m","unittest","-v","test_cloud_roundtrip_fixture.py"],
                     cwd=".github/test-fixtures/stage5-cloud",stdout=log,stderr=subprocess.STDOUT,timeout=180)
            require(result.returncode==0,"synthetic protocol fixture failed");protocol_log(root/"protocol.log")
        except (ValueError,OSError,subprocess.TimeoutExpired) as error:
            protocol_ok=False
            (root/"protocol-error.txt").write_text(str(error)+"\n")
    args=["./gradlew",":app:testAppDebugUnitTest","--no-build-cache","-Pkotlin.incremental=false",
          "-PnativeQaResources=true",f'-Porg.gradle.java.installations.paths={os.environ["NATIVE_QA_JAVA_HOME"]}',
          "--no-daemon","--max-workers=2","--stacktrace","-Pabi=arm64-v8a",
          f'-PVERSION_NAME={os.environ["R2_VERSION_NAME"]}',f'-PVERSION_CODE={os.environ["R2_VERSION_CODE"]}',
          "-PRELEASE_STORE_FILE=ci-debug.keystore","-PRELEASE_STORE_PASSWORD=legado-ci-debug",
          "-PRELEASE_KEY_ALIAS=legado-ci-debug","-PRELEASE_KEY_PASSWORD=legado-ci-debug",
          "-Dorg.gradle.jvmargs=-XX:+UseParallelGC -Xmx4g -Xms256m -XX:MaxMetaspaceSize=768m -Dfile.encoding=UTF-8"]
    xml=Path("app/build/test-results/testAppDebugUnitTest")
    rows=[];bad=not protocol_ok
    expected_workers=workers(shard)
    for worker,(cls,methods) in expected_workers.items():
        d=root/worker;d.mkdir();(d/"xml").mkdir();(d/"previews").mkdir()
        # Only the known, isolated Gradle test task's previous reports.
        for previous in xml.glob("TEST-*.xml"):previous.unlink()
        command=args+[f"-PnativeQaPreviewDir={(d/'previews').resolve()}"]
        for method in methods:command.extend(["--tests",f"{cls}.{method}"])
        start=time.monotonic()
        # Each class, or each explicit typed-journal method, gets a fresh JVM/Gradle task.
        # Long real streaming crypto/cloud or many native UI methods get a bounded cap.
        deadline=600 if any(k in cls for k in ("ProtectedBackupArchiveTest","ProtectedBackupZipTest","CompatibleProtectedBackupZipTest","NativeS3TargetRoutingTest","NativePrivateMainWebDavUploadTest","S3PreparedPayloadTest","NativeProtectedBackupHostTest","NativeBgmBackupOwnershipTest","NativeCloudAccountPendingRestoreTest")) else 300
        timedout=False
        with (d/"gradle.log").open("x") as log:
            proc=subprocess.Popen(command,stdout=log,stderr=subprocess.STDOUT,start_new_session=True)
            try:status=proc.wait(timeout=deadline)
            except subprocess.TimeoutExpired:
                timedout=True;status=124
                # Signal only this new job-owned process group (never discover/kill unrelated processes).
                try:os.killpg(proc.pid,signal.SIGTERM)
                except ProcessLookupError:pass
                try:proc.wait(timeout=12)
                except subprocess.TimeoutExpired:
                    try:os.killpg(proc.pid,signal.SIGKILL)
                    except ProcessLookupError:pass
                    proc.wait(timeout=12)
        for f in xml.glob("TEST-*.xml"):
            (d/"xml"/f.name).write_bytes(f.read_bytes())
        outcome="FAIL"
        if status==0 and not timedout:
            try:verify_class(d,cls,methods);outcome="PASS"
            except (ValueError,OSError) as e:(d/"verification-error.txt").write_text(str(e)+"\n")
        rows.append({"worker":worker,"class":cls,"status":status,"outcome":outcome,
                     "wall_seconds":round(time.monotonic()-start,3)})
        # Flush after each actual class; never synthesize success for unrun tests.
        (root/"matrix.json").write_text(json.dumps(rows,indent=2)+"\n")
        print(f"Stage5 {shard} {worker}: {outcome}, exit={status}",flush=True)
        bad|=outcome!="PASS"
        if timedout:
            # Do not trust any residual daemon/results after timeout: remaining methods are missing, aggregate fails.
            break
    require(not bad and len(rows)==len(expected_workers),"Stage5 shard failed/timeout/missing worker")
def verify(shard,root,identity):
    validate_manifest()
    G["actual_identity"](root/"run-identity.json",identity)
    expected=workers(shard)
    rows=json.loads((root/"matrix.json").read_text())
    require(len(rows)==len(expected) and {r["worker"] for r in rows}==set(expected),"missing/duplicate worker receipts")
    require({d.name for d in root.iterdir() if d.is_dir()}==set(expected),"unexpected worker reports")
    n=0
    for r in rows:
        cls,methods=expected[r["worker"]]
        require(r["class"]==cls and r["status"]==0 and r["outcome"]=="PASS","failed/skipped/timed-out worker")
        n+=verify_class(root/r["worker"],cls,methods)
    require(n==sum(len(methods) for _,methods in expected.values()),"wrong exact shard method count")
    if shard=="one":protocol_log(root/"protocol.log")
    return n
def main():
    p=argparse.ArgumentParser()
    p.add_argument("action",choices=("run","verify"))
    p.add_argument("shard",choices=SHARDS)
    p.add_argument("directory",type=Path)
    a=p.parse_args()
    if a.action=="run":run(a.shard,a.directory)
    else:print(f"PASS exact Stage5 {a.shard}: {verify(a.shard,a.directory,G['current_identity']())} JVM methods")
if __name__=="__main__":main()
