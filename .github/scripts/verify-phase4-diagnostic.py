#!/usr/bin/env python3
"""Exact 931 diagnostic only; one known failed backup method is not acceptance."""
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
PIN_HASH = "a6c196c9346aa58a7127a73d2ede9aadb0333c1317efc1597ecc2d1a4f47ed47"
G = runpy.run_path(str(HERE / "compose-parallel-gate.py"))
QA = G["QA"]
BUILD = "931b48601f35fe7adf2e50f024f05e47c97a95c3"
TREE = "67ca184436a1e0b708c915325944c6568382344f"
RUN = 51769238273
JOB = 160042445504
KNOWN_FAILURE = "io.legado.app.help.storage.NativeAiProviderBackupRoundTripTest.actualZipRestoresOrderDefaultAndExplicitFollowOverTargetOverride"
MARKER_PATHS = {
    ".github/workflows/visual-device-diagnostic.yml",
    ".github/visual-device-diagnostic-pin.json",
    ".github/scripts/verify-phase4-diagnostic.py",
}
ARTIFACT_NAMES = {
    "legado-debug-apk-arm64-v8a", "legado-device-tests-arm64-v8a",
    "legado-compose-build-proof", "legado-compose-stage3-core", "legado-compose-stage4-core",
    *("legado-compose-native-" + g for g in G["GROUPS"]),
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
            and p["build_tree"] == TREE and p["run"] == RUN and p["attempt"] == 1
            and p["known_failure"] == KNOWN_FAILURE, "not the exact approved diagnostic source/run")
    require(len(p["artifacts"]) == 11 and {a["name"] for a in p["artifacts"]} == ARTIFACT_NAMES
            and len({a["id"] for a in p["artifacts"]}) == 11, "exact eleven unique artifact pins required")
    require({j["id"] for j in p["jobs"]} == {JOB, 160042445510, 160042445548}
            and len(p["jobs"]) == 3, "unexpected required producer/shard jobs")
    return p

def verify_source(p):
    e = os.environ
    event = json.loads(Path(e["GITHUB_EVENT_PATH"]).read_text())
    require(e["GITHUB_REPOSITORY"] == "onestao/legado" and e["GITHUB_REF_NAME"] == "compose"
            and e["GITHUB_EVENT_NAME"] == "push", "wrong diagnostic destination")
    message = event["head_commit"]["message"]
    require("[visual-diagnostic-only]" in message and "[visual-smoke-only]" not in message,
            "diagnostic marker must never be full acceptance marker")
    require(event["before"] == BUILD and git("rev-parse", "HEAD^") == BUILD
            and git("rev-parse", "HEAD") == e["GITHUB_SHA"] and git("rev-parse", BUILD+"^{tree}") == TREE,
            "unexpected diagnostic source ancestry")
    require(set(git("diff", "--name-only", BUILD, "HEAD").splitlines()) == MARKER_PATHS,
            "production/instrumentation or unreviewed path changed")

def api(path):
    return json.loads(subprocess.check_output(["gh", "api", f"repos/onestao/legado/{path}"], timeout=60))

def verify_metadata(p, run, jobs, artifacts):
    require(run["id"] == RUN and run["head_sha"] == BUILD and run["head_branch"] == "compose"
            and run["name"] == "Cloud Check & Build" and run["event"] == "push" and run["run_attempt"] == 1
            and ((run["status"] == "in_progress" and run["conclusion"] is None)
                 or (run["status"] == "completed" and run["conclusion"] == "failure")),
            "unapproved/cancelled or mismatched diagnostic producer")
    for expected in p["jobs"]:
        matches = [j for j in jobs["jobs"] if j["id"] == expected["id"]]
        require(len(matches) == 1, "missing exact producer/shard job")
        j = matches[0]
        require(j["name"] == expected["name"] and j["status"] == "completed"
                and j["conclusion"] == expected["conclusion"], "producer/shard state changed")
        actual = {s["number"]: (s["name"], s["conclusion"]) for s in j["steps"]}
        wanted = {s["number"]: (s["name"], s["conclusion"]) for s in expected["steps"]}
        require(all(actual.get(n) == v for n, v in wanted.items()), "producer gate receipt differs")
        require({s["number"] for s in j["steps"] if s["conclusion"] == "failure"}
                == ({32} if j["id"] == JOB else set()), "unexpected producer/shard failure")
    rows = artifacts["artifacts"]
    require(len(rows) == artifacts["total_count"], "incomplete artifact listing")
    for a in p["artifacts"]:
        exact = [r for r in rows if r["id"] == a["id"] or r["name"] == a["name"]]
        require(len(exact) == 1, f"missing or ambiguous retained artifact {a['name']}")
        r = exact[0]
        require(r["id"] == a["id"] and not r["expired"] and r["name"] == a["name"]
                and r["size_in_bytes"] == a["size"] and r["digest"] == a["digest"]
                and r["workflow_run"]["id"] == RUN and r["workflow_run"]["head_sha"] == BUILD
                and r["workflow_run"]["head_branch"] == "compose", f"artifact identity mismatch {a['name']}")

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

