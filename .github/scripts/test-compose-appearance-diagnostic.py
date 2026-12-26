#!/usr/bin/env python3
"""Disposable synthetic parser fixtures, not actual app or optical evidence."""
import json
import os
from pathlib import Path
import runpy
import tempfile
import unittest
from unittest.mock import patch

HERE=Path(__file__).resolve().parent
D=runpy.run_path(str(HERE/"compose-appearance-diagnostic.py"))
F=runpy.run_path(str(HERE/"test-compose-qa-gates.py"))
I={"head":"a"*40,"tree":"b"*40,"run":"123","attempt":"1",
   "version_name":"3.26.12251659debug","version_code":"29969819","abi":"arm64-v8a"}
PLAN={"identity":I,"profile":"DIAGNOSTIC_ONLY","method":D["EXACT"],"release_eligible":False,"full_acceptance":False}

class Diagnostic(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        # Existing deterministic verifier fixture, never a screenshot artifact.
        cls.png=F["fixture_png"](390,820)
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory();self.addCleanup(self.tmp.cleanup)
        self.root=Path(self.tmp.name)
        (self.root/"plan.json").write_text(json.dumps(PLAN))
        (self.root/"gradle-java.txt").write_text('openjdk version "17.0.1"')
        (self.root/"test-java.txt").write_text('openjdk version "21.0.1"')
        for file in ("prepare-gradle.log","gradle.log"):(self.root/file).write_text("synthetic fixture only")
        for file in ("prepare-exit.txt","gradle-exit.txt"):(self.root/file).write_text("0\n")
        (self.root/"gradle-finished").touch()
        (self.root/"xml").mkdir();(self.root/"previews").mkdir()
        F["write_report"](self.root/"xml",[D["EXACT"]],filename="TEST-"+D["CLASS"]+".xml")
        for n in D["CAPTURES"]:(self.root/"previews"/n).write_bytes(self.png)

    def test_exact_method_five_captures_only(self):
        result=D["receipt"](self.root,PLAN)
        self.assertEqual(result["actual_method"],D["EXACT"])
        self.assertEqual(result["fresh_method_invocations"],1)
        self.assertEqual(result["actual_capture_count"],5)
        self.assertFalse(result["release_eligible"]);self.assertFalse(result["full_acceptance"])
        self.assertIn("DIAGNOSTIC_ONLY",result["result"])
        (self.root/"receipt.json").write_text(json.dumps(result))
        self.assertEqual(D["receipt"](self.root,PLAN),result)
        (self.root/"gradle.log").write_text("changed evidence")
        self.assertNotEqual(D["receipt"](self.root,PLAN),result)

    def test_timeout_or_failure_cannot_pass_with_all_images(self):
        for code in ("1","124","137"):
            (self.root/"gradle-exit.txt").write_text(code+"\n")
            with self.assertRaisesRegex(ValueError,"Gradle worker missing or failed"):
                D["receipt"](self.root,PLAN)
        (self.root/"gradle-exit.txt").write_text("0\n")
        (self.root/"gradle-finished").unlink()
        with self.assertRaisesRegex(ValueError,"Gradle worker missing or failed"):
            D["receipt"](self.root,PLAN)

    def test_missing_wrong_or_extra_xml_never_passes(self):
        f=self.root/"xml"/("TEST-"+D["CLASS"]+".xml")
        f.unlink()
        with self.assertRaisesRegex(ValueError,"missing/extra exact XML"):D["receipt"](self.root,PLAN)
        F["write_report"](self.root/"xml",[D["EXACT"]+"Other"],filename=f.name)
        with self.assertRaisesRegex(ValueError,"unexpected testcase"):D["receipt"](self.root,PLAN)
        F["write_report"](self.root/"xml",[D["EXACT"]],filename=f.name,status="skipped")
        with self.assertRaises(ValueError):D["receipt"](self.root,PLAN)
        F["write_report"](self.root/"xml",[D["EXACT"],D["EXACT"]],filename=f.name)
        with self.assertRaisesRegex(ValueError,"exactly one executed"):D["receipt"](self.root,PLAN)

    def test_missing_extra_and_invalid_capture_never_pass(self):
        path=self.root/"previews"/next(iter(D["CAPTURES"]))
        path.unlink()
        with self.assertRaises(ValueError):D["receipt"](self.root,PLAN)
        path.write_bytes(F["fixture_png"](64,64))
        with self.assertRaisesRegex(ValueError,"invalid exact screenshot size"):D["receipt"](self.root,PLAN)
        path.write_bytes(self.png)
        (self.root/"previews"/"extra.png").write_bytes(self.png)
        with self.assertRaises(ValueError):D["receipt"](self.root,PLAN)

    def test_changed_identity_configuration_and_prepare_fail_closed(self):
        with self.assertRaisesRegex(ValueError,"plan/identity mismatch"):
            D["receipt"](self.root,{**PLAN,"identity":{**I,"attempt":"2"}})
        (self.root/"test-java.txt").write_text('openjdk version "17.0.1"')
        with self.assertRaisesRegex(ValueError,"wrong actual Java"):D["receipt"](self.root,PLAN)
        (self.root/"test-java.txt").write_text('openjdk version "21.0.1"')
        (self.root/"prepare-exit.txt").write_text("1\n")
        with self.assertRaisesRegex(ValueError,"preparation missing or failed"):D["receipt"](self.root,PLAN)

    def test_only_enumerated_branch_and_method(self):
        for branch,event in (("compose","push"),("compose-preview","push"),
                             ("compose-diagnostic/other","push"),(D["BRANCH"],"workflow_dispatch")):
            with patch.dict(os.environ,{"GITHUB_REF_NAME":branch,"GITHUB_EVENT_NAME":event}):
                with self.assertRaisesRegex(ValueError,"only the enumerated"):
                    D["require_target"]()
        with patch.dict(os.environ,{"GITHUB_REF_NAME":D["BRANCH"],"GITHUB_EVENT_NAME":"push"}):
            D["require_target"]()

    def test_workflow_branch_is_disjoint_and_filter_is_literal(self):
        workflows=HERE.parent/"workflows"
        diag=(workflows/"compose-appearance-diagnostic.yml").read_text()
        full=(workflows/"cloud-ci.yml").read_text()
        preview=(workflows/"compose-scoped-preview.yml").read_text()
        self.assertIn("branches: [compose-diagnostic/appearance]",diag)
        self.assertNotIn("workflow_dispatch:",diag)
        self.assertNotIn("compose-diagnostic",full);self.assertNotIn("compose-diagnostic",preview)
        self.assertEqual(diag.count("--tests '"),1)
        self.assertIn("--tests '"+D["EXACT"]+"'",diag)
        self.assertNotIn("assembleApp",diag)
        self.assertNotIn("legado-debug-apk",diag)
        self.assertIn("if: always()",diag)

if __name__=="__main__":unittest.main(verbosity=2)
