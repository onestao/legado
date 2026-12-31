"""Only typed metadata from exact 045 source; raw metrics/logs stay private."""
import hashlib,json,pathlib,re,struct,sys,zlib
METHOD="actualNativeReaderTextDockSheetModalLeaseAndStablePrimary"
CLASS="io.legado.app.ui.book.read.NativeReaderPlayerLeaseDeviceTest"
MANDATORY=["dock-stable","dock-stable-repeat","chapter-sheet-stable","chapter-sheet-cancelled","chapter-sheet-committed-dock","rate-modal-stable","rate-closed-dock"]
OPTIONAL="dock-real-text-scrolled"
ACTIONS=["player-mode:Text","player-feature-chapter","player-speed-global","speed-popup-close"]
HOLD_SOURCE={"HOLD_no_real_scroll_action","HOLD_scroll_action_rejected","HOLD_no_actual_source_revision","HOLD_unmeasurable_dock_band","HOLD_no_positive_delta"}
def image(path):
    p=pathlib.Path(path)
    assert p.is_file() and not p.is_symlink() and 0<p.stat().st_size<=16777216
    b=p.read_bytes();assert b[:8]==b"\x89PNG\r\n\x1a\n"
    off=8;chunks=[];dimensions=None
    while off<len(b):
        assert off+12<=len(b)
        n,t=struct.unpack(">I4s",b[off:off+8]);assert off+n+12<=len(b)
        data=b[off+8:off+8+n];crc=struct.unpack(">I",b[off+8+n:off+12+n])[0]
        assert zlib.crc32(t+data)==crc
        chunks.append(t)
        if t==b"IHDR":
            assert n==13 and dimensions is None
            dimensions=struct.unpack(">II",data[:8])
            assert all(1<=v<=4096 for v in dimensions)
        off+=12+n
    assert off==len(b) and chunks[0]==b"IHDR" and chunks[-1]==b"IEND" and b"IDAT" in chunks and dimensions
    return {"bytes":len(b),"sha256":hashlib.sha256(b).hexdigest(),"dimensions":dimensions}
if sys.argv[1]=="pngonly":
    image(sys.argv[2])
    raise SystemExit(0)
raw,rc,metrics,out,copy_failed=pathlib.Path(sys.argv[1]),int(sys.argv[2]),pathlib.Path(sys.argv[3]),pathlib.Path(sys.argv[4]),int(sys.argv[5])
optional=pathlib.Path(sys.argv[6])
assert raw.stat().st_size<=2*1024*1024
lines=raw.read_text(errors="replace").splitlines()
codes=[];invalid_method=False
for line in lines:
    if line.startswith("INSTRUMENTATION_STATUS_CODE: "):
        value=line.split(": ",1)[1]
        if value not in ("-4","-3","-2","-1","0","1","2"):invalid_method=True
        else:codes.append(int(value))
failure=any("FAILURES!!!" in l or l.startswith(("INSTRUMENTATION_FAILED","INSTRUMENTATION_ABORTED")) for l in lines)
method_ok=(rc==0 and not invalid_method and not failure and codes==[1,0] and
    lines.count("INSTRUMENTATION_STATUS: class="+CLASS)==2 and lines.count("INSTRUMENTATION_STATUS: test="+METHOD)==2 and
    lines.count("INSTRUMENTATION_STATUS: numtests=1")==2 and lines.count("OK (1 test)")==1 and lines.count("INSTRUMENTATION_CODE: -1")==1)
(out/"method-summary.json").write_text(json.dumps({"method":METHOD,"hostExit":rc,"statusCodes":codes[:16],"failure":failure,"exactMethodComplete":method_ok},indent=2)+"\n")
# Match only source-declared constants and bounded numeric state. No arbitrary
# log or unknown text copied to output, including on parser failure.
num=r"(-?\d{1,12})"; boo=r"(true|false)"
reg=re.compile(r"PlayerBackdropRegionReceipt\(budgetPixels="+num+r", recordedPixels="+num+
 r", currentStatic="+boo+r", captureCount="+num+r", sourceState=source="+num+r" captured="+num+
 r" planCurrent="+boo+r" dynamic="+boo+r" frozen="+boo+r" deferred="+boo+
 r" last=(?:none|geometry=(?:true|false) content=(?:true|false) dynamic=(?:true|false))"+
 r", featherReservedPixels="+num+r", featherDrawnPixels="+num+r"\)")
