#!/usr/bin/env python3
"""Scoped synthetic API36 usage history Back receipt, not release/phone acceptance.
Native WM proof only for quiet history; modal is exact focused-window fixture
assertion and physical input/visible cancellation, NOT native WM attribution.
"""
import hashlib
import json
import re
import runpy
import struct
import sys
from pathlib import Path

PKG="io.legado.app.tts.test/"
CHILD=PKG+"io.legado.app.ui.book.read.config.AiReadAloudUsageRecordActivity"
PARENT=PKG+"io.legado.app.ui.book.read.config.AudioResourceManagementActivity"
METHOD="io.legado.app.ui.book.read.config.UsageHistoryBackDeviceTest#actualUsageHistoryNativeBackAndDialogOwnership"
SCOPE="usage-history-a11"
WM_PHASES=("quiet-before","quiet-cancel-held","quiet-cancel-reversed","quiet-after-cancel",
           "quiet-before-commit","quiet-commit-held","parent-return")
PNG_ONLY=("parent-before","selection-before","delete-confirm","delete-confirm-held",
          "delete-confirm-cancelled","delete-confirm-positive")
STATE_PHASES=("quiet-before","quiet-cancel-held","quiet-cancel-reversed","quiet-after-cancel",
              "selection-before","delete-confirm-cancelled","quiet-before-commit","quiet-commit-held")
GESTURES=("quiet-cancel","modal-cancel","quiet-commit")
STATE_COLUMNS=("phase","uptimeMs","sameChild","windowFocus","rowCount","selectedCount","backOwned",
               "rowAVisible","rowBVisible","summaryVisible","stableFrames")
GESTURE_COLUMNS=("gesture","width","height","safeTop","safeBottom","imeBottom","leftGesture","x","y","endX",
                 "down","forwards","reverse","up","cancel")
