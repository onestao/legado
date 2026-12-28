#!/usr/bin/env python3
"""A9 scoped real Android Back evidence; no global UI or optical acceptance."""
import json
import runpy
import struct
import sys
from pathlib import Path

base=Path(__file__).parent
decoder=runpy.run_path(str(base/"decode-predictive-wm-back.py"))
decode=decoder["decode"]
decode_initial_idle=decoder["decode_initial_idle"]
validate_png=runpy.run_path(str(base/"compose-qa-verify.py"))["validate_png"]
PKG="io.legado.app.tts.test/"
ROUTES={
    "a9-provider":("io.legado.app.ui.config.AiImageProviderManageActivity","io.legado.app.ui.config.ConfigActivity"),
    "a9-cover":("io.legado.app.ui.config.CoverCollectionDetailActivity","io.legado.app.ui.config.CoverCollectionManageActivity"),
}
STAGES=("before","held","reversed","cancelled","commit-held","return")
ACTIVE={"held","reversed","commit-held"}
NAMES=tuple(prefix+"-"+stage for prefix in ROUTES for stage in STAGES)
PNG_ONLY=tuple(prefix+"-parent-before" for prefix in ROUTES)+("a9-cover-dialog","a9-cover-dialog-cancelled")

def verify(path):
    p=Path(path)
    expected={name+ext for name in NAMES for ext in (".png","-window.pb")}|{"metrics.txt"}|{name+".png" for name in PNG_ONLY}
    assert {f.name for f in p.iterdir()}==expected and all(f.is_file() and not f.is_symlink() for f in p.iterdir()),"A9 exact evidence inventory"
    def metrics(activity):
        return f"A9_PHYSICAL={activity.rsplit('.',1)[-1]} SAME_INSTANCE_CANCEL=PASS EXACT_PARENT_COMMIT=PASS STATE_UNCHANGED=PASS"
    assert (p/"metrics.txt").read_text().splitlines()==[
        "sdk=36 navigation_mode=2 source=GLOBAL_TOUCHSCREEN",metrics(ROUTES["a9-provider"][0]),
        "A9_COVER_DELETE_DIALOG_BACK_ONLY=PASS",metrics(ROUTES["a9-cover"][0]),
        "A9_FIXTURE_STATE_RESTORED=PASS","A9_PHYSICAL_ROUTES=2/2","WM_TYPE_AND_WHOLE_DISPLAY_HELD_REVIEW=REQUIRED"]
    geometry=set()
    for name in NAMES+PNG_ONLY:
        image=p/(name+".png")
        validate_png(image,True)
        raw=image.read_bytes()
        assert raw[:8]==b"\x89PNG\r\n\x1a\n" and raw[12:16]==b"IHDR"
        w,h=struct.unpack(">II",raw[16:24]);assert w>0 and h>w
        geometry.add((w,h))
    assert len(geometry)==1
    data={}; failures=[]
    for prefix,(child,parent) in ROUTES.items():
        for stage in STAGES:
            name=prefix+"-"+stage
            raw=(p/(name+"-window.pb")).read_bytes()
            if name=="a9-provider-before": v=decode_initial_idle(raw,PKG+child)
            else: v=decode(raw)
            data[name]=v
            if stage in ACTIVE:
                if not (v.get("animation_in_progress") is True and v.get("animation_running") is True
                        and v.get("last_back_type")==2 and v.get("main_open_activity")==PKG+parent):
                    failures.append(name+":wrong_active_or_parent")
            elif v.get("animation_in_progress",False) or v.get("animation_running",False):
                failures.append(name+":not_idle")
    print(json.dumps({"os_server_cross_activity_gate":"PASS" if not failures else "NOT_PROVED",
        "whole_display_previous_page_visual_review":"REQUIRED","scope":"TWO_A9_SETTINGS_ROUTES_ONLY",
        "real_global_back_gesture":True,"dialog_cancel_receipt":"PASS",
        "full_predictive_back_acceptance":"NOT_EVALUATED","physical_phone_acceptance":"NOT_EVALUATED",
        "failed":failures,"decoded":data},indent=2))
    return not failures

if __name__=="__main__":
    if len(sys.argv)!=2: sys.exit("usage: verify-predictive-settings-a9-device.py EVIDENCE_DIR")
    try: sys.exit(0 if verify(sys.argv[1]) else 2)
    except (AssertionError,OSError,ValueError,struct.error) as exc:
        print("A9_SYSTEM_PREVIEW_NOT_PROVED:",exc,file=sys.stderr);sys.exit(2)
