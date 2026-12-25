#!/usr/bin/env python3
"""Parser-only fixtures. Never count these as actual Android evidence."""
import json
import hashlib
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
        # Parser-only independent-owner evidence; no actual device use.
        i=self.root/"independent-install";i.mkdir()
        cls=DEFS["INDEPENDENT"]["CLASS"]
        payload=b"synthetic-parser-only-not-real-backup"
        (i/"stored-protected.zip").write_bytes(payload)
        sha=hashlib.sha256(payload).hexdigest();name="backup2026-12-25-independent-fixture.zip"
        for owner,method,marker in (
            ("A","sourceActualCloudPublish",{"fixture_source_sha":sha,"fixture_source_name":name,"fixture_role_key":"test-role"}),
            ("B","targetActualCloudRestore",{"fixture_target_sha":sha,"fixture_target_complete":"1"})):
            lines=[f"INSTRUMENTATION_STATUS: class={cls}",f"INSTRUMENTATION_STATUS: test={method}","INSTRUMENTATION_STATUS_CODE: 1"]
            lines.extend(f"INSTRUMENTATION_STATUS: {k}={v}" for k,v in marker.items())
            lines.extend(["INSTRUMENTATION_STATUS_CODE: 2",f"INSTRUMENTATION_STATUS: class={cls}",f"INSTRUMENTATION_STATUS: test={method}",
                "INSTRUMENTATION_STATUS_CODE: 0","OK (1 test)","INSTRUMENTATION_CODE: -1"])
            (i/f"owner-{owner}.log").write_text("\n".join(lines)+"\n")
        run="a"*32;chain="LGC5_"+run[:12];port=12345;root="/dav/"+run+"/"
        state={"network":{"airplane":"1","ipv4_routes":"","ipv6_routes":"unreachable default dev lo"},"uid":0,"target_uids":[10001],
            "iptables":{"output":f"-A OUTPUT -m owner --uid-owner 10001 -j {chain}",
                "chain":f"-N {chain}\n-A {chain} -d 127.0.0.1/32 -o lo -p tcp -m tcp --dport {port} -j RETURN\n-A {chain} -j REJECT --reject-with icmp-port-unreachable"},
            "ip6tables":{"output":f"-A OUTPUT -m owner --uid-owner 10001 -j {chain}",
                "chain":f"-N {chain}\n-A {chain} -j REJECT --reject-with icmp6-port-unreachable"}}
        (i/"fence.json").write_text(json.dumps({"serial":"emulator-5554","run":run,"chain":chain,"port":port,"uids":[10001],
            "identity":json.loads((self.root/"stage5-build-identity.json").read_text()),
            "states":{key:state for key in ("before-A","after-A","before-B","after-B")}}))
        (i/"transport.json").write_text(json.dumps([
            {"method":"PROPFIND","path":root,"status":207,"sha256":None},
            {"method":"PUT","path":root+name,"status":201,"sha256":sha},
            {"method":"PROPFIND","path":root,"status":207,"sha256":None},
            {"method":"GET","path":root+name,"status":200,"sha256":sha}]))
        (i/"acceptance.json").write_text(json.dumps({"source_sha":sha,"stored_sha":sha,"target_sha":sha,
            "independent_installations":2,"physical_emulators":1,"executed_tests":2,"skips":0}))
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
    def test_independent_missing_skip_wrong_digest_or_fence_is_rejected(self):
        i=self.root/"independent-install";log=i/"owner-B.log";content=log.read_text()
        log.write_text(content.replace("STATUS_CODE: 0","STATUS_CODE: -3"))
        with self.assertRaisesRegex(ValueError,"failed/skipped"):self.verify(self.root)
        log.write_text(content)
        transport=i/"transport.json";events=json.loads(transport.read_text())
        old=transport.read_text();events[-1]["sha256"]="0"*64;transport.write_text(json.dumps(events))
        with self.assertRaisesRegex(ValueError,"transport"):self.verify(self.root)
        transport.write_text(old)
        firewall=i/"fence.json";state=json.loads(firewall.read_text());old=firewall.read_text()
        state["states"]["before-B"]["network"]["ipv4_routes"]="default via 192.0.2.1 dev eth0"
        firewall.write_text(json.dumps(state))
        with self.assertRaisesRegex(ValueError,"default route"):self.verify(self.root)
        firewall.write_text(old)
        state=json.loads(old);state["states"]["after-B"]["ip6tables"]["chain"]=""
        firewall.write_text(json.dumps(state))
        with self.assertRaisesRegex(ValueError,"egress rejection"):self.verify(self.root)
        firewall.write_text(old)
        (i/"acceptance.json").unlink()
        with self.assertRaises(OSError):self.verify(self.root)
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
