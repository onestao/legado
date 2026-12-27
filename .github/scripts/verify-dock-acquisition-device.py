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

# V1 primary block evidence is opt-in via the exact source-pinned target.
# Historical archives must not be reclassified from a field's mere presence.
PRIMARY_BLOCK_V1 = "--primary-block-v1"
BLOCK_TAGS = ("player-catalog-viewport", "speed-popup-frame")

def _rgb(argb):
    return tuple((argb >> shift) & 255 for shift in (16,8,0))

def _luminance(rgb):
    def lin(channel):
        x=channel/255
        return x/12.92 if x<=.04045 else ((x+.055)/1.055)**2.4
    return sum(w*lin(c) for w,c in zip((.2126,.7152,.0722),rgb))

def _intersects(a,b):
    return a[0]<b[2] and b[0]<a[2] and a[1]<b[3] and b[1]<a[3]

def validate_primary_block(block,occluders,dock_rect,raw=False,viewport=(1440,3168),high_dpi=True):
    assert raw is False,"reader primary must not expose a local raw lens"
    assert isinstance(block,dict) and set(block)=={"themeAccentArgb","fillArgb","inkArgb","rect"}
    for k in ("themeAccentArgb","fillArgb","inkArgb"):integer(block[k],-(2**31),2**31-1)
    theme,fill,ink=(block[k] for k in ("themeAccentArgb","fillArgb","inkArgb"))
    assert fill & 0xffffffff == (theme & 0xffffff) | 0xff000000,"native block discarded theme accent"
    assert ink & 0xff000000 == 0xff000000,"primary ink must be opaque"
    bg,fg=_luminance(_rgb(fill)),_luminance(_rgb(ink))
    assert (max(bg,fg)+.05)/(min(bg,fg)+.05)>=4.5,"primary ink contrast below 4.5:1"
    def in_viewport(r):
        return isinstance(r,list) and len(r)==4 and all(type(x) is int for x in r) and 0<=r[0]<r[2]<=viewport[0] and 0<=r[1]<r[3]<=viewport[1]
    rect=block["rect"];assert in_viewport(rect) and in_viewport(dock_rect)
    assert dock_rect[0]<=rect[0]<rect[2]<=dock_rect[2] and dock_rect[1]<=rect[1]<rect[3]<=dock_rect[3]
    w,h=rect[2]-rect[0],rect[3]-rect[1]
    if high_dpi:assert 160<=w<=205 and 160<=h<=205 and abs(w-h)<=2,"unexpected reader native block geometry at 3.5 density"
    else:assert 40<=w<=min(viewport[0],400) and 40<=h<=min(viewport[1],400) and abs(w-h)<=2,"invalid actual window primary size"
    assert isinstance(occluders,list) and len(occluders)<=2,"missing/ambiguous actual primary occluder hierarchy"
    seen=set()
    for o in occluders:
        assert isinstance(o,dict) and set(o)=={"tag","rect"}
        assert o["tag"] in BLOCK_TAGS and o["tag"] not in seen and in_viewport(o["rect"])
        seen.add(o["tag"])
    return block

def primary_owner_geometry(owner,occluders,expected_count):
    tags={o["tag"] for o in occluders}
    if owner=="DOCK":assert not tags,"closed endpoint still reports popup geometry"
    elif owner=="SHEET":assert tags=={"player-catalog-viewport"},"sheet endpoint missing actual chapter viewport"
    elif owner=="MODAL":
        assert tags==({"speed-popup-frame"} if expected_count==2 else set(BLOCK_TAGS)),"modal endpoint missing actual ownership geometry"
    else:raise AssertionError("unexpected settled owner")

