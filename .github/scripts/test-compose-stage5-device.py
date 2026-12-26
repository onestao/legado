#!/usr/bin/env python3
"""Parser-only fixtures. Never count these as actual Android evidence."""
import json
import hashlib
import http.client
import threading
import contextlib
import io
from pathlib import Path
import runpy
import tempfile
import subprocess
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
        # Synthetic parser receipt only; actual cleanup is emitted by CI after the real test.
        (self.root/"stage5-backup-recall-cleanup.txt").write_text("PASS synthetic credential cleared by verified test\n")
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
            (i/f"owner-{owner}.exit.json").write_text(json.dumps({"returncode":0,"timed_out":False}))
        run="a"*32;chain="LGC5_"+run[:12];port=12345;root="/dav/"+run+"/"
        state={"network":{"airplane":"1","main_ipv4":"","main_ipv6":"","ipv4_rules":"","ipv6_rules":"",
            "ipv4_routes":"","ipv6_routes":"unreachable default dev lo"},"uid":0,"target_uids":[10001],
            "iptables":{"output":f"-A OUTPUT -m owner --uid-owner 10001 -j {chain}",
                "chain":f"-N {chain}\n-A {chain} -d 127.0.0.1/32 -o lo -p tcp -m tcp --dport {port} -j RETURN\n-A {chain} -j REJECT --reject-with icmp-port-unreachable"},
            "ip6tables":{"output":f"-A OUTPUT -m owner --uid-owner 10001 -j {chain}",
                "chain":f"-N {chain}\n-A {chain} -j REJECT --reject-with icmp6-port-unreachable"}}
        (i/"fence.json").write_text(json.dumps({"serial":"emulator-5554","run":run,"chain":chain,"port":port,"uids":[10001],
            "identity":json.loads((self.root/"stage5-build-identity.json").read_text()),
            "states":{key:state for key in ("before-A","after-A","before-B","after-B")}}))
        (i/"route-diagnostics.json").write_text(json.dumps({
            "serial":"emulator-5554","identity":json.loads((self.root/"stage5-build-identity.json").read_text()),
            "states":{key:state["network"] for key in ("before-root","after-root","root-after-remediation",
                "before-A","after-A","before-B","after-B","after-fence-cleanup")},"deletions":[],"events":[]}))
        (i/"transport.json").write_text(json.dumps([
            {"method":"PROPFIND","path":root,"status":207,"sha256":None},
            {"method":"PUT","path":root+name,"status":201,"sha256":sha},
            {"method":"PROPFIND","path":root,"status":207,"sha256":None},
            {"method":"GET","path":root+name,"status":200,"sha256":sha}]))
        (i/"wire.json").write_text(json.dumps([
            {"method":method,"route":route,"request_protocol":"HTTP/1.1","declared_request_bytes":size,
                "body_read_bytes":size,"response_protocol":"HTTP/1.1","response_connection":"close",
                "response_status":status,"response_bytes":length,"response_started":True,"response_flushed":True}
            for method,route,size,status,length in (
                ("PROPFIND","root",40,207,80),("PUT","object",len(payload),201,0),
                ("PROPFIND","root",40,207,100),("GET","object",0,200,len(payload)))]))
        (i/"acceptance.json").write_text(json.dumps({"source_sha":sha,"stored_sha":sha,"target_sha":sha,
            "independent_installations":2,"physical_emulators":1,"executed_tests":2,"skips":0}))
    def tearDown(self):
        DEFS["G"]["current_identity"]=self.original
        self.temp.cleanup()
    def test_exact_new_methods_and_successful_parser_fixture(self):
        for group,method in BGM_GROUPS.items():
            self.assertEqual(CASES[group],{method})
        self.assertEqual(sum(len(v) for k,v in CASES.items() if k not in ("rss-migration","backup-recall","role-back")),7)
        self.assertEqual(CASES["backup-recall"], {"io.legado.app.help.storage.BackupRecallCredentialDeviceTest#actualScreenCredentialCancelSuccessAndSecureReveal"})
        self.assertEqual(CASES["role-back"], {"io.legado.app.ui.book.character.CharacterRoleBackDeviceTest#actualRoleRootsQuickPickerDirtyRelationAndCastingEntry"})
        self.assertEqual(CASES["rss-migration"],{
            "io.legado.app.RssReadHistoryIdentityMigrationTest#migration118To119PreservesAllFieldsAndIndependentSourceHistoryAndArticleReadState",
            "io.legado.app.RssReadHistoryIdentityMigrationTest#migration117Through119RetainsRolePolicyDefaultsAndLegacyHistory",
        })
        with contextlib.redirect_stdout(io.StringIO()) as output:
            self.verify(self.root)
        self.assertIn("7/7",output.getvalue())
        self.assertIn("RSS history schema migration 2/2",output.getvalue())
        self.assertIn("actual OS screen credential cancel/success and secure reveal 1/1",output.getvalue())
        self.assertIn("actual role root/modal/dirty/casting-entry/eInk system key 1/1",output.getvalue())
        receipt=self.root/"stage5-backup-recall-cleanup.txt"
        original=receipt.read_text()
        receipt.write_text("recovery only\n")
        with self.assertRaisesRegex(ValueError,"missing verified synthetic credential cleanup"):self.verify(self.root)
        receipt.write_text(original)
        recall=self.root/"stage5-backup-recall.txt"
        recall.write_text(recall.read_text().replace("STATUS_CODE: 0","STATUS_CODE: -3",1))
        with self.assertRaisesRegex(ValueError,"failure/skip backup-recall"):self.verify(self.root)
    def test_role_back_missing_skip_and_wrong_method_are_rejected(self):
        p=self.root/"stage5-role-back.txt"
        original=p.read_text()
        p.write_text(original.replace("STATUS_CODE: 0","STATUS_CODE: -3",1))
        with self.assertRaisesRegex(ValueError,"failure/skip role-back"):self.verify(self.root)
        p.write_text(original.replace("actualRoleRootsQuickPickerDirtyRelationAndCastingEntry","wrongMethod"))
        with self.assertRaisesRegex(ValueError,"missing/duplicate/unexpected Android instrumentation methods role-back"):self.verify(self.root)
        p.unlink()
        with self.assertRaises(FileNotFoundError):self.verify(self.root)
    def test_rss_migration_missing_or_skipped_is_rejected(self):
        p=self.root/"stage5-rss-migration.txt"
        old=p.read_text()
        p.write_text(old.replace("STATUS_CODE: 0","STATUS_CODE: -3",1))
        with self.assertRaisesRegex(ValueError,"failure/skip rss-migration"):self.verify(self.root)
        p.write_text(old.replace("OK (2 tests)","OK (1 test)"))
        with self.assertRaisesRegex(ValueError,"successful instrumentation completion"):self.verify(self.root)
        p.unlink()
        with self.assertRaises(OSError):self.verify(self.root)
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
        wire=i/"wire.json";old=wire.read_text();failed=json.loads(old);failed[0]["response_flushed"]=False
        wire.write_text(json.dumps(failed))
        with self.assertRaisesRegex(ValueError,"wire/body framing"):self.verify(self.root)
        wire.write_text(old)
        (i/"acceptance.json").unlink()
        with self.assertRaises(OSError):self.verify(self.root)
    def test_failed_instrumentation_and_firewall_command_outputs_are_retained(self):
        d=DEFS["INDEPENDENT"];g=d["run_test"].__globals__;old=g["adb"]
        def fake(serial,*args):
            raise subprocess.CalledProcessError(17,["adb","-s",serial,*args],output="raw synthetic runner failure\n")
        try:
            g["adb"]=fake
            log=self.root/"owner-X.log"
            with self.assertRaises(subprocess.CalledProcessError):
                d["run_test"]("emulator-5554",12345,"a"*32,"A",{},log)
            self.assertEqual(log.read_text(),"raw synthetic runner failure\n")
            status=json.loads(log.with_suffix(".exit.json").read_text())
            self.assertEqual(status["returncode"],17);self.assertFalse(status["timed_out"])
            self.assertEqual(status["output"],log.read_text())
            # Bypass only fixture construction here: this is a parser/mock
            # firewall failure recording test, not an actual device.
            fence=d["Fence"].__new__(d["Fence"])
            fence.serial="emulator-5554";fence.commands=[]
            with self.assertRaises(subprocess.CalledProcessError):fence.rule("iptables","-S","OUTPUT")
            self.assertEqual(fence.commands[0]["returncode"],17)
            self.assertEqual(fence.commands[0]["output"],"raw synthetic runner failure\n")
        finally:g["adb"]=old

    def test_host_fixture_http11_explicit_close_roundtrip_and_negative_paths(self):
        # Actual host-only HTTP fixture; NOT an Android app or device pass.
        d=DEFS["INDEPENDENT"];fixture=d["Fixture"]("a"*32,self.root)
        server=d["http"].server.ThreadingHTTPServer(("127.0.0.1",0),fixture.handler())
        thread=threading.Thread(target=server.serve_forever,daemon=True);thread.start()
        client=http.client.HTTPConnection("127.0.0.1",server.server_address[1],timeout=5)
        auth={"Authorization":d["AUTH"],"Connection":"Keep-Alive"}
        body=b"PKsynthetic-not-a-user-archive"
        name="backup2026-12-25-independent-fixture.zip";remote=fixture.root+name
        def request(method,path,body=b"",headers=None):
            # Same client object deliberately issues consecutive requests;
            # explicit close prevents stale socket reuse. No retry wrapper.
            client.request(method,path,body=body,headers=auth if headers is None else headers)
            response=client.getresponse();data=response.read()
            self.assertEqual(response.version,11);self.assertEqual(response.getheader("Connection"),"close")
            self.assertEqual(response.getheader("Content-Length"),str(len(data)))
            return response.status,data
        try:
            self.assertEqual(request("PROPFIND",fixture.root,b"<fixture/>",auth|{"Depth":"0"})[0],207)
            self.assertEqual(request("PUT",remote,body)[0],201)
            sha=hashlib.sha256(fixture.get()).hexdigest()
            self.assertEqual(request("PROPFIND",fixture.root,b"<fixture/>",auth|{"Depth":"1"})[0],207)
            self.assertEqual(request("GET",remote,headers=auth|{"If-Match":'"'+sha+'"'}),(200,body))
            self.assertEqual([event["method"] for event in fixture.events],["PROPFIND","PUT","PROPFIND","GET"])
            self.assertEqual([event["status"] for event in fixture.events],[207,201,207,200])
            self.assertTrue(all(wire["response_flushed"] and wire["response_connection"]=="close" for wire in fixture.wire))
            self.assertEqual(fixture.wire[1]["body_read_bytes"],len(body))
            self.assertEqual(fixture.wire[3]["response_bytes"],len(body))
            self.assertEqual(request("PUT",remote,b"PKother")[0],412)
            self.assertEqual(request("GET",remote,headers=auth|{"If-Match":'"wrong"'})[0],412)
            self.assertEqual(request("GET","/outside")[0],403)
            self.assertEqual(request("GET",remote,headers={})[0],403)
            self.assertEqual(fixture.get(),body)
        finally:client.close();server.shutdown();server.server_close()

    def test_policy_default_parser_exact_destination_and_safe_selectors(self):
        definitions=DEFS["INDEPENDENT"]
        state={"airplane":"1","main_ipv4":"","main_ipv6":"","ipv4_rules":"","ipv6_rules":"",
            "ipv4_routes":"10.0.2.0/24 dev eth0 table default proto kernel scope link",
            "ipv6_routes":"unreachable default table 97 proto static metric 1024"}
        definitions["validate_offline"](state) # table called default is NOT a default destination
        for raw in ("default via 10.0.2.2 dev eth0 table 1006 proto static metric 99",
                    "0.0.0.0/0 dev dummy0 table local_network",
                    "mystery default dev eth0 table 1006"):
            changed=dict(state,ipv4_routes=raw)
            with self.assertRaisesRegex(ValueError,"usable default"):definitions["validate_offline"](changed)
        actual=dict(state,ipv4_routes="default via 10.0.2.2 dev eth0 table 1006 proto static metric 99")
        row=definitions["default_rows"](actual)[0]
        self.assertEqual(definitions["delete_selector"](row),
            ("ip","-4","route","del","unicast","default","table","1006","via","10.0.2.2","dev","eth0","metric","99","proto","static"))
        v6=dict(state,ipv6_routes="default from 2001:db8::/64 via fe80::1 dev wlan0 table wlan0 proto ra metric 42 expires 24sec pref medium")
        row6=definitions["default_rows"](v6)[0]
        self.assertEqual(definitions["delete_selector"](row6),
            ("ip","-6","route","del","unicast","default","table","wlan0","from","2001:db8::/64","via","fe80::1","dev","wlan0","metric","42","proto","ra"))
        for raw in ("default via 10.0.2.2 dev eth0",
                    "default dev eth0 table main","default dev eth0 table local","default dev eth0 table 255",
                    "mystery default dev eth0 table 1006",
                    "default dev eth0 table 1006 nexthop via 10.0.2.2",
                    "default dev eth0 table 1006;anything"):
            row=definitions["default_rows"](dict(state,ipv4_routes=raw))[0]
            with self.assertRaises(ValueError):definitions["delete_selector"](row)
        # One selector lacks metric; exact equal strings would miss wildcard ambiguity.
        rows=definitions["default_rows"](dict(state,ipv4_routes="default via 10.0.2.2 dev eth0 table 1006\n"+
            "default via 10.0.2.2 dev eth0 table 1006 metric 42"))
        self.assertFalse(definitions["unique_selector"](definitions["delete_selector"](rows[0]),rows))
        named_default=definitions["default_rows"](dict(state,ipv4_routes="default dev eth0 table default"))[0]
        self.assertIn("default",definitions["delete_selector"](named_default)[6:])

    def test_raw_pre_root_diagnostics_preserve_optional_permission_failure(self):
        d=DEFS["INDEPENDENT"];cls=d["RouteDiagnostics"]
        g=cls.observe.__globals__;old=g["adb"]
        def fake(serial,*args):
            if args==("shell","settings","get","global","airplane_mode_on"):return "1"
            if args==("shell","ip","-6","rule","show"):
                raise subprocess.CalledProcessError(1,args,output="RTNETLINK answers: Permission denied")
            return ""
        try:
            g["adb"]=fake
            path=self.root/"route-unprivileged.json";diagnostic=cls(path,"emulator-5554",{})
            pre=diagnostic.observe("before-root")
            d["validate_main_offline"](pre)
            self.assertIsNone(pre["ipv6_rules"])
            saved=json.loads(path.read_text());self.assertIn("Permission denied",saved["events"][0]["output"])
            self.assertTrue(saved["events"][0]["optional_nonroot"])
            with self.assertRaises(subprocess.CalledProcessError):diagnostic.observe("after-root")
            self.assertFalse(json.loads(path.read_text())["events"][-1]["optional_nonroot"])
        finally:g["adb"]=old

    def test_policy_cleanup_mock_exact_once_preserves_terminal_and_rejects_reappearance(self):
        d=DEFS["INDEPENDENT"]
        cls=d["RouteDiagnostics"]
        globals_ref=cls.remove_observed.__globals__;old=globals_ref["adb"]
        terminal="unreachable default table 97 proto static metric 1024"
        route="default via 10.0.2.2 dev eth0 table 1006 proto static"
        state={"airplane":"1","main_ipv4":"","main_ipv6":"","ipv4_rules":"","ipv6_rules":"",
            "ipv4_routes":route+"\n"+terminal,"ipv6_routes":""}
        queries={tuple(v):k for k,v in d["ROUTE_QUERIES"].items()}
        commands=[]
        def fake(serial,*args):
            self.assertEqual(serial,"emulator-5554")
            if args==("shell","id","-u"):return "0"
            if args==("shell","getprop","ro.kernel.qemu"):return "1"
            if args[0]=="shell" and tuple(args[1:]) in queries:return state[queries[tuple(args[1:])]]
            if args[:4]==("shell","ip","-4","route"):
                self.assertEqual(args[4:],("del","unicast","default","table","1006","via","10.0.2.2","dev","eth0","proto","static"))
                commands.append(args);state["ipv4_routes"]=terminal;return ""
            raise AssertionError(args)
        try:
            globals_ref["adb"]=fake
            diagnostics=cls(self.root/"route-mock.json","emulator-5554",{})
            initial=diagnostics.observe("after-root")
            diagnostics.remove_observed(initial)
            self.assertEqual(len(commands),1)
            proof=json.loads((self.root/"route-mock.json").read_text())
            self.assertEqual(proof["states"]["delete-0-before"]["ipv4_routes"],route+"\n"+terminal)
            self.assertEqual(proof["states"]["delete-0-after"]["ipv4_routes"],terminal)
            self.assertEqual(proof["states"]["root-after-remediation"]["ipv4_routes"],terminal)
            # A blocked terminal default / table-default route produces zero mutations.
            commands.clear();diagnostics.remove_observed(diagnostics.observe("second"))
            self.assertEqual(commands,[])
            state["ipv4_routes"]=route
            def no_root(serial,*args):
                if args==("shell","id","-u"):return "2000"
                return fake(serial,*args)
            globals_ref["adb"]=no_root
            with self.assertRaisesRegex(ValueError,"root/disposable"):diagnostics.remove_observed(diagnostics.observe("nonroot"))
            self.assertEqual(commands,[])
            def reappear(serial,*args):
                result=fake(serial,*args)
                if args[:4]==("shell","ip","-4","route"):
                    state["ipv4_routes"]=route
                return result
            globals_ref["adb"]=reappear
            with self.assertRaisesRegex(ValueError,"reappearance"):diagnostics.remove_observed(diagnostics.observe("reappear"))
            self.assertEqual(len(commands),1)
        finally:globals_ref["adb"]=old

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
