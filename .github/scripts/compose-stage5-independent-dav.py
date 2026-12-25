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
import ipaddress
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
        self.wire = []
        self.name = None
        self.lock = threading.Lock()

    def get(self):
        return (self.directory / "stored-protected.zip").read_bytes()

    def handler(self):
        fixture = self
        class Handler(http.server.BaseHTTPRequestHandler):
            protocol_version="HTTP/1.1"

            def log_message(self, *_):
                # Never log credentials, raw request or body.
                pass

            def read_body(self, limit):
                assert self.headers.get("Transfer-Encoding") is None
                raw=self.headers.get_all("Content-Length",[])
                assert len(raw)<=1 and (not raw or re.fullmatch(r"[0-9]{1,10}",raw[0]))
                size=int(raw[0]) if raw else 0
                assert 0<=size<=limit
                body=self.rfile.read(size)
                self.observed["body_read_bytes"]=len(body)
                assert len(body)==size
                return body

            def answer(self, status, body=b"", headers=None):
                # The fixture intentionally does not reuse TCP connections.
                # Its former default HTTP/1.0 response implicitly closed while
                # the actual app sent Connection: Keep-Alive. Explicitly
                # frame every HTTP/1.1 response and truthfully announce close.
                self.close_connection=True
                self.observed["response_status"]=status
                self.observed["response_bytes"]=len(body)
                self.observed["response_started"]=True
                self.send_response(status)
                for key,val in (headers or {}).items():
                    self.send_header(key,val)
                self.send_header("Content-Length",str(len(body)))
                self.send_header("Connection","close")
                self.end_headers()
                if body and self.command!="HEAD":
                    self.wfile.write(body)
                self.wfile.flush()
                self.observed["response_flushed"]=True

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
                            self.read_body(0)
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
                suffix=self.path.removeprefix(fixture.root)
                raw=self.headers.get_all("Content-Length",[])
                declared=int(raw[0]) if len(raw)==1 and re.fullmatch(r"[0-9]{1,10}",raw[0]) else (0 if not raw else None)
                self.observed={"method":self.command if self.command in ("PROPFIND","PUT","GET","HEAD","MKCOL","DELETE","POST","OPTIONS","PATCH","COPY","MOVE","LOCK","UNLOCK")else "other",
                    "route":"root" if self.path==fixture.root else "object" if self.path.startswith(fixture.root) and NAME.fullmatch(suffix) else "outside",
                    "request_protocol":self.request_version if self.request_version in ("HTTP/1.0","HTTP/1.1") else "other",
                    "declared_request_bytes":declared,"body_read_bytes":None,
                    "response_protocol":"HTTP/1.1","response_connection":"close",
                    "response_status":None,"response_bytes":None,"response_started":False,"response_flushed":False}
                with fixture.lock:
                    fixture.wire.append(self.observed)
                try:
                    self.dispatch()
                except Exception as error:
                    self.observed["failure"]=type(error).__name__ if type(error).__name__ in (
                        "BrokenPipeError","ConnectionResetError","TimeoutError","OSError","AssertionError","ValueError") else "other"
                    self.close_connection=True
                    with fixture.lock:
                        self.event(500)
                    # Never append a second HTTP response to a partially
                    # transmitted original response on this connection.
                    if not self.observed["response_started"]:
                        try:self.answer(500)
                        except OSError:pass

            do_PROPFIND = do_PUT = do_GET = do_MKCOL = do_DELETE = do_HEAD = do_POST = safe_dispatch
            do_OPTIONS = do_PATCH = do_COPY = do_MOVE = do_LOCK = do_UNLOCK = safe_dispatch
        return Handler

ADB_FAILURE_LOG=None

def failure_output(error):
    output=error.output
    if isinstance(output,bytes):return output.decode("utf-8",errors="replace")
    return output or ""

def failure_record(error,command):
    return {"command":list(command),"returncode":error.returncode if isinstance(error,subprocess.CalledProcessError) else None,
            "timed_out":isinstance(error,subprocess.TimeoutExpired),"output":failure_output(error)}