def _png_roi(path,regions,viewport=(1440,3168)):
    # Decode actual Android noninterlaced RGB/RGBA screen PNG, not semantics
    # color receipts. Enforce exact image dimensions and bounded decompression.
    import struct,zlib
    data=Path(path).read_bytes()
    assert data[:8]==b"\x89PNG\r\n\x1a\n" and len(data)<=64*1024*1024
    off=8;parts=[];header=None
    while off+12<=len(data):
        size=struct.unpack_from(">I",data,off)[0];kind=data[off+4:off+8];end=off+12+size
        assert end<=len(data)
        body=data[off+8:end-4];off=end
        if kind==b"IHDR":
            assert header is None and size==13
            header=struct.unpack(">IIBBBBB",body)
        elif kind==b"IDAT":parts.append(body)
        elif kind==b"IEND":break
    assert header is not None and parts
    w,h,depth,color,comp,flt,interlace=header
    assert (w,h)==viewport and 64<=w<=4096 and 64<=h<=4096 and (depth,comp,flt,interlace)==(8,0,0,0) and color in (2,6)
    bpp=3 if color==2 else 4;stride=w*bpp;expected=h*(stride+1)
    decoder=zlib.decompressobj()
    raw=decoder.decompress(b"".join(parts),expected+1)
    assert len(raw)==expected and decoder.eof and not decoder.unused_data and not decoder.unconsumed_tail
    previous=bytearray(stride);counts=[{} for _ in regions]
    last=max(r[3] for r in regions)
    for y in range(last):
        start=y*(stride+1);mode=raw[start];row=bytearray(raw[start+1:start+1+stride])
        if mode==1:
            for i in range(bpp,stride):row[i]=(row[i]+row[i-bpp])&255
        elif mode==2:
            row=bytearray((a+b)&255 for a,b in zip(row,previous))
        elif mode==3:
            for i in range(stride):
                a=row[i-bpp] if i>=bpp else 0
                row[i]=(row[i]+((a+previous[i])//2))&255
        elif mode==4:
            for i in range(stride):
                a=row[i-bpp] if i>=bpp else 0;b=previous[i];c=previous[i-bpp] if i>=bpp else 0
                p=a+b-c;pa=abs(p-a);pb=abs(p-b);pc=abs(p-c)
                row[i]=(row[i]+(a if pa<=pb and pa<=pc else b if pb<=pc else c))&255
        else:assert mode==0
        for j,(left,top,right,bottom) in enumerate(regions):
            if top<=y<bottom:
                found=counts[j]
                for x in range(left,right):
                    i=x*bpp
                    if bpp==4:assert row[i+3]==255,"nonopaque screen capture"
                    rgb=(row[i],row[i+1],row[i+2]);found[rgb]=found.get(rgb,0)+1
        previous=row
    return counts

def primary_pixels(path,block,occluders,strict=True,viewport=(1440,3168)):
    # Two narrow inner side bands exclude the actual center glyph and rounded
    # corners. Subdivide at actual overlay boundaries: a one-pixel overlap
    # may never waive an entire band. Every exposed pixel remains accountable.
    l,t,r,b=block["rect"];w=r-l;h=b-t
    def box(x0,y0,x1,y1):
        return [l+int(w*x0),t+int(h*y0),l+int(w*x1),t+int(h*y1)]
    bands=[box(.16,.46,.23,.54),box(.77,.46,.84,.54)]
    segments=[];mapping=[]
    for band in bands:
        left,top,right,bottom=band
        xs={left,right};ys={top,bottom}
        relevant=[o for o in occluders if _intersects(band,o["rect"])]
        for o in relevant:
            ol,ot,orr,ob=o["rect"]
            xs.update((max(left,ol),min(right,orr)));ys.update((max(top,ot),min(bottom,ob)))
        xs=sorted(xs);ys=sorted(ys);indices=[]
        for x0,x1 in zip(xs,xs[1:]):
            for y0,y1 in zip(ys,ys[1:]):
                rect=[x0,y0,x1,y1];tags=tuple(o["tag"] for o in relevant if _intersects(rect,o["rect"]))
                indices.append((len(segments),tags));segments.append(rect)
        mapping.append(indices)
    counts=_png_roi(path,segments,viewport);fill=_rgb(block["fillArgb"]);out=[]
    for band,indices in zip(bands,mapping):
        size=(band[2]-band[0])*(band[3]-band[1]);hits=exposed=exposed_hits=0;tags=set();covered=0
        for index,segment_tags in indices:
            rect=segments[index];total=(rect[2]-rect[0])*(rect[3]-rect[1]);colors=counts[index]
            assert sum(colors.values())==total
            exact=colors.get(fill,0);hits+=exact
            if segment_tags:covered+=total;tags.update(segment_tags)
            else:exposed+=total;exposed_hits+=exact
        assert exposed+covered==size
        if exposed and exposed_hits*100<exposed*95:
            status="UNPROVED_COLOR"
            if strict:raise AssertionError("unoccluded actual native primary color mismatch")
        elif hits*100>=size*95:status="MATCH"
        elif covered:status="OCCLUDED_NOT_EVALUATED"
        else:raise AssertionError("inconsistent primary block pixel counts")
        out.append({"rect":band,"exactFillPixels":hits,"pixels":size,"exposedPixels":exposed,
                    "exposedExactFillPixels":exposed_hits,"occludedPixels":covered,
                    "occluders":sorted(tags),"status":status})
    return out

def primary_probe(p,final,primary_v1):
    if primary_v1:
        validate_primary_block(p["primaryBlock"],p["primaryBlockOccluders"],p["rect"],p["raw"])
    elif "primaryBlock" in p or "primaryBlockOccluders" in p:
        raise AssertionError("new primary evidence requires exact source-pinned V1 mode")

def primary_stable(samples,reference):
    for p in samples:
        if p is None or not p["present"]:continue
        assert p["primaryBlock"]==reference,"native primary block rect/theme/fill/ink changed"

def probe(p,final=False,primary_v1=False):
    assert isinstance(p,dict)
    integer(p["timeMs"])
    if p["present"] is False:
        assert not final and set(p)=={"timeMs","present"}
        return
    assert p["present"] is True and set(p)==({"timeMs","present","owner","rect","roi","density","animatorsEnabled","eInk","acquisitionMatches","acquisition",
        "presentation","raw","maskTag","glyphLayouts","glyphs","glyphHits","overlayOverlap","regions"} | ({"primaryBlock","primaryBlockOccluders"} if primary_v1 else set()))
    primary_probe(p,final,primary_v1)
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

def verify(path,primary_v1=False):
    p=Path(path)
    expected={name+".png" for name,_,_ in STAGES}|{"diagnostic.json","cleanup.txt"}
    assert {r.name for r in p.iterdir()}==expected,"missing or extra diagnostic evidence"
    assert (p/"cleanup.txt").read_text()=="DOCK_ACQUISITION_OFFLINE_SCOPED_CLEANUP=PASS\n"
    rec=json.loads((p/"diagnostic.json").read_text(),object_pairs_hook=unique_dict)
    assert isinstance(rec,list) and len(rec)==len(STAGES)
    reference=None;primary_receipts=[]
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
            probe(sample,primary_v1=primary_v1);assert sample["timeMs"]>=previous;previous=sample["timeMs"]
        before=r["before"];after=r["after"]
        probe(before,True,primary_v1);probe(after,True,primary_v1)
        if primary_v1:
            if reference is None:reference=before['primaryBlock']
            primary_stable(r['timeline']+[before,after],reference)
            assert before['primaryBlockOccluders']==after['primaryBlockOccluders'],"occlusion changed across screenshot"
            primary_owner_geometry(owner,before['primaryBlockOccluders'],count)
            bands=primary_pixels(p/(name+'.png'),reference,before['primaryBlockOccluders'])
            if owner=='DOCK':assert all(x['status']=='MATCH' for x in bands)
            primary_receipts.append({'stage':name,'bands':bands})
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
    verdict={"diagnostic_collection":"PASS","full_optical_acceptance":"NOT_EVALUATED",
                      "whole_display_visual_review":"REQUIRED","scope_results":result,"fixture_cleanup":"PASS"}
    if primary_v1:verdict.update(primary_block_schema="V1",primary_block=reference,primary_block_pixels=primary_receipts)
    print(json.dumps(verdict,indent=2))
if __name__=="__main__":
    if len(sys.argv) not in (3,4) or len(sys.argv)==4 and sys.argv[3]!=PRIMARY_BLOCK_V1:
        sys.exit("usage: verify-dock-acquisition-device.py EVIDENCE_DIR INSTRUMENTATION_LOG [--primary-block-v1]")
    try:
        verify_instrumentation(sys.argv[2]);verify(sys.argv[1],len(sys.argv)==4)
    except (AssertionError,OSError,ValueError,TypeError,KeyError) as exc:
        print("DOCK_ACQUISITION_DIAGNOSTIC_INCOMPLETE:",exc,file=sys.stderr);sys.exit(2)
