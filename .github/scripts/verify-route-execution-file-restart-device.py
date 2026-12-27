#!/usr/bin/env python3
"""Strict owned synthetic FILE/Room/process-restart receipts only; no real provider."""
import hashlib,json,os,re,struct,sys
from pathlib import Path

BASE="io.legado.app.help.readaloud.speech."
METHODS={
 "repository":(BASE+"RouteExecutionRepositoryDeviceTest",{"actualTwoRoomInstancesReserveOnceRevokeAndUnsentAbort","actualKnownBucketBlocksAliasesAndHistoricalSettlement"}),
 "files":(BASE+"RouteExecutionFileAndRestartDeviceTest",{"actualFileCacheHitWritesOneGetAndSettlesOnce","actualMalformedTruncatedRedirectRetainHoldsAndNeverResend"}),
 "prepare":(BASE+"RouteExecutionFileAndRestartDeviceTest",{"actualPreparePersistedUnknownHoldAndTerminalReceipt"}),
 "recover":(BASE+"RouteExecutionFileAndRestartDeviceTest",{"actualRecoverInNewProcessRetainsHoldAndIdempotentReceipt"})
}
def unique(pairs):
 out={}
 for k,v in pairs:
  assert k not in out,"duplicate receipt key"
  out[k]=v
 return out
def integer(v,lo=0,hi=None):
 assert type(v) is int and v>=lo and (hi is None or v<=hi)
 return v
def true(value):assert value is True
def exact(value,keys):assert isinstance(value,dict) and set(value)==keys
def digest(path):return hashlib.sha256(path.read_bytes()).hexdigest()
def hex64(value):assert isinstance(value,str) and re.fullmatch(r"[0-9a-f]{64}",value);return value
def bounded(path,limit):
 assert path.is_file() and not path.is_symlink() and 0<path.stat().st_size<=limit
 return path.read_bytes()
def load(path):
 return json.loads(bounded(path,16384).decode("utf8","strict"),object_pairs_hook=unique)
def pairs(path):
 text=bounded(path,8192).decode("utf8","strict")
 rows=[line.split("=",1) for line in text.splitlines()]
 assert all(len(row)==2 and row[0] and row[1] for row in rows)
 out=dict(rows);assert len(out)==len(rows)
 return out

def verify_runner(label,path):
 cls,methods=METHODS[label]
 data=bounded(Path(path),131072).decode("utf8","strict")
 fields={};seen={};active=None;terminal=[]
 for line in data.splitlines():
  if line.startswith("INSTRUMENTATION_STATUS: "):
   key,sep,value=line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
   assert sep and key and key not in fields,"malformed runner status"
   fields[key]=value
  elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
   code=int(line.rsplit(" ",1)[1])
   assert not terminal and code in (0,1),"failed/skipped instrumentation"
   name=fields.get("test")
   assert fields.get("class")==cls and name in methods and fields.get("id")=="AndroidJUnitRunner"
   assert fields.get("numtests")==str(len(methods))
   idx=integer(int(fields["current"]),1,len(methods))
   if code==1:
    assert name not in seen and active is None
    assert idx==len(seen)+1
    seen[name]=[idx,1];active=name
   else:
    assert active==name and seen[name]==[idx,1]
    seen[name].append(0);active=None
   fields={}
  elif re.fullmatch(r"OK \(\d+ tests?\)",line):
   assert not fields and active is None and set(seen)==methods
   assert all(v[1:]==[1,0] for v in seen.values())
   assert line==("OK (1 test)" if len(methods)==1 else "OK (%d tests)"%len(methods))
   terminal.append("OK")
  elif line.startswith("INSTRUMENTATION_CODE: "):
   assert line=="INSTRUMENTATION_CODE: -1"
   terminal.append("END")
  elif line.startswith(("INSTRUMENTATION_FAILED","INSTRUMENTATION_ABORTED","FAILURES!!!","INSTRUMENTATION_RESULT: shortMsg=","INSTRUMENTATION_RESULT: longMsg=")):
   raise AssertionError("instrumentation failed")
 assert not fields and active is None and set(seen)==methods and terminal==["OK","END"]
 return len(methods)

def deterministic_wav():
 n=96
 return (b"RIFF"+struct.pack("<I",36+n*2)+b"WAVEfmt "+struct.pack("<IHHIIHH",16,1,1,8000,16000,2,16)+
         b"data"+struct.pack("<I",n*2)+b"".join(struct.pack("<h",i%11-5) for i in range(n)))

