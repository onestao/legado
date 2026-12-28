#!/usr/bin/env python3
"""Synthetic cold-next role handoff and audio-cache receipt, not full TTS acceptance.
Never infer real provider quality, billing, physical speaker recording or forced Doze."""
import json
import re
import sys
from pathlib import Path

DIAGNOSTIC_METHOD="io.legado.app.model.ReadAloudColdNextDeviceTest#actualColdNextRolePrefetchAndNaturalHandoff"
def verify_instrumentation(path):
    cls,method=DIAGNOSTIC_METHOD.split("#")
    current={};events=[]
    for line in Path(path).read_text(errors="strict").splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key,sep,value=line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            assert key and sep and key not in current,"malformed/duplicate instrumentation status key"
            current[key]=value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code=int(line.rsplit(" ",1)[1])
            assert code in (0,1),"failed/ignored instrumentation status"
            assert current.get("class")==cls and current.get("test")==method,"unexpected instrumentation method"
            assert current.get("numtests")=="1" and current.get("current")=="1" and current.get("id")=="AndroidJUnitRunner","wrong exact runner receipt"
            events.append(code);current={}
        elif re.fullmatch(r"OK \(\d+ tests?\)",line):
            assert line=="OK (1 test)" and not current,"wrong runner completion"
            events.append("OK")
        elif line.startswith("INSTRUMENTATION_CODE: "):
            assert line=="INSTRUMENTATION_CODE: -1" and not current,"unexpected runner exit"
            events.append("END")
        elif line.startswith(("INSTRUMENTATION_FAILED", "INSTRUMENTATION_ABORTED","FAILURES!!!","INSTRUMENTATION_RESULT: shortMsg=","INSTRUMENTATION_RESULT: longMsg=")):
            raise AssertionError("instrumentation error receipt")
    assert not current and events==[1,0,"OK","END"],"missing/duplicate/out-of-order runner receipts"



def unique_dict(pairs):
    result={}
    for key,value in pairs:
        assert key not in result,"duplicate receipt key"
        result[key]=value
    return result

def integer(value,lo=0,hi=None):
    assert type(value) is int and value>=lo and (hi is None or value<=hi)
    return value

NAMES=("cold-early","cold-crossing")
SAMPLE_KEYS={"timeMs","screenInteractive","musicActive","musicVolume","activePlaybackConfigs","mediaPlaybackConfigs",
    "serviceRun","paused","serviceHttp","serviceToken","chapter","readerChapter","cue","session","chapterPosition",
    "positionMs","durationMs","playing","bufferedMs","queueCount","queueIndex","playerState","playWhenReady",
    "audioSessionId","playerError","routeId","fallback","timer","cpuWakeHeld","wifiWakeHeld","focusResumePending",
    "roleBlocked","phase","waitingCue","cachedFiles","cachedBytes","roleItems"}
BOOLS={"screenInteractive","musicActive","serviceRun","paused","serviceHttp","playing","playWhenReady","fallback",
    "cpuWakeHeld","wifiWakeHeld","focusResumePending","roleBlocked"}
EVENTS={"FOCUS_TRANSIENT","FOCUS_LOSS","FOCUS_GAIN","FOCUS_DUCK","NATURAL_BOUNDARY","NEXT_FIRST","NEXT_WARM","FIRST_QUEUE","SERVICE_ERROR"}

def sample(s):
    assert isinstance(s,dict) and set(s)==SAMPLE_KEYS
    for key in BOOLS:assert type(s[key]) is bool
    for key in ("timeMs","musicVolume","session","queueCount","playerState","audioSessionId","timer","cachedFiles","cachedBytes","roleItems"):integer(s[key])
    for key in ("activePlaybackConfigs","mediaPlaybackConfigs","chapter","readerChapter","cue","chapterPosition","positionMs","bufferedMs","queueIndex"):integer(s[key],-1)
    # Media3 TIME_UNSET is a signed sentinel for an unprepared duration.
    assert type(s["durationMs"]) is int
    for key in ("serviceToken","playerError","routeId","waitingCue"):
        assert s[key] is None or type(s[key]) is int
    assert s["phase"] is None or s["phase"] in ("preparing","buffering","playing","paused","stopped","error")
    if s["serviceRun"]:assert s["timer"]==0,"fixture sleep timer was not off"
    return s

def audible(s,ids):
    return (s["playing"] and s["musicActive"] and s["routeId"] in ids and
            not s["fallback"] and s["timer"]==0 and s["audioSessionId"]>0 and s["musicVolume"]>0)


