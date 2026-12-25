#!/usr/bin/env python3
"""Isolated loopback-only WebDAV fixture and independent-install test runner.

Explicitly disposable emulator only; never run against an attached personal
device. Official Stage5 CI-only, already verified and installed app/test APKs.
Guest remains offline; exact target/test UIDs fenced to one adb reverse
loopback port. No Gradle or external service calls.
"""
import argparse
import base64
import hashlib
import http.server
import json
import os
import pathlib
import re
import shlex
import subprocess
import threading
import uuid
import xml.sax.saxutils as xml

PACKAGE = "io.legado.app.tts.test"
TEST_PACKAGE = PACKAGE + ".test"
CLASS = "io.legado.app.help.storage.ProtectedCloudIndependentInstallDeviceTest"
AUTH = "Basic " + base64.b64encode(b"fixture-user:synthetic-fixture-dav").decode()
DATE = "Fri, 25 Dec 2026 12:00:00 GMT"
MAX = 64 * 1024 * 1024
NAME = re.compile(r"backup[0-9]{4}-[0-9]{2}-[0-9]{2}-independent-fixture\.zip")

def digest(data):
    return hashlib.sha256(data).hexdigest()

class Fixture:
    def __init__(self, run, directory):
        self.root = f"/dav/{run}/"
        self.directory = directory
        self.events = []
        self.name = None
        self.lock = threading.Lock()

    def get(self):
        return (self.directory / "stored-protected.zip").read_bytes()

    def handler(self):
        fixture = self
        class Handler(http.server.BaseHTTPRequestHandler):
            def log_message(self, *_):
                # Never log credentials, raw request or body.
                pass

            def read_body(self, limit):
                assert self.headers.get("Transfer-Encoding") is None
                size = int(self.headers.get("Content-Length", "0"))
                assert 0 <= size <= limit
                body = self.rfile.read(size)
                assert len(body) == size
                return body

            def answer(self, status, body=b"", headers=None):
                self.send_response(status)
                for key, val in (headers or {}).items():
                    self.send_header(key, val)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                if body and self.command != "HEAD":
                    self.wfile.write(body)

            def event(self, status, sha=None):
                fixture.events.append({"method": self.command,
                    "path": self.path, "status": status, "sha256": sha})

            def dispatch(self):
                self.connection.settimeout(15)
                with fixture.lock:
                    if self.headers.get("Authorization") != AUTH:
                        self.event(403)
                        return self.answer(403)
                    if self.command == "PROPFIND" and self.path == fixture.root:
                        self.read_body(8192)
                        depth = self.headers.get("Depth")
                        if depth not in ("0", "1"):
                            self.event(400)
                            return self.answer(400)
                        def prop(href, body):
                            return f"<response><href>{xml.escape(href)}</href><propstat><prop>{body}</prop><status>HTTP/1.1 200 OK</status></propstat></response>"
                        entries = prop(fixture.root, "<resourcetype><collection/></resourcetype>")
                        if depth == "1" and fixture.name:
                            data = fixture.get()
                            entries += prop(fixture.root + fixture.name,
                                f"<resourcetype/><getcontentlength>{len(data)}</getcontentlength><getetag>&quot;{digest(data)}&quot;</getetag><getlastmodified>{DATE}</getlastmodified>")
                        self.event(207)
                        return self.answer(207, ('<multistatus xmlns="DAV:">'+entries+'</multistatus>').encode(),
                            {"Content-Type": "application/xml"})
                    suffix = self.path.removeprefix(fixture.root)
                    if self.path.startswith(fixture.root) and NAME.fullmatch(suffix):
                        if self.command == "PUT":
                            if fixture.name:
                                self.event(412)
                                return self.answer(412)
                            data = self.read_body(MAX)
                            if not data or not data.startswith(b"PK"):
                                self.event(400)
                                return self.answer(400)
                            temporary = fixture.directory / "stored-protected.tmp"
                            with temporary.open("xb") as out:
                                out.write(data)
                                out.flush()
                                os.fsync(out.fileno())
                            temporary.rename(fixture.directory / "stored-protected.zip")
                            fixture.name = suffix
                            sha = digest(fixture.get())
                            self.event(201, sha)
                            return self.answer(201, headers={"ETag": '"' + sha + '"'})
                        if self.command == "GET" and suffix == fixture.name:
                            data = fixture.get()
                            sha = digest(data)
                            tag = '"' + sha + '"'
                            if self.headers.get("If-Match") != tag:
                                self.event(412)
                                return self.answer(412)
                            self.event(200, sha)
                            return self.answer(200, data, {"ETag": tag, "Last-Modified": DATE,
                                "Content-Type": "application/zip"})
                    self.event(403)
                    self.answer(403)

            def safe_dispatch(self):
                try:
                    self.dispatch()
                except Exception:
                    with fixture.lock:
                        self.event(500)
                    try:
                        self.answer(500)
                    except OSError:
                        pass

            do_PROPFIND = do_PUT = do_GET = do_MKCOL = do_DELETE = do_HEAD = do_POST = safe_dispatch
            do_OPTIONS = do_PATCH = do_COPY = do_MOVE = do_LOCK = do_UNLOCK = safe_dispatch
        return Handler