def adb(serial, *command):
    cmd=["adb","-s",serial,*command]
    try:
        return subprocess.run(cmd,check=True,
            stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,timeout=240).stdout
    except (subprocess.CalledProcessError,subprocess.TimeoutExpired) as error:
        # Official disposable synthetic fixture only; commands contain no
        # user credentials. Retain the actual subprocess result before raising.
        if ADB_FAILURE_LOG is not None:
            with ADB_FAILURE_LOG.open("a") as log:
                log.write(json.dumps(failure_record(error,cmd))+"\n")
        raise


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
    runner=TEST_PACKAGE+"/androidx.test.runner.AndroidJUnitRunner"
    exit_path=output.with_suffix(".exit.json")
    try:
        log=adb(serial,*cmd,runner)
    except (subprocess.CalledProcessError,subprocess.TimeoutExpired) as error:
        result=failure_record(error,["adb","-s",serial,*cmd,runner])
        if isinstance(error.output,bytes):output.write_bytes(error.output)
        else:output.write_text(result["output"])
        exit_path.write_text(json.dumps(result,indent=2))
        raise
    output.write_text(log)
    exit_path.write_text(json.dumps({"returncode":0,"timed_out":False},indent=2))
    return test_result(log,owner)


PRE_ROOT_OPTIONAL={"ipv4_routes","ipv6_routes","ipv4_rules","ipv6_rules"}
ROUTE_QUERIES={
    "airplane":("settings","get","global","airplane_mode_on"),
    "main_ipv4":("ip","-4","route","show","default"),
    "main_ipv6":("ip","-6","route","show","default"),
    "ipv4_routes":("ip","-4","route","show","table","all"),
    "ipv6_routes":("ip","-6","route","show","table","all"),
    "ipv4_rules":("ip","-4","rule","show"),
    "ipv6_rules":("ip","-6","rule","show"),
}
BLOCKED_ROUTE_TYPES={"unreachable","prohibit","blackhole","throw"}

def offline_state(serial):
    return {key:adb(serial,"shell",*command).strip() for key,command in ROUTE_QUERIES.items()}

def default_rows(state, usable_only=True):
    """Only the actual destination prefix, NEVER a token 'default' in a
    table name or another attribute. Handle both display spellings of /0."""
    rows=[]
    for family in ("ipv4_routes","ipv6_routes"):
        for raw in state[family].splitlines():
            words=raw.split()
            if not words:
                continue
            destinations=("default","0.0.0.0/0") if family=="ipv4_routes" else ("default","::/0")
            if words[0] in destinations:
                route_type="unicast";offset=0
            elif len(words)>1 and words[1] in destinations:
                # Unknown type followed by actual default is still unsafe,
                # never an exemption. delete_selector refuses non-unicast.
                route_type=words[0];offset=1
            else:
                continue
            dest=words[offset]
            if usable_only and route_type in BLOCKED_ROUTE_TYPES:
                continue
            rows.append({"family":family,"type":route_type,"raw":raw,"args":words[offset+1:]})
    return rows

def validate_main_offline(state):
    require(state["airplane"]=="1","guest airplane safety lost")
    # Retain the original official main-table checks verbatim. A newly
    # exposed main default is not eligible for policy-table remediation.
    require(not state["main_ipv4"] and not state["main_ipv6"],"guest main-table offline gate lost")

def validate_offline(state):
    validate_main_offline(state)
    require(not default_rows(state),"guest has usable default route in some table")

def route_key(row):
    # Ignore only the elapsed timer on dynamic RA routes. Never normalize
    # away gateway/device/table/source/metric or a destination itself.
    words=row["args"];stable=[];i=0
    while i<len(words):
        if words[i]=="expires" and i+1<len(words) and re.fullmatch(r"[0-9]+sec",words[i+1]):
            i+=2
        else:
            stable.append(words[i]);i+=1
    return (row["family"],row["type"],tuple(stable))

