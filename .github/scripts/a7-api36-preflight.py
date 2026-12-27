#!/usr/bin/env python3
"""A7 disposable API36 preflight only. No input, setting write, launch, root, or raw capture."""
import hashlib,json,os,pathlib,re,runpy,sys

PKG="io.legado.app.tts.test"
REQUIRED={3,12,13}
WAKE_NAMES={0:"Asleep",1:"Awake",2:"Dreaming",3:"Dozing"}
def read_varint(data,pos):
    value=0
    for i in range(10):
        if pos>=len(data):raise ValueError("TRUNCATED_VARINT")
        octet=data[pos];pos+=1
        if i==9 and octet>1:raise ValueError("VARINT_OVERFLOW")
        value|=(octet&127)<<(7*i)
        if octet<128:
            if i>0 and octet==0:raise ValueError("NONCANONICAL_VARINT")
            return value,pos
    raise ValueError("VARINT_OVERFLOW")
def power_proto(data):
    if data is None:return {"status":"UNAVAILABLE"}
    if not 0<len(data)<=1048576:return {"status":"INVALID_SIZE"}
    fields={};pos=0
    try:
        while pos<len(data):
            tag,pos=read_varint(data,pos)
            field,wire=tag>>3,tag&7
            if not 1<=field<(1<<29):raise ValueError("INVALID_FIELD")
            if field in REQUIRED|{4}:
                if wire!=0 or field in fields:raise ValueError("DUPLICATE_OR_WRONG_WIRE")
                fields[field],pos=read_varint(data,pos)
            elif wire==0:_,pos=read_varint(data,pos)
            elif wire==1:pos+=8
            elif wire==2:size,pos=read_varint(data,pos);pos+=size
            elif wire==5:pos+=4
            else:raise ValueError("UNSUPPORTED_WIRE")
            if pos>len(data):raise ValueError("TRUNCATED_FIELD")
    except ValueError as e:return {"status":"MALFORMED","reason":str(e)}
    if not REQUIRED<=set(fields):return {"status":"MISSING_REQUIRED_FIELDS"}
    if fields[3] not in WAKE_NAMES or fields[12] not in (0,1) or fields[13] not in (0,1) or fields.get(4,0) not in (0,1):
        return {"status":"INVALID_GLOBAL_ENUM"}
    # ProtoOutputStream omits false default bool; field4 absence means false,
    # but no default is accepted for wakefulness, boot completed or system ready.
    return {"status":"VERIFIED","globalWake":WAKE_NAMES[fields[3]],"bootCompleted":bool(fields[12]),
            "systemReady":bool(fields[13]),"changing":bool(fields.get(4,0)),
            "changingFieldPresent":4 in fields}
def text_power(data):
    if data is None:return {"status":"UNAVAILABLE"}
    try:lines=data.decode("utf8","strict").splitlines()
    except UnicodeError:return {"status":"MALFORMED"}
    headers=[i for i,x in enumerate(lines) if x.strip()=="Power Manager State:"]
    fields=[(i,x.strip().removeprefix("mWakefulness=")) for i,x in enumerate(lines) if x.strip().startswith("mWakefulness=")]
    changes=[(i,x.strip().removeprefix("mWakefulnessChanging=")) for i,x in enumerate(lines) if x.strip().startswith("mWakefulnessChanging=")]
    if len(headers)>1 or len(fields)>1 or len(changes)>1:return {"status":"AMBIGUOUS"}
    if not fields:
        if changes and (not headers or changes[0][0]<=headers[0] or changes[0][1] not in ("true","false")):return {"status":"MALFORMED"}
        return {"status":"MISSING_GLOBAL_WAKE","changing":changes[0][1]=="true" if changes else None}
    if len(headers)!=1 or fields[0][0]<=headers[0] or fields[0][1] not in WAKE_NAMES.values():
        return {"status":"MALFORMED"}
    if changes and (changes[0][0]<=headers[0] or changes[0][1] not in ("true","false")):return {"status":"MALFORMED"}
    return {"status":"VERIFIED","globalWake":fields[0][1],"changing":changes[0][1]=="true" if changes else None}
