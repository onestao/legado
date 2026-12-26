#!/usr/bin/env python3
"""Conservative preview planning and exact fresh same-run scoped evidence.
Full acceptance remains the existing compose push workflow. Never promote preview.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import runpy
import subprocess
import sys

HERE=Path(__file__).resolve().parent
G=runpy.run_path(str(HERE/"compose-parallel-gate.py"))
QA=G["QA"]
# Exact audited leaf Kotlin files. Only number-literal changes in their
# existing shape are eligible; no new declarations, imports, calls, identifiers,
# resources, tests, security/persistence or shared infrastructure.
BASE="app/src/main/java/io/legado/app/ui/"
LEAVES={
    BASE+"main/MainChromeGesturePolicy.kt":("main-chrome", ("stage4-e",), ("stage4-e",)),
    BASE+"book/read/ReadAloudPlayerDisplayPolicy.kt":("reader-display", ("stage4-b","stage4-c"), ("stage4-b","stage4-c","reader-glass")),
}
# Special scope: only typography object, not chapter identity, validation or paging.
READER_LEAF=BASE+"book/read/ReadAloudPlayerDisplayPolicy.kt"
NUM=re.compile(r"(?<![\w.])(?:0[xX][0-9a-fA-F]+|[0-9]+(?:\.[0-9]+)?)(?:[fFlL])?(?![\w.])")
# Deliberately allow numeric tuning only: operators/declarations and every other
# character remain exact. Extend leaf list only by a full-gated policy change.
def number_shape(s):
    return NUM.sub("<number>",s)
def safe_leaf(path,before,after):
    if path not in LEAVES or before==after:return False
    if path==READER_LEAF:
        boundary="/** The chapter DAO's indices"
        if before.count(boundary)!=1 or after.count(boundary)!=1:return False
        left,right=before.split(boundary,1)
        newleft,newright=after.split(boundary,1)
        return right==newright and number_shape(left)==number_shape(newleft)
    return number_shape(before)==number_shape(after)

def classify(changes,request):
    if request not in ("auto","development-preview","module","full"):raise ValueError("invalid requested profile")
    if request=="full" or not changes:return "full",[]
    modules={}
    for status,path,before,after in changes:
        if status!="M" or not safe_leaf(path,before,after):return "full",[]
        module,preview,module_groups=LEAVES[path];modules[module]=(preview,module_groups)
    profile="module" if request=="module" or len(modules)>1 else "development-preview"
    groups=sorted({g for pair in modules.values() for g in pair[1 if profile=="module" else 0]})
    return profile,groups

def git(*args,raw=False):
    data=subprocess.check_output(["git",*args])
    return data if raw else data.decode("utf-8").strip()

def source_changes(base,head):
    G["require"](bool(re.fullmatch("[0-9a-f]{40}",base)) and bool(re.fullmatch("[0-9a-f]{40}",head)),"invalid source identity")
    G["require"](git("rev-parse",base+"^{commit}")==base and git("rev-parse",head+"^{commit}")==head,"not exact commits")
    G["require"](subprocess.run(["git","merge-base","--is-ancestor",base,head]).returncode==0,"base is not ancestor; full required")
    raw=git("diff","--name-status","-z","--no-renames",base,head,raw=True).split(b"\0")
    G["require"](raw[-1]==b"" and len(raw[:-1])%2==0,"invalid changed paths")
    changes=[]
    for status,path in zip(raw[::2],raw[1::2]):
        st=status.decode("ascii");p=path.decode("utf-8")
        G["require"](p and not p.startswith("/") and ".." not in Path(p).parts and not any(ord(c)<32 for c in p),"invalid changed path")
        before=after=""
        if st=="M" and p in LEAVES:
            # File-mode or symlink changes never qualify.
            mode=lambda rev:git("ls-tree",rev,"--",p).split()[0]
            if mode(base)==mode(head)=="100644":
                before=git("show",f"{base}:{p}",raw=True).decode("utf-8")
                after=git("show",f"{head}:{p}",raw=True).decode("utf-8")
        changes.append((st,p,before,after))
    return changes

def exact_core():
    return {**G["AI_CORE"],**QA["CORE"]}

def build_plan(base,request):
    identity=G["current_identity"]()
    changes=source_changes(base,identity["head"])
    profile,groups=classify(changes,request)
    core=exact_core() if profile!="full" else {}
    groups_methods={g:list(QA["ALL_GROUPS"][g]) for g in groups}
    methods=[m for group in groups_methods.values() for m in group]
    G["require"](len(methods)==len(set(methods)),"duplicate scoped methods")
    G["require"](not set(methods)&{f"{cls}.{m}" for cls,ms in core.items() for m in ms},"core/native overlap")
    return {"schema":1,"identity":identity,"base":base,"base_tree":git("rev-parse",base+"^{tree}"),
            "request":request,"profile":profile,"changed":[[s,p] for s,p,_,_ in changes],
            "core":{k:sorted(v) for k,v in sorted(core.items())},"native":groups_methods,
            "release_eligible":False,"stage5_executed":False,"hardware_optics_executed":False}

def checked_plan(path,base=None):
    plan=json.loads(Path(path).read_text())
    if base is not None:G["require"](plan["base"]==base,"base mismatch")
    G["require"](plan==build_plan(plan["base"],plan["request"]),"plan/source/attempt mismatch")
    G["require"](plan["profile"] in ("module","development-preview"),"FULL REQUIRED: use compose push; preview cannot accept")
    return plan

def sha(p):
    with p.open("rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()

def receipt(root,plan):
    root=Path(root)
    expected={"plan.json","core",*("compose-native-"+g+"-results" for g in plan["native"])}
    G["require"]({p.name for p in root.iterdir() if p.name!="receipt.json"}==expected,"unexpected/missing scoped evidence")
    G["require"](json.loads((root/"plan.json").read_text())==plan,"artifact plan mismatch")
    expected_core={k:set(v) for k,v in plan["core"].items()}
    core=G["verify_core"](root/"core",expected_core,plan["identity"])
    G["require"](len(core)==25,"wrong exact core count")
    all_native=set()
    for g,methods in plan["native"].items():
        actual=G["verify_group"](root/f"compose-native-{g}-results",g,methods,plan["identity"])
        G["require"](not actual&all_native and not actual&core,"duplicate scoped executed method")
        all_native|=actual
    inventory={}
    for p in sorted(root.rglob("*")):
        G["require"](not p.is_symlink(),"unexpected symlink evidence")
        if p.is_file() and p!=root/"receipt.json":
            inventory[str(p.relative_to(root))]=sha(p)
    return {"schema":1,"plan":plan,"executed_core":sorted(core),"executed_native":sorted(all_native),
            "files":inventory,"result":"SCOPED_PREVIEW_ONLY","release_eligible":False}

def main():
    parser=argparse.ArgumentParser()
    sub=parser.add_subparsers(dest="cmd",required=True)
    p=sub.add_parser("plan");p.add_argument("base");p.add_argument("profile");p.add_argument("output",type=Path)
    p=sub.add_parser("allow-group");p.add_argument("plan",type=Path);p.add_argument("group")
    p=sub.add_parser("core-filters");p.add_argument("plan",type=Path)
    p=sub.add_parser("groups");p.add_argument("plan",type=Path)
    p=sub.add_parser("seal");p.add_argument("root",type=Path);p.add_argument("base")
    p=sub.add_parser("verify");p.add_argument("root",type=Path);p.add_argument("base")
    a=parser.parse_args()
    if a.cmd=="plan":
        plan=build_plan(a.base,a.profile);G["save"](a.output,plan)
        print(plan["profile"])
        if plan["profile"]=="full":raise SystemExit("FULL REQUIRED; no scoped evidence or release")
    elif a.cmd=="allow-group":
        pl=checked_plan(a.plan);G["require"](a.group in pl["native"],"group not selected")
    elif a.cmd=="core-filters":
        pl=checked_plan(a.plan)
        for cls,ms in pl["core"].items():
            for m in ms:print(f"{cls}.{m}")
    elif a.cmd=="groups":
        print("\n".join(checked_plan(a.plan)["native"]))
    else:
        plan=checked_plan(a.root/"plan.json",a.base)
        result=receipt(a.root,plan)
        if a.cmd=="seal":G["save"](a.root/"receipt.json",result)
        else:G["require"](json.loads((a.root/"receipt.json").read_text())==result,"scoped receipt hash/method mismatch")
        print(f"PASS SCOPED PREVIEW ONLY: {len(result['executed_core'])} core + {len(result['executed_native'])} selected native methods; NOT FULL; NO RELEASE")
if __name__=="__main__":main()
