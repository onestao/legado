#!/usr/bin/env python3
"""Pure verifier rejection tests; these are never Android product evidence."""
import json
from pathlib import Path
import runpy
import tempfile
import unittest

G = runpy.run_path(str(Path(__file__).with_name("compose-parallel-gate.py")))
I = {"head": "a"*40, "tree": "b"*40, "run": "123", "attempt": "1",
     "version_name": "3.26.12251659debug", "version_code": "29969819", "abi": "arm64-v8a"}
HEADER = "method\tgradle_exit\tverification_exit\twall_seconds\toutcome\n"
M = "io.legado.app.ui.main.NativeMainChromeInteractionTest.themeRepeatedUpdatesAndEngineSwitchKeepOneLiveSubtree"

class FailClosedTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        self.addCleanup(self.tmp.cleanup)

    def group(self, rows):
        G["save"](self.root / "run-identity.json", I)
        old = {k: I[k] for k in ("head","version_name","version_code","abi")}
        old.update(resources="true",gate="stage4-e")
        (self.root/"identity.txt").write_text("".join(f"{k}={v}\n" for k,v in old.items()))
        (self.root/"matrix.tsv").write_text(HEADER + rows)
        (self.root/M).mkdir()

    def test_stale_attempt_rejected(self):
        G["save"](self.root/"run-identity.json", {**I,"attempt":"2"})
        with self.assertRaisesRegex(ValueError,"mismatched provenance"):
            G["actual_identity"](self.root/"run-identity.json",I)

    def test_missing_rows_rejected(self):
        self.group("")
        with self.assertRaisesRegex(ValueError,"missing or duplicate"):
            G["verify_group"](self.root,"stage4-e",[M],I)

    def test_duplicate_rows_rejected(self):
        self.group((f"{M}\t0\t0\t1s\tPASS\n")*2)
        with self.assertRaisesRegex(ValueError,"missing or duplicate"):
            G["verify_group"](self.root,"stage4-e",[M],I)

    def test_timeout_false_green_rejected(self):
        self.group(f"{M}\t124\t0\t1s\tPASS\n")
        with self.assertRaisesRegex(ValueError,"failed/skipped/timed out"):
            G["verify_group"](self.root,"stage4-e",[M],I)

    def test_missing_worker_rejected(self):
        self.group(f"{M}\t0\t0\t1s\tPASS\n")
        with self.assertRaisesRegex(ValueError,"unfinished"):
            G["verify_group"](self.root,"stage4-e",[M],I)

    def test_missing_apk_rejected(self):
        with self.assertRaisesRegex(ValueError,"exactly one APK"):
            G["apk_entry"](self.root)

    def test_duplicate_apk_rejected(self):
        (self.root/"one.apk").write_bytes(b"fixture")
        (self.root/"two.apk").write_bytes(b"fixture")
        with self.assertRaisesRegex(ValueError,"exactly one APK"):
            G["apk_entry"](self.root)

    def test_core_missing_report_rejected(self):
        G["save"](self.root/"run-identity.json",I)
        with self.assertRaisesRegex(ValueError,"unexpected core reports"):
            G["verify_core"](self.root,G["AI_CORE"],I)

    def test_exact_gate_counts(self):
        self.assertEqual({k:len(v) for k,v in G["GROUPS"].items()},
                         {"stage2":18,"stage4-a":8,"stage4-b":11,"stage4-c":12,"stage4-d":8,"stage4-e":9})
        self.assertEqual(sum(map(len,G["AI_CORE"].values())),9)
        self.assertEqual(sum(map(len,G["QA"]["CORE"].values())),16)

if __name__ == "__main__":
    unittest.main()
