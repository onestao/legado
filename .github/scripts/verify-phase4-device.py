"""Phase4 exact device evidence only; no simulator rendering or test execution."""
import math
import json
import struct
import re
import runpy
import sys
from pathlib import Path

METHODS = {
    "g1-compose": ("io.legado.app.ui.widget.compose.ComposeRawSubregionDeviceTest",
                   "composeRawReaderSharesCaptureAndRealColorFringe"),
    "g1-main": ("io.legado.app.ui.main.MainChromeInteractiveDeviceTest",
                "productionMainChromeUsesRealCacheAndSingleRoute"),
    "player-tts": ("io.legado.app.ui.book.read.PlayerRawOpticsDeviceTest",
                   "ttsMaterialActualPrimaryOpticsAndCallbacks"),
    "player-audio": ("io.legado.app.ui.book.read.PlayerRawOpticsDeviceTest",
                     "audioMiuixActualPrimaryOpticsAndCallbacks"),
    "player-tts-illustrated": ("io.legado.app.ui.book.read.PlayerRawOpticsDeviceTest",
                               "ttsMaterialIllustratedCoverPrimaryOpticsAndCallbacks"),
    "player-audio-illustrated": ("io.legado.app.ui.book.read.PlayerRawOpticsDeviceTest",
                                 "audioMiuixIllustratedCoverPrimaryOpticsAndCallbacks"),
}
MAIN_ENGINES = ("miuix", "material_expressive")
B_PREFIXES = {"player-tts": "tts-MATERIAL_EXPRESSIVE-light",
              "player-audio": "audio-MIUIX-dark",
              "player-tts-illustrated": "tts-MATERIAL_EXPRESSIVE-light-illustrated",
              "player-audio-illustrated": "audio-MIUIX-dark-illustrated"}
FILES = {
    "g1-compose": tuple(f"g1-compose/{n}.png" for n in
        ("neutral","dispersion","inverted","drag","outside","oversized","off")) +
        ("g1-compose/metrics.txt",),
    "g1-main": tuple(f"g1-main/{engine}-{n}.png" for engine in MAIN_ENGINES for n in
        ("product","pattern","neutral","pressed","drag","cancel","route","profile","off")) +
        ("g1-main/metrics.txt",),
}
for key, stem in B_PREFIXES.items():
    illustrated = key.endswith("-illustrated")
    extra = ("pressed",) if key.startswith("player-tts") else ("clock-only","long-pressed")
    if illustrated:
        extra += ("idle-before-press", "dragged", "released")
        if key.startswith("player-audio"):
            extra += ("pressed",)
    FILES[key] = tuple(f"player-optics/{stem}-{n}.png" for n in
        ("chromatic-off","chromatic-on",*extra,"after-pointer","narrow","default-cover-paused","glass-off","eink")) + (
        f"player-optics/{stem}-metrics.txt",)

PRIMARY_BLOCK_V1="--primary-block-v1"
READER_BLOCK_STAGES=(("primary-colored","DOCK"),("primary-sheet-open","SHEET"),
    ("primary-sheet-close","DOCK"),("primary-modal-open","MODAL"),("primary-modal-close","DOCK"),
    ("glass-off","DOCK"),("eink","DOCK"))

def phase4_files(primary_v1=False):
    files=dict(FILES)
    if primary_v1:
        for group in ("player-tts","player-tts-illustrated"):
            stem=B_PREFIXES[group]
            files[group]=tuple(f"player-optics/{stem}-{label}.png" for label,_ in READER_BLOCK_STAGES)+(f"player-optics/{stem}-metrics.txt",)
    return files

