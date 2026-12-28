#!/usr/bin/env python3
"""Actual local synthetic PCM service + actual reader role marker only.
Request counts and file-byte identity are exact instrumentation assertions,
not packet capture, real provider, natural speech, audible/acoustic or full acceptance.
"""
import hashlib
import json
import re
import runpy
import struct
import sys
from pathlib import Path

METHOD = "io.legado.app.ui.book.read.PlayerRoleSpeakingDeviceTest#actualLocalPcmRoleSpeakingReceiptAndPlayerMarker"
PNGS = ("01-playing-role.png", "02-paused-role.png", "03-resumed-role.png", "04-narrator-no-marker.png")
CLEANUP = ["exact_fixture_service_stopped=1", "exact_fixture_rows_removed=1",
           "scoped_preferences_restored=1", "no_ai_requests=1"]
STAGES = ("held-before-audio", "playing-exact-role", "paused-no-marker", "resumed-role", "narrator-seek-no-marker")
STAGE_KEYS = {"stage", "phase", "serviceSession", "cueIndex", "playing", "positionMs", "audioSessionId",
              "musicActive", "actualRouteId", "cachedPcmSha256", "receiptPresent", "tagReceiptMatches",
              "markerVisible", "roleProofDigest", "planDigest", "cueDigest", "receiptExact"}
REQUEST_KEYS = {"kind", "voice", "code", "startedMs", "endedMs", "complete", "bytes", "waveSha256", "querySha256"}
BODY_BYTES = {"narrator": 384044, "role": 960044}
validate_png = runpy.run_path(str(Path(__file__).with_name("compose-qa-verify.py")))["validate_png"]

def verify_instrumentation(path):
    assert path.is_file() and not path.is_symlink()
    assert 0 < path.stat().st_size <= 4 * 1024 * 1024
    cls, method = METHOD.split("#")
    current = {}
    events = []
    for line in path.read_text(errors="strict").splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key, sep, value = line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            assert key and sep and key not in current, "malformed/duplicate instrumentation status"
            current[key] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code = int(line.rsplit(" ", 1)[1])
            assert code in (0, 1), "failed/ignored instrumentation status"
            assert current.get("class") == cls and current.get("test") == method
            assert current.get("numtests") == "1" and current.get("current") == "1"
            assert current.get("id") == "AndroidJUnitRunner", "wrong exact runner receipt"
            events.append(code)
            current = {}
        elif re.fullmatch(r"OK \(\d+ tests?\)", line):
            assert line == "OK (1 test)" and not current
            events.append("OK")
        elif line.startswith("INSTRUMENTATION_CODE: "):
            assert line == "INSTRUMENTATION_CODE: -1" and not current
            events.append("END")
        elif line.startswith(("INSTRUMENTATION_FAILED", "INSTRUMENTATION_ABORTED",
                              "FAILURES!!!", "INSTRUMENTATION_RESULT: shortMsg=",
                              "INSTRUMENTATION_RESULT: longMsg=")):
            raise AssertionError("instrumentation error receipt")
    assert not current and events == [1, 0, "OK", "END"], "missing/duplicate/out-of-order runner receipts"


def read_bounded(path, maximum):
    assert path.is_file() and not path.is_symlink()
    assert 0 < path.stat().st_size <= maximum
    data = path.read_bytes()
    assert 0 < len(data) <= maximum
    return data

def unique_object(items):
    result = {}
    for key, value in items:
        assert key not in result, "duplicate JSON key"
        result[key] = value
    return result

def integer(x, low=0, high=2**63-1):
    assert type(x) is int and low <= x <= high
    return x

def boolean(x):
    assert type(x) is bool
    return x

def digest(x):
    assert isinstance(x, str) and re.fullmatch(r"[0-9a-f]{64}", x)
    return x

def optional_digest(x):
    return None if x is None else digest(x)