def adb(serial, *command):
    return subprocess.run(["adb", "-s", serial, *command], check=True,
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=240).stdout


def require(condition, message):
    if not condition:
        raise ValueError(message)

def test_result(text, owner):
    method = "sourceActualCloudPublish" if owner == "A" else "targetActualCloudRestore"
    keys = ({"fixture_source_sha","fixture_source_name","fixture_role_key"} if owner == "A"
            else {"fixture_target_sha","fixture_target_complete"})
    current = {}; starts = []; passes = []; markers = []; timeline = []
    for line in text.splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key, _, value = line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            require(key not in current, "duplicate status key")
            current[key] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code = int(line.rsplit(" ",1)[1]);timeline.append(code)
            if code == 2:
                require(set(current) == keys, "unexpected fixture marker")
                markers.append(current)
            else:
                require(code in (0,1), "actual independent Android test failed/skipped")
                case = current.get("class","") + "#" + current.get("test","")
                (starts if code == 1 else passes).append(case)
            current = {}
    require(starts == passes == [CLASS+"#"+method] and len(markers) == 1 and timeline==[1,2,0] and not current,
            "missing, extra or duplicate independent Android methods/marker")
    require(re.search(r"^OK \(1 test\)$",text,re.M) and
            re.search(r"^INSTRUMENTATION_CODE: -1$",text,re.M), "instrumentation completion missing")
    require("FAILURES!!!" not in text and "INSTRUMENTATION_FAILED" not in text, "instrumentation failed")
    return markers[0]

def run_test(serial, port, run, owner, extra, output):
    method = "sourceActualCloudPublish" if owner == "A" else "targetActualCloudRestore"
    cmd = ["shell", "am", "instrument", "-w", "-r", "-e", "class", CLASS+"#"+method,
        "-e", "independent_fixture", "disposable-emulator-only", "-e", "fixture_run", run,
        "-e", "fixture_owner", owner, "-e", "fixture_port", str(port)]
    for key, value in extra.items():
        cmd += ["-e", key, value]
    log = adb(serial, *cmd, TEST_PACKAGE+"/androidx.test.runner.AndroidJUnitRunner")
    output.write_text(log)
    return test_result(log,owner)

def offline_state(serial):
    airplane = adb(serial,"shell","settings","get","global","airplane_mode_on").strip()
    ipv4 = adb(serial,"shell","ip","-4","route","show","table","all").strip()
    ipv6 = adb(serial,"shell","ip","-6","route","show","table","all").strip()
    return {"airplane":airplane,"ipv4_routes":ipv4,"ipv6_routes":ipv6}

def validate_offline(state):
    require(state["airplane"]=="1","guest airplane safety lost")
    for family in ("ipv4_routes","ipv6_routes"):
        for line in state[family].splitlines():
            tokens=line.split()
            if "default" in tokens:
                require(tokens[0] in ("unreachable","prohibit","blackhole","throw"),
                        "guest has usable default route in some table")