def wake_agreement(proto,text):
    if proto.get("status")!="VERIFIED":return False,"PROTO_UNPROVED"
    if proto["globalWake"]!="Awake" or not proto["bootCompleted"] or not proto["systemReady"] or proto["changing"]:return False,"PROTO_NOT_READY"
    if text["status"] not in ("VERIFIED","UNAVAILABLE","MISSING_GLOBAL_WAKE"):return False,"TEXT_AMBIGUOUS_OR_MALFORMED"
    if "globalWake" in text and text["globalWake"]!=proto["globalWake"]:return False,"TEXT_PROTO_CONFLICT"
    if text.get("changing") is not None and text["changing"]!=proto["changing"]:return False,"TEXT_PROTO_CONFLICT"
    return True,"AGREE" if text["status"]=="VERIFIED" else "AUTHORITATIVE_PROTO_TEXT_UNAVAILABLE_OR_MISSING"
def run(stage,monitor,receipt,prior=None):
    assert stage in ("PREINSTALL","POSTINSTALL","PRELAUNCH","POSTWARM","PREROUTE")
    cap=runpy.run_path(monitor)["bounded_capture"]
    out={"scope":"A7_API36_TYPED_PREFLIGHT_NO_INPUT","stage":stage,"status":"FAIL","checks":{},"firstFailed":None}
    def gate(name,ok):
        assert type(ok) is bool
        out["checks"][name]=ok
        if not ok:
            out["firstFailed"]=name
            raise RuntimeError("PREFLIGHT_REJECTED")
    def text(args,limit=8192,seconds=5):
        data=cap(args,limit=limit,seconds=seconds)
        if data is None:return None
        try:return data.decode("utf8","strict").replace("\r","").strip()
        except UnicodeError:return None
    try:
        gate("GITHUB_ACTIONS",os.environ.get("GITHUB_ACTIONS")=="true" and os.environ.get("EXACT_TARGET_SCOPE")=="search-explore-a7")
        devices=text(["adb","devices"])
        rows=[] if devices is None else devices.splitlines()
        gate("SOLE_DEVICE_LIST",bool(rows and rows[0]=="List of devices attached" and len(rows)==2 and re.fullmatch(r"emulator-\d+\s+device",rows[1])))
        serial=rows[1].split()[0]
        def shell(*args,limit=8192,seconds=5):return text(["adb","-s",serial,"shell",*args],limit,seconds)
        gate("QEMU",shell("getprop","ro.kernel.qemu")=="1")
        gate("API36",shell("getprop","ro.build.version.sdk")=="36")
        gate("USER0",shell("am","get-current-user")=="0")
        gate("UNLOCKED",shell("am","get-started-user-state","0")=="RUNNING_UNLOCKED")
        gate("AIRPLANE",shell("settings","get","global","airplane_mode_on")=="1")
        gate("NO_IPV4_DEFAULT",shell("ip","-4","route","show","default")=="")
        gate("NO_IPV6_DEFAULT",shell("ip","-6","route","show","default")=="")
        policy=shell("dumpsys","window","policy",limit=262144)
        gate("WINDOW_POLICY_CAPTURE",policy is not None)
        secure=re.findall(r"(?m)^\s*secure=(true|false)$",policy)
        showing=re.findall(r"(?m)^\s*showing=(true|false)$",policy)
        gate("KEYGUARD_NONSECURE",secure==["false"])
        gate("KEYGUARD_NOT_SHOWING",showing==["false"])
        proto=power_proto(cap(["adb","-s",serial,"exec-out","dumpsys","power","--proto"],limit=1048576,seconds=5))
        power=text_power(cap(["adb","-s",serial,"shell","dumpsys","power"],limit=262144,seconds=5))
        awake,reason=wake_agreement(proto,power)
        out["globalWakeProof"]={"proto":proto,"text":power,"agreement":reason}
        gate("GLOBAL_WAKE_READY",awake)
        fingerprint=shell("getprop","ro.build.fingerprint")
        boot=shell("cat","/proc/sys/kernel/random/boot_id")
        gate("FINGERPRINT",bool(fingerprint and re.fullmatch(r"[A-Za-z0-9_./:=+-]+",fingerprint)))
        gate("BOOT_ID",bool(boot and re.fullmatch(r"[a-f0-9-]{36}",boot)))
        out["identity"]={"serial":serial,"fingerprint":fingerprint,"bootId":boot}
        if stage!="PREINSTALL":
            gate("PRIOR_EXACT_IDENTITY",isinstance(prior,dict) and prior.get("status")=="PASS" and prior.get("stage")=="PREINSTALL" and prior.get("identity")==out["identity"])
        # Host bytes are exact signed pinned pair; guest path must be a single
        # canonical APK; never print package-path or arbitrary command output.
        for key,sha_key,bytes_key in (("VISUAL_APK","EXPECTED_APK_SHA256","EXPECTED_APK_BYTES"),("VISUAL_TEST_APK","DEVICE_TEST_APK_SHA256","DEVICE_TEST_APK_BYTES")):
            p=pathlib.Path(os.environ[key]);sha=os.environ[sha_key]
            gate("HOST_"+key+"_PIN",bool(re.fullmatch(r"[a-f0-9]{64}",sha) and p.is_file() and not p.is_symlink() and p.stat().st_size==int(os.environ[bytes_key])))
            gate("HOST_"+key+"_HASH",hashlib.sha256(p.read_bytes()).hexdigest()==sha)
        def guest_hash(package,expected,label):
            path=shell("pm","path",package)
            gate(label+"_PATH",bool(path and re.fullmatch(r"package:/data/app/[A-Za-z0-9_./=+~-]+/base\.apk",path)))
            digest=shell("sha256sum",path.removeprefix("package:"),seconds=10)
            gate(label+"_HASH",bool(digest and re.fullmatch(r"[a-f0-9]{64}\s+"+re.escape(path.removeprefix("package:")),digest) and digest.split()[0]==expected))
        guest_hash(PKG,os.environ["EXPECTED_APK_SHA256"],"INSTALLED_APP")
        if stage!="PREINSTALL":guest_hash(PKG+".test",os.environ["DEVICE_TEST_APK_SHA256"],"INSTALLED_TEST")
        gate("SAME_BOOT_FINAL",shell("cat","/proc/sys/kernel/random/boot_id")==boot and shell("getprop","ro.build.fingerprint")==fingerprint)
        out["status"]="PASS"
    except (RuntimeError,OSError,ValueError,KeyError,TypeError,OverflowError,AssertionError):
        if out["firstFailed"] is None:out["firstFailed"]="CAPTURE_OR_VALIDATION_ERROR"
    receipt.write_text(json.dumps(out,indent=2)+"\n",encoding="utf8")
    return 0 if out["status"]=="PASS" else 2