def delete_selector(row):
    """Parse an allowlisted single unicast route, not a shell command.
    All selectors come from an observed /0 row. Ambiguous/multipath/unknown
    routes are a blocker. Restrict to explicit non-main, non-local table."""
    require(row["type"]=="unicast","unsupported default route type; refusing deletion")
    family=row["family"];version=4 if family=="ipv4_routes" else 6
    words=row["args"];values={};i=0
    flags={"onlink","linkdown","offload","trap","dead","cache","notify"}
    scalar={"table","from","dev","metric","proto","scope","src","pref","expires",
            "mtu","advmss","hoplimit","rtt","rttvar","cwnd","initcwnd","initrwnd"}
    while i<len(words):
        name=words[i]
        if name in flags:
            i+=1;continue
        require(name in scalar or name=="via",f"unsupported default route attribute: {name}")
        require(name not in values and i+1<len(words),"ambiguous default route attribute")
        if name=="via" and words[i+1] in ("inet","inet6"):
            require(i+2<len(words),"missing default gateway")
            values[name]=(words[i+1],words[i+2]);i+=3
        else:
            values[name]=(words[i+1],);i+=2
    table=values.get("table",("",))[0]
    require(re.fullmatch(r"[A-Za-z0-9_.-]{1,32}",table) and table.lower() not in
            ("all","0","unspec","main","254","local","255"),"default is not in an explicit eligible policy table")
    if table.isdigit():
        require(1<=int(table)<=4294967295,"invalid policy table")
    require("dev" in values or "via" in values,"default target has no exact gateway or interface")
    def integer(name):
        value=values[name][0]
        require(re.fullmatch(r"[0-9]{1,10}",value) and int(value)<=4294967295,"invalid route metric")
    def literal(value,expected_version):
        try: addr=ipaddress.ip_address(value)
        except ValueError: raise ValueError("invalid route gateway/address") from None
        require(addr.version==expected_version and re.fullmatch(r"[0-9A-Fa-f:.%A-Za-z0-9_-]+",value),
                "invalid route address family")
    if "via" in values:
        via=values["via"]
        literal(via[-1],6 if len(via)==2 and via[0]=="inet6" else 4 if len(via)==2 else version)
    if "dev" in values:
        require(re.fullmatch(r"[A-Za-z0-9_.:@-]{1,32}",values["dev"][0]),"invalid route device")
    if "from" in values:
        value=values["from"][0]
        if value!="all":
            try: prefix=ipaddress.ip_network(value,strict=False)
            except ValueError: raise ValueError("invalid source-specific route prefix") from None
            require(prefix.version==version and re.fullmatch(r"[0-9a-fA-F:./]+",value),"invalid source-specific address family")
    if "metric" in values: integer("metric")
    if "proto" in values:
        require(re.fullmatch(r"[A-Za-z0-9_.-]{1,32}",values["proto"][0]),"invalid route protocol")
    # Attributes such as pref/src/expires do not identify the route delete;
    # the caller checks this selector maps to exactly one observed route.
    command=["ip",f"-{version}","route","del","unicast","default","table",table]
    for name in ("from","via","dev","metric","proto"):
        if name in values:command.extend([name,*values[name]])
    return tuple(command)

def matches_selector(selector, candidate):
    """A deletion that omits metric/proto/source etc may be less specific
    than another route's selector. Reject subset ambiguity, not just equal
    command tuples, before a kernel deletion."""
    if selector[:6]!=candidate[:6]:
        return False
    def attributes(command):
        result={};i=6
        while i<len(command):
            name=command[i];length=2 if name=="via" and command[i+1] in ("inet","inet6") else 1
            result[name]=command[i+1:i+1+length];i+=1+length
        return result
    wanted=attributes(selector);other=attributes(candidate)
    return all(other.get(key)==value for key,value in wanted.items())

def unique_selector(selector, rows):
    return sum(matches_selector(selector,delete_selector(row)) for row in rows)==1