def assert_no_marker(row, ui_evaluated):
    assert row["receiptPresent"] is False and row["tagReceiptMatches"] is False and row["receiptExact"] is False
    assert row["roleProofDigest"] is None
    assert row["markerVisible"] is (False if ui_evaluated else None)

def verify_receipt(path):
    data = json.loads(read_bounded(path, 32768).decode("utf-8","strict"), object_pairs_hook=unique_object,
                      parse_constant=lambda x: (_ for _ in ()).throw(ValueError("nonfinite JSON")))
    assert isinstance(data, dict) and set(data) == {"scope","stages","requests","bodyHashes"}
    assert data["scope"] == "ACTUAL_LOCAL_PCM_ROLE_SPEAKING_ONLY"
    bodies = data["bodyHashes"]
    assert isinstance(bodies,dict) and set(bodies)==set(BODY_BYTES)
    assert digest(bodies["narrator"]) != digest(bodies["role"])
    requests=data["requests"]
    assert isinstance(requests,list) and 2<=len(requests)<=8
    last_end=0
    completed=set()
    for req in requests:
        assert isinstance(req,dict) and set(req)==REQUEST_KEYS
        assert req["kind"]=="audio" and req["voice"] in BODY_BYTES and integer(req["code"])==200
        assert integer(req["startedMs"],1)>=last_end
        assert integer(req["endedMs"],1)>=req["startedMs"]
        last_end=req["endedMs"]
        assert integer(req["bytes"])==BODY_BYTES[req["voice"]]
        assert digest(req["waveSha256"])==bodies[req["voice"]]
        digest(req["querySha256"])
        if boolean(req["complete"]): completed.add(req["voice"])
    assert completed=={"narrator","role"}, "both local PCM responses must complete"
    stages=data["stages"]
    assert isinstance(stages,list) and len(stages)==len(STAGES)
    for row,name in zip(stages,STAGES):
        assert isinstance(row,dict) and set(row)==STAGE_KEYS and row["stage"]==name
        integer(row["serviceSession"],0)
        integer(row["cueIndex"],-1,2**31-1)
        integer(row["positionMs"],-1)
        integer(row["audioSessionId"],-1,2**31-1)
        for k in ("playing","musicActive","receiptPresent","tagReceiptMatches","receiptExact"): boolean(row[k])
        if row["markerVisible"] is not None: boolean(row["markerVisible"])
        if row["actualRouteId"] is not None: integer(row["actualRouteId"],1)
        for k in ("cachedPcmSha256","roleProofDigest","planDigest","cueDigest"): optional_digest(row[k])
    held,positive,paused,resumed,narrator=stages
    assert held["phase"] in ("preparing","buffering") and held["playing"] is False
    assert_no_marker(held,False)
    assert paused["phase"]=="paused" and paused["playing"] is False
    assert_no_marker(paused,True)
    for row in (positive,resumed):
        assert row["phase"]=="playing" and row["playing"] is row["musicActive"] is True
        assert row["receiptPresent"] is row["tagReceiptMatches"] is row["receiptExact"] is row["markerVisible"] is True
        integer(row["audioSessionId"],1,2**31-1)
        integer(row["positionMs"],100)
        integer(row["cueIndex"],0,2**31-1)
        integer(row["serviceSession"],1)
        integer(row["actualRouteId"],1)
        for k in ("roleProofDigest","planDigest","cueDigest"): digest(row[k])
        assert row["cachedPcmSha256"]==bodies["role"]
    assert positive["roleProofDigest"]==resumed["roleProofDigest"]
    assert positive["planDigest"]==resumed["planDigest"]
    assert positive["actualRouteId"]==resumed["actualRouteId"]
    assert narrator["phase"]=="playing" and narrator["playing"] is narrator["musicActive"] is True
    assert_no_marker(narrator,True)
    assert narrator["cachedPcmSha256"]==bodies["narrator"]
    assert integer(narrator["actualRouteId"],1)!=positive["actualRouteId"]
    assert integer(narrator["cueIndex"],0,2**31-1)!=positive["cueIndex"]
    assert digest(narrator["cueDigest"])!=positive["cueDigest"]
    integer(narrator["serviceSession"],1)
    return data

