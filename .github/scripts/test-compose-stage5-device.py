#!/usr/bin/env python3
"""Parser-only fixtures. Never count these as actual Android evidence."""
import json
import contextlib
import io
from pathlib import Path
import runpy
import tempfile
import unittest

DEFS=runpy.run_path(str(Path(__file__).with_name("compose-stage5-device.py")))
CASES=DEFS["CASES"]
BGM_GROUPS={
    "bgm":"io.legado.app.help.storage.ProtectedBgmAssetsDeviceTest#actualProtectedAudioBytesDormantNoAliasAndNoResurrection",
    "bgm-integration":"io.legado.app.help.storage.ProtectedBgmAssetsDeviceTest#actualFullWriterAndExplicitRetainedContinuation",
}

class Stage5DeviceContract(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory(prefix="stage5-parser-only-")
        self.root=Path(self.temp.name)
        identity={"fixture":"synthetic parser identity only"}
        self.verify=DEFS["verify"]
        self.original=DEFS["G"]["current_identity"]
        DEFS["G"]["current_identity"]=lambda:identity
        (self.root/"stage5-build-identity.json").write_text(json.dumps({
            "identity":identity,"app":{"sha256":"a"*64,"size":1},
            "instrumentation":{"sha256":"b"*64,"size":1},
        }))
        for group,methods in CASES.items():
            lines=[]
            for method in sorted(methods):
                cls,test=method.split("#")
                for code in [1,0]:
                    lines.extend([f"INSTRUMENTATION_STATUS: class={cls}",
                        f"INSTRUMENTATION_STATUS: test={test}",f"INSTRUMENTATION_STATUS_CODE: {code}"])
            lines.extend([f"OK ({len(methods)} {'test' if len(methods)==1 else 'tests'})",
                "INSTRUMENTATION_CODE: -1"])
            (self.root/f"stage5-{group}.txt").write_text("\n".join(lines)+"\n")
            (self.root/f"stage5-{group}.exit").write_text("0\n0\n")
    def tearDown(self):
        DEFS["G"]["current_identity"]=self.original
        self.temp.cleanup()
    def test_exact_new_methods_and_successful_parser_fixture(self):
        for group,method in BGM_GROUPS.items():
            self.assertEqual(CASES[group],{method})
        self.assertEqual(sum(map(len,CASES.values())),7)
        with contextlib.redirect_stdout(io.StringIO()) as output:
            self.verify(self.root)
        self.assertIn("7/7",output.getvalue())
    def test_missing_bgm_artifact_and_skip_are_rejected(self):
        log=self.root/"stage5-bgm.txt"
        original=log.read_text()
        log.unlink()
        with self.assertRaises(OSError):self.verify(self.root)
        log.write_text(original.replace("STATUS_CODE: 0","STATUS_CODE: -3"))
        with self.assertRaisesRegex(ValueError,"failure/skip"):self.verify(self.root)
    def test_duplicate_bgm_and_command_failure_are_rejected(self):
        log=self.root/"stage5-bgm-integration.txt"
        original=log.read_text()
        log.write_text(original+original)
        with self.assertRaisesRegex(ValueError,"missing/duplicate/unexpected"):self.verify(self.root)
        log.write_text(original)
        (self.root/"stage5-bgm-integration.exit").write_text("124\n0\n")
        with self.assertRaisesRegex(ValueError,"command failure"):self.verify(self.root)

if __name__=="__main__":unittest.main(verbosity=2)