class RouteDiagnostics:
    """Persist raw routing evidence before any validation that can fail.
    Commands are fixed queries or a validated exact observed route deletion."""
    def __init__(self,path,serial,proof):
        self.path=path;self.serial=serial
        self.data={"serial":serial,"identity":proof,"states":{},"deletions":[],"events":[]}
        self.save()
    def save(self):
        temporary=self.path.with_suffix(".tmp")
        temporary.write_text(json.dumps(self.data,indent=2))
        temporary.replace(self.path)
    def observe(self,label):
        state={}
        self.data["states"][label]=state
        self.save()
        for key,command in ROUTE_QUERIES.items():
            try:state[key]=adb(self.serial,"shell",*command).strip()
            except (subprocess.CalledProcessError,subprocess.TimeoutExpired) as error:
                output=error.output
                if isinstance(output,bytes):output=output.decode(errors="replace")
                output=output or ""
                # Unprivileged Android may refuse policy-rule/table diagnostics.
                # Record the refusal, never represent it as an empty table.
                # Original main/air checks are always mandatory; after root
                # ALL queries must succeed before any route/app operation.
                optional=(label=="before-root" and key in PRE_ROOT_OPTIONAL and
                          isinstance(error,subprocess.CalledProcessError))
                self.data["events"].append({"state":label,"query":key,"error":str(error),"output":output,
                    "optional_nonroot":optional})
                state[key]=None
                self.save()
                if not optional:raise
            self.save()
        return state
    def remove_observed(self,initial):
        validate_main_offline(initial)
        pending=default_rows(initial)
        require(len(pending)<=32,"too many observed usable defaults; refusing broad cleanup")
        initial_keys={route_key(row) for row in pending}
        require(len(initial_keys)==len(pending),"duplicate observed defaults; ambiguous")
        # Prevalidate the full plan before the first mutation. Do not delete
        # one route and discover that another default has unsupported syntax.
        selectors=[delete_selector(row) for row in pending]
        require(all(unique_selector(selector,pending) for selector in selectors),"ambiguous default route deletion selector")
        current=initial
        for ordinal,original in enumerate(pending):
            available=default_rows(current)
            live_keys={route_key(row) for row in available}
            require(live_keys<=initial_keys,"new usable default route appeared; refusing repeated cleanup")
            initial_keys.intersection_update(live_keys)
            matching=[row for row in available if route_key(row)==route_key(original)]
            if not matching:
                self.data["events"].append({"observed":original["raw"],"state":"already disappeared without deletion"})
                self.save();continue
            require(len(matching)==1,"duplicate live route")
            row=matching[0];selector=delete_selector(row)
            require(unique_selector(selector,available),"live deletion selector is ambiguous")
            require(adb(self.serial,"shell","id","-u").strip()=="0" and
                    adb(self.serial,"shell","getprop","ro.kernel.qemu").strip()=="1",
                    "root/disposable emulator proof lost before deletion")
            # Recheck immediately before executing the exact recorded command.
            before=self.observe(f"delete-{ordinal}-before");validate_main_offline(before)
            live=default_rows(before)
            keys={route_key(r) for r in live}
            require(keys<=initial_keys,"new or reappearing usable route before deletion")
            initial_keys.intersection_update(keys)
            current_candidates=[r for r in live if route_key(r)==route_key(row)]
            if not current_candidates:
                self.data["events"].append({"observed":row["raw"],"state":"disappeared immediately before deletion"})
                self.save();current=before;continue
            require(len(current_candidates)==1,"duplicate live route before deletion")
            current_row=current_candidates[0]
            require(delete_selector(current_row)==selector and unique_selector(selector,live),
                    "route deletion selector changed")
            record={"family":row["family"],"observed":current_row["raw"],"command":list(selector),
                    "before":f"delete-{ordinal}-before","after":f"delete-{ordinal}-after"}
            self.data["deletions"].append(record);self.save()
            try:
                record["output"]=adb(self.serial,"shell",*selector);record["status"]=0
            except (subprocess.CalledProcessError,subprocess.TimeoutExpired) as error:
                output=error.output
                if isinstance(output,bytes):output=output.decode(errors="replace")
                record["output"]=output;record["error"]=str(error)
                self.save()
                self.observe(record["after"])
                raise
            self.save()
            current=self.observe(record["after"]);validate_main_offline(current)
            after_keys={route_key(r) for r in default_rows(current)}
            blocked_before={route_key(r) for r in default_rows(before,False) if r["type"] in BLOCKED_ROUTE_TYPES}
            blocked_after={route_key(r) for r in default_rows(current,False) if r["type"] in BLOCKED_ROUTE_TYPES}
            require(route_key(row) not in after_keys and after_keys==keys-{route_key(row)} and blocked_before<=blocked_after,
                    "unexpected default route change/removal or reappearance")
            initial_keys.remove(route_key(row))
        result=self.observe("root-after-remediation")
        validate_offline(result)
        return result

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
        self.created=[];self.hooks=[];self.states={};self.commands=[]
    def rule(self, family, *parts):
        cmd=["shell",family,"-w","5",*parts]
        try:
            output=adb(self.serial,*cmd)
        except (subprocess.CalledProcessError,subprocess.TimeoutExpired) as error:
            self.commands.append(failure_record(error,["adb","-s",self.serial,*cmd]))
            raise
        self.commands.append({"command":["adb","-s",self.serial,*cmd],"returncode":0,
                              "timed_out":False,"output":output})
        return output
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
    def snapshot(self,label,route_state):
        # Record progressively before validation. A failed readback is not
        # an empty rule set and must not discard preceding real evidence.
        value={"network":route_state}
        self.states[label]=value
        value["target_uids"]=sorted({package_uid(self.serial,PACKAGE),package_uid(self.serial,TEST_PACKAGE)})
        require(value["target_uids"]==self.uids,"package UID changed after fence")
        value["uid"]=int(adb(self.serial,"shell","id","-u").strip())
        for family in ("iptables","ip6tables"):
            value[family]={}
            value[family]["output"]=self.rule(family,"-S","OUTPUT")
            value[family]["chain"]=self.rule(family,"-S",self.chain)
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

