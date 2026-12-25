#!/usr/bin/env python3
"""One exact diagnostic-only run; cannot issue full acceptance or official pin."""
import csv
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import runpy
import stat
import subprocess
import tempfile
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path.cwd()
HERE = Path(__file__).resolve().parent
PIN_FILE = ROOT / ".github/visual-device-diagnostic-pin.json"
PIN_HASH = "881c549d748df1453859a441de051d38c9234e74fbe8102e533ffc5942a91878"
G = runpy.run_path(str(HERE / "compose-parallel-gate.py"))
QA = G["QA"]
BUILD = "4744dd515ba5f387131ed6c695ee9e531db90f79"
PARENT = "1958ec593aced694b2946f00d92bc09cedc95b75"
RUN = 51759281699
JOB = 160010452636
MARKER_PATHS = {
    ".github/workflows/cloud-ci.yml", ".github/workflows/visual-device-diagnostic.yml",
    ".github/visual-device-diagnostic-pin.json", ".github/scripts/verify-phase4-diagnostic.py",
}
PARENT_DIFF = {
    ".github/workflows/cloud-ci.yml", ".github/scripts/compose-native-stage2.sh",
    ".github/scripts/compose-parallel-gate.py", ".github/scripts/test-compose-parallel-gate.py",
    "app/src/test/java/io/legado/app/ui/main/explore/NativeDiscoveryGlobalSelectTest.kt",
}

def require(ok, message):
    if not ok:
        raise ValueError(message)

