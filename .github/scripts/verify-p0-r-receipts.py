"""Strictly materialize allowlisted synthetic receipt fields before exit validation."""
import json, pathlib, re, sys
owner, method, rc, private, out = sys.argv[1:]
p, o = pathlib.Path(private), pathlib.Path(out)
raw = p / f"raw-{owner}.txt"
assert raw.stat().st_size <= 2*1024*1024, "instrumentation output exceeds bound"
lines = raw.read_text(errors="replace").splitlines()
frames, current, codes, invalid = [], {}, [], False
for ln in lines:
    if ln.startswith("INSTRUMENTATION_STATUS: "):
        k, sep, v = ln[len("INSTRUMENTATION_STATUS: "):].partition("=")
        if sep:
            if k in current: invalid = True
            current[k]=v
    elif ln.startswith("INSTRUMENTATION_STATUS_CODE: "):
        n = ln.split(": ",1)[1]
        if not re.fullmatch(r"-?\d+",n): invalid=True; continue
        codes.append(int(n))
        if n=="2":
            frames.append(current)
        current={}
hex64 = lambda s: isinstance(s,str) and re.fullmatch("[a-f0-9]{64}",s)
intstr = lambda s: isinstance(s,str) and re.fullmatch("[0-9]{1,9}",s)
schema={
 "SOURCE_COMPLETE": {"proofs":intstr,"recognitionFixtureCalls":intstr,"archiveSha":hex64,"archiveBytes":intstr,"semanticSha":hex64},
 "PENDING_NEXT_GATE": {"archiveSha":hex64,"queued":intstr,"unqueuedControlDispatch":intstr,"postImportControlDispatch":intstr,"pendingDispatch":intstr,"pendingCompleted":lambda s:s in ("true","false"),"activeRows":intstr},
 "LATER_PENDING_NEXT_FAILURE":{"chapter":intstr,"pendingDispatch":intstr,"pendingCompleted":lambda s:s in ("true","false"),"activeRows":intstr},
 "TARGET_100_CURRENT_COMPLETE":{"archiveSha":hex64,"activeRows":intstr,"semanticSha":hex64,"pendingDispatch":intstr,"newRecognitionAllowed":lambda s:s in ("true","false")},
}
valid=[]
for f in frames:
    phase=f.get("phase")
    fields=schema.get(phase)
    if fields is None or set(f)!=set(fields)|{"phase"} or not all(test(f[k]) for k,test in fields.items()):
        invalid=True
        continue
    valid.append(f)
# Typed failure receipt is safely retained even when test intentionally fails.
(o/"typed-receipts.json").write_text(json.dumps(valid,indent=2)+"\n")
failure = any(x.startswith(("INSTRUMENTATION_FAILED", "INSTRUMENTATION_ABORTED")) or "FAILURES!!!" in x for x in lines)
# Do not copy arbitrary assertion messages or stack traces. Record allowlisted known
# failure tags, preserving a bounded indication for actual gate diagnosis.
known=("Exact pending NEXT must not dispatch recognition","NEXT must complete, not timeout/cancel",
       "Unqueued NEXT control must actually reach the dispatch boundary","Post-import unqueued NEXT must reach dispatch",
       "Fresh raw AI preferences required","Fresh local receipt password required",
       "Exact synthetic provider/model authority required","Role and NEXT full-mode selection required","No usable network","No playback service")
(o/"method-summary.json").write_text(json.dumps({"owner":owner,"method":method,"hostExit":int(rc),"codes":codes[:40],"failure":failure,"invalidReceipt":invalid,"knownFailureTags":[x for x in known if any(x in ln for ln in lines)]},indent=2)+"\n")
assert not invalid and not failure and rc=="0", "instrumentation failed (see bounded typed receipt and summary)"
assert lines.count("OK (1 test)")==1 and lines.count("INSTRUMENTATION_CODE: -1")==1
assert lines.count("INSTRUMENTATION_STATUS: test="+method)==2
assert lines.count("INSTRUMENTATION_STATUS: class=io.legado.app.help.storage.RoleCacheIndependentRestoreDeviceTest")==2
assert codes==([1,2,0] if owner=="A" else [1,2,2,0]), "exact test and receipt sequence required"
if owner=="A":
    assert len(valid)==1
    s=valid[0]
    assert s["phase"]=="SOURCE_COMPLETE" and s["proofs"]==s["recognitionFixtureCalls"]=="100"
    assert 0<int(s["archiveBytes"])<=67108864
    with (p/"source.identity").open("x") as f: f.write(f'{s["archiveSha"]} {s["archiveBytes"]} {s["semanticSha"]}\n')
    (o/"status.txt").write_text("SOURCE_COMPLETE\n")
else:
    sha, n, semantic=(p/"source.identity").read_text().split()
    assert len(valid)==2
    assert valid[0]==dict(phase="PENDING_NEXT_GATE",archiveSha=sha,queued="100",unqueuedControlDispatch="1",postImportControlDispatch="1",pendingDispatch="0",pendingCompleted="true",activeRows="0")
    assert valid[1]==dict(phase="TARGET_100_CURRENT_COMPLETE",archiveSha=sha,activeRows="100",semanticSha=semantic,pendingDispatch="0",newRecognitionAllowed="false")
    (o/"status.txt").write_text("TARGET_100_CURRENT_COMPLETE\n")
