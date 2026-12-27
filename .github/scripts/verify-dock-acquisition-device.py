#!/usr/bin/env python3
"""Actual high-DPI dock acquisition diagnostic. Collection is not optical acceptance.
Mismatch/invalid/held mask states are retained and reported, not treated as
a test failure or a release pass. Invalid provenance/receipt/PNG/cleanup fails.
"""
import json
import math
import re
import runpy
import sys
from pathlib import Path

validate_png = runpy.run_path(str(Path(__file__).with_name("compose-qa-verify.py")))["validate_png"]
DIAGNOSTIC_METHOD="io.legado.app.ui.book.read.PlayerRawOpticsDeviceTest#ttsMiuixLightActualDockAcquisitionDiagnostic"
OWNERS=(("single","DOCK",1),("dual","SHEET",2),("triple","MODAL",3))
STAGES=tuple((prefix+"-"+suffix,owner,count) for prefix,owner,count in OWNERS for suffix in ("a","idle","b"))

def verify_instrumentation(path):
    cls,method=DIAGNOSTIC_METHOD.split("#")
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

def ready(p,count):
    return len(p["regions"])==count and all(r["static"] and r["recorded"]>0 for r in p["regions"]) and p["regions"][0]["drawn"]==p["regions"][0]["reserved"]>0

def probe(p,final=False):
    assert isinstance(p,dict)
    integer(p["timeMs"])
    if p["present"] is False:
        assert not final and set(p)=={"timeMs","present"}
        return
    assert p["present"] is True and set(p)=={"timeMs","present","owner","rect","roi","density","animatorsEnabled","eInk","acquisitionMatches","acquisition",
        "presentation","raw","maskTag","glyphLayouts","glyphs","glyphHits","overlayOverlap","regions"}
    assert p["owner"] is None or p["owner"] in ("DOCK","SHEET","MODAL","NONE")
    rect_ok=valid_rect(p["rect"]);roi_ok=valid_rect(p["roi"])
    if final:assert rect_ok and roi_ok and p["density"]==3.5
    else:assert type(p["density"]) in (int,float) and math.isfinite(p["density"]) and p["density"]>0
    assert type(p["animatorsEnabled"]) is bool and type(p["eInk"]) is bool
    n=integer(p["acquisitionMatches"])
    a=p["acquisition"]
    if a is not None:
        assert n==1 and set(a)=={"live","generation","maskAlpha"}
        assert type(a["live"]) is bool
        integer(a["generation"])
        assert type(a["maskAlpha"]) in (int,float) and math.isfinite(a["maskAlpha"]) and 0<=a["maskAlpha"]<=1
    pr=p["presentation"]
    if pr is not None:
        assert set(pr)=={"underlapDp","modalContinuity","surfaceArgb","continuityArgb"}
        assert type(pr["underlapDp"]) in (int,float) and math.isfinite(pr["underlapDp"]) and pr["underlapDp"]>=0
        assert type(pr["modalContinuity"]) is bool
        for k in ("surfaceArgb","continuityArgb"):integer(pr[k],-(2**31),2**31-1)
    for k in ("raw","maskTag"):assert type(p[k]) is bool
    assert p["overlayOverlap"] is None or type(p["overlayOverlap"]) is bool
    integer(p["glyphLayouts"]);integer(p["glyphs"]);integer(p["glyphHits"],hi=p["glyphs"])
    assert isinstance(p["regions"],list) and len(p["regions"])<=3
    for r in p["regions"]:
        assert set(r)=={"budget","recorded","reserved","drawn","captures","static","regionReceipt"}
        for k in ("budget","recorded","reserved","drawn","captures"):integer(r[k])
        assert type(r["static"]) is bool and isinstance(r["regionReceipt"],str) and len(r["regionReceipt"])<=512
        # Do not treat a runtime budget/coverage defect as collection failure;
        # these remain exact observed values and are reported separately.

