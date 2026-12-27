#!/usr/bin/env python3
"""Independent actual OS edge Search/Explore proof (not optical acceptance).
The WM server exposes the opening Activity, not the closing Activity; actual
Activity identity/terminal receipts bind the closing root. PNGs require review.
"""
import json
import re
import runpy
import struct
import sys
from pathlib import Path

wm_decoder = runpy.run_path(str(Path(__file__).with_name("decode-predictive-wm-back.py")))
decode = wm_decoder["decode"]
decode_initial_idle = wm_decoder["decode_initial_idle"]
validate_png = runpy.run_path(str(Path(__file__).with_name("compose-qa-verify.py")))["validate_png"]
PKG="io.legado.app.tts.test"
ROUTES={
    "search":("SearchActivity","MainActivity","io.legado.app.ui.main.MainActivity"),
    "explore":("ExploreShowActivity","MainActivity","io.legado.app.ui.main.MainActivity")
}
STAGES=("before","held","reversed","cancelled","commit-held","return")
NAMES=tuple(prefix+"-"+stage for prefix in ROUTES for stage in STAGES)
PNG_ONLY=tuple(prefix+"-parent-before" for prefix in ROUTES)
HELD={prefix+"-"+stage:pkg_class for prefix,(_,_,pkg_class) in ROUTES.items() for stage in ("held","reversed","commit-held")}

RULE_METHOD="io.legado.app.ui.book.search.SearchExploreBackDeviceTest#actualSearchExploreLoadingAndPhysicalBack"

def verify_instrumentation(path):
    cls,method=RULE_METHOD.split("#")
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

def verify(path):
    p=Path(path)
    expected={name+ext for name in NAMES for ext in (".png","-window.pb")}|{"metrics.txt"}|{name+".png" for name in PNG_ONLY}
    assert {f.name for f in p.iterdir()}==expected,"missing or unexpected Search/Explore evidence"
    log=(p/"metrics.txt").read_text().splitlines()
    expected_log=[
        "sdk=36 navigation_mode=2 source=GLOBAL_TOUCHSCREEN",
        "SEARCH_ACTUAL_FOCUS_IME_BACK_QUERY_AND_DELAYED_NONEMPTY_RESULTS=PASS",
        "SEARCH_EXPLORE_PHYSICAL=SearchActivity PREDECESSOR=MainActivity REVERSE_MOVE=PASS CANCEL_SAME_INSTANCE=PASS TERMINAL_RETURN=PASS",
        "EXPLORE_ACTUAL_PAGE_ONE_PICKER_CANCEL_CONFIRM_DELAYED_PAGE_TWO=PASS",
        "SEARCH_EXPLORE_PHYSICAL=ExploreShowActivity PREDECESSOR=MainActivity REVERSE_MOVE=PASS CANCEL_SAME_INSTANCE=PASS TERMINAL_RETURN=PASS",
        "SEARCH_EXPLORE_PHYSICAL_REPRESENTATIVES=2/2",
        "LOOPBACK_EXACT_THREE_REQUESTS_NO_EXTERNAL_ROUTE=PASS",
        "SEARCH_EXPLORE_OFFLINE_SCOPED_CLEANUP=PASS"
    ]
    assert log==expected_log,"wrong/missing/duplicate actual Search/Explore receipts"
    geometry=set();data={}
    for name in NAMES+PNG_ONLY:
        image=p/(name+".png")
        validate_png(image,True)
        raw=image.read_bytes()
        assert len(raw)>1000 and raw[:8]==b"\x89PNG\r\n\x1a\n" and raw[12:16]==b"IHDR",f"bad actual display PNG {name}"
        w,h=struct.unpack(">II",raw[16:24])
        assert w>0 and h>w
        geometry.add((w,h))
        if name in NAMES:
            dump=(p/(name+"-window.pb")).read_bytes()
            if name=="search-before":
                data[name]=decode_initial_idle(dump,PKG+"/io.legado.app.ui.book.search.SearchActivity")
            else:
                data[name]=decode(dump)
    assert len(geometry)==1,"inconsistent Search/Explore screenshot geometry"
    failures=[]
    for name,opening in HELD.items():
        d=data[name]
        if not (d.get("animation_in_progress") is True and d.get("animation_running") is True
                and d.get("last_back_type")==2 and d.get("main_open_activity")==PKG+"/"+opening):
            failures.append(name)
    for name in set(NAMES)-HELD.keys():
        if data[name].get("animation_in_progress",False) or data[name].get("animation_running",False):
            failures.append(name+":not_idle")
    print(json.dumps({"os_server_search_explore_cross_activity_gate":"PASS" if not failures else "NOT_PROVED",
                      "whole_display_previous_page_visual_review":"REQUIRED",
                      "physical_representatives":[r[:2] for r in ROUTES.values()],
                      "same_MainActivity_predecessor":"PASS","fixture_cleanup":"PASS",
                      "failed":failures,"decoded":data},indent=2))
    return not failures

if __name__=="__main__":
    if len(sys.argv)!=3:sys.exit("usage: verify-search-explore-predictive-device.py EVIDENCE_DIR INSTRUMENTATION_LOG")
    try:
        verify_instrumentation(sys.argv[2])
        sys.exit(0 if verify(sys.argv[1]) else 2)
    except (AssertionError,OSError,ValueError,struct.error) as exc:
        print("SEARCH_EXPLORE_SYSTEM_PREVIEW_NOT_PROVED:",exc,file=sys.stderr)
        sys.exit(2)
