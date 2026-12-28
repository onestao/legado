#!/usr/bin/env python3
"""Fail-closed scoped outer role-edit synthetic API36 device receipt.
No real provider, full release, or physical-phone acceptance implied.
Whole-display evidence needs a separate human review.
"""
import hashlib
import json
import re
import runpy
import struct
import sys
from pathlib import Path


PKG="io.legado.app.tts.test/"
CHILD=PKG+"io.legado.app.ui.book.character.BookCharacterEditActivity"
PARENT=PKG+"io.legado.app.ui.book.character.BookCharacterCardActivity"
CLASS="io.legado.app.ui.book.character.CharacterEditBackDeviceTest#"
CLEAN="outer-role-edit-clean"
DRAFT="outer-role-edit-draft"
METHODS={CLEAN:CLASS+"actualOuterEditCleanNativeBackCancelAndCommit",
         DRAFT:CLASS+"actualOuterEditDirtyImeDiscardAndSaveScope"}
CLEAN_PHASES=("clean-before","clean-cancel-held","clean-cancel-reversed","clean-after-cancel","clean-commit-held","clean-parent-return")
DRAFT_PHASES=("dirty-ime-before","dirty-ime-held","dirty-ime-after")
DRAFT_PNG=("dirty-discard-confirm","dirty-cancel-retained","dirty-discard-confirmed",
           "dirty-parent-after-discard","save-draft-before","save-parent-after","wrong-book-error",
           "missing-id-error","wrong-uuid-error","new-role-uuid-error")
STATE_COLUMNS=("phase","uptimeMs","sameChild","windowFocus","fieldFocus","nameKind","imeVisible",
               "imeBottom","backOwned","saveVisible","stableFrames")
GESTURE_COLUMNS=("gesture","width","height","safeTop","safeBottom","imeBottom","leftGesture","x","y","endX",
                 "down","forwards","reverse","up","cancel")
CLEAN_METRICS=["CLEAN_NATIVE_ROOT_PHYSICAL_CANCEL_SAME_CHILD_COMMIT_EXACT_ROLE_CARD=PASS",
               "EXACT_ROLE_AND_OTHER_ROWS_UNCHANGED=PASS"]
DRAFT_METRICS=["FIRST_PHYSICAL_BACK_HIDES_IME_PRESERVES_DIRTY_TEXT_NO_WRITE=PASS",
               "DIRTY_PHYSICAL_BACK_PROMPT_CANCEL_DRAFT_RETAINED_CONFIRM_DISCARD_ZERO_WRITES=PASS",
               "EXPLICIT_SAVE_EXACT_ROW_MANUAL_DEFAULT_AND_OTHER_ROWS_UNCHANGED=PASS",
               "WRONG_BOOK_MISSING_ID_WRONG_UUID_NEW_ROLE_UUID_FAIL_CLOSED_NO_WRITE=PASS"]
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
    # Only native exact role-card parent or local callback ownership is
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
    # Exact editor manifest declares stateHidden|adjustResize; do not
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

