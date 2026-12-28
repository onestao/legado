#!/usr/bin/env python3
"""Strict isolated API36 BookSource IME-only receipt (About predecessor).
Only synthetic application state and allowlisted AOSP typed facts are emitted.
Not an original full A10/Me/native-preview/physical-phone/release acceptance.
"""
import hashlib
import json
import re
import runpy
import struct
import sys
from pathlib import Path

METHOD = "io.legado.app.ui.book.source.manage.BookSourceImeBackDeviceTest#actualWhitespaceImeConsumesFirstPhysicalBackThenQuery"
CHILD = "io.legado.app.tts.test/io.legado.app.ui.book.source.manage.BookSourceActivity"
PHASES = ("ime-before", "ime-held", "ime-after", "query-held", "query-after")
METRICS = [
    "sdk=36 scope=BOOK_SOURCE_IME_ONLY parent=ABOUT_IN_TASK source=GLOBAL_TOUCHSCREEN",
    "FOCUSED_SPACE_AND_VISIBLE_IME_STABLE=PASS",
    "FIRST_PHYSICAL_BACK_IME_HIDDEN_SPACE_RETAINED_SAME_CHILD=PASS",
    "SECOND_PHYSICAL_BACK_QUERY_CLEARED_SAME_CHILD=PASS",
    "PHYSICAL_EDGE_INPUTS_1_DOWN_10_MOVE_1_UP_EACH=PASS",
    "EXACT_SYNTHETIC_SOURCE_STATE_RESTORED_OFFLINE=PASS",
]
COLUMNS = ("phase", "uptimeMs", "sameChild", "windowFocus", "editorFocus", "query",
           "imeVisible", "imeBottom", "clearCount", "placeholderCount", "backOwned",
           "width", "height", "fieldLeft", "fieldTop", "fieldRight", "fieldBottom",
           "safeTop", "safeBottom", "leftGesture", "x", "y", "endX",
           "down", "moves", "up", "stableFrames")
decoder = runpy.run_path(str(Path(__file__).with_name("decode-predictive-wm-back.py")))
fields = decoder["fields"]
validate_png = runpy.run_path(str(Path(__file__).with_name("compose-qa-verify.py")))["validate_png"]

def read_bounded(path, maximum):
    assert path.is_file() and not path.is_symlink()
    assert 0 < path.stat().st_size <= maximum
    data = path.read_bytes()
    assert 0 < len(data) <= maximum
    return data

def typed(data, kinds, required, label):
    result = {}
    for number, kind, value in fields(data):
        if number not in kinds or kind != kinds[number] or number in result:
            raise ValueError("unexpected or duplicate typed field: " + label)
        if kind == 2 and not value:
            raise ValueError("empty typed field: " + label)
        result[number] = value
    if not set(required) <= set(result):
        raise ValueError("missing required typed field: " + label)
    return result

def boolean(record, number):
    value = record.get(number, 0)
    assert value in (0, 1), "invalid typed boolean"
    return bool(value)

def identifier(raw):
    item = typed(raw, {1:0, 2:0, 3:2}, (1, 3), "window identifier")
    assert item[1] != 0
    return item[3].decode("utf-8", "strict")

def wm(data):
    # AOSP android-16.0.0_r3 WindowManagerServiceDumpProto. Complete
    # hierarchy/focus/valid frames required on every phase, even if the
    # optional BackNavigation message was omitted as all-default.
    root = typed(data, {**{i:2 for i in (1,2,3,4,5,12)},
                        **{i:0 for i in (6,7,8,9,10,11)}},
                 (1,2,3,4,11), "WMS")
    assert boolean(root,11) and list(fields(root[1])), "WMS policy/frames invalid"
    containers = [(kind,v) for n,kind,v in fields(root[2]) if n==1]
    assert len(containers)==1 and containers[0][0]==2 and list(fields(containers[0][1]))
    assert root[4].decode("utf-8","strict")==CHILD and identifier(root[3])==CHILD, "WMS child not focused"
    if 5 in root: identifier(root[5])  # validate framing; do not emit raw window name
    if 12 not in root:
        return {"serialized":False, "active":False, "running":False, "type":None}
    back = typed(root[12], {1:0,2:0,3:0,4:2,5:0}, (), "WMS BackNavigation")
    t = back.get(2,0)
    assert t<=0x7fffffff or 0xffffffff80000000<=t<=0xffffffffffffffff
    t = t & 0xffffffff
    if t>=0x80000000: t-=0x100000000
    active, running = boolean(back,1), boolean(back,5)
    boolean(back,3)
    if 4 in back: back[4].decode("utf-8","strict")
    # Active native cross-activity/home/dialog is not the intended local
    # IME/query ownership. A stale terminal last_back_type is not positive.
    if active or running:
        assert t==4 and 4 not in back, "unexpected active native Back target"
    return {"serialized":True, "active":active, "running":running, "type":t}