def delta(v,roi_pixels,comparable):
    if not comparable:
        assert v is None
        return
    assert isinstance(v,dict) and set(v)=={"pixels","changed","over8","sumMaxChannelDelta"}
    assert v["pixels"]==roi_pixels
    integer(v["changed"],hi=roi_pixels);integer(v["over8"],hi=v["changed"])
    integer(v["sumMaxChannelDelta"],lo=v["changed"],hi=v["changed"]*255)
    assert v["sumMaxChannelDelta"]>=v["over8"]*9

def compare_geometry(a,b):
    return a["rect"]==b["rect"] and a["roi"]==b["roi"]

def budget_ok(p,count):
    return len(p["regions"])==count and all(r["budget"]==800000//count and r["recorded"]+r["reserved"]<=r["budget"] and r["drawn"]<=r["reserved"] for r in p["regions"]) and sum(r["budget"] for r in p["regions"])<=800000

def classify(a,idle,b,count):
    samples=[r[key] for r in (a,idle,b) for key in ("before","after")]
    states=[p["acquisition"] for p in samples]
    if any(s is None for s in states):
        return "ACQUISITION_KEY_UNAVAILABLE_REDUCED_MOTION" if any(s is None and (not p["animatorsEnabled"] or p["eInk"])
            for p,s in zip(samples,states)) else "ACQUISITION_KEY_UNAVAILABLE_OR_AMBIGUOUS"
    if any(not s["live"] for s in states):
        return "ACQUISITION_INVALID_WITH_CURRENT_INNER" if any(not s["live"] and ready(p,count)
            for p,s in zip(samples,states)) else "ACQUISITION_INVALID_OR_INNER_NOT_READY"
    if any(s["maskAlpha"]>0 for s in states):
        for r in (a,idle,b):
            since=r["readySinceMs"]
            if since is None or r["before"]["timeMs"]-since<1500:continue
            tail=[p for p in r["timeline"] if p["timeMs"]>=since]
            tail.extend((r["before"],r["after"]))
            if len(tail)>=3 and all(p["present"] and ready(p,count) and p["acquisition"] is not None and
                    p["acquisition"]["live"] and p["acquisition"]["maskAlpha"]==1 for p in tail):
                return "ACQUISITION_MASK_STUCK_OPAQUE_WITH_CURRENT_INNER"
        return "ACQUISITION_MASK_HELD_WITH_CURRENT_INNER" if any(s["maskAlpha"]>0 and ready(p,count)
            for p,s in zip(samples,states)) else "ACQUISITION_MASK_HELD_OR_INNER_NOT_READY"
    if not all(r["stableAcrossScreenshot"] for r in (a,idle,b)):return "UNSTABLE_DISPLAY_RECEIPT"
    if not all(ready(p,count) for p in samples):return "CLEAR_MASK_INNER_NOT_READY"
    if not all(budget_ok(p,count) for p in samples):return "CLEAR_MASK_BUDGET_OR_ACCOUNTING_MISMATCH"
    if not all(y["captures"]>x["captures"] for x,y in zip(a["after"]["regions"],b["before"]["regions"])):return "CLEAR_MASK_SOURCE_REVISION_NOT_PROVED"
    if any(p["overlayOverlap"] is not False or p["glyphLayouts"]<=0 or p["glyphHits"]<=0 for p in (a["before"],b["before"])):
        return "CLEAR_MASK_GLYPH_OR_OVERLAY_GEOMETRY_UNPROVED"
    if b["sourceDelta"] is None or b["idleDelta"] is None:return "CLEAR_MASK_ROI_GEOMETRY_CHANGED"
    if b["sourceDelta"]["sumMaxChannelDelta"]<=b["idleDelta"]["sumMaxChannelDelta"]:return "CLEAR_MASK_CURRENT_SOURCE_NO_VISIBLE_DELTA"
    return "CLEAR_MASK_VISIBLE_SOURCE_DELTA_MANUAL_REVIEW_REQUIRED"

def verify(path):
    p=Path(path)
    expected={name+".png" for name,_,_ in STAGES}|{"diagnostic.json","cleanup.txt"}
    assert {r.name for r in p.iterdir()}==expected,"missing or extra diagnostic evidence"
    assert (p/"cleanup.txt").read_text()=="DOCK_ACQUISITION_OFFLINE_SCOPED_CLEANUP=PASS\n"
    rec=json.loads((p/"diagnostic.json").read_text(),object_pairs_hook=unique_dict)
    assert isinstance(rec,list) and len(rec)==len(STAGES)
    for r,(name,owner,count) in zip(rec,STAGES):
        keys={"label","expectedOwner","expectedCount","startMs","timeline","readySinceMs","before","after","stableAcrossScreenshot","samplePixels","continuityExactPixels","surfaceExactPixels"}
        if name.endswith("-b"):keys|={"idleDelta","sourceDelta"}
        assert set(r)==keys
        assert r["label"]==name and r["expectedOwner"]==owner and r["expectedCount"]==count
        validate_png(p/(name+".png"),True,(1440,3168))
        integer(r["startMs"])
        assert isinstance(r["timeline"],list) and 1<=len(r["timeline"])<=100
        previous=r["startMs"]
        for sample in r["timeline"]:
            probe(sample);assert sample["timeMs"]>=previous;previous=sample["timeMs"]
        before=r["before"];after=r["after"]
        probe(before,True);probe(after,True)
        assert previous<=before["timeMs"]<=after["timeMs"]
        assert before["owner"]==owner
        if r["readySinceMs"] is not None:integer(r["readySinceMs"],r["startMs"],previous)
        stable=all(before[k]==after[k] for k in ("rect","roi","owner","acquisition","presentation","regions"))
        assert r["stableAcrossScreenshot"] is stable
        roi=before["roi"]
        assert r["samplePixels"]==(roi[2]-roi[0])*(roi[3]-roi[1])
        for key in ("continuityExactPixels","surfaceExactPixels"):
            if before["presentation"] is None:assert r[key] is None
            else:integer(r[key],hi=r["samplePixels"])
    result=[]
    for i,(prefix,owner,count) in enumerate(OWNERS):
        a,idle,b=rec[3*i:3*i+3]
        roi=a["before"]["roi"];total=(roi[2]-roi[0])*(roi[3]-roi[1])
        delta(b["idleDelta"],total,compare_geometry(a["before"],idle["before"]))
        delta(b["sourceDelta"],total,compare_geometry(a["before"],b["before"]))
        result.append({"scope":prefix,"owner":owner,"disposition":classify(a,idle,b,count),
                       "idleDelta":b["idleDelta"],"sourceDelta":b["sourceDelta"],
                       "captures":[{"label":r["label"],"readySinceMs":r["readySinceMs"],
                           "before":r["before"]["acquisition"],"after":r["after"]["acquisition"],
                           "innerReadyBefore":ready(r["before"],count),"innerReadyAfter":ready(r["after"],count),
                           "glyphHits":r["before"]["glyphHits"],"overlayOverlap":r["before"]["overlayOverlap"],
                           "presentation":r["before"]["presentation"],"samplePixels":r["samplePixels"],
                           "continuityExactPixels":r["continuityExactPixels"],"surfaceExactPixels":r["surfaceExactPixels"]}
                          for r in (a,idle,b)]})
    print(json.dumps({"diagnostic_collection":"PASS","full_optical_acceptance":"NOT_EVALUATED",
                      "whole_display_visual_review":"REQUIRED","scope_results":result,"fixture_cleanup":"PASS"},indent=2))
if __name__=="__main__":
    if len(sys.argv)!=3:sys.exit("usage: verify-dock-acquisition-device.py EVIDENCE_DIR INSTRUMENTATION_LOG")
    try:
        verify_instrumentation(sys.argv[2]);verify(sys.argv[1])
    except (AssertionError,OSError,ValueError,TypeError,KeyError) as exc:
        print("DOCK_ACQUISITION_DIAGNOSTIC_INCOMPLETE:",exc,file=sys.stderr);sys.exit(2)