owner_re=re.compile(r"owner=(DOCK|SHEET|MODAL) regions=\[(.*)\] primary=PlayerPrimaryBlockSnapshot\(themeAccentArgb="+num+
 r", fillArgb="+num+r", inkArgb="+num+r"\) dock=IntRect\.fromLTRB\("+num+r", "+num+r", "+num+r", "+num+
 r"\) sourceIdentity="+num)
events=[];unknown=0;last=-1
if metrics.exists() and metrics.is_file() and not metrics.is_symlink() and metrics.stat().st_size<=262144:
    for ln in metrics.read_text(errors="replace").splitlines():
        m=re.fullmatch(r"uptimeMs=(\d{1,14}) (.{1,4000})",ln)
        if not m:unknown+=1;continue
        ts=int(m[1]);content=m[2]
        if ts<last:unknown+=1;continue
        last=ts; e={"uptimeMs":ts}
        try:
            if (m:=owner_re.fullmatch(content)):
                owner,body,*values=m.groups()
                regions=[]
                # require complete list consumption (no trailing unknown text)
                pos=0
                while pos<len(body):
                    r=reg.match(body,pos);assert r
                    budget,pixels,current,captures,source,captured,plan,dynamic,frozen,deferred,reserved,drawn=r.groups()
                    budget,pixels,captures,source,captured,reserved,drawn=map(int,(budget,pixels,captures,source,captured,reserved,drawn))
                    assert 1<=budget<=1600000 and pixels>0 and captures>0 and 0<=reserved and pixels+reserved<=budget and drawn>=0
                    assert current==plan=="true" and dynamic==deferred=="false" and source==captured
                    regions.append({"budgetPixels":budget,"recordedPixels":pixels,"captureCount":captures,"sourceRevision":source,
                                    "capturedRevision":captured,"currentStatic":True,"frozen":frozen=="true",
                                    "featherReservedPixels":reserved,"featherDrawnPixels":drawn})
                    pos=r.end()
                    if pos<len(body):assert body[pos:pos+2]==", ";pos+=2
                assert len(regions)==(1 if owner=="DOCK" else 2)
                accent,fill,ink,left,top,right,bottom,identity=map(int,values)
                assert all(-2**31<=v<2**31 for v in (accent,fill,ink,identity))
                assert fill&0xff000000==0xff000000 and ink&0xff000000==0xff000000
                assert left<right and top<bottom and all(-8192<=v<=8192 for v in (left,top,right,bottom))
                e.update(kind="owner",owner=owner,regions=regions,colors=[accent,fill,ink],dock=[left,top,right,bottom],sourceIdentity=identity)
            elif content.startswith("action=") and content[7:] in ACTIONS:e.update(kind="action",action=content[7:])
            elif (m:=re.fullmatch(r"primaryVisible=(true|false) ringProved=(true|false)",content)):
                e.update(kind="ring",visible=m[1]=="true",proved=m[2]=="true")
            elif (m:=re.fullmatch(r"matched-stable-copy=([a-z0-9-]+) durationMs=(\d{1,8})",content)) and m[1] in MANDATORY+[OPTIONAL]:
                e.update(kind="copy",name=m[1],durationMs=int(m[2]))
            elif content.startswith("sourceDependentPixelChange=") and content.split("=",1)[1] in HOLD_SOURCE:
                e.update(kind="source-change",status=content.split("=",1)[1])
            elif (m:=re.fullmatch(r"realTextScrollCaptureIncrease=true leadingDockNoise=(\d{1,15}) leadingDockDelta=(\d{1,15}) sourceDependentPixelChange=(OBSERVED|HOLD_no_positive_delta)",content)):
                noise,delta=int(m[1]),int(m[2]);assert (delta>noise and delta>0)==(m[3]=="OBSERVED")
                e.update(kind="source-change",status=m[3],noise=noise,delta=delta,captureIncrease=True)
            elif content=="sheetVisiblePrimaryColor=HOLD_no_exact_full_shell_bounds":e.update(kind="scope",sheetVisiblePrimaryColor="HOLD_no_exact_full_shell_bounds")
            elif content=="modalVisiblePrimaryColor=HOLD_inline_scrim":e.update(kind="scope",modalVisiblePrimaryColor="HOLD_inline_scrim")
            elif content=="firstPostActionFlash=HOLD_not_measured; physicalGesture=HOLD":e.update(kind="scope",firstPostActionFlash="HOLD_not_measured",physicalGesture="HOLD")
            elif content=="actual-native-host-stable-lease-complete":e.update(kind="complete")
            else:raise ValueError()
            events.append(e)
        except (ValueError,AssertionError,TypeError):unknown+=1