def verify_old_group(directory, identity):
    """Retain an exact known real failure, not an exception to acceptance."""
    G["actual_identity"](directory / "run-identity.json", identity)
    expected = {"head": identity["head"], "version_code": identity["version_code"],
                "version_name": identity["version_name"], "abi": identity["abi"], "resources": "true"}
    fields = [x.split("=", 1) for x in (directory / "identity.txt").read_text().splitlines()]
    require(len(fields) == len(expected) and dict(fields) == expected, "old native provenance mismatch")
    methods = G["GROUPS"]["stage2"]
    with (directory / "matrix.tsv").open(newline="") as f:
        reader = csv.DictReader(f, delimiter="\t")
        require(reader.fieldnames == ["method", "gradle_exit", "verification_exit", "wall_seconds", "outcome"], "bad matrix")
        rows = list(reader)
    require(len(rows) == len(methods) and {r["method"] for r in rows} == set(methods), "missing/duplicate old native methods")
    require({d.name for d in directory.iterdir() if d.is_dir()} == set(methods), "unexpected method directory")
    good, bad = set(), set()
    for row in rows:
        method = row["method"]
        folder = directory / method
        qualified = method if method.startswith("io.legado.app.") else G["OLD_PREFIX"] + method
        cls, case = qualified.rsplit(".", 1)
        require((folder / "gradle-finished").is_file() and bool(re.fullmatch(r"[0-9]+s", row["wall_seconds"])),
                "unfinished native worker")
        if qualified == KNOWN_FAILURE:
            require(row["gradle_exit"] == row["verification_exit"] == "1" and row["outcome"] == "TEST_FAILED",
                    "known backup must be real failed assertion, not missing/skip/timeout")
            reports = list((folder / "xml").glob("TEST-*.xml"))
            require(len(reports) == 1, "missing failed backup XML")
            root = ET.parse(reports[0]).getroot()
            cases = list(root.iter("testcase"))
            require(len(cases) == 1 and cases[0].get("classname") == cls and cases[0].get("name") == case,
                    "incorrect failed backup method")
            fail = cases[0].find("failure")
            require(all(int(root.get(k, "0")) == v for k, v in
                        {"tests": 1, "failures": 1, "errors": 0, "skipped": 0}.items())
                    and len(cases[0].findall("failure")) == 1 and fail is not None
                    and all(cases[0].find(k) is None for k in ("error", "skipped", "assumption"))
                    and "BackupGenerationFailed" in (fail.get("message") or "")
                    and "BackupGenerationFailed" in (fail.text or ""), "known actual backup failure changed")
            bad.add(qualified)
            continue
        require(row["gradle_exit"] == row["verification_exit"] == "0" and row["outcome"] == "PASS",
                f"failed/timeout/skipped previously passed old native {method}")
        require(QA["verify_native"](folder, cls, case, "stage2") == 0, f"independent native gate failed {method}")
        good.add(qualified)
    require(len(good) == 17 and bad == {KNOWN_FAILURE}, "not exact 17 passed + one failed old native")
    return good, bad

