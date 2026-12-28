#!/usr/bin/env python3
"""Scoped synthetic API36 world-book Back receipt, not release/phone acceptance.
Native WM attribution applies only to quiet root; IME and nested/modal claims
are local physical outcomes. No import, actual nonce/CAS, or provider acceptance.
"""
import hashlib
import json
import re
import runpy
import struct
import sys
from pathlib import Path

PKG="io.legado.app.tts.test/"
CHILD=PKG+"io.legado.app.ui.config.AiWorldBookManageActivity"
PARENT=PKG+"io.legado.app.ui.config.ConfigActivity"
METHOD="io.legado.app.ui.config.WorldBookBackDeviceTest#actualWorldBookNativeBackImeSearchAndNestedDrafts"
SCOPE="world-book-a12"
NATIVE=("quiet-before","quiet-cancel-held","quiet-cancel-reversed","quiet-after-cancel",
        "quiet-before-commit","quiet-commit-held","parent-return")
IME=("root-ime-before","root-ime-held","root-ime-after")
PREFIX=("book","entry","paste","export")
WM_PHASES=NATIVE[:4]+IME+NATIVE[4:]
PNG_ONLY=("parent-before","root-query-cleared","add-menu","add-menu-cancelled","clean-book-return")+tuple(
    f"{p}-{s}" for p in PREFIX for s in ("discard-prompt","retained","returned"))
STATE_PHASES=NATIVE[:4]+IME+("root-query-cleared","root-filtered","clean-book-return")+tuple(
    f"{p}-{s}" for p in PREFIX for s in ("ime-hidden","retained","returned"))+NATIVE[4:6]
GESTURES=("quiet-cancel","root-ime","root-query","add-popup-back","root-filter-ime","clean-book-back")+tuple(
    f"{p}-{s}" for p in PREFIX for s in ("ime","dirty-back","discard-back"))+("root-filter-clear","quiet-commit")
STATE_COLUMNS=("phase","uptimeMs","valueKind","fieldFocus","imeVisible","imeBottom","backOwned","stableFrames")
GESTURE_COLUMNS=("gesture","width","height","safeTop","safeBottom","imeBottom","leftGesture","x","y","endX",
                 "down","forwards","reverse","up","cancel")
METRICS=[
    "sdk=36 scope=WORLD_BOOK_A12 parent=ACTUAL_AI_SETTINGS source=GLOBAL_TOUCHSCREEN",
    "QUIET_NATIVE_CANCEL_EXACT_CHILD_AND_RECORDS_UNCHANGED=PASS",
    "FIRST_PHYSICAL_BACK_HIDES_IME_RETAINS_RAW_SPACE_SECOND_CLEARS_EXACT_QUERY=PASS",
    "PHYSICAL_BACK_DISMISSES_ADD_POPUP_ONLY_NO_IMPORT=PASS",
    "CLEAN_NESTED_BACK_RETURNS_LOCAL_LIST_WITH_QUERY_NO_WRITE=PASS",
    "DIRTY_BOOK_RAW_WHITESPACE_CONTINUE_RETAINS_DISCARD_LOCAL_NO_WRITE=PASS",
    "DIRTY_ENTRY_CONTINUE_RETAINS_DISCARD_PRESERVES_EXPANSION_NO_WRITE=PASS",
    "DIRTY_PASTE_JSON_CONTINUE_RETAINS_DISCARD_NO_IMPORT=PASS",
    "DIRTY_EXPORT_JSON_CONTINUE_RETAINS_DISCARD_NO_WRITE=PASS",
    "QUIET_NATIVE_COMMIT_EXACT_AI_SETTINGS_PARENT_RECORDS_UNCHANGED=PASS",
    "EXACT_SYNTHETIC_WORLD_BOOKS_REMOVED_OFFLINE_NO_REAL_IMPORT_OR_SERVICE=PASS"
]
decoder = runpy.run_path(str(Path(__file__).with_name("decode-predictive-wm-back.py")))
fields = decoder["fields"]
validate_png = runpy.run_path(str(Path(__file__).with_name("compose-qa-verify.py")))["validate_png"]

def read_bounded(path, maximum):
    assert path.is_file() and not path.is_symlink()
    assert 0 < path.stat().st_size <= maximum
    data = path.read_bytes()
    assert 0 < len(data) <= maximum
    return data

