#!/usr/bin/env python3
"""Targeted actual normal-reader first-open/reopen receipt only.
No full optical claim: real whole-display frames still require visual review."""
import json
import re
import runpy
import sys
from pathlib import Path

validate_png=runpy.run_path(str(Path(__file__).with_name("compose-qa-verify.py")))["validate_png"]
DIAGNOSTIC_METHOD="io.legado.app.ui.book.read.ReaderMenuOpeningDeviceTest#actualNormalReaderGlassFirstOpenAndReopenNoWhiteFlash"
def verify_instrumentation(path, *, performance_only=False):
    selected=DIAGNOSTIC_METHOD if not performance_only else DIAGNOSTIC_METHOD.split("#")[0]+"#actualNormalReaderPopupPerformanceTwoOpenings"
    cls,method=selected.split("#")
    current={};events=[]
    for line in Path(path).read_text(errors="strict").splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key,sep,value=line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            assert key and sep and key not in current,"malformed/duplicate instrumentation status key"
            current[key]=value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code=int(line.rsplit(" ",1)[1])
            assert code in (0,1),"failed/ignored instrumentation status"
            assert current.get("class")==cls and current.get("test")==method,"unexpected instrumentation method"
            assert current.get("numtests")=="1" and current.get("current")=="1" and current.get("id")=="AndroidJUnitRunner","wrong exact runner receipt"
            events.append(code);current={}
        elif re.fullmatch(r"OK \(\d+ tests?\)",line):
            assert line=="OK (1 test)" and not current,"wrong runner completion"
            events.append("OK")
        elif line.startswith("INSTRUMENTATION_CODE: "):
            assert line=="INSTRUMENTATION_CODE: -1" and not current,"unexpected runner exit"
            events.append("END")
        elif line.startswith(("INSTRUMENTATION_FAILED", "INSTRUMENTATION_ABORTED","FAILURES!!!","INSTRUMENTATION_RESULT: shortMsg=","INSTRUMENTATION_RESULT: longMsg=")):
            raise AssertionError("instrumentation error receipt")
    assert not current and events==[1,0,"OK","END"],"missing/duplicate/out-of-order runner receipts"



def unique_dict(pairs):
    result={}
    for key,value in pairs:
        assert key not in result,"duplicate receipt key"
        result[key]=value
    return result

def integer(value,lo=0,hi=None):
    assert type(value) is int and value>=lo and (hi is None or value<=hi)
    return value

def valid_rect(r):
    assert isinstance(r,list) and len(r)==4 and all(type(x) is int for x in r)
    return 0<=r[0]<r[2]<=1440 and 0<=r[1]<r[3]<=3168


FRAME_KEYS={"phase","topReady","bottomReady","topSurface","bottomSurface","topPrimary","bottomPrimary",
            "topSecondary","bottomSecondary","topAccent","bottomAccent","topTint","bottomTint","reason"}
RECEIPT_KEYS={"epoch","phase","withheld","startedMs","firstVisibleMs","suppressedDraws","visibleDraws",
              "firstVisible","committed","fallbackReason","firstVisibleTopRevision","firstVisibleBottomRevision"}
def glass_frame(f):
    assert isinstance(f,dict) and set(f)==FRAME_KEYS
    assert f["phase"]=="GLASS" and f["reason"]=="ADAPTIVE_BOTH"
    assert f["topReady"] is True and f["bottomReady"] is True
    for k in FRAME_KEYS-{"phase","reason","topReady","bottomReady"}:
        assert type(f[k]) is int and -(2**31)<=f[k]<=2**31-1
    assert all(0<((f[k]>>24)&255)<255 for k in ("topTint","bottomTint"))

def receipt(r,epoch=None):
    assert isinstance(r,dict) and set(r)==RECEIPT_KEYS
    integer(r["epoch"]);integer(r["startedMs"]);integer(r["suppressedDraws"]);integer(r["visibleDraws"])
    assert type(r["withheld"]) is bool
    if epoch is not None:assert r["epoch"]==epoch
    if r["firstVisibleMs"] is not None:integer(r["firstVisibleMs"],lo=r["startedMs"])
    if r["firstVisible"] is None:
        assert r["firstVisibleMs"] is None and r["visibleDraws"]==0
        assert r["firstVisibleTopRevision"] is None and r["firstVisibleBottomRevision"] is None
    else:assert r["firstVisibleMs"] is not None and r["visibleDraws"]>0
    if r["withheld"]:assert r["firstVisible"] is None and r["visibleDraws"]==0
    return r

