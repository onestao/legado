#!/usr/bin/env python3
"""Synthetic loopback acoustic diagnostic receipt, not full TTS acceptance.
Never infer physical speaker recording, cold AI classification, or long Doze from it."""
import json
import re
import sys
from pathlib import Path

DIAGNOSTIC_METHOD="io.legado.app.model.ReadAloudAcousticContinuityDeviceTest#actualLoopbackReadAloudContinuityDiagnostic"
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

NAMES=("warm-off","plain-on","role-on","role-off")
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

def case_report(c,idx,requests):
    name=NAMES[idx]
    assert c["name"]==name
    if name=="role-off" and c.get("outcome")=="NOT_RUN_BASELINES_NOT_PROVED":
        assert set(c)=={"name","outcome"}
        return {"name":name,"outcome":c["outcome"],"healthy":False,"notRun":True}
    base={"name","outcome","roleCacheSeeded","screenOff","warmCurrent","startedMs","endedMs","healthy",
          "samples","events","primaryId","roleId","wakeLockPreference","serviceStopped","fixtureRowsRemoved",
          "readerCallbackDetached","readerDetachObservedMs","readerDirectLaunch","readerLaunchOwned","readerFinishRequested","readerDestroyed"}
    if idx>=2:base.add("exactRoleRows")
    if c["outcome"]!="NO_INITIAL_AUDIO":
        base.update({"firstPlayingMs","screenBefore","observationStartedMs","screenStayedExpected","actualAudibleRouteIds"})
        base.update({"observedProgressMs","sameSession","sameCue"} if idx==0 else
                    {"priorPlayingMs","nextPlayingMs","observedBoundaryIntervalMs","nextProgressMs"})
    assert set(c)==base,"unexpected or missing case receipt fields"
    assert c["roleCacheSeeded"] is (idx>=2)
    assert c["screenOff"] is (idx in (0,3))
    assert c["warmCurrent"] is (idx==0)
    assert type(c["wakeLockPreference"]) is bool
    assert c["fixtureRowsRemoved"] is True and c["serviceStopped"] is True
    for key in ("readerCallbackDetached","readerDirectLaunch","readerLaunchOwned","readerFinishRequested","readerDestroyed"):
        assert c[key] is True
    integer(c["readerDetachObservedMs"],0,16_000)
    assert type(c["healthy"]) is bool
    start=integer(c["startedMs"]);end=integer(c["endedMs"],start)
    assert end-start<=180_000,"case exceeded bounded diagnostic duration"
    primary=integer(c["primaryId"],1)
    ids={primary}
    if idx>=2:
        role=integer(c["roleId"],1);assert role!=primary
        ids.add(role);assert c["exactRoleRows"]==2
    else:assert c["roleId"] is None
    rows=[sample(s) for s in c["samples"]]
    assert rows and len(rows)<=600
    assert all(start<=s["timeMs"]<=end for s in rows)
    assert all(a["timeMs"]<=b["timeMs"] for a,b in zip(rows,rows[1:]))
    ev=c["events"];assert isinstance(ev,list) and len(ev)<=101
    for event in ev:
        assert event["kind"] in EVENTS and type(event["wallOffsetMs"]) is int
        assert not set(event)-{"kind","wallOffsetMs","elapsedMs","requested","completed","exactReady","exactFirstReady","fileMode","mode"}
        for k in set(event)-{"kind","wallOffsetMs"}:
            assert isinstance(event[k],str) and re.fullmatch(r"[0-9]+|true|false|readyObserved|normalBatch",event[k])
    actual={s["routeId"] for s in rows if audible(s,ids)}
    if "actualAudibleRouteIds" in c:
        actual_ids=c["actualAudibleRouteIds"]
        assert isinstance(actual_ids,list) and len(actual_ids)==len(set(actual_ids))<=2
        assert all(type(i) is int and i in ids for i in actual_ids)
        assert set(actual_ids)==actual
        assert type(c["screenStayedExpected"]) is bool and c["screenBefore"] is True
        first=integer(c["firstPlayingMs"],start,end)
        obs=integer(c["observationStartedMs"],first,end)
        if idx==0:
            assert type(c["sameSession"]) is bool and type(c["sameCue"]) is bool
            assert type(c["observedProgressMs"]) is int
        else:
            integer(c["priorPlayingMs"],first,end)
            if c["nextPlayingMs"] is None:
                assert c["observedBoundaryIntervalMs"] is None and c["nextProgressMs"] is None
            else:
                integer(c["nextPlayingMs"],c["priorPlayingMs"],end)
                assert integer(c["observedBoundaryIntervalMs"])==c["nextPlayingMs"]-c["priorPlayingMs"]
                if c["nextProgressMs"] is not None:integer(c["nextProgressMs"],600)
    rs=[r for r in requests if r["case"]==name]
    if c["healthy"]:
        assert c["screenStayedExpected"] is True
        first=integer(c["firstPlayingMs"],start,end)
        initial=[s for s in rows if s["timeMs"]==first and s["chapter"]==0 and s["screenInteractive"] and audible(s,ids)]
        assert initial,"missing independently checked initial media activity"
        base=initial[0]
        assert base["serviceRun"] and base["serviceHttp"] and base["session"]>0 and base["cachedFiles"]>0 and base["cachedBytes"]>0
        obs=integer(c["observationStartedMs"],first,end)
        assert all(s["screenInteractive"] is (not c["screenOff"]) for s in rows if s["timeMs"]>=obs)
        assert any(r["responseComplete"] for r in rs),"no actual loopback response"
        if idx==0:
            assert c["outcome"]=="WARM_SCREEN_OFF_PROGRESSED"
            assert c["sameSession"] is True and c["sameCue"] is True
            delta=integer(c["observedProgressMs"],1500)
            last=rows[-1]
            assert audible(last,ids) and last["screenInteractive"] is False and last["chapter"]==0
            assert last["session"]==base["session"] and last["serviceToken"]==base["serviceToken"] and last["cue"]==base["cue"]
            assert last["positionMs"]-base["positionMs"]==delta
        else:
            assert c["outcome"]=="BOUNDARY_PROGRESSED"
            prev=integer(c["priorPlayingMs"],first,end)
            nxt=integer(c["nextPlayingMs"],prev,end)
            assert integer(c["observedBoundaryIntervalMs"])==nxt-prev
            forward=integer(c["nextProgressMs"],600)
            assert any(s["timeMs"]==prev and s["chapter"]==0 and audible(s,ids) for s in rows)
            matches=[s for s in rows if s["timeMs"]==nxt and s["chapter"]==1 and audible(s,ids)]
            assert matches,"no actual next-chapter audio sample"
            new=matches[0]
            assert new["session"]!=base["session"] and new["serviceToken"]==base["serviceToken"]
            assert any(s["timeMs"]>nxt and s["chapter"]==1 and s["cue"]==new["cue"] and audible(s,ids)
                       and s["session"]==new["session"] and s["positionMs"]-new["positionMs"]==forward for s in rows)
            if idx>=2:
                assert actual==ids,"both actual role routes did not play"
                assert {r["voice"] for r in rs if r["responseComplete"]}=={"primary","role"}
    else:
        assert c["outcome"] in {"NO_INITIAL_AUDIO","WARM_SCREEN_OFF_NOT_PROVED","BOUNDARY_NOT_PROVED"}
        if c["outcome"]=="NO_INITIAL_AUDIO":assert "firstPlayingMs" not in c
    return {"name":name,"healthy":c["healthy"],"outcome":c["outcome"],"notRun":False,
            "samples":len(rows),"actualRoutes":len(actual),"completedResponses":sum(r["responseComplete"] for r in rs),
            "nextCacheRequests":sum(r["cue"]=="next" and r["responseComplete"] for r in rs),
            "observedBoundaryIntervalMs":c.get("observedBoundaryIntervalMs"),
            "observedProgressMs":c.get("observedProgressMs"),"focusEvents":[e["kind"] for e in ev if e["kind"].startswith("FOCUS_")],
            "wakeLockPreference":c["wakeLockPreference"]}