def package_uid(serial, package):
    output=adb(serial,"shell","cmd","package","list","packages","-U",package)
    values=re.findall(r"^package:"+re.escape(package)+r" uid:([0-9]+)$",output,re.M)
    require(len(values)==1 and int(values[0])>=10000,"invalid synthetic app UID")
    return int(values[0])

def installed_sha(serial,package):
    paths=adb(serial,"shell","pm","path",package).splitlines()
    require(len(paths)==1 and paths[0].startswith("package:/") and paths[0].endswith("/base.apk"),
            "unexpected installed split/base APK")
    # Exact installed artifact bytes, not merely package display/version.
    path=paths[0].removeprefix("package:")
    require(re.fullmatch(r"/[A-Za-z0-9_./=+~-]+",path),"invalid installed APK path")
    return adb(serial,"shell","sha256sum",path).split()[0]

def verify_installed(serial,proof):
    for package,kind in ((PACKAGE,"app"),(TEST_PACKAGE,"instrumentation")):
        require(installed_sha(serial,package)==proof[kind]["sha256"],"installed APK hash mismatch")
    runners=adb(serial,"shell","pm","list","instrumentation").splitlines()
    require(runners.count("instrumentation:"+TEST_PACKAGE+"/androidx.test.runner.AndroidJUnitRunner (target="+PACKAGE+")")==1,
            "unexpected instrumented target/runner identity")

def validate_fence(state,port,uids,chain):
    validate_offline(state["network"])
    require(state["uid"]==0 and state["target_uids"]==uids,"root/fence UID proof missing")
    for family in ("iptables","ip6tables"):
        rules=[shlex.split(line) for line in state[family]["output"].splitlines() if line.startswith("-A OUTPUT ")]
        expected={frozenset(["-A","OUTPUT","-m","owner","--uid-owner",str(uid),"-j",chain]) for uid in uids}
        require(len(rules)>=len(uids) and {frozenset(r) for r in rules[:len(uids)]}==expected,
                "UID guard not first OUTPUT rules")
        entries=[shlex.split(line) for line in state[family]["chain"].splitlines() if line.startswith("-A ")]
        reject=["-A",chain,"-j","REJECT"]
        # iptables -S canonically adds reject-with; it remains a terminal reject.
        require(entries and entries[-1][:4]==reject and
            (len(entries[-1])==4 or (len(entries[-1])==6 and entries[-1][4]=="--reject-with")),
            "missing terminal egress rejection")
        if family=="iptables":
            require(len(entries)==2 and frozenset(entries[0])==frozenset(["-A",chain,"-d","127.0.0.1/32","-o","lo",
                "-p","tcp","-m","tcp","--dport",str(port),"-j","RETURN"]),"IPv4 loopback allow is not exact")
        else:
            require(len(entries)==1,"IPv6 egress is not denied")

class Fence:
    """Own only a fresh OUTPUT hook/chain for the disposable app and test UIDs.
    No enabling Wi-Fi/data, no network route or existing rules altered.
    Missing root or firewall tooling is a hard blocker, not a fallback.
    """
    def __init__(self,serial,port,run):
        self.serial=serial;self.port=port;self.chain="LGC5_"+run[:12]
        self.uids=sorted({package_uid(serial,PACKAGE),package_uid(serial,TEST_PACKAGE)})
        self.created=[];self.hooks=[]
    def rule(self, family, *parts):
        return adb(self.serial,"shell",family,"-w","5",*parts)
    def open(self):
        for family in ("iptables","ip6tables"):
            self.rule(family,"-N",self.chain);self.created.append(family)
            if family=="iptables":
                self.rule(family,"-A",self.chain,"-o","lo","-d","127.0.0.1/32","-p","tcp",
                          "--dport",str(self.port),"-j","RETURN")
            self.rule(family,"-A",self.chain,"-j","REJECT")
            for uid in self.uids:
                self.rule(family,"-I","OUTPUT","1","-m","owner","--uid-owner",str(uid),"-j",self.chain)
                self.hooks.append((family,uid))
    def snapshot(self):
        require(sorted({package_uid(self.serial,PACKAGE),package_uid(self.serial,TEST_PACKAGE)})==self.uids,
                "package UID changed after fence")
        value={"network":offline_state(self.serial),"uid":int(adb(self.serial,"shell","id","-u").strip()),"target_uids":self.uids}
        for family in ("iptables","ip6tables"):
            value[family]={"output":self.rule(family,"-S","OUTPUT"),
                           "chain":self.rule(family,"-S",self.chain)}
        validate_fence(value,self.port,self.uids,self.chain)
        return value
    def close(self):
        for family,uid in reversed(self.hooks):
            self.rule(family,"-D","OUTPUT","-m","owner","--uid-owner",str(uid),"-j",self.chain)
        for family in reversed(self.created):
            self.rule(family,"-F",self.chain)
            self.rule(family,"-X",self.chain)

