#!/usr/bin/env python3
"""Verify only the exact synthetic loopback role-audition Android fixture receipt.
Four requests and three player admissions are exact fixture assertions,
not raw packet capture or acoustic/service-lifecycle evidence.
"""
import hashlib
import json
import re
import runpy
import struct
import sys
from pathlib import Path

METHOD = "io.legado.app.ui.book.character.CharacterVoiceDraftDeviceTest#actualRoleAuditionExplicitLoopbackStopDisposeAndPreemptHook"
PNG_NAMES = (
    "role-audition-playing",
    "role-audition-stopped",
    "role-audition-preempt",
    "role-audition-disposed",
    "role-audition-reopened",
)
METRICS = [
    "sdk=36 scope=SYNTHETIC_ROLE_AUDITION_LOOPBACK_ONLY service_start=NOT_EVALUATED",
    "OPEN_SEARCH_DRAFT_AND_THROWING_OWNER_ZERO_REQUESTS=PASS",
    "EXPLICIT_TAP_ACTUAL_WAV_ONE_REQUEST_OWNER_STOP_TEMP_REMOVED=PASS",
    "FOREIGN_OWNER_NO_STOP_DIRECT_SERVICE_HOOK_STOP_NO_SERVICE_START=PASS",
    "DISPOSE_HELD_REQUEST_LATE_RESPONSE_NO_NEW_PLAYER_CREATION_OR_REQUEST=PASS",
    "FRESH_OWNER_ACTUAL_WAV_EXACT_FOUR_TOTAL_REQUESTS_NO_ROLE_OR_PROBE_WRITES=PASS",
    "EXACT_FIXTURE_REMOVED_OFFLINE_NO_SERVICE_TEMP_FILES=PASS",
]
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


def verify(path, instrumentation):
    verify_instrumentation(instrumentation)
    assert path.is_dir() and not path.is_symlink()
    expected = {"metrics.txt"} | {name + ".png" for name in PNG_NAMES}
    assert {f.name for f in path.iterdir()} == expected
    assert all(f.is_file() and not f.is_symlink() for f in path.iterdir())
    metrics = path / "metrics.txt"
    assert 0 < metrics.stat().st_size <= 4096
    assert metrics.read_text(errors="strict").splitlines() == METRICS, "wrong role-audition scenario receipt"
    geometry = set()
    for name in PNG_NAMES:
        image = path / (name + ".png")
        assert 0 < image.stat().st_size <= 24 * 1024 * 1024
        validate_png(image, True)
        with image.open("rb") as stream:
            raw = stream.read(24)
        assert raw[:8] == b"\x89PNG\r\n\x1a\n" and raw[12:16] == b"IHDR"
        width, height = struct.unpack(">II", raw[16:24])
        assert width > 0 and height > width
        geometry.add((width, height))
    assert len(geometry) == 1, "inconsistent full-display geometry"
    digests = {}
    for name in sorted(expected):
        with (path / name).open("rb") as stream:
            digests[name] = hashlib.file_digest(stream, "sha256").hexdigest()
    with instrumentation.open("rb") as stream:
        runner_digest = hashlib.file_digest(stream, "sha256").hexdigest()
    width, height = next(iter(geometry))
    return {
        "scope": "ROLE_AUDITION_ACTUAL_SYNTHETIC_LOOPBACK_DEVICE_ONLY",
        "status": "SCOPED_CURRENT_DEVICE_GATE_PASS",
        "method": METHOD,
        "exact_test_count": 1,
        "whole_display_visual_review": "REQUIRED",
        "device_geometry": [width, height],
        "actual_stage_receipt": METRICS,
        "evidence_sha256": digests,
        "instrumentation_sha256": runner_digest,
        "actual_open_search_draft_no_request": "PASS",
        "actual_throwing_and_reentrant_callback_no_request": "PASS",
        "actual_local_silent_pcm_playing_state_and_own_stop": "PASS",
        "actual_foreign_owner_no_stop_and_direct_preempt_hook": "PASS",
        "actual_held_request_dispose_no_late_player_admission": "PASS",
        "actual_fresh_owner_playing_state": "PASS",
        "fixture_asserted_loopback_gets": 4,
        "fixture_asserted_loopback_connections": 4,
        "fixture_asserted_player_creation_admissions": 3,
        "count_evidence_scope": "EXACT_INSTRUMENTATION_ASSERTIONS_NOT_PACKET_CAPTURE",
        "actual_no_role_or_probe_writes_and_temp_cleanup": "PASS",
        "actual_synthetic_scope_cleanup": "PASS",
        "actual_reader_service_lifecycle": "NOT_EVALUATED",
        "real_provider_or_billing": "NOT_EVALUATED",
        "acoustic_output": "NOT_EVALUATED",
        "outer_role_edit_activity": "NOT_EVALUATED",
        "short_viewport_ime_miuix_eink": "NOT_EVALUATED",
        "physical_phone_acceptance": "NOT_EVALUATED",
        "full_acceptance": "NOT_EVALUATED",
        "release_eligible": False,
    }


if not __debug__:
    sys.exit("optimized Python is not a valid acceptance verifier")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit("usage: verify-role-audition-device.py EVIDENCE_DIR INSTRUMENTATION_RECEIPT")
    try:
        print(json.dumps(verify(Path(sys.argv[1]), Path(sys.argv[2])), indent=2, sort_keys=True))
    except (AssertionError, OSError, ValueError, struct.error) as exc:
        print("ROLE_AUDITION_ACTUAL_NOT_PROVED:", exc, file=sys.stderr)
        sys.exit(2)