def typed(data, kinds, required, label, *, repeat_identical=None):
    result = {}
    repeats = 0
    for number, kind, value in fields(data):
        if number not in kinds or kind != kinds[number]:
            raise ValueError("unexpected typed field: " + label)
        if kind == 2 and not value:
            raise ValueError("empty typed field: " + label)
        if number in result:
            if number != repeat_identical or repeats != 0 or result[number] != value:
                raise ValueError("unexpected or conflicting duplicate typed field: " + label)
            repeats += 1
            continue
        result[number] = value
    if repeat_identical is not None and repeats != 1:
        raise ValueError("missing exact identical repeated field: " + label)
    if not set(required) <= set(result):
        raise ValueError("missing required typed field: " + label)
    return result

def boolean(record, number):
    value = record.get(number, 0)
    assert value in (0, 1), "invalid typed boolean"
    return bool(value)

def identifier(raw):
    item = typed(raw, {1:0, 2:0, 3:2}, (1, 3), "window identifier")
    # IdentifierProto.hash_code is a signed int32 in protobuf; compare
    # the same unsigned 32-bit pattern used by Integer.toHexString.
    h = item[1]
    assert 0 < h <= 0x7fffffff or 0xffffffff80000000 <= h <= 0xffffffffffffffff
    return h & 0xffffffff, item[3].decode("utf-8", "strict")

def wm(data, expected_focus):
    # AOSP android-16.0.0_r3 WindowManagerServiceDumpProto. Complete
    # hierarchy/focus/valid frames required on every phase, even if the
    # optional BackNavigation message was omitted as all-default.
    root = typed(data, {**{i:2 for i in (1,2,3,4,5,12)},
                        **{i:0 for i in (6,7,8,9,10,11)}},
                 (1,2,3,4,11), "WMS")
    assert boolean(root,11) and list(fields(root[1])), "WMS policy/frames invalid"
    for n in (6,10,11): boolean(root,n)
    for n in (7,8,9):
        if n in root: assert root[n]<=0x7fffffff or 0xffffffff80000000<=root[n]<=0xffffffffffffffff
    containers = [(kind,v) for n,kind,v in fields(root[2]) if n==1]
    assert len(containers)==1 and containers[0][0]==2 and list(fields(containers[0][1]))
    window_hash, window_title = identifier(root[3])
    assert root[4].decode("utf-8","strict")==expected_focus and window_title==expected_focus, "WMS child not focused"
    if 5 in root: identifier(root[5])  # validate framing; do not emit raw window name
    if 12 not in root:
        return {"serialized":False, "active":False, "running":False, "type":None, "exact_parent":False}, window_hash
    back = typed(root[12], {1:0,2:0,3:0,4:2,5:0}, (), "WMS BackNavigation")
    t = back.get(2,0)
    assert t<=0x7fffffff or 0xffffffff80000000<=t<=0xffffffffffffffff
    t = t & 0xffffffff
    if t>=0x80000000: t-=0x100000000
    active, running = boolean(back,1), boolean(back,5)
    boolean(back,3)
    # Only native exact AI settings parent or local callback ownership is
    # admissible while active. A stale terminal type is not positive.
    target = back[4].decode("utf-8","strict") if 4 in back else None
    if active or running:
        assert (t==2 and target==PARENT) or (t==4 and target is None), "unexpected active Back target"
    return {"serialized":True, "active":active, "running":running, "type":t,
            "exact_parent":target==PARENT}, window_hash

def ime(data, window_hash):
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
    # Android16 r3 IMMS.dumpDebug calls ImeBindingState.dumpDebug,
    # which writes field 6, then writes the same soft-input mode again.
    # Only these two byte-identical string occurrences are legal here;
    # all other duplicate/conflicting/unknown/wrong-wire fields fail.
    service=typed(entry[3],kinds,(1,4,5,6,16,20),"IMMS service",repeat_identical=6)
    # Exact world-book manifest declares stateHidden|adjustResize; do not
    # accept the old BookSource stateUnspecified|adjustPan mode.
    assert service[6] in (b"STATE_HIDDEN|ADJUST_RESIZE",
                          b"STATE_HIDDEN|ADJUST_RESIZE|IS_FORWARD_NAVIGATION"), "unexpected fixture soft-input mode"
    assert boolean(service,16) and boolean(service,20), "IMMS not ready/interactive"
    # WindowManagerService.getWindowName -> WindowState.getName:
    # exact lowercase Integer.toHexString(identityHashCode) + space +
    # title. Bind current focus AND last target to the actual WMS
    # Identifier hash in the same phase, never an arbitrary prefix.
    expected_name = f"{window_hash:x} {CHILD}".encode("utf-8")
    assert service[4]==expected_name, "IMMS child focus absent"
    assert service[5]==expected_name, "IMMS last target changed"
    if 7 in service: assert list(fields(service[7])), "empty IMMS editor info"
    for i in (10,11,12,13,16,18,19,20,23,24,25,26): boolean(service,i)
    vis=service.get(22,0)
    assert vis in (0,1,2,3), "unknown IME visibility bits"
    return {"elapsed_ns":elapsed,"input_shown":boolean(service,12),
            "window_visible":bool(vis&2),"window_active":bool(vis&1)}

