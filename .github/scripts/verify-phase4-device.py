"""Phase4 exact device evidence only; no simulator rendering or test execution."""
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
}
MAIN_ENGINES = ("miuix", "material_expressive")
B_PREFIXES = {"player-tts": "tts-MATERIAL_EXPRESSIVE-light",
              "player-audio": "audio-MIUIX-dark"}
FILES = {
    "g1-compose": tuple(f"g1-compose/{n}.png" for n in
        ("neutral","dispersion","inverted","drag","outside","oversized","off")) +
        ("g1-compose/metrics.txt",),
    "g1-main": tuple(f"g1-main/{engine}-{n}.png" for engine in MAIN_ENGINES for n in
        ("product","pattern","neutral","pressed","drag","cancel","route","profile","off")) +
        ("g1-main/metrics.txt",),
}
for key, stem in B_PREFIXES.items():
    extra = ("pressed",) if key == "player-tts" else ("clock-only","long-pressed")
    FILES[key] = tuple(f"player-optics/{stem}-{n}.png" for n in
        ("chromatic-off","chromatic-on",*extra,"after-pointer","narrow","default-cover-paused","glass-off","eink")) + (
        f"player-optics/{stem}-metrics.txt",)

def verify_player_profile(data, group):
    # Same actual method emits measured source contrast bounds before PixelCopy.
    # No derived/simulated image or counter-only result substitutes for the
    # original shader and RGB evidence below.
    rows = re.findall(r"^realDockTintAlpha=(\S+) sourceBounds=\[([^\]\r\n]+)\]$", data, re.M)
    assert len(rows) == 1, (group, "missing/duplicate actual dock tint metrics")
    alpha, bound_text = rows[0]
    assert 0.0 <= float(alpha) <= 1.0, (group, "invalid actual dock tint alpha")
    bounds = bound_text.split(", ")
    assert all(re.fullmatch(r"[0-9a-f]{1,8}", value) for value in bounds), (group, "invalid source ARGB bounds")
    assert len({int(value, 16) for value in bounds}) >= 2, (group, "missing distinct actual source ARGB quantities")

def verify_phase4(out, verify_status):
    # Keep old device status parser exactly, independently check all four new
    # methods and actual PixelCopy file contracts. Verify every group even
    # when a different method failed so the resulting diagnosis is complete.
    failures = []
    png = runpy.run_path(str(Path(__file__).with_name("compose-qa-verify.py")))["validate_png"]
    for group, case in METHODS.items():
        try:
            verify_status(f"instrumentation-{group}.txt", {case})
            for name in FILES[group]:
                f = out / "pixelcopy" / name
                if f.suffix == ".png":
                    png(f, True)
                else:
                    data = f.read_text()
                    assert data.strip(), f"missing actual metrics {name}"
            data = (out/"pixelcopy"/FILES[group][-1]).read_text()
            if group == "g1-compose":
                m=re.fullmatch(r"actual sameRect=.+ chromaticPixels=(\d+) rgbDelta=([0-9.]+) captureCount=([1-9]\d*) successfulDraws=([1-9]\d*) PASS",data.strip())
                assert m and int(m[1])>=20 and float(m[2])>=.5, group
            elif group == "g1-main":
                for engine in MAIN_ENGINES:
                    m=re.findall(rf"^{engine} sameRect=.+ actual chromatic A/B=Fringe\(before=\d+, after=\d+, increased=(\d+), delta=([0-9.]+)\)$",data,re.M)
                    assert len(m)==1 and int(m[0][0])>=20 and float(m[0][1])>=.5,engine
                    assert len(re.findall(rf"^{engine} real 5 tabs; press/drag/cancel/route/tap/off; static raw=[1-9]\d* PASS$",data,re.M))==1,engine
            else:
                assert re.search(r"rect=.+ roi=.+ changed=[1-9]\d* chromaticDeltaPixels=[1-9]\d* maxChromaticDelta=[1-9]\d*",data),group
                assert "before=" in data and "after=" in data,group
                verify_player_profile(data, group)
            print("PASS complete actual Phase4 device evidence",group)
        except (AssertionError, OSError, ValueError) as exc:
            failures.append(group+": "+str(exc))
    assert not failures, failures

if __name__ == "__main__":
    assert sys.argv[1:] == ["files"]
    values=[name for names in FILES.values() for name in names]
    assert len(values)==len(set(values))
    print("\n".join(values))
