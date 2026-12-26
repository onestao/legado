#!/usr/bin/env python3
"""Disposable parser-unit fixtures only; no app, emulator, or screenshots claimed."""
import runpy
import tempfile
import unittest
from pathlib import Path

G=runpy.run_path(str(Path(__file__).with_name("verify-reader-glass-device.py")))
Q=runpy.run_path(str(Path(__file__).with_name("test-compose-qa-gates.py")))

class ReaderGlassReceipts(unittest.TestCase):
    def test_exact_three_diagnostics_and_capture_files(self):
        self.assertEqual((len(G["CASES"]),len(G["CAPSULE_IMAGES"]),len(G["RATE_IMAGES"]),
                          len(G["METRICS"]),len(set(G["files"]()))),(3,32,18,3,53))
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp)
            calls=[]
            def verify(log,methods): calls.append((log,methods))
            frame=Q["fixture_png"](360,640)
            for name in G["CAPSULE_IMAGES"]+G["RATE_IMAGES"]:
                p=root/"pixelcopy"/name;p.parent.mkdir(parents=True,exist_ok=True);p.write_bytes(frame)
            path=root/"pixelcopy"/G["METRICS"][0]
            path.write_text("\n".join(f"scale={s} {m}" for s in ("0","1") for m in
                            ("source=1","glyphEdgeEnergy 1","broad raw=1","fine raw=1","normalized actual broad=1")))
            for name in G["METRICS"][1:]:
                (root/"pixelcopy"/name).write_text("ROI=1 refBroad=1 actualBroad=1 corr=1 broadTransfer=1 fineTransfer=1 idleNoise=0 offNoise=0 capture=1")
            G["verify_diagnostics"](root,verify)
            self.assertEqual(calls,[(f"instrumentation-{n}.txt",{c}) for n,c in G["CASES"].items()])
            p=root/"pixelcopy"/G["CAPSULE_IMAGES"][0]
            p.write_bytes(Q["fixture_png"](320,640))
            with self.assertRaisesRegex(AssertionError,"viewport"):G["verify_diagnostics"](root,verify)
            p.unlink()
            with self.assertRaises(FileNotFoundError):G["verify_diagnostics"](root,verify)

if __name__=="__main__":unittest.main()