def clear_disposable(serial):
    for package in (TEST_PACKAGE,PACKAGE):
        adb(serial,"shell","am","force-stop",package)
        require(adb(serial,"shell","pm","clear",package).strip()=="Success","fresh owner clear failed")

def verify_evidence(root,proof):
    a=test_result((root/"owner-A.log").read_text(),"A")
    b=test_result((root/"owner-B.log").read_text(),"B")
    sha=a["fixture_source_sha"];name=a["fixture_source_name"]
    require(re.fullmatch(r"[0-9a-f]{64}",sha) and NAME.fullmatch(name),"invalid source identity")
    require(re.fullmatch(r"[a-zA-Z0-9_.:-]{1,256}",a["fixture_role_key"]),"invalid source role evidence")
    require(b=={"fixture_target_sha":sha,"fixture_target_complete":"1"},"target SHA/completion mismatch")
    events=json.loads((root/"transport.json").read_text())
    fence=json.loads((root/"fence.json").read_text())
    require(fence["identity"]==proof and re.fullmatch(r"emulator-[0-9]+",fence["serial"]) and
            re.fullmatch(r"[0-9a-f]{32}",fence["run"]) and
            fence["chain"]=="LGC5_"+fence["run"][:12] and 1024<=fence["port"]<=65535,
            "wrong build/fixture identity")
    root_path="/dav/"+fence["run"]+"/"
    require(events==[
        {"method":"PROPFIND","path":root_path,"status":207,"sha256":None},
        {"method":"PUT","path":root_path+name,"status":201,"sha256":sha},
        {"method":"PROPFIND","path":root_path,"status":207,"sha256":None},
        {"method":"GET","path":root_path+name,"status":200,"sha256":sha}],
        "unexpected transport request or digest")
    require(0<(root/"stored-protected.zip").stat().st_size<=MAX,"stored archive size invalid")
    require(digest((root/"stored-protected.zip").read_bytes())==sha,"stored archive SHA mismatch")
    require(set(fence["states"])=={"before-A","after-A","before-B","after-B"} and
            1<=len(fence["uids"])<=2 and fence["uids"]==sorted(set(fence["uids"])) and
            all(isinstance(uid,int) and uid>=10000 for uid in fence["uids"]),"missing fence sequence")
    for state in fence["states"].values():
        validate_fence(state,fence["port"],fence["uids"],fence["chain"])
    final=json.loads((root/"acceptance.json").read_text())
    require(final=={"source_sha":sha,"stored_sha":sha,"target_sha":sha,
        "independent_installations":2,"physical_emulators":1,"executed_tests":2,"skips":0},
        "inconsistent independent acceptance")
    print("PASS actual WebDAV independent installations A/B 2/2 (one emulator, not two physical devices)")