METRICS=[
    "sdk=36 scope=USAGE_HISTORY_NATIVE_BACK parent=ACTUAL_AUDIO_RESOURCE_ROLE source=GLOBAL_TOUCHSCREEN",
    "QUIET_NATIVE_CANCEL_EXACT_CHILD_AND_BOTH_ROWS_UNCHANGED=PASS",
    "PHYSICAL_BACK_DISMISSES_EXACT_DELETE_CONFIRM_ONLY_AND_PRESERVES_SELECTION_AND_BOTH_ROWS=PASS",
    "EXPLICIT_SELECTED_DELETE_REMOVES_ONLY_ONE_SYNTHETIC_ROW_OTHER_EXACT=PASS",
    "QUIET_NATIVE_COMMIT_EXACT_ROLE_PARENT_AND_OTHER_ROW_UNCHANGED=PASS",
    "EXACT_SYNTHETIC_LEDGER_REMOVED_OFFLINE_NO_ACTIVE_SERVICE=PASS",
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

def typed(data, kinds, required, label):
    result = {}
    for number, kind, value in fields(data):
        if number not in kinds or kind != kinds[number]:
            raise ValueError("unexpected typed field: " + label)
        if kind == 2 and not value:
            raise ValueError("empty typed field: " + label)
        if number in result:
            raise ValueError("duplicate typed field: " + label)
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
    assert root[4].decode("utf-8","strict")==expected_focus and window_title==expected_focus, "WMS exact Activity not focused"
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
    # Only native exact AudioResourceManagement predecessor is
    # admissible while active. A stale terminal type is not positive.
    target = back[4].decode("utf-8","strict") if 4 in back else None
    if active or running:
        assert t==2 and target==PARENT, "unexpected active native Back target"
    return {"serialized":True, "active":active, "running":running, "type":t,
            "exact_parent":target==PARENT}, window_hash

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


def verify_states(path):
    rows=table(path,STATE_COLUMNS,STATE_PHASES,{"phase"})
    expected=((2,0,3),(2,0,0),(2,0,0),(2,0,3),(2,1,3),(2,1,3),(1,0,3),(1,0,0))
    assert all(a["uptimeMs"]<b["uptimeMs"] for a,b in zip(rows.values(),list(rows.values())[1:]))
    for phase,exp in zip(STATE_PHASES,expected):
        r=rows[phase]
        assert r["uptimeMs"]>0
        assert r["sameChild"]==r["windowFocus"]==r["summaryVisible"]==r["rowBVisible"]==1
        assert r["backOwned"]==0, "not quiet actual history root"
        assert tuple(r[k] for k in ("rowCount","selectedCount","stableFrames"))==exp
        assert r["rowAVisible"]==(1 if exp[0]==2 else 0)
    return rows

def verify_gestures(path):
    gestures=table(path,GESTURE_COLUMNS,GESTURES,{"gesture"})
    dims={(g["width"],g["height"]) for g in gestures.values()}
    assert len(dims)==1
    width,height=next(iter(dims))
    assert 0<width<height<=16384
    for label,g in gestures.items():
        assert g["imeBottom"]==0 and 0<=g["safeTop"]<g["y"]<g["safeBottom"]<=height
        assert g["y"]==g["safeTop"]+(g["safeBottom"]-g["safeTop"])//2
        assert g["x"]==1 and 1<g["leftGesture"]<g["endX"]==width*4//5<width
        assert tuple(g[k] for k in ("down","forwards","reverse","up","cancel"))==(
            (1,10,10,0,1) if label=="quiet-cancel" else (1,10,0,1,0))
    return gestures,width,height

def verify(directory,instrumentation):
    runner=verify_instrumentation(instrumentation)
    assert directory.is_dir() and not directory.is_symlink()
    pics=WM_PHASES+PNG_ONLY
    inventory={"states.tsv","metrics.txt","gestures.tsv"}|{p+".png" for p in pics}|{p+"-window.pb" for p in WM_PHASES}
    assert len(inventory)==23 and {p.name for p in directory.iterdir()}==inventory
    assert read_bounded(directory/"metrics.txt",4096).decode("utf-8","strict").splitlines()==METRICS
    rows=verify_states(directory/"states.tsv")
    gestures,width,height=verify_gestures(directory/"gestures.tsv")
    for phase in pics:
        raw=read_bounded(directory/(phase+".png"),24*1024*1024)
        validate_png(directory/(phase+".png"),True)
        assert raw[:8]==b"\x89PNG\r\n\x1a\n" and raw[12:16]==b"IHDR"
        assert struct.unpack(">II",raw[16:24])==(width,height)
    facts={};child_ids=[]
    for phase in WM_PHASES:
        parent=phase=="parent-return"
        w,window_hash=wm(read_bounded(directory/(phase+"-window.pb"),16*1024*1024),PARENT if parent else CHILD)
        if not parent: child_ids.append(window_hash)
        else: assert window_hash not in child_ids
        if phase in ("quiet-cancel-held","quiet-commit-held"):
            assert w["active"] and w["running"] and w["type"]==2 and w["exact_parent"], "native exact ROLE predecessor preview not proved"
        elif phase=="quiet-cancel-reversed":
            # Reversal may already cancel; while still active it must remain
            # the exact in-task native predecessor, never a different target.
            if w["active"] or w["running"]: assert w["type"]==2 and w["exact_parent"]
        else:
            assert not w["active"] and not w["running"], "terminal WMS Back still active"
        facts[phase]={"wms":w}
    assert len(set(child_ids))==1, "not the same actual history child across native snapshots"
    hashes={}
    for name in sorted(inventory):
        with (directory/name).open("rb") as stream: hashes[name]=hashlib.file_digest(stream,"sha256").hexdigest()
    return {"scope":SCOPE,"status":"SCOPED_CURRENT_DEVICE_GATE_PASS","method":METHOD,"exact_test_count":1,
            "actual_stage_receipt":METRICS,"typed_stage_states":rows,"physical_gestures":gestures,
            "typed_system_facts":facts,"evidence_sha256":hashes,"instrumentation_sha256":runner,
            "native_exact_audio_resource_role_predecessor":"PASS",
            "modal_exact_owner_physical_cancel_preserves_selection_rows":"PASS",
            "modal_native_animation_attribution":"NOT_EVALUATED",
            "explicit_single_synthetic_delete_other_unchanged":"PASS",
            "pending_delete_busy_window_race":"NOT_EVALUATED",
            "whole_display_visual_review":"REQUIRED","real_provider_acceptance":"NOT_EVALUATED",
            "physical_phone_acceptance":"NOT_EVALUATED","full_acceptance":"NOT_EVALUATED",
            "release_eligible":False}

if not __debug__: sys.exit("optimized Python is not a valid acceptance verifier")

if __name__=="__main__":
    if len(sys.argv)!=3: sys.exit("usage: verify-usage-history-a11-device.py EVIDENCE_DIR RUNNER_RECEIPT")
    try: print(json.dumps(verify(Path(sys.argv[1]),Path(sys.argv[2])),indent=2,sort_keys=True))
    except (AssertionError,OSError,ValueError,struct.error) as exc:
        print("USAGE_HISTORY_A11_ACTUAL_NOT_PROVED:",exc,file=sys.stderr); sys.exit(2)