def healthy(r,epoch=None):
    receipt(r,epoch)
    assert r["phase"]=="GLASS" and r["withheld"] is False and r["fallbackReason"] is None and r["visibleDraws"]>0
    glass_frame(r["firstVisible"]);glass_frame(r["committed"])
    assert r["firstVisible"]==r["committed"],"visible card palette/ready state changed"
    integer(r["firstVisibleTopRevision"]);integer(r["firstVisibleBottomRevision"])
    assert r["firstVisibleTopRevision"]==r["firstVisibleBottomRevision"],"first top and bottom producer generations differ"
    assert 0<=r["firstVisibleMs"]-r["startedMs"]<=1500,"opening exceeded bounded wait"

MOTION_KEYS={"scale","pending","running","committedMs","startedMs","finishedMs","intermediateUpdates"}
def motion_receipt(m,scale,pending,running):
    assert isinstance(m,dict) and set(m)==MOTION_KEYS
    assert type(m["scale"]) in (int,float) and abs(m["scale"]-scale)<.0001
    assert m["pending"] is pending and m["running"] is running
    integer(m["intermediateUpdates"])
    return m
def unstarted_motion(m,scale=1.0,pending=False):
    motion_receipt(m,scale,pending,False)
    assert m["committedMs"] is None and m["startedMs"] is None and m["finishedMs"] is None and m["intermediateUpdates"]==0