def verify(directory,instrumentation,scope):
    assert scope in METHODS
    clean=scope==CLEAN
    runner=verify_instrumentation(instrumentation,METHODS[scope])
    assert directory.is_dir() and not directory.is_symlink()
    phases=CLEAN_PHASES if clean else DRAFT_PHASES
    pics=phases if clean else phases+DRAFT_PNG
    inventory={"states.tsv","metrics.txt","gestures.tsv"}|{p+".png" for p in pics}|{p+"-window.pb" for p in phases}
    if not clean: inventory|={p+"-ime.pb" for p in phases}
    assert len(inventory)==(15 if clean else 22) and {p.name for p in directory.iterdir()}==inventory
    metrics=[f"sdk=36 scope={scope} parent=ACTUAL_ROLE_CARD source=GLOBAL_TOUCHSCREEN"]+(CLEAN_METRICS if clean else DRAFT_METRICS)+["EXACT_SYNTHETIC_FIXTURE_REMOVED_OFFLINE_NO_ACTIVE_SERVICE=PASS"]
    assert read_bounded(directory/"metrics.txt",4096).decode("utf-8","strict").splitlines()==metrics
    state_labels=phases[:-1] if clean else phases+("dirty-cancel-retained","save-draft-before")
    rows=table(directory/"states.tsv",STATE_COLUMNS,state_labels,{"phase","nameKind"})
    gest_labels=("clean-cancel","clean-commit") if clean else ("dirty-ime","dirty-discard","dirty-discard-confirmed","save-ime")
    gestures=table(directory/"gestures.tsv",GESTURE_COLUMNS,gest_labels,{"gesture"})
    assert all(a["uptimeMs"]<b["uptimeMs"] for a,b in zip(rows.values(),list(rows.values())[1:]))
    dims={(g["width"],g["height"]) for g in gestures.values()}
    assert len(dims)==1
    width,height=next(iter(dims))
    assert 0<width<height<=16384
    for phase,r in rows.items():
        held=phase.endswith("-held") or phase.endswith("-reversed")
        assert r["sameChild"]==r["windowFocus"]==r["saveVisible"]==1 and r["uptimeMs"]>0
        assert r["fieldFocus"] in (0,1) and r["imeVisible"] in (0,1) and 0<=r["imeBottom"]<height
        assert r["stableFrames"]==(0 if held else 3)
        assert r["backOwned"]==(0 if clean else 1), "wrong Back owner"
        assert r["nameKind"]==("ORIGINAL" if clean else "SAVED" if phase=="save-draft-before" else "CHANGED")
        if clean or phase in ("dirty-ime-after","dirty-cancel-retained","save-draft-before"):
            assert r["imeVisible"]==r["imeBottom"]==0
        elif phase=="dirty-ime-before":
            assert r["fieldFocus"]==r["imeVisible"]==1 and r["imeBottom"]>0
    bases={"clean-cancel":"clean-before","clean-commit":"clean-after-cancel"} if clean else {
        "dirty-ime":"dirty-ime-before","dirty-discard":"dirty-ime-after","dirty-discard-confirmed":"dirty-cancel-retained"}
    for name,g in gestures.items():
        assert 0<=g["safeTop"]<g["y"]<g["safeBottom"]<=height-g["imeBottom"] and 0<=g["imeBottom"]<height
        assert g["y"]==g["safeTop"]+(g["safeBottom"]-g["safeTop"])//2
        assert g["x"]==1 and 1<g["leftGesture"]<g["endX"]==width*4//5<width
        assert tuple(g[k] for k in ("down","forwards","reverse","up","cancel"))==((1,10,10,0,1) if name=="clean-cancel" else (1,10,0,1,0))
        if name in bases: assert g["imeBottom"]==rows[bases[name]]["imeBottom"]
        else: assert name=="save-ime" and g["imeBottom"]>0
    for phase in pics:
        raw=read_bounded(directory/(phase+".png"),24*1024*1024)
        validate_png(directory/(phase+".png"),True)
        assert raw[:8]==b"\x89PNG\r\n\x1a\n" and raw[12:16]==b"IHDR"
        assert struct.unpack(">II",raw[16:24])==(width,height)
    facts={}; window_identities=[]; state_times=[]
    for phase in phases:
        parent=phase=="clean-parent-return"
        w,window_hash=wm(read_bounded(directory/(phase+"-window.pb"),16*1024*1024),PARENT if parent else CHILD)
        if not parent: window_identities.append(window_hash)
        else: assert window_hash not in window_identities
        if clean and phase in ("clean-cancel-held","clean-commit-held"):
            assert w["active"] and w["running"] and w["type"]==2 and w["exact_parent"], "native exact parent preview not proved"
        elif clean and phase=="clean-cancel-reversed":
            # Reversal may already cancel the preview; if still active it
            # remains exact native parent, never a different callback/target.
            if w["active"] or w["running"]: assert w["type"]==2 and w["exact_parent"]
        elif phase!="dirty-ime-held":
            assert not w["active"] and not w["running"], "terminal WMS Back still active"
        elif w["active"] or w["running"]:
            assert w["type"]==4 and not w["exact_parent"], "IME gesture unexpectedly native cross-activity"
        facts[phase]={"wms":w}
        if not clean:
            i=ime(read_bounded(directory/(phase+"-ime.pb"),1024*1024),window_hash)
            if phase=="dirty-ime-before": assert i["input_shown"] and i["window_visible"]
            if phase=="dirty-ime-after": assert not i["input_shown"] and not i["window_visible"]
            state_times.append(i["elapsed_ns"])
            facts[phase]["imms"]=i
    assert len(set(window_identities))==1, "not same exact child window across snapshots"
    assert all(a<b for a,b in zip(state_times,state_times[1:]))
    hashes={}
    for name in sorted(inventory):
        with (directory/name).open("rb") as stream: hashes[name]=hashlib.file_digest(stream,"sha256").hexdigest()
    return {"scope":scope,"status":"SCOPED_CURRENT_DEVICE_GATE_PASS","method":METHODS[scope],
            "exact_test_count":1,"actual_stage_receipt":metrics,"typed_stage_states":rows,"physical_gestures":gestures,
            "typed_system_facts":facts,"evidence_sha256":hashes,"instrumentation_sha256":runner,
            "native_exact_role_card_preview":"PASS" if clean else "NOT_EVALUATED",
            "dirty_ime_discard_save_invalid_scope":"NOT_EVALUATED" if clean else "PASS",
            "whole_display_visual_review":"REQUIRED","role_picker_prior":"NOT_REEVALUATED",
            "real_provider_acceptance":"NOT_EVALUATED","physical_phone_acceptance":"NOT_EVALUATED",
            "full_acceptance":"NOT_EVALUATED","release_eligible":False}

if not __debug__: sys.exit("optimized Python is not a valid acceptance verifier")

if __name__=="__main__":
    if len(sys.argv)!=4: sys.exit("usage: verify-outer-role-edit-back-device.py SCOPE EVIDENCE_DIR RUNNER_RECEIPT")
    try: print(json.dumps(verify(Path(sys.argv[2]),Path(sys.argv[3]),sys.argv[1]),indent=2,sort_keys=True))
    except (AssertionError,OSError,ValueError,struct.error) as exc:
        print("OUTER_ROLE_EDIT_ACTUAL_NOT_PROVED:",exc,file=sys.stderr); sys.exit(2)
