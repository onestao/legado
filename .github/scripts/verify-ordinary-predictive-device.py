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

wm_decoder = runpy.run_path(str(Path(__file__).with_name("decode-predictive-wm-back.py")))
decode = wm_decoder["decode"]
decode_initial_idle = wm_decoder["decode_initial_idle"]
validate_png = runpy.run_path(str(Path(__file__).with_name("compose-qa-verify.py")))["validate_png"]
PKG="io.legado.app.tts.test"
NAMES = ("settings-child-before","settings-child-held","settings-child-cancelled",
         "settings-child-commit-held","settings-parent-return","settings-parent-held",
         "list-before","list-held","list-cancelled","list-commit-held","main-return",
         *tuple(prefix+"-"+stage for prefix in ("a2-dict","a2-bubble","a3-share")
                for stage in ("before","held","cancelled","commit-held","return")))
HELD = {"settings-child-held":"ConfigActivity","settings-child-commit-held":"ConfigActivity",
        "settings-parent-held":"MainActivity","list-held":"MainActivity","list-commit-held":"MainActivity",
        "a2-dict-held":"MainActivity","a2-dict-commit-held":"MainActivity",
        "a2-bubble-held":"ConfigActivity","a2-bubble-commit-held":"ConfigActivity",
        "a3-share-held":"ConfigActivity","a3-share-commit-held":"ConfigActivity"}
PNG_ONLY=("settings-parent-before","main-before-list","a2-dict-parent-before","a2-bubble-parent-before","a3-share-parent-before")
A2_PHYSICAL={"DictRuleActivity","BubbleManageActivity"}
A2_ORDINARY={"BookshelfTagManageActivity","RuleSubActivity","AutoTaskActivity","TxtTocRuleActivity",
             "CoverCollectionManageActivity","EpubLoadingTemplateManageActivity"}

A3_PHYSICAL={"ShareNoteTemplateManageActivity"}
A3_ORDINARY={"AdvancedTitleManageActivity","AdvancedTipManageActivity","EpubLoadingTemplatePreviewActivity"}

def verify(path):
    p=Path(path)
    expected={name+ext for name in NAMES for ext in (".png","-window.pb")}|{"metrics.txt"}|{name+".png" for name in PNG_ONLY}
    assert {f.name for f in p.iterdir() if f.is_file()} == expected, "missing or unexpected actual ordinary Activity evidence"
    log=(p/"metrics.txt").read_text()
    assert "source=GLOBAL_TOUCHSCREEN" in log and "ACTUAL_ORDINARY_ACTIVITY_CROSS_ACTIVITY_CANCEL_AND_COMMIT=PASS" in log
    # Fail closed on missing/duplicate A2 route receipts. Physical evidence is
    # separately decoded below; no receipt claims held pixels for other roots.
    a2=[line for line in log.splitlines() if line.startswith("A2_RUNTIME_QUIET=")]
    expected_a2={f"A2_RUNTIME_QUIET={name} TERMINAL_RETURN=PASS" for name in A2_ORDINARY}|{
        f"A2_RUNTIME_QUIET={name} TERMINAL_RETURN=PASS PHYSICAL_CANCEL_COMMIT=PASS" for name in A2_PHYSICAL}
    assert len(a2)==8 and set(a2)==expected_a2,"missing/duplicate A2 quiet/return receipt"
    assert "A2_ACTUAL_ROOTS_RUNTIME_QUIET_AND_TERMINAL=8/8 PHYSICAL_REPRESENTATIVES=2/2" in log
    a3=[line for line in log.splitlines() if line.startswith("A3_RUNTIME_QUIET=")]
    expected_a3={f"A3_RUNTIME_QUIET={name} TERMINAL_RETURN=PASS" for name in A3_ORDINARY}|{
        f"A3_RUNTIME_QUIET={name} TERMINAL_RETURN=PASS PHYSICAL_CANCEL_COMMIT=PASS" for name in A3_PHYSICAL}
    assert len(a3)==4 and set(a3)==expected_a3,"missing/duplicate A3 quiet/return receipt"
    assert "A3_ACTUAL_ROOTS_RUNTIME_QUIET_AND_TERMINAL=4/4 PHYSICAL_REPRESENTATIVES=1/1" in log
    geometry=set()
    data={}
    for name in NAMES+PNG_ONLY:
        image=p/(name+".png")
        validate_png(image,True)
        raw=image.read_bytes()
        assert raw[:8]==b"\x89PNG\r\n\x1a\n" and raw[12:16]==b"IHDR", f"bad actual display PNG {name}"
        w,h=struct.unpack(">II",raw[16:24])
        assert w>0 and h>w
        geometry.add((w,h))
        if name in NAMES:
            dump=(p/(name+"-window.pb")).read_bytes()
            if name=="settings-child-before":
                data[name]=decode_initial_idle(dump,"io.legado.app.tts.test/io.legado.app.ui.config.NavigationBarManageActivity")
            else:
                data[name]=decode(dump)
    assert len(geometry)==1,"inconsistent whole-display geometry"
    failures=[]
    for name,activity in HELD.items():
        v=data[name]
        if not (v.get("animation_in_progress") is True and v.get("animation_running") is True
            and v.get("last_back_type")==2
            and v.get("main_open_activity")==PKG+"/io.legado.app.ui."
                + {"ConfigActivity":"config.ConfigActivity","MainActivity":"main.MainActivity"}[activity]):
            failures.append(name)
    for name in set(NAMES)-HELD.keys():
        if data[name].get("animation_in_progress",False) or data[name].get("animation_running",False):
            failures.append(name+":not_idle")
    print(json.dumps({"os_server_cross_activity_gate":"PASS" if not failures else "NOT_PROVED",
                      "whole_display_previous_page_visual_review":"REQUIRED",
                      "a2_runtime_quiet_ordinary_roots":sorted(A2_ORDINARY),
                      "a2_physical_representatives":sorted(A2_PHYSICAL),
                      "a3_runtime_quiet_ordinary_roots":sorted(A3_ORDINARY),
                      "a3_physical_representatives":sorted(A3_PHYSICAL),"failed":failures,
                      "decoded":data},indent=2))
    return not failures

if __name__=="__main__":
    if len(sys.argv)!=2: sys.exit("usage: verify-ordinary-predictive-device.py EVIDENCE_DIR")
    try: sys.exit(0 if verify(sys.argv[1]) else 2)
    except (AssertionError, OSError, ValueError, struct.error) as exc:
        print("ORDINARY_SYSTEM_PREVIEW_NOT_PROVED:",exc,file=sys.stderr)
        sys.exit(2)
