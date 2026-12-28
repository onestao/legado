#!/usr/bin/env python3
"""Synthetic strict contracts for the player popup diagnostic parser only."""
import copy
import runpy
from pathlib import Path

scope = runpy.run_path(str(Path(__file__).with_name("verify-dock-popup-transition-device.py")))
display, geometry = scope["exact_display_block"],scope["primary_geometry"]

def reject(fn):
    try:
        fn()
    except (AssertionError, TypeError, KeyError):
        return
    raise AssertionError("invalid receipt was accepted")

def signed(v): return v - (1 << 32)

reference = {"themeAccentArgb":signed(0xff884641),"fillArgb":signed(0xff884641),"inkArgb":-1,"rect":[622,2650,818,2846]}
frame = {"tag":"speed-popup-frame","rect":[56,1110,1384,2022]}
plain = {"owner":"DOCK","scrimMatches":0,"scrimAlpha":None,"primaryBlockOccluders":[]}
modal = {"owner":"MODAL","scrimMatches":1,"scrimAlpha":.22,"primaryBlockOccluders":[frame]}
assert display(reference,plain)==reference
d=display(reference,modal)
assert d["fillArgb"]==signed(0xff6a3733) and d["inkArgb"]==signed(0xffc7c7c7)
assert d["themeAccentArgb"]==reference["themeAccentArgb"] and d["rect"]==reference["rect"]
for changes in ({"scrimAlpha":.21},{"owner":"SHEET"},{"scrimMatches":0},{"primaryBlockOccluders":[]},{"primaryBlockOccluders":None}):
    reject(lambda changes=changes: display(reference,{**modal,**changes}))
unknown = {
    "primaryBlock":reference,"rect":[42,2251,1398,3042],"raw":False,
    "primaryBlockOccluders":None,
    "primaryOccluderStates":[{"tag":"player-catalog-viewport","state":"UNMEASURED","count":1,"rect":None},
                              {"tag":"speed-popup-frame","state":"ABSENT","count":0,"rect":None}]
}
# Transient unknown may preserve intrinsic block diagnostics, never final or
# a fabricated empty occlusion proof.
geometry(unknown,False,True)
reject(lambda: geometry(unknown,True,True))
reject(lambda: geometry({**unknown,"primaryBlockOccluders":[]},False,True))
bad=copy.deepcopy(unknown);bad["primaryOccluderStates"][0]["count"]=0
reject(lambda: geometry(bad,False,True))
bad=copy.deepcopy(unknown);bad["primaryBlock"]["fillArgb"]=-1
reject(lambda: geometry(bad,False,True))
print("PASS exact modal composition and fail-closed transient occluder contracts (synthetic only)")
