#!/usr/bin/env python3
"""Additive actual hardware diagnostics; independent of the established Phase4 9 methods.
This checks exact receipt and evidence presence/geometry. It is not a claim of
calibrated full optical acceptance, device portability, or production ReaderActivity coverage.
"""
import argparse
from pathlib import Path
import struct
import re

CASES = {
    "reader-capsule": ("io.legado.app.ui.book.read.ReaderFloatingCapsuleOpticsDeviceTest",
        "actualCapsuleStaticOpticsWithReducedMotionAndOff"),
    "rate-global": ("io.legado.app.ui.book.read.PlayerRawOpticsDeviceTest",
        "ttsMaterialLightActualGlobalRateSamplesReaderText"),
    "rate-correction": ("io.legado.app.ui.book.read.PlayerRawOpticsDeviceTest",
        "ttsMiuixDarkActualCorrectionRateSamplesReaderText"),
}
CAPSULE = "reader-floating-capsule/"
RATE = "player-optics/"
RATE_PREFIXES = ("rate-modal-MATERIAL_EXPRESSIVE-player-speed-global",
                 "rate-modal-MIUIX-player-speed-correction")
CAPSULE_IMAGES = tuple(CAPSULE + f"scale-{scale}-{kind}-phase{phase}.png"
    for scale in ("0", "1") for kind in (
      "on", "on-fine", "off", "off-fine", "raw", "raw-fine",
      "configured-tint-no-blur", "configured-tint-no-blur-fine") for phase in (0, 1))
RATE_IMAGES = tuple(RATE + prefix + "-" + kind + ".png"
    for prefix in RATE_PREFIXES for kind in ("unobscured-a","unobscured-b","blur-a",
    "blur-a-idle","blur-b","off-a","off-b","analytical-tint-only-a","analytical-tint-only-b",
    "explicit-opacity-100","explicit-opacity-0-safe","explicit-opacity-99","explicit-opacity-reset-legacy"))
METRICS = (CAPSULE+"metrics.txt", *(RATE+p+"-metrics.txt" for p in RATE_PREFIXES))

def files():
    return CAPSULE_IMAGES + RATE_IMAGES + METRICS

def verify_diagnostics(root, verify):
    for name, case in CASES.items():
        verify(f"instrumentation-{name}.txt", {case})
    dimensions=set()
    for name in CAPSULE_IMAGES+RATE_IMAGES:
        payload=(root/"pixelcopy"/name).read_bytes()
        assert len(payload)>1000 and payload.startswith(b"\x89PNG\r\n\x1a\n"),name
        assert payload[12:16]==b"IHDR",name
        w,h=struct.unpack(">II",payload[16:24])
        assert w>0 and h>0,name
        dimensions.add((w,h))
    assert len(dimensions)==1,"Expected same physical emulator viewport across diagnostics"
    capsule=(root/"pixelcopy"/METRICS[0]).read_text()
    for scale in ("0","1"):
        for phrase in ("source=", "glyphEdgeEnergy ", "broad raw=", "fine raw=", "normalized actual broad="):
            assert f"scale={scale} {phrase}" in capsule,(scale,phrase)
    for path in METRICS[1:]:
        text=(root/"pixelcopy"/path).read_text()
        for metric in ("ROI=", "refBroad=", "actualBroad=", "corr=", "broadTransfer=", "fineTransfer=", "idleNoise=", "offNoise=", "capture="):
            assert metric in text,(path,metric)
        assert not re.search(r"(?:^|[= ])(?:NaN|Infinity)(?:$|[ ,;])",text,re.M),path
    print("PASS exact three reader glass hardware diagnostic methods, captured reference/control/actual frames; full user-scene acceptance remains separate")

if __name__ == "__main__":
    p=argparse.ArgumentParser();p.add_argument("action",choices=("files","filters"));a=p.parse_args()
    if a.action=="files":print("\n".join(files()))
    else:print("\n".join(f"{name}:{cls}#{method}" for name,(cls,method) in CASES.items()))
