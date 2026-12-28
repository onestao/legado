#!/usr/bin/env python3
"""Exact BookSource A10 scoped real Android Back evidence; not full/physical acceptance."""
import json
import re
import runpy
import struct
import sys
from pathlib import Path

base=Path(__file__).parent
decoder=runpy.run_path(str(base/"decode-predictive-wm-back.py"))
decode=decoder["decode"]
decode_initial_idle=decoder["decode_initial_idle"]
fields=decoder["fields"]
validate_png=runpy.run_path(str(base/"compose-qa-verify.py"))["validate_png"]
PKG="io.legado.app.tts.test/"
CHILD=PKG+"io.legado.app.ui.book.source.manage.BookSourceActivity"
PARENT=PKG+"io.legado.app.ui.main.MainActivity"
DIAGNOSTIC_METHOD="io.legado.app.ui.main.MainChromeInteractiveDeviceTest#actualBookSourceDynamicPredictiveBack"
PNG_NAMES=["a10-parent","a10-menu-open","a10-menu-dismissed","a10-query-before","a10-query-held","a10-query-cancelled","a10-query-commit-held","a10-query-cleared","a10-root-before","a10-root-reversed","a10-root-held","a10-root-cancelled","a10-root-commit-held","a10-root-return","a10-ime-before","a10-ime-held","a10-ime-hidden-query-retained","a10-whitespace-query-cleared"]
WM_NAMES=["a10-parent","a10-query-before","a10-query-held","a10-root-before","a10-root-reversed","a10-root-held","a10-root-cancelled","a10-root-commit-held","a10-root-return"]
ROOT_ACTIVE={"a10-root-held","a10-root-reversed","a10-root-commit-held"}
ROOT_IDLE={"a10-root-cancelled","a10-root-return"}
METRICS=[
    "sdk=36 navigation_mode=2 source=GLOBAL_TOUCHSCREEN",
    "A10_QUERY_CANCEL_AND_CLEAR=PASS SAME_CHILD=PASS",
    "A10_QUIET_PHYSICAL_ROOT_CANCEL=PASS EXACT_PARENT_COMMIT=PASS",
    "A10_IME_BACK_RETAINS_WHITESPACE=PASS A10_NEXT_BACK_CLEARS_WHITESPACE=PASS SAME_CHILD=PASS",
    "A10_FIXTURE_STATE_RESTORED=PASS A10_MODAL_OWNER=PASS",
    "WM_TYPE_AND_WHOLE_DISPLAY_HELD_REVIEW=REQUIRED",
]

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




def idle(value):
    return not value.get("animation_in_progress",False) and not value.get("animation_running",False)

def guarded_query(raw):
    # A guarded search's app callback need not create a WMS server animation.
    # Absence of field 12 is *negative* evidence only, accepted here with the
    # existing strict Android 16 complete envelope/exact-child focus check.
    # This branch is NEVER used to pass a positive root-held proof.
    if not any(number==12 for number,_,_ in fields(raw)):
        value=decode_initial_idle(raw,CHILD)
        assert value.get("back_navigation_serialized") is False
        return value
    return decode(raw)

def verify(path,instrumentation):
    verify_instrumentation(instrumentation)
    p=Path(path)
    expected={name+".png" for name in PNG_NAMES}|{name+"-window.pb" for name in WM_NAMES}|{"metrics.txt"}
    assert {f.name for f in p.iterdir()}==expected and all(f.is_file() and not f.is_symlink() for f in p.iterdir()),"A10 exact evidence inventory"
    assert (p/"metrics.txt").read_text().splitlines()==METRICS,"A10 exact scenario completion"
    geometry=set()
    for name in PNG_NAMES:
        image=p/(name+".png")
        validate_png(image,True)
        raw=image.read_bytes()
        assert raw[:8]==b"\x89PNG\r\n\x1a\n" and raw[12:16]==b"IHDR"
        w,h=struct.unpack(">II",raw[16:24]);assert w>0 and h>w
        geometry.add((w,h))
    assert len(geometry)==1
    data={};failures=[]
    for name in WM_NAMES:
        raw=(p/(name+"-window.pb")).read_bytes()
        if name=="a10-query-held":v=guarded_query(raw)
        elif name=="a10-parent":v=decode_initial_idle(raw,PARENT)
        elif name in {"a10-query-before","a10-root-before"}:v=decode_initial_idle(raw,CHILD)
        else:v=decode(raw)
        data[name]=v
        if name in ROOT_ACTIVE:
            if not (v.get("animation_in_progress") is True and v.get("animation_running") is True
                    and v.get("last_back_type")==2 and v.get("main_open_activity")==PARENT):
                failures.append(name+":wrong_active_or_parent")
        elif name=="a10-query-held":
            if not idle(v) and not (v.get("last_back_type")==4 and not v.get("animation_running",False)
                                    and not v.get("main_open_activity")):
                failures.append(name+":unexpected_cross_activity")
        elif not idle(v):
            failures.append(name+":not_idle")
    result={"os_server_cross_activity_gate":"PASS" if not failures else "NOT_PROVED",
        "whole_display_previous_page_visual_review":"REQUIRED","scope":"ONE_A10_BOOK_SOURCE_DYNAMIC_ROUTE_ONLY",
        "real_global_back_gesture":True,"same_child_query_cancel_clear":"PASS",
        "ime_back_then_exact_whitespace_clear":"PASS","modal_back_only":"PASS",
        "query_held_native_cross_activity_not_observed":"PASS" if not any(x.startswith("a10-query-held:") for x in failures) else "NOT_PROVED",
        "focused_empty_quiet_native_root":"NOT_EVALUATED",
        "full_predictive_back_acceptance":"NOT_EVALUATED","physical_phone_acceptance":"NOT_EVALUATED",
        "failed":failures,"decoded":data}
    print(json.dumps(result,indent=2))
    return not failures

if __name__=="__main__":
    if len(sys.argv)!=3:sys.exit("usage: verify-predictive-book-source-a10-device.py EVIDENCE_DIR INSTRUMENTATION_RECEIPT")
    try:sys.exit(0 if verify(sys.argv[1],sys.argv[2]) else 2)
    except (AssertionError,OSError,ValueError,struct.error) as exc:
        print("A10_SYSTEM_PREVIEW_NOT_PROVED:",exc,file=sys.stderr);sys.exit(2)