def main():
    if not __debug__:
        raise RuntimeError("Do not disable fixture assertions")
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial",required=True)
    parser.add_argument("--app-apk",type=pathlib.Path,required=True)
    parser.add_argument("--test-apk",type=pathlib.Path,required=True)
    parser.add_argument("--proof",type=pathlib.Path,required=True)
    parser.add_argument("--evidence",type=pathlib.Path,required=True)
    args=parser.parse_args()
    require(os.environ.get("GITHUB_ACTIONS")=="true" and os.environ.get("PKG")==PACKAGE,"official CI-only gate")
    require(re.fullmatch(r"emulator-[0-9]+",args.serial),"not an emulator serial")
    require(adb(args.serial,"shell","getprop","ro.kernel.qemu").strip()=="1","not an emulator guest")
    validate_offline(offline_state(args.serial))
    proof=json.loads(args.proof.read_text())
    for path,kind,var in ((args.app_apk,"app","EXPECTED_APK_SHA256"),
                         (args.test_apk,"instrumentation","DEVICE_TEST_APK_SHA256")):
        require(path.stat().st_size==proof[kind]["size"] and
                digest(path.read_bytes())==proof[kind]["sha256"]==os.environ.get(var),"APK proof mismatch")
    for package in (TEST_PACKAGE,PACKAGE):
        adb(args.serial,"shell","am","force-stop",package)
    # Root is needed to prove/enforce an app-UID firewall on this disposable
    # userdebug emulator. Never turn on network as a replacement if unavailable.
    adb(args.serial,"root")
    adb(args.serial,"wait-for-device")
    require(adb(args.serial,"shell","id","-u").strip()=="0","offline egress fence needs guest root")
    validate_offline(offline_state(args.serial))
    verify_installed(args.serial,proof)
    root=args.evidence.resolve();root.mkdir(mode=0o700)
    run=uuid.uuid4().hex;fixture=Fixture(run,root)
    server=http.server.ThreadingHTTPServer(("127.0.0.1",0),fixture.handler())
    port=server.server_address[1]
    thread=threading.Thread(target=server.serve_forever,daemon=True);thread.start()
    reverse_owned=False;fence=Fence(args.serial,port,run);states={}
    try:
        fence.open()
        adb(args.serial,"reverse","--no-rebind",f"tcp:{port}",f"tcp:{port}");reverse_owned=True
        clear_disposable(args.serial);verify_installed(args.serial,proof)
        states["before-A"]=fence.snapshot()
        a=run_test(args.serial,port,run,"A",{},root/"owner-A.log")
        states["after-A"]=fence.snapshot()
        source_sha=a["fixture_source_sha"];source_name=a["fixture_source_name"];role_key=a["fixture_role_key"]
        require(re.fullmatch(r"[0-9a-f]{64}",source_sha) and NAME.fullmatch(source_name) and
                re.fullmatch(r"[a-zA-Z0-9_.:-]{1,256}",role_key),"invalid source marker")
        require(source_sha==digest(fixture.get()) and source_name==fixture.name,"source vs stored archive mismatch")
        require([e["method"] for e in fixture.events]==["PROPFIND","PUT"],"unexpected source request")
        clear_disposable(args.serial);verify_installed(args.serial,proof)
        states["before-B"]=fence.snapshot()
        b=run_test(args.serial,port,run,"B",{"fixture_expected_sha":source_sha,
            "fixture_expected_name":source_name,"fixture_role_key":role_key},root/"owner-B.log")
        states["after-B"]=fence.snapshot()
        (root/"acceptance.json").write_text(json.dumps({"source_sha":source_sha,"stored_sha":digest(fixture.get()),
            "target_sha":b["fixture_target_sha"],"independent_installations":2,
            "physical_emulators":1,"executed_tests":2,"skips":0},indent=2))
    finally:
        (root/"transport.json").write_text(json.dumps(fixture.events,indent=2))
        (root/"fence.json").write_text(json.dumps({"serial":args.serial,"run":run,"port":port,"chain":fence.chain,"uids":fence.uids,
            "identity":proof,"states":states},indent=2))
        try:
            for package in (TEST_PACKAGE,PACKAGE):
                adb(args.serial,"shell","am","force-stop",package)
            if reverse_owned:
                adb(args.serial,"reverse","--remove",f"tcp:{port}")
            fence.close()
            validate_offline(offline_state(args.serial))
        finally:
            server.shutdown();server.server_close()
    verify_evidence(root,proof)

if __name__=="__main__":
    main()