def verify_route_diagnostics(root,proof,fence):
    data=json.loads((root/"route-diagnostics.json").read_text())
    require(data["serial"]==fence["serial"] and data["identity"]==proof,"wrong route diagnostic identity")
    states=data["states"]
    require(set(("before-root","after-root","root-after-remediation","before-A","after-A","before-B","after-B","after-fence-cleanup"))<=set(states),
            "missing route diagnostics")
    for label in ("before-root","after-root"):
        validate_main_offline(states[label])
    for label in ("root-after-remediation","before-A","after-A","before-B","after-B","after-fence-cleanup"):
        validate_offline(states[label])
    for label in ("before-A","after-A","before-B","after-B"):
        require(states[label]==fence["states"][label]["network"],"route snapshot differs from actual fence state")
    observed=default_rows(states["after-root"]);remaining={route_key(r) for r in observed}
    monotonic=remaining.copy()
    for label,state in states.items():
        if label.startswith("delete-") or label=="root-after-remediation":
            current={route_key(r) for r in default_rows(state)}
            require(current<=monotonic,"new/reappearing policy default in diagnostic sequence")
            monotonic=current
    require(len(observed)<=32 and len(remaining)==len(observed),"invalid original policy defaults")
    planned=[delete_selector(r) for r in observed]
    require(all(unique_selector(selector,observed) for selector in planned),"ambiguous original route selectors")
    require(len(data["deletions"])<=len(observed),"extra route removals")
    for deletion in data["deletions"]:
        require(deletion.get("status")==0 and "error" not in deletion,"route delete failed")
        before=states[deletion["before"]];after=states[deletion["after"]]
        validate_main_offline(before);validate_main_offline(after)
        live=default_rows(before);keys={route_key(r) for r in live}
        require(keys<=remaining,"new or reappearing default in diagnostic")
        matches=[r for r in live if r["family"]==deletion["family"] and r["raw"]==deletion["observed"]]
        require(len(matches)==1,"route removal not tied to one observed default")
        selector=delete_selector(matches[0])
        require(list(selector)==deletion["command"] and unique_selector(selector,live),
                "route removal selector mismatch")
        after_keys={route_key(r) for r in default_rows(after)}
        blocked_before={route_key(r) for r in default_rows(before,False) if r["type"] in BLOCKED_ROUTE_TYPES}
        blocked_after={route_key(r) for r in default_rows(after,False) if r["type"] in BLOCKED_ROUTE_TYPES}
        require(after_keys==keys-{route_key(matches[0])} and blocked_before<=blocked_after,
                "unexpected policy default change")
        remaining=after_keys
    require(not any("adb-root-error" in e or ("error" in e and not (
        e.get("optional_nonroot") is True and e.get("state")=="before-root" and e.get("query") in PRE_ROOT_OPTIONAL
        and states["before-root"].get(e["query"]) is None))for e in data["events"]),"failed route diagnostic recorded")