def ime(data):
    # AOSP Android16 r3 InputMethodManagerService#dumpAsProtoNoCheck:
    # trace envelope magic IMMTRACE, exactly one timestamped service entry.
    trace = typed(data, {1:1,2:2,3:1}, (1,2,3), "IMMS trace")
    assert trace[1]==b"IMMTRACE"
    offset = struct.unpack("<Q",trace[3])[0]
    entry = typed(trace[2], {1:1,2:2,3:2}, (1,2,3), "IMMS entry")
    elapsed = struct.unpack("<Q",entry[1])[0]
    assert offset>0 and elapsed>0
    assert entry[2]==b"InputMethodManagerService.mPriorityDumper#dumpAsProtoNoCheck"
    kinds={**{i:2 for i in (1,3,4,5,6,7,8,14)},
           **{i:0 for i in (2,10,11,12,13,15,16,18,19,20,21,22,23,24,25,26)}}
    service=typed(entry[3],kinds,(1,4,16,20),"IMMS service")
    assert boolean(service,16) and boolean(service,20), "IMMS not ready/interactive"
    assert service[4].decode("utf-8","strict")==CHILD, "IMMS child focus absent"
    # WMS WindowState.getName() is the exact focused activity title,
    # not a window-token hash. Last target may be absent after hide.
    if 5 in service:
        assert service[5].decode("utf-8","strict")==CHILD, "IMMS last target changed"
    if 7 in service: assert list(fields(service[7])), "empty IMMS editor info"
    for i in (10,11,12,13,16,18,19,20,23,24,25,26): boolean(service,i)
    vis=service.get(22,0)
    assert vis in (0,1,2,3), "unknown IME visibility bits"
    return {"elapsed_ns":elapsed,"input_shown":boolean(service,12),
            "window_visible":bool(vis&2),"window_active":bool(vis&1)}

def verify_instrumentation(path):
    raw=read_bounded(path,4*1024*1024)
    cls,method=METHOD.split("#")
    current={}; events=[]
    for line in raw.decode("utf-8","strict").splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key,sep,value=line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            assert key and sep and key not in current
            current[key]=value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code=int(line.rsplit(" ",1)[1])
            assert code in (0,1)
            assert current.get("class")==cls and current.get("test")==method
            assert current.get("numtests")=="1" and current.get("current")=="1"
            assert current.get("id")=="AndroidJUnitRunner"
            events.append(code); current={}
        elif re.fullmatch(r"OK \(\d+ tests?\)",line):
            assert line=="OK (1 test)" and not current; events.append("OK")
        elif line.startswith("INSTRUMENTATION_CODE: "):
            assert line=="INSTRUMENTATION_CODE: -1" and not current; events.append("END")
        elif line.startswith(("INSTRUMENTATION_FAILED","INSTRUMENTATION_ABORTED","FAILURES!!!",
                              "INSTRUMENTATION_RESULT: shortMsg=","INSTRUMENTATION_RESULT: longMsg=")):
            raise AssertionError("instrumentation failure")
    assert not current and events==[1,0,"OK","END"]
    return hashlib.sha256(raw).hexdigest()

def states(raw):
    rows=raw.decode("utf-8","strict").splitlines()
    assert len(rows)==6 and tuple(rows[0].split("\t"))==COLUMNS
    result={}
    for line,phase in zip(rows[1:],PHASES):
        vals=line.split("\t")
        assert len(vals)==len(COLUMNS) and vals[0]==phase
        row={}
        for name,value in zip(COLUMNS,vals):
            if name in ("phase","query"): row[name]=value
            else:
                assert re.fullmatch(r"-?(0|[1-9][0-9]*)",value)
                row[name]=int(value)
        assert row["sameChild"]==1 and row["windowFocus"]==1
        assert row["editorFocus"] in (0,1) and row["backOwned"] in (0,1)
        assert row["query"] in ("SPACE","EMPTY") and row["imeVisible"] in (0,1)
        assert 0<=row["imeBottom"]<row["height"]
        assert 0<row["width"]<row["height"]<=16384
        assert 0<=row["fieldLeft"]<row["fieldRight"]<=row["width"]
        assert 0<=row["fieldTop"]<row["fieldBottom"]<=row["height"]
        assert 0<row["leftGesture"]<row["width"]
        assert row["x"]==1 and row["x"]<row["leftGesture"]<row["endX"]<row["width"]
        assert row["endX"]==row["width"]*4//5
        assert row["clearCount"] in (0,1) and row["placeholderCount"] in (0,1)
        assert row["uptimeMs"]>0
        result[phase]=row
    assert len({(r["width"],r["height"]) for r in result.values()})==1
    assert all(a["uptimeMs"]<b["uptimeMs"] for a,b in zip(result.values(),list(result.values())[1:]))
    for phase,receipt in zip(PHASES,((0,0,0,3),(1,10,0,0),(1,10,1,3),(1,10,0,0),(1,10,1,3))):
        r=result[phase]
        assert tuple(r[k] for k in ("down","moves","up","stableFrames"))==receipt
    def check(phase,expected):
        assert all(result[phase][k]==v for k,v in expected.items()), "unexpected actual stage: "+phase
    check("ime-before",dict(editorFocus=1,query="SPACE",imeVisible=1,clearCount=1,placeholderCount=0,backOwned=1))
    assert result["ime-before"]["imeBottom"]>0
    check("ime-held",dict(query="SPACE"))
    check("ime-after",dict(query="SPACE",imeVisible=0,imeBottom=0,clearCount=1,placeholderCount=0,backOwned=1))
    check("query-held",dict(query="SPACE",imeVisible=0,imeBottom=0))
    check("query-after",dict(query="EMPTY",imeVisible=0,imeBottom=0,clearCount=0,placeholderCount=1))
    # First plan must derive from actual before safe area; second from
    # first terminal safe area. Held/post layout can legitimately change.
    for basis,phases in (("ime-before",PHASES[:3]),("ime-after",PHASES[3:])):
        start=result[basis]; coordinate=result[phases[0]]
        assert 0<=start["fieldBottom"]<=start["safeTop"]<coordinate["y"]<start["safeBottom"]<=start["height"]
        assert start["safeBottom"]<=start["height"]-start["imeBottom"]
        assert coordinate["y"]==start["safeTop"]+(start["safeBottom"]-start["safeTop"])//2
        for phase in phases:
            assert all(result[phase][k]==coordinate[k] for k in ("x","y","endX"))
    return result

