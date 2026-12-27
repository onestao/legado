#!/usr/bin/env python3
"""Actual popup-transition committed-frame diagnostic, not optical acceptance."""
import json
import math
import re
import runpy
import sys
from pathlib import Path

validate_png = runpy.run_path(str(Path(__file__).with_name("compose-qa-verify.py")))["validate_png"]
DIAGNOSTIC_METHOD="io.legado.app.ui.book.read.PlayerRawOpticsDeviceTest#ttsMiuixLightActualDockPopupTransitionDiagnostic"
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
        "presentation","raw","maskTag","glyphLayouts","glyphs","glyphHits","overlayOverlap","regions",
        "drawMatches","actualDraw","palette","scrimMatches","scrimAlpha"}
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


    matches=integer(p["drawMatches"])
    d=p["actualDraw"]
    if d is not None:
        assert matches==1 and set(d)=={"sequence","atMs","hardware","valid","rendered","overlayAlpha","opaqueReplacement",
            "generation","live","budget","captures","handleToken","divisor","requestedOpacity","surfaceArgb","candidateTintArgb","sourceState"}
        for k in ("sequence","atMs","generation","budget","captures","handleToken"):integer(d[k])
        assert d["atMs"]<=p["timeMs"]
        for k in ("hardware","valid","rendered","opaqueReplacement","live"):assert type(d[k]) is bool
        assert type(d["overlayAlpha"]) in (int,float) and math.isfinite(d["overlayAlpha"]) and 0<=d["overlayAlpha"]<=1
        if d["divisor"] is not None:integer(d["divisor"],1,3)
        if d["requestedOpacity"] is not None:integer(d["requestedOpacity"],0,100)
        for k in ("surfaceArgb","candidateTintArgb"):
            if d[k] is not None:integer(d[k],-(2**31),2**31-1)
        assert isinstance(d["sourceState"],str) and len(d["sourceState"])<=2048
    pal=p["palette"]
    if pal is not None:
        assert set(pal)=={"primaryArgb","secondaryArgb","accentArgb"}
        for value in pal.values():integer(value,-(2**31),2**31-1)
    sm=integer(p["scrimMatches"])
    sa=p["scrimAlpha"]
    if sa is not None:
        assert sm==1 and type(sa) in (int,float) and math.isfinite(sa) and 0<=sa<=1

EVENTS=(("sheet-open","player-feature-chapter","DOCK",1,"SHEET",2),
        ("sheet-close","player-feature-chapter","SHEET",2,"DOCK",1),
        ("modal-open","player-speed-global","DOCK",1,"MODAL",2),
        ("modal-close","speed-popup-close","MODAL",2,"DOCK",1))

def classify(record,draws,observations):
    before=record["before"]; baseline=before["actualDraw"]
    fresh=[d for d in draws if d["atMs"]>=record["downMs"]]
    after_up=[d for d in fresh if d["atMs"]>=record["upMs"]]
    timely=[d for d in after_up if d["atMs"]<=record["upEndMs"]+300]
    max_alpha=max((d["overlayAlpha"] for d in fresh),default=None)
    replaces=any(d["opaqueReplacement"] for d in fresh)
    changed_handles=sorted({d["handleToken"] for d in fresh if baseline is not None and d["handleToken"]!=baseline["handleToken"]})
    palette=[p["palette"] for p in observations if p is not None and p["present"] and p["palette"] is not None]
    material=[p["presentation"] for p in observations if p is not None and p["present"] and p["presentation"] is not None]
    scrim=[p["scrimAlpha"] for p in observations if p is not None and p["present"] and p["scrimAlpha"] is not None]
    return {"actualDrawsAfterDown":len(fresh),"actualDrawsWithin300msAfterUp":len(timely),
            "drawEvidence":"ACTUAL_EARLY_DRAWS" if timely else "UNPROVED_NO_TIMELY_ACTUAL_DRAW",
            "actualMaxMaskAlpha":max_alpha,"actualOpaqueReplacementObserved":replaces,
            "changedHandleTokens":changed_handles,
            "controlPaletteChanged":None if before["palette"] is None or not palette else any(p!=before["palette"] for p in palette),
            "materialSurfaceChanged":None if before["presentation"] is None or not material else
                any(p["surfaceArgb"]!=before["presentation"]["surfaceArgb"] for p in material),
            "modalContinuityStates":sorted({p["modalContinuity"] for p in material}),
            "observedInlineScrimAlphas":sorted(set(scrim)),
            "actualDraws":fresh}

