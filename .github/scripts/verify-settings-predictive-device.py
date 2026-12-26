#!/usr/bin/env python3
"""Independent diagnostic; actual display preview requires visual review.
TYPE_CROSS_ACTIVITY=2 per AOSP BackNavigationInfo (Android 16).
Never infer physical proof from a direct dispatcher callback or a screenshot alone.
"""
import json
import runpy
import struct
import sys
from pathlib import Path

decode = runpy.run_path(str(Path(__file__).with_name("decode-predictive-wm-back.py")))["decode"]
NAMES = ("child-before","child-held","child-cancelled","child-commit-held","overview-return",
         "overview-held","overview-cancelled","overview-commit-held","main-return")
HELD = {"child-held":"ConfigActivity","child-commit-held":"ConfigActivity",
        "overview-held":"MainActivity","overview-commit-held":"MainActivity"}

def verify(path):
    p=Path(path)
    expected={name+ext for name in NAMES for ext in (".png","-window.pb")}|{"metrics.txt"}
    assert {f.name for f in p.iterdir() if f.is_file()} == expected, "missing or unexpected actual settings evidence"
    log=(p/"metrics.txt").read_text()
    assert "source=GLOBAL_TOUCHSCREEN" in log and "ACTUAL_SETTINGS_CROSS_ACTIVITY_CANCEL_AND_COMMIT=PASS" in log
    geometry=set()
    data={}
    for name in NAMES:
        raw=(p/(name+".png")).read_bytes()
        assert raw[:8]==b"\x89PNG\r\n\x1a\n" and raw[12:16]==b"IHDR", f"bad actual display PNG {name}"
        w,h=struct.unpack(">II",raw[16:24])
        assert w>0 and h>w
        geometry.add((w,h))
        data[name]=decode((p/(name+"-window.pb")).read_bytes())
    assert len(geometry)==1,"inconsistent whole-display geometry"
    failures=[]
    for name,activity in HELD.items():
        v=data[name]
        if not (v.get("animation_in_progress") is True and v.get("animation_running") is True
            and v.get("last_back_type")==2 and activity in v.get("main_open_activity","")):
            failures.append(name)
    for name in set(NAMES)-HELD.keys():
        if data[name].get("animation_in_progress",False):
            failures.append(name+":not_idle")
    print(json.dumps({"os_server_cross_activity_gate":"PASS" if not failures else "NOT_PROVED",
                      "whole_display_previous_page_visual_review":"REQUIRED","failed":failures,
                      "decoded":data},indent=2))
    return not failures

if __name__=="__main__":
    if len(sys.argv)!=2: sys.exit("usage: verify-settings-predictive-device.py EVIDENCE_DIR")
    try: sys.exit(0 if verify(sys.argv[1]) else 2)
    except (AssertionError, OSError, ValueError, struct.error) as exc:
        print("SETTINGS_SYSTEM_PREVIEW_NOT_PROVED:",exc,file=sys.stderr)
        sys.exit(2)
