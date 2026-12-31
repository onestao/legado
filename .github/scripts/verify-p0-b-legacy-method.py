"""Sanitized exact test terminal. Counts are source-asserted contract, not exported DB rows."""
import pathlib,sys,json
raw,rc,out=pathlib.Path(sys.argv[1]),int(sys.argv[2]),pathlib.Path(sys.argv[3])
assert raw.stat().st_size<=2*1024*1024
lines=raw.read_text(errors="replace").splitlines()
cls="io.legado.app.SpeakerCastingMigrationTest"
method="migration113To118PreservesSixLegacyGroups57MembersAndUnshownGroup"
codes=[]
invalid=False
for line in lines:
    if line.startswith("INSTRUMENTATION_STATUS_CODE: "):
        value=line.split(": ",1)[1]
        if value not in ("-4","-3","-2","-1","0","1","2"): invalid=True
        else: codes.append(int(value))
failure=any("FAILURES!!!" in l or l.startswith(("INSTRUMENTATION_FAILED","INSTRUMENTATION_ABORTED")) for l in lines)
result={"class":cls,"method":method,"hostExit":rc,"statusCodes":codes[:16],"failure":failure,"invalid":invalid,
        "scope":"legacy synthetic migration113To118 only; actual schema119 and full P0-B/backup remain HOLD"}
good=(rc==0 and not invalid and not failure and codes==[1,0] and
    lines.count("INSTRUMENTATION_STATUS: class="+cls)==2 and
    lines.count("INSTRUMENTATION_STATUS: test="+method)==2 and
    lines.count("INSTRUMENTATION_STATUS: numtests=1")==2 and
    lines.count("OK (1 test)")==1 and lines.count("INSTRUMENTATION_CODE: -1")==1)
result["exactMethodComplete"]=good
if good:
    result["methodAssertions"]={"totalGroups":7,"displayedGroups":6,"displayedMembers":57,"otherGroupMembers":2,"totalMemberRows":59,"roleRows":3,
        "duplicateSharedPhysicalMembershipsRetained":2,"castingGenderAllAuto":True,
        "legacyVoiceBindingAndUnknownRoleSourcePreserved":True,"actual119":False,"backupAcceptance":False}
(out/"migration-method-summary.json").write_text(json.dumps(result,indent=2)+"\n")
assert good,"Exact one executed migration method not proven (bounded summary only)"