def verify(path, *, performance_only=False, emit=True):
    root=Path(path)
    stages={f"open{i}-{s}.png" for i in (1,2) for s in ("closed","first","settled")}
    assert {f.name for f in root.iterdir()}==stages|{"opening.json","cleanup.txt"}|({"performance.json"} if performance_only else set()),"missing or extra evidence"
    assert (root/"cleanup.txt").read_text()=="READER_OPENING_OFFLINE_SCOPED_CLEANUP=PASS\n"
    for s in stages:validate_png(root/s,True,(1440,3168))
    all_receipts=json.loads((root/"opening.json").read_text(),object_pairs_hook=unique_dict)
    assert set(all_receipts)=={"opens","frames","pendingCancellation","diagnostics"}
    assert len(all_receipts["opens"])==len(all_receipts["frames"])==len(all_receipts["diagnostics"])==2
    result=[];epochs=[]
    for i,(o,t) in enumerate(zip(all_receipts["opens"],all_receipts["frames"]),1):
        assert set(o)=={"open","tapMs","firstCaptureStartMs","firstCaptureEndMs","firstCommitMs","first","settled",
                        "lenses","glyphs","closedAndUnmounted","sameReaderPage"}
        assert o["open"]==i and o["closedAndUnmounted"] is True and o["sameReaderPage"] is True
        assert set(t)=={"open","rows"} and t["open"]==i and 1<=len(t["rows"])<=179
        first=o["first"];settled=o["settled"]
        healthy(first);epoch=first["epoch"];epochs.append(epoch);healthy(settled,epoch)
        assert first["firstVisible"]==settled["firstVisible"] and first["firstVisibleMs"]==settled["firstVisibleMs"]
        assert first["startedMs"]==settled["startedMs"] and first["visibleDraws"]<=settled["visibleDraws"]
        for k in ("firstVisibleTopRevision","firstVisibleBottomRevision"):assert first[k]==settled[k]
        for k in ("tapMs","firstCaptureStartMs","firstCaptureEndMs","firstCommitMs"):integer(o[k])
        assert o["tapMs"]<=first["startedMs"]<=first["firstVisibleMs"]<=o["firstCaptureStartMs"]<=o["firstCaptureEndMs"]
        assert first["firstVisibleMs"]<=o["firstCommitMs"]<=o["firstCaptureEndMs"]
        assert o["firstCaptureStartMs"]<=first["firstVisibleMs"]+500,"first captured display too late"
        assert o["firstCaptureEndMs"]-o["firstCaptureStartMs"]<=10000
        # Extra diagnostic evidence, not a substitute for any original gate.
        d=all_receipts["diagnostics"][i-1]
        assert set(d)=={"open","tapMs","firstCaptureStartMs","firstCaptureEndMs","first","stagesAtFirst",
                        "stagesAtSettled","settledObservedMs","lastStages",
                        "motionAtFirst","motionAtSettled","motionAfterClose","exactMotionCommitMs","firstDisplayChange"}
        for k in ("open","tapMs","firstCaptureStartMs","firstCaptureEndMs","first"):assert d[k]==o[k]
        stage_keys={"topMeasure","bottomMeasure","positivePlanMs","topPixels","bottomPixels",
                    "topReadyCallbackMs","bottomReadyCallbackMs","topAdmittedReadyMs","bottomAdmittedReadyMs","drawProof"}
        first_stage=d["stagesAtFirst"];settled_stage=d["stagesAtSettled"];last_stage=d["lastStages"]
        settled_observed=integer(d["settledObservedMs"],first["firstVisibleMs"])
        # This is motion state/render-layer update evidence, NOT actual display
        # motion or a substitute for any first-frame optical gate.
        unstarted_motion(d["motionAtFirst"],.94,True)
        motion=motion_receipt(d["motionAtSettled"],1.0,False,False)
        motion_commit=integer(d["exactMotionCommitMs"],first["firstVisibleMs"],o["firstCaptureStartMs"])
        assert motion["committedMs"]==motion_commit
        motion_start=integer(motion["startedMs"],motion_commit,settled_observed)
        motion_finish=integer(motion["finishedMs"],motion_start+1,min(settled_observed,motion_start+1000))
        integer(motion["intermediateUpdates"],1)
        assert motion_receipt(d["motionAfterClose"],1.0,False,False)==motion
        for s in (first_stage,settled_stage,last_stage):
            assert isinstance(s,dict) and set(s)==stage_keys
            for k in ("topMeasure","bottomMeasure"):
                measured=s[k];assert isinstance(measured,dict) and set(measured)=={"atMs","width","height"}
                integer(measured["atMs"],first["startedMs"],first["firstVisibleMs"])
                integer(measured["width"],1);integer(measured["height"],1)
            integer(s["positivePlanMs"],max(s["topMeasure"]["atMs"],s["bottomMeasure"]["atMs"]),first["firstVisibleMs"])
            integer(s["topPixels"],1);integer(s["bottomPixels"],1);assert s["topPixels"]+s["bottomPixels"]<=1_000_000
            for region in ("top","bottom"):
                integer(s[region+"AdmittedReadyMs"],s["positivePlanMs"],first["firstVisibleMs"])
                if s is first_stage:
                    if s[region+"ReadyCallbackMs"] is not None:
                        integer(s[region+"ReadyCallbackMs"],first["startedMs"],first["firstVisibleMs"])
                else:
                    integer(s[region+"ReadyCallbackMs"],first["startedMs"],settled_observed)
        # A native pre-draw records synchronously; its UI notification is
        # asynchronous. The exact draw proof, not a notification, gates the
        # first dispatch. Require both original notifications by settled.
        callback_keys={"topReadyCallbackMs","bottomReadyCallbackMs"}
        assert {k:v for k,v in first_stage.items() if k not in callback_keys}=={k:v for k,v in settled_stage.items() if k not in callback_keys},"first admission proof mutated"
        assert settled_stage==last_stage,"settled diagnostic mutated"
        for key in callback_keys:
            if first_stage[key] is not None:assert first_stage[key]==settled_stage[key]
            else:assert first["firstVisibleMs"]<=settled_stage[key]
        proof=first_stage["drawProof"]
        assert isinstance(proof,dict) and set(proof)=={"paletteEpoch","paletteCommittedMs","palette","topReadyMs","bottomReadyMs",
            "top","bottom","topSize","bottomSize","topPixels","bottomPixels","insets"}
        insets=proof["insets"]
        assert isinstance(insets,dict) and set(insets)=={"rootTop","rootBottom","insetTop","insetBottom","topTop","topBottom","bottomTop","bottomBottom"}
        root_top=integer(insets["rootTop"],0)
        root_bottom=integer(insets["rootBottom"],root_top+1)
        safe_top=root_top+integer(insets["insetTop"],1)
        safe_bottom=root_bottom-integer(insets["insetBottom"],1)
        assert safe_top<safe_bottom
        for region in ("top","bottom"):
            a,b=insets[region+"Top"],insets[region+"Bottom"]
            assert type(a) in (int,float) and type(b) in (int,float) and safe_top<=a<b<=safe_bottom,"first card outside stable system-bar safe window"
        assert proof["paletteEpoch"]==first["epoch"]
        palette_ms=integer(proof["paletteCommittedMs"],first["startedMs"],first["firstVisibleMs"])
        glass=first["firstVisible"];palette=proof["palette"]
        assert isinstance(palette,dict) and set(palette)==set(glass)
        assert palette["reason"] in ("NOT_MEASURED","ADAPTIVE_BOTH")
        assert {k:v for k,v in palette.items() if k!="reason"}=={k:v for k,v in glass.items() if k!="reason"},"committed prospective palette mismatch"
        both_pixels=0;total_native_charge=0
        for region in ("top","bottom"):
            ready_ms=integer(proof[region+"ReadyMs"],max(palette_ms,first_stage["positivePlanMs"],
                first_stage[region+"AdmittedReadyMs"]),first["firstVisibleMs"])
            assert ready_ms-first["startedMs"]<=1000,"native readiness/draw lease exceeded original deadline"
            geom=proof[region+"Size"]
            assert isinstance(geom,dict) and set(geom)=={"atMs","width","height"} and geom["atMs"]==ready_ms
            integer(geom["width"],1);integer(geom["height"],1)
            alloc=integer(proof[region+"Pixels"],1,1_000_000);both_pixels+=alloc
            rec=proof[region]
            assert isinstance(rec,dict) and set(rec)=={"revision","pixels","captures"}
            revision_key="firstVisible"+region.capitalize()+"Revision"
            assert integer(rec["revision"])==first[revision_key],"stale/native wrong producer recording"
            charge=integer(rec["pixels"],1,alloc);assert charge%4==0;total_native_charge+=charge
            integer(rec["captures"],1)
        assert proof["topReadyMs"]==proof["bottomReadyMs"] and both_pixels==1_000_000 and total_native_charge<=both_pixels
        top_area=proof["topSize"]["width"]*proof["topSize"]["height"]
        bottom_area=proof["bottomSize"]["width"]*proof["bottomSize"]["height"]
        expected_top=max(4,min(999996,int(1_000_000*top_area/(top_area+bottom_area))))
        assert proof["topPixels"]==expected_top and proof["bottomPixels"]==1_000_000-expected_top,"draw plan is not exact canonical measured allocation"
        assert isinstance(o["lenses"],list) and len(o["lenses"])==2 and {v["region"] for v in o["lenses"]}=={"top","bottom"}
        assert set(o["glyphs"])=={"top","bottom"}
        assert isinstance(d["firstDisplayChange"],dict) and set(d["firstDisplayChange"])=={"top","bottom"}
        charges=0
        for l in o["lenses"]:
            assert set(l)=={"region","rect","ready","status","pixels","captures","revision"}
            assert l["ready"] is True and l["status"]=="READY" and valid_rect(l["rect"])
            integer(l["pixels"],1,1_000_000);integer(l["captures"],1);integer(l["revision"])
            assert l["pixels"]%4==0;charges+=l["pixels"]
            g=o["glyphs"][l["region"]]
            assert set(g)=={"roi","samples","backgroundLuma70","darkSamples"} and valid_rect(g["roi"])
            x,y,X,Y=l["rect"];dx=int((X-x)*.10);dy=int((Y-y)*.10)
            draw_size=proof[l["region"]+"Size"]
            assert (X-x,Y-y)==(draw_size["width"],draw_size["height"]),"draw and settled host geometry differ"
            assert g["roi"]==[x+dx,y+dy,X-dx,Y-dy]
            rw=g["roi"][2]-g["roi"][0];rh=g["roi"][3]-g["roi"][1]
            assert g["samples"]==((rw+2)//3)*((rh+2)//3)
            integer(g["samples"],101);integer(g["backgroundLuma70"],25,255);integer(g["darkSamples"],16)
            assert g["darkSamples"]<g["samples"]/2
            change=d["firstDisplayChange"][l["region"]]
            assert isinstance(change,dict) and set(change)=={"roi","samples","changed"} and change["roi"]==g["roi"]
            left,top,right,bottom=change["roi"]
            nx=(right-1)//12-(left+11)//12+1;ny=(bottom-1)//12-(top+11)//12+1
            assert nx>0 and ny>0 and change["samples"]==nx*ny
            integer(change["samples"],101);integer(change["changed"],1,change["samples"])
            assert change["changed"]*10>=change["samples"],"actual first display remains stale in card region"
        assert charges<=1_000_000,"both region charges exceed HIGH minus capsule reserve"
        commits=[];last_pre=last_commit=last_observed=0
        last_post_visible=0
        for row in t["rows"]:
            assert set(row)=={"preMs","commitMs","observedMs","shown","pre","post"}
            pre=integer(row["preMs"],last_pre);commit=integer(row["commitMs"],max(pre,last_commit))
            observed=integer(row["observedMs"],max(commit,last_observed));last_pre,last_commit,last_observed=pre,commit,observed
            assert type(row["shown"]) is bool
            for key in ("pre","post"):
                r=row[key]
                if r is None:continue
                receipt(r)
                if r["epoch"]!=epoch:continue
                assert r["phase"] in ("GLASS","WAITING") and r["fallbackReason"] is None
                if r["phase"]=="WAITING":assert r["withheld"]
                if r["visibleDraws"]>0:
                    healthy(r,epoch)
                    assert r["firstVisible"]==first["firstVisible"] and r["firstVisibleMs"]==first["firstVisibleMs"]
                    for k in ("firstVisibleTopRevision","firstVisibleBottomRevision"):assert r[k]==first[k]
            r=row["post"]
            if r is not None and r["epoch"]==epoch:
                assert r["visibleDraws"]>=last_post_visible;last_post_visible=r["visibleDraws"]
                if pre>=o["tapMs"] and commit>=first["firstVisibleMs"] and row["shown"] and r["visibleDraws"]>0:commits.append(commit)
        assert commits and commits[0]==o["firstCommitMs"],"missing first committed visible frame"
        result.append({"open":i,"firstDrawLatencyMs":first["firstVisibleMs"]-first["startedMs"],
                       "firstCapturedAfterDrawMs":o["firstCaptureStartMs"]-first["firstVisibleMs"],
                       "committedTraceRows":len(t["rows"]),"bothLivePixelCharge":charges,
                       "sameReaderPage":True,"paletteStable":True,
                       "foregroundMotionUpdated":True,"foregroundMotionDurationMs":motion_finish-motion_start,
                       "firstDisplayBothCardRegionsChanged":True,
                       "firstVisibleTopRevision":first["firstVisibleTopRevision"],"firstVisibleBottomRevision":first["firstVisibleBottomRevision"]})
    assert epochs[0]<epochs[1]
    c=all_receipts["pendingCancellation"]
    if performance_only:
        assert c is None,"performance fixture must not claim auxiliary cancellation"
    else:
        assert set(c)=={"before","after","touchConsumed","focusAndAccessRestored","unmounted","sameReaderPage",
                        "motionAfterCancel","reducedMotionPending","reducedMotionAfterCancel"}
        for key in ("motionAfterCancel","reducedMotionPending","reducedMotionAfterCancel"):unstarted_motion(c[key])
        for k in ("touchConsumed","focusAndAccessRestored","unmounted","sameReaderPage"):assert c[k] is True
        r=receipt(c["before"]);a=receipt(c["after"],r["epoch"])
        assert r["epoch"]>epochs[-1] and r["phase"]=="WAITING" and r["withheld"] is True
        assert r["visibleDraws"]==0 and r["firstVisible"] is None and r["fallbackReason"] is None
        assert a["phase"]=="LEGACY_SOLID" and a["withheld"] is False and a["visibleDraws"]==0 and a["firstVisible"] is None
    output={"opening_receipt":"PASS","full_optical_acceptance":"NOT_EVALUATED",
        "whole_display_visual_review":"REQUIRED","foreground_motion_display_review":"REQUIRED",
        "foreground_motion_state":"PASS","pending_owner_cancellation":"NOT_EVALUATED" if performance_only else "PASS","opens":result,"fixture_cleanup":"PASS"}
    if emit:print(json.dumps(output,indent=2))
    return output
if __name__=="__main__":
    if len(sys.argv)!=3:sys.exit("usage: verify-reader-menu-opening-device.py EVIDENCE_DIR INSTRUMENTATION_LOG")
    try:
        verify_instrumentation(sys.argv[2]);verify(sys.argv[1])
    except (AssertionError,OSError,ValueError,TypeError,KeyError) as exc:
        print("READER_MENU_OPENING_INCOMPLETE:",exc,file=sys.stderr);sys.exit(2)