def verify(root):
 root=Path(root)
 evidence={"file-cache.json","file-failures.json","restart-prepare.json","restart-state.json","restart-recover.json"}
 logs={f"{label}.instrumentation.txt{suffix}" for label in METHODS for suffix in ("",".exit")}
 expected=evidence|logs|{"run-identity.txt","restart-boundary.txt","cleanup.txt","guest-receipts.txt",
                         "expected-guest-receipts.txt","evidence-sha256.txt"}
 assert {p.name for p in root.iterdir()} in (expected,expected|{"final-gate.json"}),"missing or unexpected fixture files"
 for name in expected:assert (root/name).is_file() and not (root/name).is_symlink()
 identity=pairs(root/"run-identity.txt")
 exact(identity,{"source_commit","source_tree","source_ci_run","app_artifact_id","test_artifact_id","app_apk_sha256",
                 "test_apk_sha256","installed_app_sha256","installed_test_sha256","visual_run_id","visual_run_attempt",
                 "serial","build_fingerprint","boot_id","owner_digest"})
 for k in ("source_commit","source_tree"):assert re.fullmatch(r"[0-9a-f]{40}",identity[k])
 for k in ("source_ci_run","app_artifact_id","test_artifact_id","visual_run_id","visual_run_attempt"):assert re.fullmatch(r"[1-9]\d*",identity[k])
 for k in ("app_apk_sha256","test_apk_sha256","installed_app_sha256","installed_test_sha256","owner_digest"):hex64(identity[k])
 assert identity["app_apk_sha256"]==identity["installed_app_sha256"]
 assert identity["test_apk_sha256"]==identity["installed_test_sha256"]
 assert re.fullmatch(r"emulator-\d+",identity["serial"])
 assert re.fullmatch(r"[A-Za-z0-9_./:=+-]+",identity["build_fingerprint"])
 assert re.fullmatch(r"[a-f0-9-]{36}",identity["boot_id"])
 # When run by the host wrapper, bind exact source/pair external pin too.
 for k,env in (("source_commit","PREDICTIVE_SOURCE_COMMIT"),("source_tree","PREDICTIVE_SOURCE_TREE"),
               ("source_ci_run","PREDICTIVE_SOURCE_CI_RUN_ID"),("app_artifact_id","PREDICTIVE_APP_ARTIFACT_ID"),
               ("test_artifact_id","PREDICTIVE_TEST_ARTIFACT_ID"),("app_apk_sha256","PREDICTIVE_APP_SHA256"),
               ("test_apk_sha256","PREDICTIVE_TEST_SHA256"),("visual_run_id","GITHUB_RUN_ID"),("visual_run_attempt","GITHUB_RUN_ATTEMPT")):
  if env in os.environ:assert identity[k]==os.environ[env],"exact pinned identity mismatch"

 methods=0
 for label in METHODS:
  assert bounded(root/(label+".instrumentation.txt.exit"),64)==b"0\n0\n0\n"
  methods+=verify_runner(label,root/(label+".instrumentation.txt"))
 assert methods==6
 sha_rows=bounded(root/"evidence-sha256.txt",1024).decode("ascii").splitlines()
 shas={}
 for row in sha_rows:
  m=re.fullmatch(r"([a-f0-9]{64})  ([a-z-]+\.json)",row)
  assert m and m[2] not in shas and m[2] in evidence
  shas[m[2]]=m[1]
 assert set(shas)==evidence
 for name,sha in shas.items():
  bounded(root/name,16384);assert digest(root/name)==sha
 guest_files="file-cache.json\nfile-failures.json\nrestart-prepare.json\nrestart-recover.json\n"
 for n in ("guest-receipts.txt","expected-guest-receipts.txt"):
  assert bounded(root/n,512).decode("ascii")==guest_files
 assert pairs(root/"cleanup.txt")=={"exact_fixture_stopped":"1","exact_fixture_files_removed":"1","owner_marker_removed":"1","offline_identity_verified":"1"}

 base={"case","ownerDigest","bootId","pid","elapsedMs"}
 def receipt(name,case,keys):
  data=load(root/name);exact(data,base|keys)
  assert data["case"]==case and data["ownerDigest"]==identity["owner_digest"] and data["bootId"]==identity["boot_id"]
  integer(data["pid"],1,1000000);integer(data["elapsedMs"],1)
  return data
 cache=receipt("file-cache.json","fileCache",{"getCount","firstStatus","hitStatus","sha256","bytes","exactCachedBytes",
      "initialUnits","remainingUnits","balanceRevision","attempts","receipts","ledgerUnchangedOnHit","cleanup"})
 assert cache["firstStatus"]=="SETTLED" and cache["hitStatus"]=="CACHE_HIT"
 wav=deterministic_wav()
 assert hex64(cache["sha256"])==hashlib.sha256(wav).hexdigest()
 for k,v in {"getCount":1,"bytes":len(wav),"initialUnits":8,"remainingUnits":7,"balanceRevision":2,"attempts":1,"receipts":1}.items():assert integer(cache[k])==v
 for k in ("exactCachedBytes","ledgerUnchangedOnHit","cleanup"):true(cache[k])
 fail=receipt("file-failures.json","fileFailures",{"cases","cleanup"});true(fail["cleanup"])
 assert isinstance(fail["cases"],list) and len(fail["cases"])==3
 for i,(case,kind) in enumerate(zip(fail["cases"],("MALFORMED","TRUNCATED","REDIRECT"))):
  exact(case,{"kind","getCount","rejected","state","sameStatus","freshStatus","unitsBefore","unitsAfter","balanceRevision","noReceipt","noCache","noRepeat"})
  assert case["kind"]==kind and case["state"]=="PENDING_RECONCILIATION"
  assert case["sameStatus"]=="RESERVE_EXISTING" and case["freshStatus"]=="RESERVE_DENIED"
  for k,v in {"getCount":1,"unitsBefore":8-i,"unitsAfter":7-i,"balanceRevision":i+1}.items():assert integer(case[k])==v
  for k in ("rejected","noReceipt","noCache","noRepeat"):true(case[k])

 state=receipt("restart-state.json","restartState",{"unknownPhysical","unknownRequest","terminalPhysical","terminalRequest","terminalReceipt","remainingUnits","balanceRevision"})
 ids=[hex64(state[k]) for k in ("unknownPhysical","unknownRequest","terminalPhysical","terminalRequest","terminalReceipt")]
 assert len(set(ids))==5 and integer(state["remainingUnits"])==5 and integer(state["balanceRevision"])==3
 prep=receipt("restart-prepare.json","restartPrepare",{"markerSha256","unknownState","terminalState","remainingUnits","balanceRevision","attempts","receipts","durableHoldCommitted","wireRequests"})
 assert prep["pid"]==state["pid"] and prep["elapsedMs"]>=state["elapsedMs"]
 assert prep["unknownState"]=="MAY_HAVE_SENT" and prep["terminalState"]=="VERIFIED_TERMINAL"
 for k,v in {"remainingUnits":5,"balanceRevision":3,"attempts":2,"receipts":1,"wireRequests":0}.items():assert integer(prep[k])==v
 true(prep["durableHoldCommitted"]);assert prep["markerSha256"]==shas["restart-state.json"]
 border=pairs(root/"restart-boundary.txt")
 assert border=={"forced_stop":"1","pid_absent_after_stop":"1","same_boot":"1",
                 "marker_sha_before":shas["restart-state.json"],"marker_sha_after":shas["restart-state.json"]}
 rec=receipt("restart-recover.json","restartRecover",{"preparePid","markerSha256","unknownRetained","freshDenied","unsentAbortDenied",
      "priorReceiptIdempotent","exactReceiptIdempotent","unitsBefore","unitsAfter","balanceBefore","balanceAfter","attempts","receipts","wireRequests","cleanup"})
 assert integer(rec["preparePid"],1,1000000)==prep["pid"] and rec["pid"]!=prep["pid"]
 assert rec["elapsedMs"]>=prep["elapsedMs"] and rec["markerSha256"]==shas["restart-state.json"]
 for k,v in {"unitsBefore":5,"unitsAfter":6,"balanceBefore":3,"balanceAfter":4,"attempts":2,"receipts":2,"wireRequests":0}.items():assert integer(rec[k])==v
 for k in ("unknownRetained","freshDenied","unsentAbortDenied","priorReceiptIdempotent","exactReceiptIdempotent","cleanup"):true(rec[k])
 return {"status":"PASS","scope":"OWNED_SYNTHETIC_FILE_ROOM_AND_REAL_PROCESS_RESTART_ONLY",
         "exactMethods":methods,"actualLoopbackGets":4,"fileCacheHitNoSend":True,
         "uncertainCases":["MALFORMED","TRUNCATED","REDIRECT"],"distinctPrepareRecoverPid":True,
         "holdRetainedAndIdempotent":True,"fixtureCleanup":"PASS",
         "restartSeam":"DURABLE_MAY_HAVE_SENT_BEFORE_POSSIBLE_WIRE_NOT_ABRUPT_KILL",
         "realProviderCharge":"NOT_EVALUATED","normalPlayback":"NOT_EVALUATED","productionRouteExecution":"NOT_EVALUATED"}

if __name__=="__main__":
 try:
  if len(sys.argv)==4 and sys.argv[1]=="--runner":
   assert sys.argv[2] in METHODS
   verify_runner(sys.argv[2],sys.argv[3])
  else:
   assert len(sys.argv)==2
   print(json.dumps(verify(sys.argv[1]),sort_keys=True,indent=2))
 except (AssertionError,OSError,ValueError,TypeError,KeyError,UnicodeError):
  print("ROUTE_EXECUTION_FIXTURE_NOT_PROVED",file=sys.stderr);sys.exit(2)
