#!/usr/bin/env python3
"""Targeted synthetic protected/basic appearance A/B fixture, local only.

Run on the exact, already installed CI test APK pair and disposable offline
emulator. The two owners use separately cleared application data, no account,
external service or synthetic network bypass. The owned temporary transport
contains only fixture-produced archives and is never uploaded as CI evidence.
This is not all appearance assets, S3, or two physical-device acceptance.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import tempfile

PKG = "io.legado.app.tts.test"
CLASS = PKG.removesuffix(".tts.test") + ".help.storage.ProtectedAppearanceIndependentInstallDeviceTest"
METHOD = {"A": "sourceActualProtectedAndBasicAppearance", "B": "targetActualSelectedAppearanceContinuation"}
GUEST = "files/appearance-independent-fixture"
SOURCE_KEYS = {"run","fullSha","basicSha","fontSha","bgSha","sourceTextSize","sourcePaddingTop"}
TARGET_TRUE = {"basicNoLayouts","wrongPassDenied","fullPreviewNoLayoutMutation",
               "separateApprovedFontAndTypography","nonSharedPending","localCredentialsUnchanged","offline"}
TARGET_KEYS = {"run","fullSha","basicSha","restoredFontSha","preservedTargetBgSha","textSize","paddingTop"} | TARGET_TRUE
EVIDENCE_REQUIRED = {"run-identity.json","owner-A.txt","owner-B.txt","owner-A.exit","owner-B.exit",
                     "source.json","target.json","transfer.json","cleanup.txt"}
SECRET_LITERALS = ("synthetic protected appearance archive key","synthetic wrong appearance archive key",
                   "synthetic local appearance receipt key A","synthetic local appearance receipt key B",
                   "synthetic-local-only-A","synthetic-local-only-B")
IDENTITY_KEYS = {"sourceCommit","sourceTree","sourceRun","appArtifact","testArtifact","appSha","testSha",
                 "installedAppSha","installedTestSha","visualRun","visualAttempt","serial","fingerprint"}

def require(ok, message):
    if not ok:
        raise ValueError(message)

def sha(path):
    h = hashlib.sha256()
    with path.open("rb") as f:
        for b in iter(lambda:f.read(65536),b""):
            h.update(b)
    return h.hexdigest()

def expected_identity():
    def get(name, pattern):
        v=os.environ[name]
        require(re.fullmatch(pattern,v) is not None,"invalid exact source environment "+name)
        return v
    return {"sourceCommit":get("PREDICTIVE_SOURCE_COMMIT",r"[0-9a-f]{40}"),
            "sourceTree":get("PREDICTIVE_SOURCE_TREE",r"[0-9a-f]{40}"),
            "sourceRun":get("PREDICTIVE_SOURCE_CI_RUN_ID",r"[0-9]+"),
            "appArtifact":get("PREDICTIVE_APP_ARTIFACT_ID",r"[0-9]+"),
            "testArtifact":get("PREDICTIVE_TEST_ARTIFACT_ID",r"[0-9]+"),
            "appSha":get("PREDICTIVE_APP_SHA256",r"[0-9a-f]{64}"),
            "testSha":get("PREDICTIVE_TEST_SHA256",r"[0-9a-f]{64}"),
            "visualRun":get("GITHUB_RUN_ID",r"[0-9]+"),
            "visualAttempt":get("GITHUB_RUN_ATTEMPT",r"1")}
def save(path,value):
    with path.open("x",encoding="utf8") as f:
        json.dump(value,f,ensure_ascii=False,indent=2)
        f.write("\n")
def read(path):
    def unique(items):
        obj=dict(items)
        require(len(obj)==len(items),"duplicate receipt fields")
        return obj
    return json.loads(path.read_text(encoding="utf8"),object_pairs_hook=unique)

def verify_log(path,owner):
    current={};timeline=[];starts=[];passes=[];markers=[]
    data=path.read_text(encoding="utf8")
    for row in data.splitlines():
        if row.startswith("INSTRUMENTATION_STATUS: "):
            k,sep,v=row.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            require(bool(sep) and k not in current,"ambiguous instrumentation status")
            current[k]=v
        elif row.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code=int(row.rsplit(" ",1)[1]);timeline.append(code)
            if code==2:
                require(current=={("appearance_source" if owner=="A" else "appearance_target"):"1"},"unexpected fixture marker")
                markers.append(code)
            elif code==1 or code==0:
                item=current.get("class","")+"#"+current.get("test","")
                (starts if code==1 else passes).append(item)
            else:raise ValueError("actual instrumented method failed/ignored")
            current={}
    require(not current and timeline==[1,2,0] and len(markers)==1 and starts==passes==[CLASS+"#"+METHOD[owner]],"incomplete instrumentation order")
    require(len(re.findall(r"^OK \(1 test\)$",data,re.M))==1 and
            len(re.findall(r"^INSTRUMENTATION_CODE: -1$",data,re.M))==1,"missing Android successful terminal marker")

def verify(root,expected):
    files={p.name for p in root.iterdir()}
    require(files in (EVIDENCE_REQUIRED,EVIDENCE_REQUIRED|{"summary.json"}) and
            all(p.is_file() and not p.is_symlink() for p in root.iterdir()),"unexpected evidence file or directory")
    for p in root.iterdir():
        require(p.stat().st_size<=1024*1024,"unbounded evidence file")
        require(all(v not in p.read_text(encoding="utf8") for v in SECRET_LITERALS),"synthetic secret in evidence")
    ident=read(root/"run-identity.json")
    require(set(ident)==IDENTITY_KEYS and all(ident[k]==v for k,v in expected.items()),"wrong exact source identity")
    require(ident["installedAppSha"]==expected["appSha"] and ident["installedTestSha"]==expected["testSha"],"installed pair mismatch")
    require(re.fullmatch(r"emulator-[0-9]+",ident["serial"]) is not None and
            isinstance(ident["fingerprint"],str) and "sdk" in ident["fingerprint"].lower(),"not disposable SDK emulator")
    verify_log(root/"owner-A.txt","A");verify_log(root/"owner-B.txt","B")
    require((root/"owner-A.exit").read_text().splitlines()==["0"] and
            (root/"owner-B.exit").read_text().splitlines()==["0"],"shell command failure")
    s=read(root/"source.json");t=read(root/"target.json");x=read(root/"transfer.json")
    require(set(s)==SOURCE_KEYS and set(t)==TARGET_KEYS,"unexpected receipt fields")
    require(all(isinstance(s[k],str) and re.fullmatch(r"[a-f0-9]{64}",s[k]) for k in ("fullSha","basicSha","fontSha","bgSha")),"invalid source hash")
    require(re.fullmatch(r"[a-f0-9]{32}",s["run"]) is not None and t["run"]==s["run"],"owner token mismatch")
    require(s["fullSha"]!=s["basicSha"] and t["fullSha"]==s["fullSha"] and t["basicSha"]==s["basicSha"],"wrong archive bytes across installs")
    require(t["restoredFontSha"]==s["fontSha"] and re.fullmatch(r"[a-f0-9]{64}",t["preservedTargetBgSha"]) is not None and t["preservedTargetBgSha"]!=s["bgSha"],"wrong restored font or local bg preservation")
    require((s["sourceTextSize"],s["sourcePaddingTop"],t["textSize"],t["paddingTop"])==(34,25,34,25)
            and all(type(t[k]) is bool and t[k] for k in TARGET_TRUE),"missing actual typed restoration receipt")
    require(set(x)=={"run","fullSha","basicSha","fullBytes","basicBytes","sourceJsonSha","targetFullSha","targetBasicSha","targetSourceJsonSha"} and x["run"]==s["run"],"wrong transfer receipt")
    require(x["fullSha"]==x["targetFullSha"]==s["fullSha"] and
            x["basicSha"]==x["targetBasicSha"]==s["basicSha"] and
            x["sourceJsonSha"]==x["targetSourceJsonSha"]==sha(root/"source.json"),"host/target transport hash mismatch")
    require(type(x["fullBytes"]) is int and 1<=x["fullBytes"]<=64*1024*1024 and
            type(x["basicBytes"]) is int and 1<=x["basicBytes"]<=1024*1024,"unbounded transfer bytes")
    require((root/"cleanup.txt").read_text().splitlines()==["PASS two isolated owners; fixture data cleared; offline maintained"],"cleanup/owner isolation missing")
    return {"status":"PASS","methods":2,"independentAppDataOwners":2,"physicalEmulators":1,
            "scope":"exact shared font and selected typography; explicit protected/basic local writer; non-shared background pending",
            "allAppearanceAssetsAcceptance":"NOT_EVALUATED","S3CloudAcceptance":"NOT_EVALUATED"}

def run(serial,root,expected):
    require(os.environ.get("GITHUB_ACTIONS")=="true" and re.fullmatch(r"emulator-[0-9]+",serial),"CI disposable emulator only")
    require(not root.exists(),"fresh dedicated evidence directory required")
    def adb(*args,timeout=20,**kwargs):
        return subprocess.run(["adb","-s",serial,*args],timeout=timeout,check=True,**kwargs)
    def shell(*args,timeout=20):
        return adb("shell",*args,timeout=timeout,stdout=subprocess.PIPE,text=True).stdout.replace("\r","").strip()
    fingerprint=None
    def guard():
        listing=subprocess.run(["adb","devices"],timeout=20,check=True,stdout=subprocess.PIPE,text=True).stdout.splitlines()
        require([l.split() for l in listing[1:] if l.strip()]==[[serial,"device"]],"single authorized emulator required")
        if fingerprint is not None:
            require(shell("getprop","ro.build.fingerprint")==fingerprint,"guest fingerprint changed")
        require(shell("getprop","ro.kernel.qemu")=="1" and shell("getprop","ro.build.version.sdk")=="36" and
                shell("am","get-current-user")=="0" and "sdk" in shell("getprop","ro.build.fingerprint").lower(),"wrong emulator")
        require(shell("settings","get","global","airplane_mode_on")=="1" and
                not shell("ip","-4","route","show","default") and not shell("ip","-6","route","show","default"),"offline gate")
    def installed(package):
        value=shell("pm","path",package)
        require(re.fullmatch(r"package:/data/app/[A-Za-z0-9_./=+~-]+/base\.apk",value) is not None,"unexpected split APK")
        h=shell("sha256sum",value.removeprefix("package:")).split()
        require(len(h)==2 and re.fullmatch(r"[0-9a-f]{64}",h[0]) is not None,"installed bytes unknown")
        return h[0]
    def pair():
        guard()
        a,b=installed(PKG),installed(PKG+".test")
        require(a==expected["appSha"] and b==expected["testSha"],"installed pair changed")
        return a,b
    def clear():
        check_owner()
        for package in (PKG+".test",PKG):
            check_owner()
            shell("am","force-stop",package)
            check_owner()
            require(shell("pm","clear",package,timeout=45)=="Success","fresh app owner clear failed")
        check_owner()
        adb("shell","run-as",PKG,"test","!","-e",GUEST)
    def instrument(owner,token):
        check_owner()
        # Keep unpublished raw instrumentation outside evidence and redact fixed
        # synthetic-only credentials even on timeout/loss of the test process.
        with tempfile.TemporaryFile(mode="w+b",dir=os.environ["RUNNER_TEMP"]) as raw:
            try:
                p=subprocess.run(["adb","-s",serial,"shell","-T","am","instrument","-w","-r",
                    "-e","class",CLASS+"#"+METHOD[owner],"-e","appearance_fixture","disposable-emulator-only",
                    "-e","appearance_owner",owner,"-e","appearance_run",token,PKG+".test/androidx.test.runner.AndroidJUnitRunner"],
                    timeout=240,stdout=raw,stderr=subprocess.STDOUT)
            finally:
                raw.seek(0)
                data=raw.read(1024*1024+1)
                primary_failed=sys.exc_info()[0] is not None
                if len(data)>1024*1024:
                    if not primary_failed:raise ValueError("unbounded instrumentation log")
                    print("Unbounded instrumentation log omitted; original failure preserved.",file=sys.stderr)
                else:
                    sanitized=data.decode("utf8",errors="replace")
                    for value in SECRET_LITERALS:sanitized=sanitized.replace(value,"[synthetic credential redacted]")
                    (root/f"owner-{owner}.txt").write_text(sanitized,encoding="utf8")
        (root/f"owner-{owner}.exit").write_text(str(p.returncode)+"\n")
        require(p.returncode==0,"instrumentation shell failed");verify_log(root/f"owner-{owner}.txt",owner);pair()
    def pull(name,destination,limit):
        count=shell("run-as",PKG,"stat","-c","%s",f"{GUEST}/{name}")
        require(count.isdigit() and 1<=int(count)<=limit,"unbounded fixture input")
        with destination.open("xb") as f:adb("exec-out","run-as",PKG,"cat",f"{GUEST}/{name}",timeout=90,stdout=f)
        require(destination.stat().st_size==int(count),"fixture pull changed")
    def pull_receipt(name,temp,owner,token):
        path=temp/name
        pull(name,path,16384)
        receipt=read(path)
        keys=SOURCE_KEYS if owner=="A" else TARGET_KEYS
        require(type(receipt) is dict and set(receipt)==keys and receipt["run"]==token,"unexpected fixture receipt")
        hashes=("fullSha","basicSha","fontSha","bgSha") if owner=="A" else ("fullSha","basicSha","restoredFontSha","preservedTargetBgSha")
        numbers=("sourceTextSize","sourcePaddingTop") if owner=="A" else ("textSize","paddingTop")
        require(all(type(receipt[k]) is str and re.fullmatch(r"[a-f0-9]{64}",receipt[k]) for k in hashes) and
                all(type(receipt[k]) is int and 0<=receipt[k]<=100 for k in numbers) and
                (owner=="A" or all(type(receipt[k]) is bool for k in TARGET_TRUE)),"invalid receipt value")
        # Write only a fully typed receipt; no arbitrary file bytes reach evidence.
        with (root/name).open("xb") as f:f.write(path.read_bytes())
        return receipt
    def push(name,source):
        target=GUEST+"/inbox/"+name
        adb("shell","run-as",PKG,"test","!","-e",target)
        with source.open("rb") as f:
            adb("shell","-T",f"run-as {PKG} sh -c 'cat > {target}'",timeout=90,stdin=f,stdout=subprocess.PIPE)
        value=shell("run-as",PKG,"sha256sum",target).split()
        require(len(value)==2 and value[0]==sha(source),"fixture transfer changed")
        return value[0]
    guard()
    require(sha(Path(os.environ["VISUAL_APK"]))==expected["appSha"] and sha(Path(os.environ["VISUAL_TEST_APK"]))==expected["testSha"],"wrong input pair bytes")
    fingerprint=shell("getprop","ro.build.fingerprint")
    app,test=pair();root.mkdir(parents=True)
    save(root/"run-identity.json",expected|{"installedAppSha":app,"installedTestSha":test,"serial":serial,"fingerprint":fingerprint})
    token=secrets.token_hex(16)
    # Ownership lease remains outside both cleared app data stores. It is unique
    # to this verified disposable guest and must still match before every clear.
    marker="/data/local/tmp/legado-appearance-owner-"+token
    def check_owner():
        pair()
        require(shell("cat",marker)==token,"disposable ownership lease changed")
    ownership_started=False
    both_finished=False
    pair()
    adb("shell",f"umask 077; set -C; printf '%s\\n' '{token}' > '{marker}'")
    check_owner()
    ownership_started=True
    # No archive payload is retained in the result artifact; exact local transport via
    # private temporary directory and fresh independent installed data owners.
    try:
        with tempfile.TemporaryDirectory(prefix="legado-appearance-transport-",dir=os.environ["RUNNER_TEMP"]) as temp:
            temp=Path(temp)
            clear();instrument("A",token)
            pull("full.zip",temp/"full.zip",64*1024*1024)
            pull("basic.zip",temp/"basic.zip",1024*1024)
            source=pull_receipt("source.json",temp,"A",token)
            require(source["run"]==token and source["fullSha"]==sha(temp/"full.zip") and source["basicSha"]==sha(temp/"basic.zip"),"source receipt not actual transported bytes")
            clear()
            adb("shell","run-as",PKG,"mkdir","-p",GUEST+"/inbox")
            x={"run":token,"fullSha":sha(temp/"full.zip"),"basicSha":sha(temp/"basic.zip"),
                "fullBytes":(temp/"full.zip").stat().st_size,"basicBytes":(temp/"basic.zip").stat().st_size,
                "sourceJsonSha":sha(root/"source.json")}
            for name,path,k in [("full.zip",temp/"full.zip","targetFullSha"),
                                 ("basic.zip",temp/"basic.zip","targetBasicSha"),
                                 ("source.json",root/"source.json","targetSourceJsonSha")]:
                x[k]=push(name,path)
            save(root/"transfer.json",x)
            instrument("B",token);pull_receipt("target.json",temp,"B",token)
            both_finished=True
    finally:
        primary_failed=sys.exc_info()[0] is not None
        if ownership_started:
            try:
                # No destructive action if device, installed pair, offline guard
                # or exact disposable ownership lease is no longer proven.
                check_owner()
                clear()
                check_owner()
                adb("shell","rm",marker)
                pair()
                adb("shell","test","!","-e",marker)
                (root/"cleanup.txt").write_text(
                    ("PASS two isolated owners; fixture data cleared; offline maintained" if both_finished
                     else "PASS incomplete fixture data cleared; offline maintained")+"\\n")
            except Exception:
                if not primary_failed:raise
                print("Cleanup not verified; original fixture failure preserved.",file=sys.stderr)
    save(root/"summary.json",verify(root,expected))
def main():
    p=argparse.ArgumentParser();p.add_argument("mode",choices=["run","verify"]);p.add_argument("directory",type=Path);p.add_argument("--serial")
    a=p.parse_args();expected=expected_identity()
    if a.mode=="run":run(a.serial,a.directory,expected)
    else:print(json.dumps(verify(a.directory,expected),indent=2))
if __name__=="__main__":main()