def verify(root):
    root=Path(root)
    assert {p.name for p in root.iterdir()}=={"continuity.json","cleanup.txt"}
    assert (root/"cleanup.txt").read_text()=="READALOUD_CONTINUITY_OFFLINE_SCOPED_CLEANUP=PASS\n"
    data=json.loads((root/"continuity.json").read_text(),object_pairs_hook=unique_dict)
    assert set(data)=={"scope","cases","requests"} and data["scope"]=="SYNTHETIC_LOOPBACK_DIAGNOSTIC_ONLY"
    assert len(data["cases"])==4 and [c["name"] for c in data["cases"]]==list(NAMES)
    requests=data["requests"];assert isinstance(requests,list) and requests and len(requests)<=256
    hashes={};ids=set()
    for r in requests:
        # No paid/external/provider traffic; even a reject-only AI attempt is not
        # a verified cached-role fixture and fails this diagnostic provenance gate.
        assert set(r)=={"startedMs","endedMs","kind","case","voice","cue","code","bytes","responseComplete","durationMs","waveSha256"}
        assert r["kind"]=="audio" and r["case"] in NAMES and r["voice"] in {"primary","role"} and r["cue"] in {"current","next","other"}
        assert r["code"]==200 and type(r["responseComplete"]) is bool
        start=integer(r["startedMs"]);integer(r["endedMs"],start,start+12_000)
        seconds=integer(r["durationMs"])//1000
        assert r["durationMs"]==seconds*1000 and seconds==(20 if r["case"]=="warm-off" else 6 if r["cue"]=="next" else 3)
        assert r["bytes"]==44+48_000*seconds and re.fullmatch(r"[0-9a-f]{64}",r["waveSha256"])
        key=(r["voice"],seconds);prior=hashes.setdefault(key,r["waveSha256"]);assert prior==r["waveSha256"]
    for seconds in (3,6,20):
        if ("primary",seconds) in hashes and ("role",seconds) in hashes:
            assert hashes[("primary",seconds)]!=hashes[("role",seconds)]
    for c in data["cases"]:
        if c.get("outcome")=="NOT_RUN_BASELINES_NOT_PROVED":continue
        for i in [c["primaryId"],c["roleId"]]:
            if i is not None:assert i not in ids;ids.add(i)
    for r in requests:
        c=data["cases"][NAMES.index(r["case"])]
        assert c.get("outcome")!="NOT_RUN_BASELINES_NOT_PROVED"
        assert c["startedMs"]<=r["startedMs"]<=c["endedMs"]
        assert r["voice"]=="primary" or c["roleCacheSeeded"] is True
    reports=[case_report(c,idx,requests) for idx,c in enumerate(data["cases"])]
    baseline=all(c["healthy"] for c in reports[:3])
    assert reports[3]["notRun"] is (not baseline)
    return {"result":"DIAGNOSTIC_ONLY_NOT_ACCEPTANCE","fixtureCleanup":True,"aiRequests":0,
            "audioProof":"actual local generated PCM response, Media3 progress/session/route and guest active media; no microphone capture",
            "coldAIClassification":"NOT_EVALUATED_CACHED_ROLE_LAYOUT_ONLY","forcedDoze":"NOT_EVALUATED",
            "cases":reports}

if __name__=="__main__":
    assert len(sys.argv)==3,"usage: verifier evidence-directory instrumentation-receipt"
    verify_instrumentation(sys.argv[2])
    print(json.dumps(verify(sys.argv[1]),indent=2))