def verify_evidence(root,proof):
    for owner in ("A","B"):
        require(json.loads((root/f"owner-{owner}.exit.json").read_text())=={"returncode":0,"timed_out":False},
                "independent Android adb command did not complete")
    error_log=root/"runner-adb-errors.jsonl"
    if error_log.exists():
        # Only exact optional unprivileged route diagnostics may have nonzero
        # command status; every other adb command failure is fatal.
        diagnostics=json.loads((root/"route-diagnostics.json").read_text())
        optional=[e for e in diagnostics["events"] if e.get("optional_nonroot") is True]
        errors=[json.loads(line) for line in error_log.read_text().splitlines()]
        require(len(errors)==len(optional),"unexpected runner adb error")
        for error,event in zip(errors,optional):
            require(error["command"]==["adb","-s",diagnostics["serial"],"shell",*ROUTE_QUERIES[event["query"]]]
                    and error["timed_out"] is False and error["output"]==event["output"],
                    "adb failure not the recorded optional pre-root query")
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
    wire=json.loads((root/"wire.json").read_text())
    require(len(wire)==4,"unexpected host wire request count")
    for record,event,route in zip(wire,events,("root","object","root","object")):
        require(record["method"]==event["method"] and record["route"]==route and
            record["request_protocol"]=="HTTP/1.1" and
            isinstance(record["declared_request_bytes"],int) and
            record["declared_request_bytes"]==record["body_read_bytes"] and
            record["response_protocol"]=="HTTP/1.1" and record["response_connection"]=="close" and
            record["response_status"]==event["status"] and record["response_started"] is True and
            record["response_flushed"] is True and isinstance(record["response_bytes"],int) and
            "failure" not in record,"incomplete host wire/body framing")
    require(wire[1]["body_read_bytes"]==(root/"stored-protected.zip").stat().st_size and
        wire[3]["response_bytes"]==(root/"stored-protected.zip").stat().st_size,
        "host wire bytes differ from stored archive")
    require(0<(root/"stored-protected.zip").stat().st_size<=MAX,"stored archive size invalid")
    require(digest((root/"stored-protected.zip").read_bytes())==sha,"stored archive SHA mismatch")
    require(set(fence["states"])=={"before-A","after-A","before-B","after-B"} and
            1<=len(fence["uids"])<=2 and fence["uids"]==sorted(set(fence["uids"])) and
            all(isinstance(uid,int) and uid>=10000 for uid in fence["uids"]),"missing fence sequence")
    for state in fence["states"].values():
        validate_fence(state,fence["port"],fence["uids"],fence["chain"])
    require(all(entry.get("returncode")==0 and entry.get("timed_out") is False for entry in fence.get("commands",[])),
            "failed firewall command recorded")
    verify_route_diagnostics(root,proof,fence)
    final=json.loads((root/"acceptance.json").read_text())
    require(final=={"source_sha":sha,"stored_sha":sha,"target_sha":sha,
        "independent_installations":2,"physical_emulators":1,"executed_tests":2,"skips":0},
        "inconsistent independent acceptance")
    print("PASS actual WebDAV independent installations A/B 2/2 (one emulator, not two physical devices)")