if __name__=="__main__":
    if len(sys.argv)==4 and sys.argv[1]=="WAKE_ONLY":
        assert os.environ.get("GITHUB_ACTIONS")=="true" and os.environ.get("EXACT_TARGET_SCOPE")=="search-explore-a7" and os.environ.get("A7_TYPED_PREFLIGHT")=="1"
        serial,monitor=sys.argv[2:]
        assert re.fullmatch(r"emulator-\d+",serial)
        cap=runpy.run_path(monitor)["bounded_capture"]
        proto=power_proto(cap(["adb","-s",serial,"exec-out","dumpsys","power","--proto"],limit=1048576,seconds=5))
        text=text_power(cap(["adb","-s",serial,"shell","dumpsys","power"],limit=262144,seconds=5))
        ok,_=wake_agreement(proto,text)
        if ok:print("Awake")
        sys.exit(0 if ok else 2)
    assert len(sys.argv) in (4,5)
    stage,monitor,dest=sys.argv[1:4]
    p=pathlib.Path(dest)
    assert not p.exists() and not p.is_symlink()
    initial=None
    if len(sys.argv)==5:
        try:
            prior_path=pathlib.Path(sys.argv[4])
            if prior_path.is_file() and not prior_path.is_symlink() and 0<prior_path.stat().st_size<=16384:
                initial=json.loads(prior_path.read_text())
        except (OSError,ValueError,TypeError):pass
    sys.exit(run(stage,monitor,p,initial))
