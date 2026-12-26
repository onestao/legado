#!/usr/bin/env python3
"""One enumerated resource-backed JVM diagnostic; never full acceptance."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import runpy
import subprocess

HERE=Path(__file__).resolve().parent
G=runpy.run_path(str(HERE/"compose-parallel-gate.py"))
QA=G["QA"]
BRANCH="compose-diagnostic/appearance"
BASE="20cb73e4cb1cedbb5221a074500662ca99e3beaf"
BASE_TREE="e5584a92abdab7643c472bb33ed2a7e4b2cd787c"
GROUP="appearance-ui"
CLASS="io.legado.app.ui.main.NativeBVisualPagesTest"
METHOD="miuixActualAppearanceFragmentApi35"
EXACT=CLASS+"."+METHOD
CAPTURES={
    "actual-appearance-fragment-MIUIX-api35.png":(390,820),
    "actual-appearance-fragment-MIUIX-SYSTEM-api35.png":(390,820),
    "actual-appearance-fragment-MIUIX-EXISTING-api35.png":(390,820),
    "actual-appearance-fragment-MIUIX-SEED-api35.png":(390,820),
    "actual-appearance-fragment-dynamic-switch-MIUIX-api35.png":(390,820),
}
def require(condition,message):
    if not condition: raise ValueError(message)
def git(*args,raw=False):
    result=subprocess.check_output(["git",*args])
    return result if raw else result.decode("utf-8").strip()
def require_target():
    require(os.environ.get("GITHUB_EVENT_NAME")=="push" and os.environ.get("GITHUB_REF_NAME")==BRANCH,
            "only the enumerated diagnostic branch push is permitted")
    require(EXACT in QA["ALL_GROUPS"][GROUP] and QA["EXACT_NATIVE_CAPTURES"].get(EXACT)==CAPTURES,
            "exact diagnostic method/capture contract changed; review required")
def make_plan():
    require_target()
    identity=G["current_identity"]()
    require(git("rev-parse",BASE+"^{tree}")==BASE_TREE,"reviewed diagnostic base mismatch")
    require(subprocess.run(["git","merge-base","--is-ancestor",BASE,identity["head"]]).returncode==0,
            "diagnostic branch is not based on reviewed full-run source")
    raw=git("diff","--name-status","-z","--no-renames",BASE,identity["head"],raw=True).split(b"\0")
    require(raw[-1]==b"" and len(raw[:-1])%2==0,"malformed changed-path inventory")
    changes=[]
    for status,path in zip(raw[::2],raw[1::2]):
        status=status.decode("ascii");path=path.decode("utf-8")
        require(path and not path.startswith("/") and ".." not in Path(path).parts
                and not any(ord(c)<32 for c in path),"invalid diagnostic path")
        changes.append([status,path])
    return {"schema":1,"profile":"DIAGNOSTIC_ONLY","identity":identity,"base":BASE,"base_tree":BASE_TREE,
            "branch":BRANCH,"changed":changes,"method":EXACT,"gate":GROUP,
            "captures":{n:list(v) for n,v in CAPTURES.items()},"release_eligible":False,"full_acceptance":False,
            "hardware_optics":False,"resources":True,"gradle_java":17,"test_java":21,
            "fresh_method_workers":1,"apk_assembled":False}
def sha(path):
    with path.open("rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()
def verify_java_logs(root):
    for file,ver in (("gradle-java.txt",17),("test-java.txt",21)):
        require(re.search(r'version "'+str(ver)+r'([."]|$)',(root/file).read_text()),"wrong actual Java execution environment")
def receipt(root,plan):
    require(json.loads((root/"plan.json").read_text())==plan,"diagnostic plan/identity mismatch")
    verify_java_logs(root)
    require((root/"prepare-gradle.log").is_file() and (root/"prepare-exit.txt").read_text()=="0\n",
            "resource preparation missing or failed")
    require((root/"gradle.log").is_file() and (root/"gradle.log").stat().st_size>0 and
            (root/"gradle-finished").is_file() and (root/"gradle-exit.txt").read_text()=="0\n",
            "actual diagnostic Gradle worker missing or failed")
    require({p.name for p in (root/"xml").glob("TEST-*.xml")}=={f"TEST-{CLASS}.xml"},"missing/extra exact XML")
    require(QA["verify_native"](root,CLASS,METHOD,GROUP)==0,"actual method/captures failed")
    # QA verifies exact names, actual PNG validity and dimensions and no failures/skips.
    # Reject any unexpected file in capture folder, not merely an extra PNG.
    require({p.name for p in (root/"previews").iterdir()}==set(CAPTURES),"incorrect exact capture inventory")
    files={}
    for p in sorted(root.rglob("*")):
        require(not p.is_symlink(),"unexpected diagnostic symlink")
        if p.is_file() and p!=root/"receipt.json":
            files[str(p.relative_to(root))]=sha(p)
    return {"schema":1,"plan":plan,"result":"PASS_EXACT_METHOD_DIAGNOSTIC_ONLY",
            "actual_method":EXACT,"fresh_method_invocations":1,"actual_capture_count":5,
            "files":files,"release_eligible":False,"full_acceptance":False,"hardware_optics":False}
def main():
    p=argparse.ArgumentParser()
    p.add_argument("action",choices=("plan","seal","verify"))
    p.add_argument("directory",type=Path)
    a=p.parse_args()
    plan=make_plan()
    if a.action=="plan":
        a.directory.mkdir()
        G["save"](a.directory/"plan.json",plan)
        print("DIAGNOSTIC ONLY",EXACT)
    else:
        result=receipt(a.directory,plan)
        if a.action=="seal":G["save"](a.directory/"receipt.json",result)
        else:require(json.loads((a.directory/"receipt.json").read_text())==result,"diagnostic receipt/source/hash mismatch")
        print("PASS exact one actual native method and five captures; DIAGNOSTIC ONLY; no full acceptance or release")
if __name__=="__main__":main()