def sha(s):
    assert isinstance(s,str) and re.fullmatch(r"[0-9a-f]{64}",s)
    return s

def cold_sample(s):
    assert set(s)==SAMPLE_KEYS|{"cacheKey"}
    key=s["cacheKey"]
    assert key is None or sha(key)
    sample({k:v for k,v in s.items() if k!="cacheKey"})
    return s

def case_report(c,idx,requests,ai):
    name=NAMES[idx]
    base={"name","outcome","roleCacheSeeded","screenOff","warmCurrent","startedMs","endedMs","healthy",
          "samples","events","primaryId","roleId","wakeLockPreference","serviceStopped","fixtureRowsRemoved",
          "readerCallbackDetached","readerDetachObservedMs","readerDirectLaunch","readerLaunchOwned",
          "readerFinishRequested","readerDestroyed","nextRoleCacheSeeded","exactCurrentRoleRows","expectedNextUnitCount",
          "sourceWorkToken","sourceRoleRowAbsent","firstPlayed","promotedRoleCache","roleUsageRequests",
          "originalRolesUnchanged","nextAudibleRouteIds","firstPlayingMs","screenBefore","observationStartedMs",
          "priorPlayingMs","nextPlayingMs","observedBoundaryIntervalMs","nextProgressMs","screenStayedExpected",
          "actualAudibleRouteIds"}
    assert set(c)==base|({"prefetch"} if idx==0 else {"crossing"}),"unexpected/missing cold case fields"
    assert c["name"]==name and c["outcome"]=="COLD_NEXT_PROGRESSED"
    for key in ("roleCacheSeeded","healthy","serviceStopped","fixtureRowsRemoved","readerCallbackDetached",
                "readerDirectLaunch","readerLaunchOwned","readerFinishRequested","readerDestroyed",
                "sourceRoleRowAbsent","promotedRoleCache","originalRolesUnchanged","screenBefore","screenStayedExpected"):
        assert c[key] is True
    assert c["warmCurrent"] is False and c["nextRoleCacheSeeded"] is False and c["screenOff"] is (idx==1)
    assert type(c["wakeLockPreference"]) is bool
    assert c["exactCurrentRoleRows"]==1 and c["roleUsageRequests"]==1
    integer(c["expectedNextUnitCount"],1,16)
    assert type(c["sourceWorkToken"]) is int
    integer(c["readerDetachObservedMs"],0,16000)
    start=integer(c["startedMs"]);end=integer(c["endedMs"],start,start+180000)
    ids={integer(c["primaryId"],1),integer(c["roleId"],1)};assert len(ids)==2
    rows=[cold_sample(s) for s in c["samples"]]
    assert 1<=len(rows)<=800 and all(start<=s["timeMs"]<=end for s in rows)
    assert all(a["timeMs"]<=b["timeMs"] for a,b in zip(rows,rows[1:]))
    assert set(c["actualAudibleRouteIds"])=={s["routeId"] for s in rows if audible(s,ids)}==ids
    assert len(c["actualAudibleRouteIds"])==2
    assert set(c["nextAudibleRouteIds"])=={s["routeId"] for s in rows if s["chapter"]==1 and audible(s,ids)}==ids
    assert len(c["nextAudibleRouteIds"])==2
    first=integer(c["firstPlayingMs"],start,end)
    obs=integer(c["observationStartedMs"],first,end)
    prev=integer(c["priorPlayingMs"],first,end)
    nxt=integer(c["nextPlayingMs"],prev,end)
    assert integer(c["observedBoundaryIntervalMs"])==nxt-prev
    gain=integer(c["nextProgressMs"],600)
    initial=next(s for s in rows if s["timeMs"]==first and s["chapter"]==0 and s["screenInteractive"] and audible(s,ids))
    assert initial["serviceRun"] and initial["serviceHttp"] and initial["session"]>0 and initial["cachedFiles"]>0
    prior=next(s for s in rows if s["timeMs"]==prev and s["chapter"]==0 and audible(s,ids))
    actual=next(s for s in rows if s["timeMs"]==nxt and s["chapter"]==1 and s["cue"]==0 and audible(s,ids))
    assert prior["serviceToken"]==actual["serviceToken"]==initial["serviceToken"] and actual["session"]!=initial["session"]
    assert all(s["screenInteractive"] is (idx==0) for s in rows if s["timeMs"]>=obs)
    assert any(s["timeMs"]>nxt and s["chapter"]==1 and s["cue"]==actual["cue"] and audible(s,ids)
               and s["session"]==actual["session"] and s["positionMs"]-actual["positionMs"]==gain for s in rows)
    assert all(s["playerError"] is None for s in rows)
    ev=c["events"];assert isinstance(ev,list) and len(ev)<=101
    for event in ev:
        assert event["kind"] in EVENTS and type(event["wallOffsetMs"]) is int
        assert not set(event)-{"kind","wallOffsetMs","elapsedMs","requested","completed","exactReady","exactFirstReady","fileMode","mode"}
        for k in set(event)-{"kind","wallOffsetMs"}:
            assert isinstance(event[k],str) and re.fullmatch(r"[0-9]+|true|false|readyObserved|normalBatch",event[k])
    assert sum(e["kind"]=="NATURAL_BOUNDARY" for e in ev)==1
    assert not any(e["kind"] in {"SERVICE_ERROR","FOCUS_LOSS","FOCUS_TRANSIENT"} for e in ev)
    assert set(ai)=={"case","requestCount","unitCount","requestedMs","releasedMs","completedMs","responseComplete"}
    assert ai["case"]==name and ai["requestCount"]==1 and ai["unitCount"]==c["expectedNextUnitCount"] and ai["responseComplete"] is True
    dispatched=integer(ai["requestedMs"],start,end);released=integer(ai["releasedMs"],dispatched,end)
    completed=integer(ai["completedMs"],released,end)
    assert dispatched<=prev and completed<=nxt
    play=c["firstPlayed"];assert set(play)=={"key","sha256","routeId","preBoundaryHit"}
    assert sha(play["key"])==actual["cacheKey"] and sha(play["sha256"]) and play["routeId"]==actual["routeId"]
    assert play["preBoundaryHit"] is (idx==0)
    own=[r for r in requests if r["case"]==name]
    assert own and all(start<=r["startedMs"]<=r["endedMs"]<=end for r in own)
    assert {r["voice"] for r in own if r["responseComplete"]}=={"primary","role"}
    assert any(r["cue"]=="next" and r["responseComplete"] and r["waveSha256"]==play["sha256"] for r in own)
    if idx==0:
        pre=c["prefetch"];assert set(pre)=={"key","sha256","routeId","textDigest","readyMs","roleRowStillAbsent","candidateWorkToken"}
        assert pre["roleRowStillAbsent"] is True and pre["candidateWorkToken"]==c["sourceWorkToken"]
        assert pre["key"]==play["key"] and pre["sha256"]==play["sha256"] and pre["routeId"]==play["routeId"]
        ready=integer(pre["readyMs"],completed,prev)
        assert any(s["timeMs"]>=ready and s["timeMs"]<nxt and s["chapter"]==0 and audible(s,ids) for s in rows)
        voice="primary" if pre["routeId"]==c["primaryId"] else "role"
        responses=[r for r in own if r["voice"]==voice and r["textDigest"]==sha(pre["textDigest"])]
        assert len(responses)==1 and responses[0]["cue"]=="next" and responses[0]["responseComplete"] is True
        assert responses[0]["waveSha256"]==pre["sha256"] and responses[0]["endedMs"]<=ready
        # Exact fixture routes use synthesisThreadCount=1. Production
        # cachedStartupBatch returns null for chunk.size < 2, so its
        # actual cache hit queues as normalBatch, not readyObserved.
        # Do not infer a cache hit from this log: require the independent
        # key/hash/route/single-GET proof above and complete warmed cohort.
        expected_count=integer(actual["queueCount"],3,3)  # heading + two synthetic next paragraphs
        assert {s["cue"] for s in rows if s["chapter"]==1 and audible(s,ids)}==set(range(expected_count))
        next_requests=[r for r in own if r["cue"]=="next"]
        assert len(next_requests)==len({(r["voice"],r["textDigest"]) for r in next_requests})==expected_count
        assert all(r["responseComplete"] is True and r["endedMs"]<=prev for r in next_requests)
        first_events=[e for e in ev if e["kind"]=="NEXT_FIRST"]
        warm_events=[e for e in ev if e["kind"]=="NEXT_WARM"]
        boundary_events=[e for e in ev if e["kind"]=="NATURAL_BOUNDARY"]
        assert len(first_events)==len(warm_events)==len(boundary_events)==1
        first_event,warm_event,boundary_event=first_events[0],warm_events[0],boundary_events[0]
        assert first_event.get("exactReady")=="true"
        assert warm_event.get("exactFirstReady")=="true" and warm_event.get("fileMode")=="true"
        assert warm_event.get("requested")==warm_event.get("completed")==str(expected_count)
        first_offset,warm_offset,boundary_offset=(e["wallOffsetMs"] for e in (first_event,warm_event,boundary_event))
        queues=[e for e in ev if e["kind"]=="FIRST_QUEUE"]
        before_queues=[e for e in queues if e["wallOffsetMs"]<first_offset]
        after_queues=[e for e in queues if e["wallOffsetMs"]>boundary_offset]
        assert len(queues)==2 and len(before_queues)==len(after_queues)==1
        assert before_queues[0].get("mode")==after_queues[0].get("mode")=="normalBatch"
        assert 0<=before_queues[0]["wallOffsetMs"]<first_offset<warm_offset<boundary_offset<after_queues[0]["wallOffsetMs"]<=end-start
    else:
        cross=c["crossing"];assert set(cross)=={"observedMs","readerChapter","workToken","phase","roleRowStillAbsent","nextAudioRequestsBeforeRelease"}
        seen=integer(cross["observedMs"],prev,released)
        assert cross["readerChapter"]==1 and cross["workToken"]==c["sourceWorkToken"]
        assert cross["phase"] in {"HANDOFF","ENTRY"} and cross["roleRowStillAbsent"] is True and cross["nextAudioRequestsBeforeRelease"]==0
        assert any(s["timeMs"]==seen and s["readerChapter"]==1 and s["serviceRun"] and s["serviceToken"]==initial["serviceToken"] for s in rows)
        assert all(r["startedMs"]>=released for r in own if r["cue"]=="next")
    return {"name":name,"actualRoleRequests":1,"naturalBoundaryIntervalMs":nxt-prev,"aiRequestToReleaseMs":released-dispatched,
            "aiReleaseToCompleteMs":completed-released,"firstNextCacheHitBeforeBoundary":idx==0,
            "nextProgressMs":gain,"screenOff":c["screenOff"],"ordinaryScreenObservationMs":rows[-1]["timeMs"]-obs}

