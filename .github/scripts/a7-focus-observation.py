#!/usr/bin/env python3
"""A7 no-input first-launch focus observation; fixed enums only, never write raw UI or focus dumps."""
import json, os, pathlib, re, runpy, sys, time, xml.etree.ElementTree as ET
PKG="io.legado.app.tts.test"
TARGETS={PKG+"/io.legado.app.ui.welcome.WelcomeActivity",PKG+"/io.legado.app.ui.main.MainActivity"}
KEYS=("mCurrentFocus","mFocusedWindow","mFocusedApp","topResumedActivity","mResumedActivity","ResumedActivity","Resumed")
def normalize(component):
    a,b=component.split("/",1)
    return a+"/"+(a+b if b.startswith(".") else b)
def record(rows,kind):
    if not rows:return {"status":"NO_FIELD","count":0},None
    if any("Application Not Responding:" in v for v in rows):return {"status":"SYSTEM_ANR","count":len(rows)},None
    if "null" in rows:return {"status":"NULL_FOCUS" if all(v=="null" for v in rows) else "AMBIGUOUS","count":len(rows)},None
    matches=[]
    for value in rows:
        pattern=kind+r"\{([0-9a-fA-F]+)\s+u(\d+)\s+([A-Za-z0-9_.$]+/[A-Za-z0-9_.$]+)(?:\s+t\d+)?\}"
        m=re.fullmatch(pattern,value)
        if not m:return {"status":"UNRECOGNIZED","count":len(rows)},None
        token,user,component=m.groups()
        matches.append((token,user,normalize(component)))
    if len(set(matches))!=1:return {"status":"AMBIGUOUS","count":len(rows)},None
    item=matches[0]
    status="TARGET_COMPONENT" if item[1]=="0" and item[2] in TARGETS else "OTHER_COMPONENT"
    return {"status":status,"count":len(rows)},item
def focus_dump(data):
    if data is None:return {"status":"UNAVAILABLE"},{}
    if not data or len(data)>262144:return {"status":"INVALID_SIZE"},{}
    try:lines=data.decode("utf8","strict").splitlines()
    except UnicodeError:return {"status":"MALFORMED"},{}
    fields={}
    for key in KEYS:
        fields[key]=[m.group(1) for l in lines if (m:=re.fullmatch(r"\s*"+key+r"\s*[:=]\s*(.*?)\s*",l))]
    records={};out={"status":"OBSERVED","fields":{}}
    for key in KEYS:
        kind="Window" if key in ("mCurrentFocus","mFocusedWindow") else "ActivityRecord"
        out["fields"][key],records[key]=record(fields[key],kind)
    resumed=[records[k] for k in KEYS[3:] if records[k] is not None]
    out["currentFocusedWindowSame"]=records["mCurrentFocus"] is not None and records["mCurrentFocus"]==records["mFocusedWindow"]
    out["focusedAppResumedSame"]=bool(resumed and records["mFocusedApp"] and all(x==records["mFocusedApp"] for x in resumed))
    out["anySystemAnr"]=any(v["status"]=="SYSTEM_ANR" for v in out["fields"].values())
    return out,records
def hierarchy(data):
    if data is None:return {"status":"UNAVAILABLE"}
    if not 0<len(data)<=262144:return {"status":"INVALID_SIZE"}
    try:
        body=data.decode("utf8","strict")
        # uiautomator emits a fixed terminal status after the XML stream.
        body=re.sub(r"\s*UI hierchary dumped to: /dev/stdout\s*$","",body).strip()
        root=ET.fromstring(body)
        if root.tag!="hierarchy":raise ValueError()
    except (ValueError,UnicodeError,ET.ParseError):return {"status":"MALFORMED"}
    nodes=list(root.iter("node"))
    owned=[n for n in nodes if n.get("package")==PKG]
    system={n.get("resource-id") for n in nodes if n.get("package")=="android"}
    title=[n for n in owned if n.get("resource-id")==PKG+":id/alertTitle" and n.get("text") in {"User Privacy and Agreement","用户隐私与协议"}]
    buttons=[n for n in owned if n.get("resource-id")=="android:id/button1" and n.get("class")=="android.widget.Button" and n.get("clickable")=="true" and n.get("enabled")=="true" and n.get("text") in {"Agree","AGREE","同意"}]
    return {"status":"OBSERVED","nodeCount":min(len(nodes),4096),"targetNodeCount":min(len(owned),4096),"targetOnly":bool(nodes and len(owned)==len(nodes)),"agreementTitleCount":min(len(title),4096),"agreementButtonCount":min(len(buttons),4096),"systemAnrDialog":{"android:id/aerr_close","android:id/aerr_wait"}<=system}