def verify_receipts(p, directory):
    identity = {"abi": "arm64-v8a", "attempt": str(p["attempt"]), "head": BUILD, "tree": TREE, "run": str(RUN),
                "version_code": str(p["version_code"]), "version_name": p["version_name"]}
    QA["validate_manifest"]()
    proof = json.loads((directory / "legado-compose-build-proof/compose-build-proof.json").read_text())
    require(proof == {"identity": identity, "app": G["apk_entry"](directory / "legado-debug-apk-arm64-v8a"),
                      "instrumentation": G["apk_entry"](directory / "legado-device-tests-arm64-v8a")},
            "exact build proof mismatch")
    core3 = G["verify_core"](directory / "legado-compose-stage3-core/compose-stage3-core-results", G["AI_CORE"], identity)
    core4 = G["verify_core"](directory / "legado-compose-stage4-core/compose-stage4-core-results", QA["CORE"], identity)
    require(len(core3) == 9 and len(core4) == 16 and not core3 & core4, "unexpected exact core tests")
    good, bad = verify_old_group(directory / "legado-compose-native-stage2", identity)
    phase4 = set()
    for group, methods in G["GROUPS"].items():
        if group == "stage2":
            continue
        passed = G["verify_group"](directory / f"legado-compose-native-{group}", group, methods, identity)
        require(not (good | bad | phase4) & passed, "duplicate native methods")
        phase4 |= passed
    require(len(phase4) == 48 and len(good | phase4) == 65 and not (good | phase4 | bad) & (core3 | core4),
            "incorrect independent exact native methods")
    return {"core_pass": 25, "native_pass": 65, "phase4_pass": 48, "native_failed": sorted(bad),
            "stage5_acceptance": False, "full_acceptance": False}

def main():
    p = read_pin()
    verify_source(p)
    run = api(f"actions/runs/{RUN}")
    jobs = api(f"actions/runs/{RUN}/jobs?per_page=100")
    artifacts = api(f"actions/runs/{RUN}/artifacts?per_page=100")
    verify_metadata(p, run, jobs, artifacts)
    with tempfile.TemporaryDirectory(dir=os.environ["RUNNER_TEMP"]) as temp:
        path = Path(temp)
        download(p, path)
        receipt = verify_receipts(p, path)
        for art, dest, info in (
            ("legado-debug-apk-arm64-v8a", "visual-device-apk", p["app"]),
            ("legado-device-tests-arm64-v8a", "visual-device-test-apk", p["instrumentation"])):
            items = list((path / art).rglob("*.apk"))
            require(len(items) == 1, "unexpected APK count")
            f = items[0]
            require(sha(f) == info["sha256"] and f.stat().st_size == info["bytes"], "inner APK mismatch")
            Path(dest).mkdir()
            f.rename(Path(dest) / f.name)
    report = {"mode": "DIAGNOSTIC_ONLY", "producer": RUN, "job": JOB, "source": BUILD,
              "producer_status": run["status"], "producer_conclusion": run["conclusion"],
              "receipts": receipt, "pins": p["artifacts"], "no_release": True}
    (ROOT / "visual-device-results/build-provenance.json").write_text(json.dumps(report, indent=2)+"\n")
    with Path(os.environ["GITHUB_ENV"]).open("a") as f:
        for k, v in {"EXPECTED_APK_SHA256": p["app"]["sha256"], "EXPECTED_APK_BYTES": p["app"]["bytes"],
                     "EXPECTED_VERSION_CODE": p["version_code"], "EXPECTED_VERSION_NAME": p["version_name"],
                     "DEVICE_TEST_ARTIFACT": "legado-device-tests-arm64-v8a",
                     "DEVICE_TEST_APK_SHA256": p["instrumentation"]["sha256"],
                     "DEVICE_TEST_APK_BYTES": p["instrumentation"]["bytes"],
                     "DEVICE_TEST_CLASS": p["instrumentation"]["test_class"]}.items():
            f.write(f"{k}={v}\n")
    with Path(os.environ["GITHUB_OUTPUT"]).open("a") as f:
        f.write("has_instrumentation=true\nhas_g0=true\nhas_phase4=true\n")
    print("DIAGNOSTIC ONLY: verified 25 core, 48 Phase4, 17 other native; exact backup failure retained; not acceptance")

if __name__ == "__main__":
    main()