def verify(root):
    root=Path(root)
    assert {p.name for p in root.iterdir()}=={"continuity.json","cleanup.txt"}
    assert all(p.is_file() and not p.is_symlink() for p in root.iterdir())
    assert (root/"cleanup.txt").read_text()=="READALOUD_COLD_NEXT_OFFLINE_SCOPED_CLEANUP=PASS\n"
    data=json.loads((root/"continuity.json").read_text(),object_pairs_hook=unique_dict)
    assert set(data)=={"scope","cases","requests","aiRequests","invalidAiRequests"}
    assert data["scope"]=="SYNTHETIC_COLD_NEXT_ROLE_DIAGNOSTIC_ONLY" and data["invalidAiRequests"]==0
    assert [c["name"] for c in data["cases"]]==list(NAMES) and len(data["aiRequests"])==2
    requests=data["requests"];assert type(requests) is list and 1<=len(requests)<=256
    hashes={}
    for r in requests:
        assert set(r)=={"startedMs","endedMs","kind","case","voice","cue","code","bytes","responseComplete","durationMs","waveSha256","textDigest"}
        assert r["kind"]=="audio" and r["case"] in NAMES and r["voice"] in {"primary","role"} and r["cue"] in {"current","next"}
        assert r["code"]==200 and type(r["responseComplete"]) is bool
        start=integer(r["startedMs"]);integer(r["endedMs"],start,start+12000)
        seconds=6 if r["cue"]=="next" else 3
        assert r["durationMs"]==seconds*1000 and r["bytes"]==44+48000*seconds
        key=(r["voice"],seconds);digest=sha(r["waveSha256"]);sha(r["textDigest"])
        assert hashes.setdefault(key,digest)==digest
    for seconds in (3,6):
        if ("primary",seconds) in hashes and ("role",seconds) in hashes:
            assert hashes[("primary",seconds)]!=hashes[("role",seconds)]
    ids=[c[k] for c in data["cases"] for k in ("primaryId","roleId")]
    assert len(ids)==len(set(ids))==4
    reports=[case_report(c,i,requests,data["aiRequests"][i]) for i,c in enumerate(data["cases"])]
    return {"result":"SCOPED_SYNTHETIC_COLD_NEXT_PASS","fixtureCleanup":True,"externalProviderCalls":0,
            "actualLocalSyntheticRoleRequests":2,"fullAcceptance":"NOT_EVALUATED",
            "realProviderQualityBilling":"NOT_EVALUATED","forcedDoze":"NOT_EVALUATED","cases":reports}

if __name__=="__main__":
    assert len(sys.argv)==3,"usage: verifier evidence-dir instrumentation-receipt"
    verify_instrumentation(sys.argv[2])
    print(json.dumps(verify(sys.argv[1]),indent=2))