def sha(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()

def git(*args):
    return subprocess.check_output(["git", *args], text=True).strip()

def read_pin(path=PIN_FILE):
    require(sha(path) == PIN_HASH, "one-time reviewed diagnostic pin hash mismatch")
    p = json.loads(path.read_text())
    require(p["mode"] == "DIAGNOSTIC_ONLY" and p["build_head"] == BUILD
            and p["parent"] == PARENT and p["run"] == RUN and p["job"] == JOB and p["attempt"] == 1,
            "not approved diagnostic source/run")
    require(len(p["artifacts"]) == 10 and len({a["name"] for a in p["artifacts"]}) == 10
            and len({a["id"] for a in p["artifacts"]}) == 10, "exact ten unique artifact pins required")
    return p

def verify_source(p):
    e = os.environ
    event = json.loads(Path(e["GITHUB_EVENT_PATH"]).read_text())
    require(e["GITHUB_REPOSITORY"] == "onestao/legado" and e["GITHUB_REF_NAME"] == "compose"
            and e["GITHUB_EVENT_NAME"] == "push", "wrong diagnostic destination")
    message = event["head_commit"]["message"]
    require("[visual-diagnostic-only]" in message and "[visual-smoke-only]" not in message,
            "diagnostic marker must never be full acceptance marker")
    require(event["before"] == PARENT and git("rev-parse", "HEAD^") == PARENT
            and git("rev-parse", PARENT+"^") == BUILD and git("rev-parse", "HEAD") == e["GITHUB_SHA"],
            "unexpected diagnostic source ancestry")
    require(git("rev-parse", BUILD+"^{tree}") == p["build_tree"]
            and git("rev-parse", PARENT+"^{tree}") == p["parent_tree"], "exact source tree mismatch")
    require(set(git("diff","--name-only",BUILD,PARENT).splitlines()) == PARENT_DIFF
            and set(git("diff","--name-only",PARENT,"HEAD").splitlines()) == MARKER_PATHS,
            "production/instrumentation or unreviewed path changed")
    # Real device execution, optical verifier and offline fixture are unchanged.
    for path in (".github/workflows/visual-device-smoke.yml",
                 ".github/scripts/visual-device-smoke.py", ".github/scripts/verify-phase4-device.py",
                 ".github/visual-device-pin.json", ".github/scripts/compose-qa-verify.py"):
        require(git("rev-parse", f"{BUILD}:{path}") == git("rev-parse", f"HEAD:{path}"), f"strict official/device source changed: {path}")

def api(path):
    # Standard Actions read token only; no token values printed or saved.
    return json.loads(subprocess.check_output(["gh","api",f"repos/onestao/legado/{path}"],timeout=60))

def verify_metadata(p, run, jobs, artifacts):
    require(run["id"] == RUN and run["head_sha"] == BUILD and run["head_branch"] == "compose"
            and run["name"] == "Cloud Check & Build" and run["event"] == "push"
            and run["status"] == "completed" and run["conclusion"] == "failure"
            and run["run_attempt"] == 1, "not the exact failed-A run")
    matches = [j for j in jobs["jobs"] if j["id"] == JOB]
    require(len(matches) == 1, "expected exact producer job")
    job = matches[0]
    require(job["status"] == "completed" and job["conclusion"] == "failure", "producer state changed")
    wanted = {s["number"]:(s["name"],s["conclusion"]) for s in p["steps"]}
    actual = {s["number"]:(s["name"],s["conclusion"]) for s in job["steps"]}
    require(all(actual.get(n) == v for n,v in wanted.items()), "producer gate receipt differs")
    require({s["number"] for s in job["steps"] if s["conclusion"] == "failure"} == {29},
            "only the real group A failure is expected")
    rows = artifacts["artifacts"]
    require(len(rows) == 10 and artifacts["total_count"] == 10, "unexpected artifact list")
    for a in p["artifacts"]:
        exact=[r for r in rows if r["id"] == a["id"]]
        require(len(exact)==1, f"missing retained artifact {a['name']}")
        r=exact[0]
        require(not r["expired"] and r["name"]==a["name"] and r["size_in_bytes"]==a["size"]
                and r["digest"]==a["digest"] and r["workflow_run"]["id"]==RUN
                and r["workflow_run"]["head_sha"]==BUILD, f"artifact identity mismatch {a['name']}")

def safe_extract(z, dest):
    names = set()
    for entry in z.infolist():
        name = PurePosixPath(entry.filename)
        require(not name.is_absolute() and ".." not in name.parts and "\\" not in entry.filename
                and entry.filename not in names and not stat.S_ISLNK(entry.external_attr >> 16),
                f"unsafe or duplicate archive entry {entry.filename}")
        names.add(entry.filename)
    require(z.testzip() is None, "archive CRC failure")
    z.extractall(dest)

def download(p, directory):
    for a in p["artifacts"]:
        zpath = directory / (a["name"]+".zip")
        with zpath.open("xb") as f:
            subprocess.run(["gh","api",f"repos/onestao/legado/actions/artifacts/{a['id']}/zip"],
                           stdout=f, check=True, timeout=120)
        require(zpath.stat().st_size == a["size"] and "sha256:"+sha(zpath)==a["digest"],
                f"original ZIP bytes/digest mismatch: {a['name']}")
        dest=directory/a["name"]; dest.mkdir()
        with zipfile.ZipFile(zpath) as z:
            safe_extract(z,dest)

def verify_old_core(directory, expectation):
    require({x.name for x in directory.glob("TEST-*.xml")}==
            {f"TEST-{c}.xml" for c in expectation},"missing or extra core reports")
    tests=set()
    for cls,methods in expectation.items():
        cases=QA["report_cases"](directory/f"TEST-{cls}.xml",True)
        require(len(cases)==len(methods) and {c.get("name") for c in cases}==methods,
                f"incorrect core methods {cls}")
        for case in cases:
            require(case.get("classname")==cls and not QA["case_failed"](case),"core failed/skipped")
            tests.add(f'{cls}.{case.get("name")}')
    return tests

def verify_old_group(directory,group,methods,p):
    expected={"head":BUILD,"version_code":str(p["version_code"]),"version_name":p["version_name"],
              "abi":"arm64-v8a","resources":"true"}
    if group!="stage2": expected["gate"]=group
    fields=[x.split("=",1) for x in (directory/"identity.txt").read_text().splitlines()]
    require(len(fields)==len(expected) and dict(fields)==expected,f"old native provenance mismatch {group}")
    with (directory/"matrix.tsv").open(newline="") as f:
        reader=csv.DictReader(f,delimiter="\t")
        require(reader.fieldnames==["method","gradle_exit","verification_exit","wall_seconds","outcome"],"bad matrix")
        rows=list(reader)
    require(len(rows)==len(methods) and {r["method"] for r in rows}==set(methods),"missing or duplicate matrix methods")
    require({d.name for d in directory.iterdir() if d.is_dir()}==set(methods),"unexpected method directory")
    good,bad=set(),set()
    for row in rows:
        method=row["method"];folder=directory/method
        qualify=method if method.startswith("io.legado.app.") else G["OLD_PREFIX"]+method
        cls,case=qualify.rsplit(".",1)
        require((folder/"gradle-finished").is_file() and bool(re.fullmatch(r"[0-9]+s",row["wall_seconds"])),
                "unfinished native worker")
        if group=="stage4-a" and cls=="io.legado.app.ui.main.explore.NativeDiscoveryGlobalSelectTest":
            require(row["gradle_exit"]==row["verification_exit"]=="1" and row["outcome"]=="TEST_FAILED",
                    "expected genuine failed A assertion, never green")
            reports=list((folder/"xml").glob("TEST-*.xml"));require(len(reports)==1,"missing failed A XML")
            root=ET.parse(reports[0]).getroot();cases=list(root.iter("testcase"))
            require(len(cases)==1 and cases[0].get("classname")==cls and cases[0].get("name")==case
                    and cases[0].find("failure") is not None and cases[0].find("error") is None
                    and cases[0].find("skipped") is None
                    and "Expected actual cache refresh/selection 0" in cases[0].find("failure").get("message",""),
                    "expected exact actual Discover failure")
            bad.add(qualify);continue
        require(row["gradle_exit"]==row["verification_exit"]=="0" and row["outcome"]=="PASS",
                f"failed/timeout/skipped independent gate {method}")
        require(QA["verify_native"](folder,cls,case,group)==0,"independent native gate failed")
        good.add(qualify)
    return good,bad

def verify_receipts(p, directory):
    QA["validate_manifest"]()
    core3=verify_old_core(directory/"legado-compose-stage3-core/compose-stage3-core-results",G["AI_CORE"])
    core4=verify_old_core(directory/"legado-compose-stage4-core/compose-stage4-core-results",QA["CORE"])
    require(len(core3)==9 and len(core4)==16 and not core3&core4,"exact core count")
    good,bad=set(),set()
    for group,methods in G["GROUPS"].items():
        passed,failed=verify_old_group(directory/f"legado-compose-native-{group}",group,methods,p)
        require(not (good|bad)&(passed|failed),"duplicate methods")
        good|=passed;bad|=failed
    require(len(good)==62 and len(bad)==4 and not (good|bad)&(core3|core4),
            "expected 62 independent passed native (including 4 AI), 4 failed Discover; not accepted")
    return {"core_pass":25,"native_pass":62,"native_failed":sorted(bad),"full_acceptance":False}

def main():
    p=read_pin();verify_source(p)
    run=api(f"actions/runs/{RUN}")
    jobs=api(f"actions/runs/{RUN}/jobs?per_page=100")
    artifacts=api(f"actions/runs/{RUN}/artifacts?per_page=100")
    verify_metadata(p,run,jobs,artifacts)
    with tempfile.TemporaryDirectory(dir=os.environ["RUNNER_TEMP"]) as temp:
        path=Path(temp)
        download(p,path)
        receipt=verify_receipts(p,path)
        # Same original ZIPs; no second build or second network download.
        for art,dest,info in (
            ("legado-debug-apk-arm64-v8a","visual-device-apk",p["app"]),
            ("legado-device-tests-arm64-v8a","visual-device-test-apk",p["instrumentation"])):
            items=list((path/art).rglob("*.apk"));require(len(items)==1,"unexpected APK count")
            f=items[0];require(sha(f)==info["sha256"] and f.stat().st_size==info["bytes"],"inner APK mismatch")
            Path(dest).mkdir();f.rename(Path(dest)/f.name)
    report={"mode":"DIAGNOSTIC_ONLY","producer":RUN,"job":JOB,"source":BUILD,
            "producer_conclusion":"failure","receipts":receipt,"pins":p["artifacts"],"no_release":True}
    (ROOT/"visual-device-results/build-provenance.json").write_text(json.dumps(report,indent=2)+"\n")
    with Path(os.environ["GITHUB_ENV"]).open("a") as f:
        for k,v in {"EXPECTED_APK_SHA256":p["app"]["sha256"],"EXPECTED_APK_BYTES":p["app"]["bytes"],
                    "EXPECTED_VERSION_CODE":p["version_code"],"EXPECTED_VERSION_NAME":p["version_name"],
                    "DEVICE_TEST_ARTIFACT":"legado-device-tests-arm64-v8a",
                    "DEVICE_TEST_APK_SHA256":p["instrumentation"]["sha256"],
                    "DEVICE_TEST_APK_BYTES":p["instrumentation"]["bytes"],
                    "DEVICE_TEST_CLASS":p["instrumentation"]["test_class"]}.items():
            f.write(f"{k}={v}\n")
    with Path(os.environ["GITHUB_OUTPUT"]).open("a") as f:
        f.write("has_instrumentation=true\nhas_g0=true\nhas_phase4=true\n")
    print("DIAGNOSTIC_ONLY: prior source failed four Discover methods; verified 25 core and 62 independent native passes")

if __name__=="__main__":
    main()