def observe(serial,monitor,dest):
    assert os.environ.get("GITHUB_ACTIONS")=="true" and os.environ.get("EXACT_TARGET_SCOPE")=="search-explore-a7"
    assert re.fullmatch(r"emulator-\d+",serial)
    cap=runpy.run_path(monitor)["bounded_capture"]
    def raw(args,limit=262144,seconds=8):return cap(["adb","-s",serial,*args],limit=limit,seconds=seconds)
    def val(args):
        b=raw(args,limit=16384,seconds=10)
        return b.decode("utf8","strict").replace("\r","").strip() if b is not None else None
    out={"scope":"A7_FOCUS_OBSERVATION_ONLY","interaction":"NONE","launcherInvocations":0,"launchResult":"NOT_RUN","observations":[],"termination":"NOT_STARTED"}
    try:
        component=val(["shell","cmd","package","resolve-activity","--brief","-a","android.intent.action.MAIN","-c","android.intent.category.LAUNCHER","-p",PKG])
        c=component.splitlines() if component else []
        expected={PKG+"/io.legado.app.ui.welcome.WelcomeActivity",PKG+"/.ui.welcome.WelcomeActivity"}
        if not (len(c) in (1,2) and c[-1] in expected and (len(c)==1 or re.fullmatch(r"priority=-?\d+ preferredOrder=-?\d+ match=0x[0-9a-fA-F]+ specificIndex=-?\d+ isDefault=(?:true|false)",c[0]))):
            out["termination"]="LAUNCHER_UNPROVED";return 2
        names=val(["shell","ps","-A","-o","NAME"])
        lines=names.splitlines() if names else []
        if not (lines and lines[0].strip()=="NAME" and not any(n.strip()==PKG or n.strip().startswith(PKG+":") for n in lines[1:])):
            out["termination"]="COLD_PROCESS_UNPROVED";return 2
        out["launcherInvocations"]=1
        launch=raw(["shell","am","start","-W","-n",PKG+"/io.legado.app.ui.welcome.WelcomeActivity","-a","android.intent.action.MAIN","-c","android.intent.category.LAUNCHER"],limit=16384,seconds=45)
        # am start output is only examined in memory; never emit content.
        if launch is None or not re.search(rb"(?m)^Status: ok\r?$",launch):
            out["launchResult"]="UNPROVED";out["termination"]="LAUNCH_RESULT_UNPROVED";return 2
        out["launchResult"]="OK"
        for attempt in range(3):
            # Read-only focus bracket around one in-memory hierarchy; no raw UI
            # file path, input, screenshot, click, Wait or other interaction.
            prior,pr=focus_dump(raw(["shell","dumpsys","activity","activities"]))
            window,wr=focus_dump(raw(["shell","dumpsys","window","windows"]))
            if prior.get("anySystemAnr") or window.get("anySystemAnr"):
                out["observations"].append({"activityBefore":prior,"window":window,"hierarchy":{"status":"SKIPPED_ANR"},"activityAfter":{"status":"SKIPPED_ANR"},"sameCurrentBeforeAfter":False,"windowActivityCurrentSame":False})
                out["termination"]="SYSTEM_ANR_NO_INTERACTION";return 0
            ui=hierarchy(raw(["exec-out","uiautomator","dump","/dev/stdout"],seconds=15))
            after,ar=focus_dump(raw(["shell","dumpsys","activity","activities"]))
            comparison={"activityBefore":prior,"window":window,"hierarchy":ui,"activityAfter":after,
                        "sameCurrentBeforeAfter":pr.get("mCurrentFocus") is not None and pr.get("mCurrentFocus")==ar.get("mCurrentFocus"),
                        "windowActivityCurrentSame":wr.get("mCurrentFocus") is not None and wr.get("mCurrentFocus")==ar.get("mCurrentFocus")}
            out["observations"].append(comparison)
            if ui.get("systemAnrDialog") or after.get("anySystemAnr"):
                out["termination"]="SYSTEM_ANR_NO_INTERACTION";return 0
            if ui.get("agreementButtonCount")==1 and ui.get("agreementTitleCount")==1 and ui.get("targetOnly"):
                out["termination"]="AGREEMENT_OBSERVED_NO_INTERACTION";return 0
            if attempt<2:time.sleep(2)
        out["termination"]="BOUNDED_OBSERVATION_COMPLETE_NO_INTERACTION";return 0
    except (OSError,UnicodeError,ValueError,TypeError,KeyError):
        out["termination"]="CAPTURE_OR_VALIDATION_ERROR";return 2
    finally:
        dest.write_text(json.dumps(out,indent=2)+"\n")
if __name__=="__main__":
    assert len(sys.argv)==4
    p=pathlib.Path(sys.argv[3]);assert not p.exists() and not p.is_symlink()
    sys.exit(observe(sys.argv[1],sys.argv[2],p))