def verify(directory,instrumentation):
    runner=verify_instrumentation(instrumentation)
    assert directory.is_dir() and not directory.is_symlink()
    inventory={"states.tsv","metrics.txt"}|{p+s for p in PHASES for s in (".png","-window.pb","-ime.pb")}
    assert len(inventory)==17 and {p.name for p in directory.iterdir()}==inventory
    assert read_bounded(directory/"metrics.txt",4096).decode("utf-8","strict").splitlines()==METRICS
    rows=states(read_bounded(directory/"states.tsv",8192))
    facts={}; state_times=[]
    for phase in PHASES:
        raw=read_bounded(directory/(phase+".png"),24*1024*1024)
        validate_png(directory/(phase+".png"),True)
        assert raw[:8]==b"\x89PNG\r\n\x1a\n" and raw[12:16]==b"IHDR"
        assert struct.unpack(">II",raw[16:24])==(rows[phase]["width"],rows[phase]["height"])
        w=wm(read_bounded(directory/(phase+"-window.pb"),16*1024*1024))
        i=ime(read_bounded(directory/(phase+"-ime.pb"),1024*1024))
        if phase in ("ime-before","ime-after","query-after"):
            assert not w["active"] and not w["running"], "terminal WMS Back still active"
        if phase=="ime-before":
            assert i["input_shown"] and i["window_visible"], "prior visible IME unproved"
        if phase in ("ime-after","query-held","query-after"):
            assert not i["input_shown"] and not i["window_visible"], "hidden IME unproved"
        state_times.append(i["elapsed_ns"])
        facts[phase]={"wms":w,"imms":i}
    assert all(a<b for a,b in zip(state_times,state_times[1:])), "out-of-order IMMS snapshots"
    hashes={}
    for name in sorted(inventory):
        with (directory/name).open("rb") as stream: hashes[name]=hashlib.file_digest(stream,"sha256").hexdigest()
    def attribution(phase):
        w=facts[phase]["wms"]
        return "ACTIVE_CALLBACK_TYPE4_OBSERVED" if w["active"] and w["type"]==4 else "NOT_PROVED"
    return {"scope":"BOOK_SOURCE_IME_ONLY_ABOUT_PREDECESSOR_ACTUAL_DEVICE",
            "status":"SCOPED_CURRENT_DEVICE_GATE_PASS","method":METHOD,"exact_test_count":1,
            "actual_stage_receipt":METRICS,"typed_stage_states":rows,"typed_system_facts":facts,
            "evidence_sha256":hashes,"instrumentation_sha256":runner,
            "first_physical_back_hides_ime_preserves_space":"PASS",
            "second_physical_back_clears_space_same_child":"PASS",
            "first_wms_callback_attribution":attribution("ime-held"),
            "second_wms_callback_attribution":attribution("query-held"),
            "whole_display_visual_review":"REQUIRED","original_me_native_preview":"NOT_REEVALUATED",
            "original_full_a10":"NOT_REEVALUATED","physical_phone_acceptance":"NOT_EVALUATED",
            "full_acceptance":"NOT_EVALUATED","release_eligible":False}

if __name__=="__main__":
    if len(sys.argv)!=3: sys.exit("usage: verify-book-source-ime-back-device.py EVIDENCE_DIR RUNNER_RECEIPT")
    try: print(json.dumps(verify(Path(sys.argv[1]),Path(sys.argv[2])),indent=2,sort_keys=True))
    except (AssertionError,OSError,ValueError,struct.error) as exc:
        print("BOOK_SOURCE_IME_ACTUAL_NOT_PROVED:",exc,file=sys.stderr); sys.exit(2)