def main():
    global ADB_FAILURE_LOG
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
    proof=json.loads(args.proof.read_text())
    root=args.evidence.resolve();root.mkdir(mode=0o700)
    ADB_FAILURE_LOG=root/"runner-adb-errors.jsonl"
    routes=RouteDiagnostics(root/"route-diagnostics.json",args.serial,proof)
    pre_root=routes.observe("before-root")
    validate_main_offline(pre_root)
    for path,kind,var in ((args.app_apk,"app","EXPECTED_APK_SHA256"),
                         (args.test_apk,"instrumentation","DEVICE_TEST_APK_SHA256")):
        require(path.stat().st_size==proof[kind]["size"] and
                digest(path.read_bytes())==proof[kind]["sha256"]==os.environ.get(var),"APK proof mismatch")
    for package in (TEST_PACKAGE,PACKAGE):
        adb(args.serial,"shell","am","force-stop",package)
    # Root is needed to prove/enforce an app-UID firewall on this disposable
    # userdebug emulator. Never turn on network as a replacement if unavailable.
    try:
        routes.data["events"].append({"adb-root":adb(args.serial,"root")});routes.save()
        adb(args.serial,"wait-for-device")
    except (subprocess.CalledProcessError,subprocess.TimeoutExpired) as error:
        output=error.output
        if isinstance(output,bytes):output=output.decode(errors="replace")
        routes.data["events"].append({"adb-root-error":str(error),"output":output});routes.save();raise
    rooted=routes.observe("after-root")
    require(adb(args.serial,"shell","id","-u").strip()=="0","offline egress fence needs guest root")
    validate_main_offline(rooted)
    verify_installed(args.serial,proof)
    # Only now, in the verified isolated official guest with the exact
    # installed APK pair and no app running, remove observed policy defaults.
    routes.remove_observed(rooted)
    run=uuid.uuid4().hex;fixture=Fixture(run,root)
    server=http.server.ThreadingHTTPServer(("127.0.0.1",0),fixture.handler())
    port=server.server_address[1]
    thread=threading.Thread(target=server.serve_forever,daemon=True);thread.start()
    reverse_owned=False;fence=None
    try:
        fence=Fence(args.serial,port,run)
        fence.open()
        adb(args.serial,"reverse","--no-rebind",f"tcp:{port}",f"tcp:{port}");reverse_owned=True
        clear_disposable(args.serial);verify_installed(args.serial,proof)
        fence.snapshot("before-A",routes.observe("before-A"))
        a=run_test(args.serial,port,run,"A",{},root/"owner-A.log")
        fence.snapshot("after-A",routes.observe("after-A"))
        source_sha=a["fixture_source_sha"];source_name=a["fixture_source_name"];role_key=a["fixture_role_key"]
        require(re.fullmatch(r"[0-9a-f]{64}",source_sha) and NAME.fullmatch(source_name) and
                re.fullmatch(r"[a-zA-Z0-9_.:-]{1,256}",role_key),"invalid source marker")
        require(source_sha==digest(fixture.get()) and source_name==fixture.name,"source vs stored archive mismatch")
        require([e["method"] for e in fixture.events]==["PROPFIND","PUT"],"unexpected source request")
        clear_disposable(args.serial);verify_installed(args.serial,proof)
        fence.snapshot("before-B",routes.observe("before-B"))
        b=run_test(args.serial,port,run,"B",{"fixture_expected_sha":source_sha,
            "fixture_expected_name":source_name,"fixture_role_key":role_key},root/"owner-B.log")
        fence.snapshot("after-B",routes.observe("after-B"))
        (root/"acceptance.json").write_text(json.dumps({"source_sha":source_sha,"stored_sha":digest(fixture.get()),
            "target_sha":b["fixture_target_sha"],"independent_installations":2,
            "physical_emulators":1,"executed_tests":2,"skips":0},indent=2))
    finally:
        (root/"transport.json").write_text(json.dumps(fixture.events,indent=2))
        (root/"wire.json").write_text(json.dumps(fixture.wire,indent=2))
        try:
            for package in (TEST_PACKAGE,PACKAGE):
                adb(args.serial,"shell","am","force-stop",package)
            if reverse_owned:
                adb(args.serial,"reverse","--remove",f"tcp:{port}")
            if fence is not None:fence.close()
            validate_offline(routes.observe("after-fence-cleanup"))
        finally:
            # Keep even a partial snapshot, all exact firewall commands and
            # their actual result (including cleanup errors).
            (root/"fence.json").write_text(json.dumps({"serial":args.serial,"run":run,"port":port,
                "chain":fence.chain if fence is not None else "LGC5_"+run[:12],
                "uids":fence.uids if fence is not None else [],"identity":proof,
                "states":fence.states if fence is not None else {},
                "commands":fence.commands if fence is not None else []},indent=2))
            server.shutdown();server.server_close()
    verify_evidence(root,proof)

if __name__=="__main__":
    main()
