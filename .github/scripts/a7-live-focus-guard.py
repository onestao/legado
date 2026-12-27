#!/usr/bin/env python3
"""Read-only authorization predicate for one of three owned first-run taps. Never executes input."""
import json,os,pathlib,re,runpy,time,xml.etree.ElementTree as ET
PKG="io.legado.app.tts.test"
KEYS=("mCurrentFocus","mFocusedWindow","mFocusedApp","topResumedActivity","mResumedActivity","ResumedActivity","Resumed")
REQUIRED={"mCurrentFocus","mFocusedWindow","mFocusedApp","topResumedActivity","ResumedActivity","Resumed"}
def positive(snapshot,records):
    if snapshot.get("status")!="OBSERVED" or snapshot.get("anySystemAnr"):return False
    for k in KEYS:
        field=snapshot["fields"][k]
        if k in REQUIRED or field["count"]:
            if field!={"status":"TARGET_COMPONENT","count":1} or records.get(k) is None:return False
    return (snapshot["currentFocusedWindowSame"] is True and snapshot["focusedAppResumedSame"] is True
            and records["mCurrentFocus"][1:]==records["mFocusedApp"][1:])
def window_agrees(snapshot,records,activity):
    if snapshot.get("status")!="OBSERVED" or snapshot.get("anySystemAnr"):return False
    # Actual 0109 observation showed all seven fields absent from window windows.
    # Accept only missing fields or exact positive same-token records, never conflict.
    for key in KEYS:
        f=snapshot["fields"][key]
        if f=={"status":"NO_FIELD","count":0}:continue
        if f!={"status":"TARGET_COMPONENT","count":1} or records.get(key)!=activity.get(key):return False
    return True