def verify(path):
    root=Path(path)
    pngs={f"{label}-{stage}.png" for label,*_ in EVENTS for stage in ("before","early","settled")}
    assert {f.name for f in root.iterdir()}==pngs|{"transition.json","cleanup.txt"},"missing or extra evidence"
    assert (root/"cleanup.txt").read_text()=="DOCK_POPUP_TRANSITION_OFFLINE_SCOPED_CLEANUP=PASS\n"
    for f in pngs:validate_png(root/f,True,(1440,3168))
    records=json.loads((root/"transition.json").read_text(),object_pairs_hook=unique_dict)
    assert isinstance(records,list) and len(records)==4
    result=[]
    for r,(label,tag,owner,count,to,to_count) in zip(records,EVENTS):
        assert set(r)=={"label","tag","from","fromCount","to","toCount","touch","before","downMs","downEndMs","upMs",
            "upEndMs","earlyStartMs","earlyEndMs","earlyBefore","earlyAfter","settled","frames"}
        assert (r["label"],r["tag"],r["from"],r["fromCount"],r["to"],r["toCount"])==(label,tag,owner,count,to,to_count)
        assert type(r["touch"]) is list and len(r["touch"])==2
        integer(r["touch"][0],0,1439);integer(r["touch"][1],0,3167)
        times=[integer(r[k]) for k in ("downMs","downEndMs","upMs","upEndMs","earlyStartMs","earlyEndMs")]
        assert times==sorted(times)
        for name in ("before","settled"):probe(r[name],True)
        for name,bound in (("earlyBefore","earlyStartMs"),("earlyAfter","earlyEndMs")):
            p=r[name]
            # The read is an already committed observation, not a synchronous
            # pre-screenshot semantics traversal. Missing or stale is explicit.
            if p is not None:
                probe(p);assert p["timeMs"]<=r[bound],"early observation time is after capture boundary"
        assert r["before"]["owner"]==owner and r["settled"]["owner"]==to
        assert r["before"]["timeMs"]<=r["downMs"] and r["settled"]["timeMs"]>=r["earlyEndMs"]
        assert r["earlyStartMs"]-r["upEndMs"]<=500,"early display snapshot too late"
        assert r["earlyEndMs"]-r["earlyStartMs"]<=10000
        assert isinstance(r["frames"],list) and 1<=len(r["frames"])<=179
        early_obs=[]
        actual={};commits=[];prev=(0,0,0)
        for frame in r["frames"]:
            assert set(frame)=={"preMs","commitMs","observedMs","pre","post"}
            a=integer(frame["preMs"],prev[0]);b=integer(frame["commitMs"],max(a,prev[1]))
            c=integer(frame["observedMs"],max(b,prev[2]));prev=(a,b,c)
            for name,t in (("pre",a),("post",c)):
                p=frame[name];probe(p);assert p["timeMs"]==t
                early_obs.append(p)
                if p["present"] and p["actualDraw"] is not None:
                    d=p["actualDraw"];k=(d["handleToken"],d["sequence"])
                    assert k not in actual or actual[k]==d,"same native draw receipt mutated"
                    actual[k]=d
            if b>=r["upMs"] and b<=r["upEndMs"]+500:commits.append(b)
        # Do not promote a screenshot collected only after settled readiness.
        assert commits,"no committed frame observed within bounded early event interval"
        observed=early_obs+[r["earlyBefore"],r["earlyAfter"]]
        draws=sorted(actual.values(),key=lambda d:(d["atMs"],d["handleToken"],d["sequence"]))
        findings=classify(r,draws,observed)
        findings.update({"event":label,"firstEarlyCommittedMs":min(commits)-r["upMs"],
                         "earlyScreenshotStartAfterUpMs":r["earlyStartMs"]-r["upMs"],
                         "earlyBeforeObservationMs":None if r["earlyBefore"] is None else r["earlyBefore"]["timeMs"],
                         "earlyAfterObservationMs":None if r["earlyAfter"] is None else r["earlyAfter"]["timeMs"],
                         "dockGeometryStable":r["before"]["rect"]==r["settled"]["rect"]})
        result.append(findings)
    print(json.dumps({"diagnostic_collection":"PASS","full_optical_acceptance":"NOT_EVALUATED",
        "whole_display_visual_review":"REQUIRED","scope_results":result,"fixture_cleanup":"PASS"},indent=2))
if __name__=="__main__":
    if len(sys.argv)!=3:sys.exit("usage: verify-dock-popup-transition-device.py EVIDENCE_DIR INSTRUMENTATION_LOG")
    try:verify_instrumentation(sys.argv[2]);verify(sys.argv[1])
    except (AssertionError,OSError,ValueError,TypeError,KeyError) as e:
        print("DOCK_POPUP_TRANSITION_INCOMPLETE:",e,file=sys.stderr);sys.exit(2)