def verify_reader_primary(data,group,out,helper):
    rows=re.findall(r"^primaryBlockRoute=(\S+) owner=(\S+) visiblePixelProof=(true|false) (\{.*\})$",data,re.M)
    assert len(rows)==len(READER_BLOCK_STAGES),"missing/duplicate native primary receipts"
    assert len(re.findall(r"^primaryBlockRoute=.*$",data,re.M))==len(rows),"malformed native primary receipt"
    assert len(re.findall(r"^READER_PRIMARY_COLORED_BLOCK_NATIVE_CALLBACKS_PASS$",data,re.M))==1
    reference=None;viewport=None
    for (label,owner,visible,payload),(expected_label,expected_owner) in zip(rows,READER_BLOCK_STAGES):
        assert (label,owner)==(expected_label,expected_owner),"wrong native primary stage"
        receipt=json.loads(payload,object_pairs_hook=helper["unique_dict"])
        assert isinstance(receipt,dict) and set(receipt)=={"primaryBlock","primaryBlockOccluders"}
        block,occluders=receipt["primaryBlock"],receipt["primaryBlockOccluders"]
        path=out/"pixelcopy"/f"player-optics/{B_PREFIXES[group]}-{label}.png"
        with path.open("rb") as f:header=f.read(24)
        size=struct.unpack_from(">II",header,16);assert all(64<=n<=4096 for n in size)
        if viewport is None:viewport=size
        assert size==viewport,"actual primary window size changed"
        helper["validate_primary_block"](block,occluders,[0,0,*size],False,size,False)
        helper["primary_owner_geometry"](owner,occluders,1 if owner=="DOCK" else 2)
        visible_now=not any(helper["_intersects"](block["rect"],o["rect"]) for o in occluders)
        assert (visible=="true")==visible_now,"declared primary visibility disagrees with actual hierarchy"
        if reference is None:reference=block
        assert {k:block[k] for k in ("themeAccentArgb","fillArgb","inkArgb")}=={k:reference[k] for k in ("themeAccentArgb","fillArgb","inkArgb")}
        if label not in ("glass-off","eink"):assert block["rect"]==reference["rect"]
        bands=helper["primary_pixels"](path,block,occluders,viewport=size)
        if visible_now:assert all(x["status"]=="MATCH" for x in bands)
        print("actual reader primary block",group,label,json.dumps(bands,separators=(",",":")))


def verify_player_profile(data, group):
    # Same actual method emits measured source contrast bounds before PixelCopy.
    # No derived/simulated image or counter-only result substitutes for the
    # original shader and RGB evidence below.
    rows = re.findall(r"^realDockTintAlpha=(\S+) realLocalTintAlpha=(\S+) sourceBounds=\[([^\]\r\n]+)\] localFill=([0-9a-f]{1,8}) localInk=([0-9a-f]{1,8})$", data, re.M)
    assert len(rows) == 1, (group, "missing/duplicate actual dock tint metrics")
    alpha, local_alpha, bound_text, fill, ink = rows[0]
    assert all(0.0 <= float(value) <= 1.0 for value in (alpha,local_alpha)), (group, "invalid actual tint alpha")
    assert int(fill,16) != int(ink,16), (group, "actual material ink and fill must differ")
    bounds = bound_text.split(", ")
    assert all(re.fullmatch(r"[0-9a-f]{1,8}", value) for value in bounds), (group, "invalid source ARGB bounds")
    assert len({int(value, 16) for value in bounds}) >= 2, (group, "missing distinct actual source ARGB quantities")

def one(data, pattern, group):
    rows = re.findall(pattern, data, re.M)
    assert len(rows) == 1, (group, "missing/duplicate exact optical metric", pattern)
    return rows[0]