def verify(directory,instrumentation):
    verify_instrumentation(instrumentation)
    assert directory.is_dir() and not directory.is_symlink()
    expected={"receipt.json","cleanup.txt"}|set(PNGS)
    assert len(expected)==6 and {f.name for f in directory.iterdir()}==expected
    assert all(f.is_file() and not f.is_symlink() for f in directory.iterdir())
    data=verify_receipt(directory/"receipt.json")
    assert read_bounded(directory/"cleanup.txt",4096).decode("utf-8","strict").splitlines()==CLEANUP
    geometry=set()
    for name in PNGS:
        pic=directory/name
        raw=read_bounded(pic,24*1024*1024)
        validate_png(pic,True)
        assert raw[:8]==b"\x89PNG\r\n\x1a\n" and raw[12:16]==b"IHDR"
        w,h=struct.unpack(">II",raw[16:24])
        assert 0<w<h<=16384
        geometry.add((w,h))
    assert len(geometry)==1
    digests={}
    for name in sorted(expected):
        with (directory/name).open("rb") as f: digests[name]=hashlib.file_digest(f,"sha256").hexdigest()
    with instrumentation.open("rb") as f: runner_digest=hashlib.file_digest(f,"sha256").hexdigest()
    return {
        "scope":"ACTUAL_LOCAL_PCM_ROLE_SPEAKING_ONLY",
        "status":"SCOPED_CURRENT_DEVICE_GATE_PASS",
        "method":METHOD,
        "exact_test_count":1,
        "device_geometry":list(next(iter(geometry))),
        "evidence_sha256":digests,
        "instrumentation_sha256":runner_digest,
        "actual_receipt":data,
        "actual_cleanup_receipt":CLEANUP,
        "actual_held_before_audio_no_service_receipt":"PASS",
        "actual_local_http_pcm_media3_service_role_receipt_and_panel_marker":"PASS",
        "actual_pause_resume_and_narrator_seek_marker_clearing":"PASS",
        "actual_foreign_stale_matcher_with_actual_receipt":"FIXTURE_ASSERTION_PASS_NOT_REAL_FOREIGN_PLAYBACK",
        "actual_current_role_cache":"SEEDED_EXACT_SUCCESS_NOT_AI_GENERATION",
        "fixture_asserted_loopback_audio_gets":len(data["requests"]),
        "fixture_asserted_ai_requests":0,
        "request_evidence_scope":"EXACT_INSTRUMENTATION_ASSERTIONS_NOT_PACKET_CAPTURE",
        "pcm_file_identity_scope":"FIXTURE_ASSERTED_EXACT_LOCAL_WAV_CACHE_SHA_NOT_ACOUSTIC_PROOF",
        "whole_display_visual_review":"REQUIRED",
        "actual_buffering_ui_marker":"NOT_EVALUATED_BEFORE_PANEL_OPEN",
        "actual_acoustic_output":"NOT_EVALUATED",
        "native_tts_plugin_acceptance":"NOT_EVALUATED",
        "real_provider_or_billing":"NOT_EVALUATED",
        "physical_phone_acceptance":"NOT_EVALUATED",
        "full_acceptance":"NOT_EVALUATED",
        "release_eligible":False,
    }

if not __debug__: sys.exit("optimized Python is not a valid acceptance verifier")

if __name__=="__main__":
    if len(sys.argv)!=3: sys.exit("usage: verify-player-role-speaking-device.py EVIDENCE_DIR INSTRUMENTATION_RECEIPT")
    try: print(json.dumps(verify(Path(sys.argv[1]),Path(sys.argv[2])),indent=2,sort_keys=True))
    except (AssertionError,OSError,ValueError,TypeError,KeyError,struct.error) as exc:
        print("PLAYER_ROLE_SPEAKING_ACTUAL_NOT_PROVED:",exc,file=sys.stderr);sys.exit(2)