def verify_instrumentation(path, method):
    raw=read_bounded(path,4*1024*1024)
    cls,method=method.split("#")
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


def table(path, columns, labels, strings):
    lines=read_bounded(path,8192).decode("utf-8","strict").splitlines()
    assert len(lines)==len(labels)+1 and tuple(lines[0].split("\t"))==columns
    result={}
    for line,label in zip(lines[1:],labels):
        vals=line.split("\t")
        assert len(vals)==len(columns) and vals[0]==label
        row={}
        for key,val in zip(columns,vals):
            if key in strings: row[key]=val
            else:
                assert re.fullmatch(r"0|[1-9][0-9]{0,15}",val)
                row[key]=int(val)
        result[label]=row
    return result

def verify(directory,instrumentation):
    runner=verify_instrumentation(instrumentation,METHOD)
    assert directory.is_dir() and not directory.is_symlink()
    pics=WM_PHASES+PNG_ONLY
    inventory={"states.tsv","metrics.txt","gestures.tsv"}|{p+".png" for p in pics}|{p+"-window.pb" for p in WM_PHASES}|{p+"-ime.pb" for p in IME}
    assert len(pics)==27 and len(WM_PHASES)==10 and len(IME)==3
    assert len(inventory)==43 and {p.name for p in directory.iterdir()}==inventory
    assert read_bounded(directory/"metrics.txt",4096).decode("utf-8","strict").splitlines()==METRICS
    rows=table(directory/"states.tsv",STATE_COLUMNS,STATE_PHASES,{"phase","valueKind"})
    gestures=table(directory/"gestures.tsv",GESTURE_COLUMNS,GESTURES,{"gesture"})
    assert len(rows)==24 and len(gestures)==20
    assert all(a["uptimeMs"]<b["uptimeMs"] for a,b in zip(rows.values(),list(rows.values())[1:]))
    dims={(g["width"],g["height"]) for g in gestures.values()}
    assert len(dims)==1
    width,height=next(iter(dims))
    assert 0<width<height<=16384
    for phase,r in rows.items():
        held=phase.endswith("-held") or phase.endswith("-reversed")
        quiet=phase in NATIVE or phase=="root-query-cleared"
        expected_kind=("EMPTY" if quiet else "SPACE" if phase in IME else
                       "DIRTY" if phase.endswith(("-ime-hidden","-retained")) else "FILTER")
        assert r["uptimeMs"]>0 and r["valueKind"]==expected_kind
        assert r["fieldFocus"] in (0,1) and r["imeVisible"] in (0,1) and 0<=r["imeBottom"]<height
        assert r["stableFrames"]==(0 if held else 3)
        assert r["backOwned"]==(0 if quiet else 1), "wrong Back ownership"
        if quiet:
            assert r["fieldFocus"]==r["imeVisible"]==r["imeBottom"]==0
        elif phase=="root-ime-before":
            assert r["fieldFocus"]==r["imeVisible"]==1 and r["imeBottom"]>0
        elif phase=="root-ime-held":
            # While held, IME animation/geometry may already change. Exact
            # terminal behavior is required after the physical UP, not here.
            pass
        else:
            assert r["imeVisible"]==r["imeBottom"]==0
    positive_ime={"root-ime","root-filter-ime"}|{f"{p}-ime" for p in PREFIX}
    for name,g in gestures.items():
        assert 0<=g["safeTop"]<g["y"]<g["safeBottom"]<=height-g["imeBottom"] and 0<=g["imeBottom"]<height
        assert g["y"]==g["safeTop"]+(g["safeBottom"]-g["safeTop"])//2
        assert g["x"]==1 and 1<g["leftGesture"]<g["endX"]==width*4//5<width
        assert tuple(g[k] for k in ("down","forwards","reverse","up","cancel"))==(
            (1,10,10,0,1) if name=="quiet-cancel" else (1,10,0,1,0))
        assert (g["imeBottom"]>0)==(name in positive_ime)
        if name=="root-ime": assert g["imeBottom"]==rows["root-ime-before"]["imeBottom"]
    for phase in pics:
        raw=read_bounded(directory/(phase+".png"),24*1024*1024)
        validate_png(directory/(phase+".png"),True)
        assert raw[:8]==b"\x89PNG\r\n\x1a\n" and raw[12:16]==b"IHDR"
        assert struct.unpack(">II",raw[16:24])==(width,height)
    facts={};child_ids=[];state_times=[]
    for phase in WM_PHASES:
        parent=phase=="parent-return"
        w,window_hash=wm(read_bounded(directory/(phase+"-window.pb"),16*1024*1024),PARENT if parent else CHILD)
        if not parent: child_ids.append(window_hash)
        else: assert window_hash not in child_ids
        if phase in ("quiet-cancel-held","quiet-commit-held"):
            assert w["active"] and w["running"] and w["type"]==2 and w["exact_parent"], "native exact AI settings preview not proved"
        elif phase=="quiet-cancel-reversed":
            if w["active"] or w["running"]: assert w["type"]==2 and w["exact_parent"]
        elif phase=="root-ime-held":
            if w["active"] or w["running"]: assert w["type"]==4 and not w["exact_parent"], "IME unexpectedly native cross-activity"
        else:
            assert not w["active"] and not w["running"], "terminal WMS Back still active"
        facts[phase]={"wms":w}
        if phase in IME:
            i=ime(read_bounded(directory/(phase+"-ime.pb"),1024*1024),window_hash)
            if phase=="root-ime-before": assert i["input_shown"] and i["window_visible"]
            if phase=="root-ime-after": assert not i["input_shown"] and not i["window_visible"]
            state_times.append(i["elapsed_ns"])
            facts[phase]["imms"]=i
    assert len(set(child_ids))==1, "not the same actual world-book child across snapshots"
    assert all(a<b for a,b in zip(state_times,state_times[1:]))
    hashes={}
    for name in sorted(inventory):
        with (directory/name).open("rb") as stream: hashes[name]=hashlib.file_digest(stream,"sha256").hexdigest()
    return {"scope":SCOPE,"status":"SCOPED_CURRENT_DEVICE_GATE_PASS","method":METHOD,"exact_test_count":1,
            "actual_stage_receipt":METRICS,"typed_stage_states":rows,"physical_gestures":gestures,
            "typed_system_facts":facts,"evidence_sha256":hashes,"instrumentation_sha256":runner,
            "native_exact_ai_settings_predecessor":"PASS",
            "root_ime_then_exact_raw_search_local":"PASS","add_modal_physical_cancel_no_import":"PASS",
            "nested_clean_and_four_dirty_continue_discard_no_writes":"PASS",
            "exact_synthetic_records_unchanged_then_removed":"PASS",
            "nested_modal_native_animation_attribution":"NOT_EVALUATED",
            "actual_pending_import_nonce_cas_rotation":"NOT_EVALUATED","real_import_acceptance":"NOT_EVALUATED",
            "whole_display_visual_review":"REQUIRED","real_provider_acceptance":"NOT_EVALUATED",
            "physical_phone_acceptance":"NOT_EVALUATED","full_acceptance":"NOT_EVALUATED","release_eligible":False}

if not __debug__: sys.exit("optimized Python is not a valid acceptance verifier")

if __name__=="__main__":
    if len(sys.argv)!=3: sys.exit("usage: verify-world-book-a12-device.py EVIDENCE_DIR RUNNER_RECEIPT")
    try: print(json.dumps(verify(Path(sys.argv[1]),Path(sys.argv[2])),indent=2,sort_keys=True))
    except (AssertionError,OSError,ValueError,struct.error) as exc:
        print("WORLD_BOOK_A12_ACTUAL_NOT_PROVED:",exc,file=sys.stderr); sys.exit(2)