def verify_player_optics(data, group):
    illustrated = group.endswith("-illustrated")
    roi, changed, fringe, delta = map(int, one(data,
        r"^rect=.+ roi=(\d+) changed=(\d+) chromaticDeltaPixels=(\d+) maxChromaticDelta=(\d+)$", group))
    assert roi > 0 and max(4,roi//500) <= changed <= roi and 0 <= fringe <= changed and 0 <= delta <= 510, group
    threshold = max(2,roi//1000)
    # Plain TTS now uses the measured offset-neutral source; plain audio
    # remains centered. Neither is a positive fringe proof. The two
    # illustrated cases must independently satisfy the original threshold.
    marker_lines = re.findall(r"^(?:CENTERED_CONTROL|OFFSET_NEUTRAL_CONTROL).*",data,re.M)
    controls = re.findall(r"^(CENTERED_CONTROL|OFFSET_NEUTRAL_CONTROL) chromaticPixels=(\d+) originalPositiveThreshold=(\d+) positiveGate=NOT_APPLICABLE$",data,re.M)
    assert len(marker_lines)==len(controls), (group,"malformed neutral control classification")
    if illustrated:
        assert not controls and fringe >= threshold and delta >= 3, (group,"actual positive RGB fringe")
    else:
        expected = "OFFSET_NEUTRAL_CONTROL" if group=="player-tts" else "CENTERED_CONTROL"
        assert controls == [(expected,str(fringe),str(threshold))], (group,"exact case-specific neutral control classification")
    for name, mode in (("before","false"),("after","true")):
        observed = one(data, rf"^{name}=(Observation\(.+)$", group)
        assert "sampleAvailable=true" in observed and f"actualChromatic={mode}" in observed and "coverReady=true" in observed, (group,name)
    scale, probes, strong, quadrants, maximum = one(data,
        rf"^coverGradientPreflight illustrated={str(illustrated).lower()} scale=(\S+) probes=(\d+) strong=(\d+) quadrants=\[([^\]\r\n]*)\] maxGradient=(\d+)$",group)
    assert math.isfinite(float(scale)) and float(scale)>0 and int(probes)>0 and 0<=int(strong)<=int(probes) and 0<=int(maximum)<=255,group
    values = quadrants.split(", ") if quadrants else []
    assert len(values)==len(set(values)) and set(values)<=set("0123"),group
    if illustrated:
        assert int(strong)>=24 and len(values)>=2 and int(maximum)>=96, group
        for stage in ("press","drag"):
            rim, sectors, spread = one(data,
                rf"^realSpecular stage={stage} changedRim=(\d+) sectorLumaDelta=\[([^\]\r\n]+)\] directionalSpread=(\S+)$",group)
            sector = list(map(float,sectors.split(", ")))
            spread = float(spread)
            assert len(sector)==8 and all(math.isfinite(v) and -255<=v<=255 for v in sector),group
            assert int(rim)>=12 and math.isfinite(spread) and spread>=.75 and math.isclose(spread,max(sector)-min(sector),abs_tol=1e-8),group
        angles=[]
        for label in ("realHeld","realDrag"):
            held=one(data,rf"^{label}=(Observation\(.+)$",group)
            # Current debug snapshots append numeric capture diagnostics after the
            # existing pressure/angle pair. Accept only the exact old or new schema;
            # keep both measured values, uniqueness and numerical gates unchanged.
            suffix = (r"(?:, sourceCurrentStatic=(?:true|false), "
                      r"sourceCaptureState=source=-?\d+ captured=-?\d+ planCurrent=(?:true|false) "
                      r"dynamic=(?:true|false) frozen=(?:true|false) deferred=(?:true|false) "
                      r"last=(?:none|geometry=(?:true|false) content=(?:true|false) dynamic=(?:true|false)))?")
            pressure, angle = one(held,r"pressure=(\S+), lightAngle=([^,)]+)"+suffix+r"\)",group)
            assert math.isfinite(float(pressure)) and float(pressure)>=.8 and math.isfinite(float(angle)),group
            angles.append(float(angle))
        assert abs((angles[1]-angles[0]+180)%360-180)>=10,group
    pixel, expected, difference = one(data,
        r"^ordinaryFallbackPixel=([0-9a-f]{1,8}) expected=([0-9a-f]{1,8}) delta=(\d+)$",group)
    physical = max(abs(((int(pixel,16)>>shift)&255)-((int(expected,16)>>shift)&255)) for shift in (0,8,16))
    assert physical==int(difference)<=3, (group,"ordinary fallback pixel")
    verify_player_profile(data,group)

def verify_phase4(out, verify_status, primary_v1=False):
    # Keep old device status parser exactly, independently check all six
    # methods and actual PixelCopy file contracts. Verify every group even
    # when a different method failed so the resulting diagnosis is complete.
    failures = []
    png = runpy.run_path(str(Path(__file__).with_name("compose-qa-verify.py")))["validate_png"]
    files=phase4_files(primary_v1)
    helper=runpy.run_path(str(Path(__file__).with_name('verify-dock-acquisition-device.py'))) if primary_v1 else None
    for group, case in METHODS.items():
        try:
            verify_status(f"instrumentation-{group}.txt", {case})
            for name in files[group]:
                f = out / "pixelcopy" / name
                if f.suffix == ".png":
                    png(f, True)
                else:
                    data = f.read_text()
                    assert data.strip(), f"missing actual metrics {name}"
            data = (out/"pixelcopy"/files[group][-1]).read_text()
            if group == "g1-compose":
                m=re.fullmatch(r"actual sameRect=.+ chromaticPixels=(\d+) rgbDelta=([0-9.]+) captureCount=([1-9]\d*) successfulDraws=([1-9]\d*) PASS",data.strip())
                assert m and int(m[1])>=20 and float(m[2])>=.5, group
            elif group == "g1-main":
                for engine in MAIN_ENGINES:
                    m=re.findall(rf"^{engine} sameRect=.+ actual chromatic A/B=Fringe\(before=\d+, after=\d+, increased=(\d+), delta=([0-9.]+)\)$",data,re.M)
                    assert len(m)==1 and int(m[0][0])>=20 and float(m[0][1])>=.5,engine
                    assert len(re.findall(rf"^{engine} real 5 tabs; press/drag/cancel/route/tap/off; static raw=[1-9]\d* PASS$",data,re.M))==1,engine
            elif primary_v1 and group in ('player-tts','player-tts-illustrated'):
                verify_reader_primary(data,group,out,helper)
            else:
                verify_player_optics(data, group)
            print("PASS complete actual Phase4 device evidence",group)
        except (AssertionError, OSError, ValueError) as exc:
            failures.append(group+": "+str(exc))
    assert not failures, failures

if __name__ == "__main__":
    assert sys.argv[1:] in (["files"],["files",PRIMARY_BLOCK_V1])
    values=[name for names in phase4_files(len(sys.argv)==3).values() for name in names]
    assert len(values)==len(set(values))
    print("\n".join(values))