else:unknown+=1
# Bounded partial typed evidence retained even if instrumentation or metric
# verification fails. The nonce, raw text, raw metrics/DB are never exported.
(out/"lease-metrics-sanitized.json").write_text(json.dumps({"events":events[:100],"unknownOrRejectedLines":unknown,"firstPostActionFlash":"HOLD","physicalGesture":"HOLD","fullOpticalAcceptance":"HOLD","actualAudio":"HOLD","dynamicOptics":"HOLD","fullPanelCloseStructuralEdge":"HOLD"},indent=2)+"\n")
# Validate owner sequence, all seven actual matched stable copies and ring
# proof for every DOCK frame; sheet/modal visible color remains explicitly HOLD.
owners=[e for e in events if e["kind"]=="owner"]
copies=[e for e in events if e["kind"]=="copy"]
rings=[e for e in events if e["kind"]=="ring"]
sources=[e for e in events if e["kind"]=="source-change"]
actions=[e["action"] for e in events if e["kind"]=="action"]
optional_observed=any(e["name"]==OPTIONAL for e in copies)
expected=MANDATORY[:2]+([OPTIONAL] if optional_observed else [])+MANDATORY[2:]
expected_owners=["DOCK"]+(["DOCK"] if optional_observed else [])+["SHEET","SHEET","DOCK","MODAL","DOCK"]
# Optional image may be published ONLY when matched receipt and actual source
# change (higher capture count) prove it belongs to this exact fixture.
if optional_observed:
    assert len(owners)>=2 and owners[0]["owner"]==owners[1]["owner"]=="DOCK"
    assert owners[1]["regions"][0]["captureCount"]>owners[0]["regions"][0]["captureCount"]
    assert len(sources)==1 and sources[0]["status"] in {"OBSERVED","HOLD_no_positive_delta","HOLD_unmeasurable_dock_band"}
    image(optional)
    optional.rename(out/"player-lease045"/(OPTIONAL+".png"))
assert method_ok and copy_failed==0 and unknown==0
assert [e["name"] for e in copies]==expected and len(rings)==len(copies)
assert [e["owner"] for e in owners]==expected_owners and actions==ACTIONS and len(sources)==1
# Validate the exact full interleaving from the source, not independent
# lists which could accidentally align receipts to another frame.
kind_sequence=["action","owner","ring","copy","ring","copy"]
if optional_observed: kind_sequence+=["owner","ring","copy"]
kind_sequence+=["source-change","action","owner","ring","copy","scope",
                "owner","ring","copy","owner","ring","copy","action","owner","ring","copy","scope",
                "action","owner","ring","copy","scope","complete"]
assert [e["kind"] for e in events]==kind_sequence
scope=[{k:v for k,v in e.items() if k not in ("kind","uptimeMs")} for e in events if e["kind"]=="scope"]
assert scope==[{"sheetVisiblePrimaryColor":"HOLD_no_exact_full_shell_bounds"},
               {"modalVisiblePrimaryColor":"HOLD_inline_scrim"},
               {"firstPostActionFlash":"HOLD_not_measured","physicalGesture":"HOLD"}]
assert len(set(e["sourceIdentity"] for e in owners))==1
assert len(set(tuple(e["colors"]) for e in owners))==1 and len(set(tuple(e["dock"]) for e in owners))==1
assert all(sum(r["budgetPixels"] for r in e["regions"])<=sum(r["budgetPixels"] for r in owners[0]["regions"]) for e in owners)
for copy,ring in zip(copies,rings):
    assert ring["uptimeMs"]<=copy["uptimeMs"]
    if copy["name"] in ("dock-stable","dock-stable-repeat",OPTIONAL,"chapter-sheet-committed-dock","rate-closed-dock"):
        assert ring["visible"] and ring["proved"]
    else: assert not ring["proved"]
assert events[-1]["kind"]=="complete" and sum(e["kind"]=="complete" for e in events)==1
assert [e for e in events if e["kind"]=="scope"] and all(any(k in e for e in events) for k in ("sheetVisiblePrimaryColor","modalVisiblePrimaryColor","firstPostActionFlash","physicalGesture"))
if not optional_observed:assert sources[0]["status"] in HOLD_SOURCE-{"HOLD_no_positive_delta","HOLD_unmeasurable_dock_band"}
path=out/"player-lease045"
assert set(f.name for f in path.iterdir())=={n+".png" for n in expected}
records={f.name:image(f) for f in sorted(path.iterdir())}
assert len({tuple(v["dimensions"]) for v in records.values()})==1
(out/"stable-image-validation.json").write_text(json.dumps(records,indent=2)+"\n")
print("Exact stable native witness complete; first action flash/dynamic/physical/full optics/audio remain HOLD")