def dialog_tap(data,x,y):
    if not data or len(data)>262144:return "HIERARCHY_UNAVAILABLE",None
    try:
        body=data.decode("utf8","strict")
        body=re.sub(r"\s*UI hierchary dumped to: /dev/stdout\s*$","",body).strip()
        root=ET.fromstring(body)
        if root.tag!="hierarchy":raise ValueError()
    except (UnicodeError,ValueError,ET.ParseError):return "HIERARCHY_MALFORMED",None
    nodes=list(root.iter("node"))
    system={n.get("resource-id") for n in nodes if n.get("package")=="android"}
    if {"android:id/aerr_close","android:id/aerr_wait"}<=system:return "SYSTEM_ANR",None
    if not nodes or any(n.get("package")!=PKG for n in nodes):return "HIERARCHY_OTHER_PACKAGE",None
    def matched(labels,resource=None):
        return [n for n in nodes if n.get("text") in labels and (resource is None or n.get("resource-id")==resource)]
    def singleton(rows):
        if len(rows)!=1:raise ValueError()
        return rows[0]
    def bounds(n):
        m=re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]",n.get("bounds",""))
        if not m:raise ValueError()
        l,t,r,b=map(int,m.groups())
        if not (l<r and t<b):raise ValueError()
        return l,t,r,b
    def button(resource,labels):
        n=singleton(matched(labels,resource))
        if n.get("class")!="android.widget.Button" or not (n.get("clickable")==n.get("enabled")=="true"):raise ValueError()
        return bounds(n)
    def center(a):return ((a[0]+a[2])//2,(a[1]+a[3])//2)
    def disjoint(a,b):return a[2]<=b[0] or b[2]<=a[0] or a[3]<=b[1] or b[3]<=a[1]
    agreement=matched({"User Privacy and Agreement","用户隐私与协议"},PKG+":id/alertTitle")
    help_titles=matched({"Help","帮助"})
    password=matched({"Setting the local password","设置本地密码"},PKG+":id/alertTitle")
    selected=sum(bool(v) for v in (agreement,help_titles,password))
    if selected!=1:return "UNKNOWN_OR_AMBIGUOUS_DIALOG",None
    try:
        if agreement:
            singleton(agreement);a=button("android:id/button1",{"Agree","AGREE","同意"});dialog="OWN_AGREEMENT"
        elif help_titles:
            singleton(help_titles)
            singleton([n for n in nodes if all(word in n.get("text","") for word in ("帮助文档","新人必读","阅读只是一个转码工具"))])
            parents={child:parent for parent in root.iter() for child in parent}
            def action(node):
                while node is not None and node.get("package")==PKG:
                    if node.get("enabled")=="true" and node.get("clickable")=="true":return node
                    node=parents.get(node)
                raise ValueError()
            close=singleton(matched({"Close","关闭"}));edit=singleton(matched({"Edit Content","编辑内容"}))
            ac,ae=action(close),action(edit)
            if ac is ae:raise ValueError()
            a,b=bounds(ac),bounds(ae);cl=bounds(close)
            if not (a[0]<=cl[0]<cl[2]<=a[2] and a[1]<=cl[1]<cl[3]<=a[3] and disjoint(a,b)):raise ValueError()
            dialog="OWN_HELP_CLOSE"
        else:
            singleton(password)
            messages={"The local password is used to encrypt and decrypt the sensitive information of the backup, if you need to synchronize between different devices, the local password should be the same.","本地密码用来对备份的敏感信息加密和解密,如需在不同设备之间同步,本地密码需一致."}
            singleton(matched(messages,"android:id/message"))
            field=singleton([n for n in nodes if n.get("resource-id")==PKG+":id/edit_view"])
            if not (field.get("class")=="android.widget.AutoCompleteTextView" and field.get("hint")=="password" and field.get("text") in {"","password"} and field.get("focused")=="false"):raise ValueError()
            a=button("android:id/button2",{"Cancel","CANCEL","取消"})
            b=button("android:id/button1",{"OK","Ok","确定","確定"})
            if not disjoint(a,b):raise ValueError()
            dialog="OWN_PASSWORD_CANCEL"
        if center(a)!=(x,y):return "CONTROL_GEOMETRY_CHANGED",None
        return "OWN_EXACT_CONTROL",dialog
    except (ValueError,TypeError):return "CONTROL_UNPROVED",None
def authorize(serial,monitor,prior,dest,args):
    assert os.environ.get("GITHUB_ACTIONS")=="true" and os.environ.get("EXACT_TARGET_SCOPE")=="search-explore-a7"
    assert re.fullmatch(r"emulator-\d+",serial)
    assert not dest.exists() and not dest.is_symlink()
    receipt={"scope":"A7_LIVE_FOCUS_GUARD_NO_INPUT","status":"REJECTED","reason":"UNPROVED","dialog":None,"attempts":[]}
    try:
        if len(args)!=4 or args[:2]!=("input","tap") or not all(re.fullmatch(r"\d{1,5}",str(v)) for v in args[2:]):
            receipt["reason"]="UNSUPPORTED_INPUT";return receipt
        x,y=map(int,args[2:])
        preflight=runpy.run_path(".github/scripts/a7-api36-preflight.py")
        focus=runpy.run_path(".github/scripts/a7-focus-observation.py")
        cap=runpy.run_path(monitor)["bounded_capture"]
        def raw(a,seconds=8):return cap(["adb","-s",serial,*a],limit=262144,seconds=seconds)
        if not prior.is_file() or prior.is_symlink() or not 0<prior.stat().st_size<=16384:
            receipt['reason']='PRIOR_IDENTITY_UNPROVED';return receipt
        prior_data=json.loads(prior.read_text())
        if prior_data.get("identity",{}).get("serial")!=serial:
            receipt["reason"]="IDENTITY_SERIAL_MISMATCH";return receipt
        def fence(suffix):
            path=dest.with_name(dest.stem+"-"+suffix+".json")
            assert not path.exists() and not path.is_symlink()
            return preflight["run"]("POSTINSTALL",monitor,path,prior_data)==0
        if not fence("before"):
            receipt["reason"]="IDENTITY_BEFORE";return receipt
        for attempt in range(3):
            before,br=focus["focus_dump"](raw(["shell","dumpsys","activity","activities"]))
            window,wr=focus["focus_dump"](raw(["shell","dumpsys","window","windows"]))
            entry={"activityBefore":before,"window":window}
            receipt["attempts"].append(entry)
            if before.get("anySystemAnr") or window.get("anySystemAnr"):
                receipt["reason"]="SYSTEM_ANR";return receipt
            if not positive(before,br) or not window_agrees(window,wr,br):
                receipt["reason"]="FOCUS_OR_CONFLICT_UNPROVED";return receipt
            state,dialog=dialog_tap(raw(["exec-out","uiautomator","dump","/dev/stdout"],seconds=15),x,y)
            entry["hierarchy"]=state
            if state=="SYSTEM_ANR":
                receipt["reason"]="SYSTEM_ANR";return receipt
            if state in ("HIERARCHY_UNAVAILABLE","HIERARCHY_MALFORMED") and attempt<2:
                time.sleep(1);continue
            if state!="OWN_EXACT_CONTROL":
                receipt["reason"]=state;return receipt
            after,ar=focus["focus_dump"](raw(["shell","dumpsys","activity","activities"]))
            entry["activityAfter"]=after
            entry["sameFocusBeforeAfter"]=br.get("mCurrentFocus")==ar.get("mCurrentFocus")
            entry["sameAppBeforeAfter"]=br.get("mFocusedApp")==ar.get("mFocusedApp")
            if after.get("anySystemAnr"):
                receipt["reason"]="SYSTEM_ANR";return receipt
            if not positive(after,ar) or not entry["sameFocusBeforeAfter"] or not entry["sameAppBeforeAfter"]:
                receipt["reason"]="FOCUS_CHANGED";return receipt
            if not fence("after"):
                receipt["reason"]="IDENTITY_AFTER";return receipt
            # Final read-only sample after the identity fence, immediately before caller's tap.
            final,fr=focus["focus_dump"](raw(["shell","dumpsys","activity","activities"]))
            entry["activityFinal"]=final
            entry["sameFinalFocus"]=ar.get("mCurrentFocus")==fr.get("mCurrentFocus") and ar.get("mFocusedApp")==fr.get("mFocusedApp")
            if final.get("anySystemAnr"):
                receipt["reason"]="SYSTEM_ANR";return receipt
            if not positive(final,fr) or not entry["sameFinalFocus"]:
                receipt["reason"]="FINAL_FOCUS_CHANGED";return receipt
            receipt.update(status="AUTHORIZED",reason="EXACT_LIVE_FOCUS_AND_CONTROL",dialog=dialog)
            return receipt
        receipt["reason"]="HIERARCHY_UNPROVED";return receipt
    except (RuntimeError,OSError,ValueError,KeyError,TypeError,OverflowError,AssertionError):
        receipt["reason"]="CAPTURE_OR_VALIDATION_ERROR";return receipt
    finally:
        dest.write_text(json.dumps(receipt,indent=2)+"\n")

def wrap_live_shell(legacy,raw_shell,fail_before_input):
    """Wrap only this new actual-lane guard; legacy handles all non-input calls."""
    calls=0
    def guarded(*args,**kwargs):
        nonlocal calls
        if not args or args[0]!="input":return legacy(*args,**kwargs)
        calls+=1
        if calls>3:fail_before_input(False,False)
        p=pathlib.Path("visual-device-results/a7-live-focus")/("tap-%d.json"%calls)
        r=authorize(os.environ["ANDROID_SERIAL"],os.path.join(os.environ["RUNNER_TEMP"],"startup-app-monitor.py"),pathlib.Path("visual-device-results/a7-typed-preflight/PREINSTALL.json"),p,args)
        if r["status"]!="AUTHORIZED":fail_before_input(r["reason"]=="SYSTEM_ANR",False)
        return raw_shell(*args,**kwargs)
    return guarded
