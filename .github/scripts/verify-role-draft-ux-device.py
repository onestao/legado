#!/usr/bin/env python3
"""Verify only the exact synthetic role-draft Android fixture receipt.
No real provider, full UI, physical-phone or outer-edit acceptance claim.
"""
import hashlib
import json
import re
import runpy
import struct
import sys
from pathlib import Path

METHOD = "io.legado.app.ui.book.character.CharacterVoiceDraftDeviceTest#actualRoleDraftCancelConfirmStaleAndMissingBookScope"
PNG_NAMES = (
    "role-card-before",
    "role-draft-selected",
    "role-discard-confirm",
    "role-card-after-cancel",
    "role-card-after-confirm",
    "role-card-after-stale",
    "role-card-after-removed",
    "role-card-after-reset",
    "role-card-missing-book",
)
METRICS = [
    "sdk=36 scope=SYNTHETIC_ROLE_DRAFT_ONLY engine=MATERIAL_EXPRESSIVE",
    "OPEN_SEARCH_STAGE_CANCEL_BACK_DISCARD_ZERO_WRITES=PASS",
    "EXPLICIT_CONFIRM_EXACT_ROLE_ROUTE_POLICY_OTHER_ROLES_UNCHANGED=PASS",
    "STALE_OPENING_ROLE_REJECTED_ACTUAL_DB_UNCHANGED=PASS",
    "REMOVED_LOCAL_VOICE_REJECTED_ACTUAL_DB_UNCHANGED=PASS",
    "DEFAULT_RESET_CANCEL_THEN_EXACT_MANUAL_DEFAULT=PASS",
    "MISSING_SAVED_BOOK_EXACT_ROLE_READ_ONLY=PASS",
    "EXACT_SYNTHETIC_FIXTURE_REMOVED_OFFLINE_NO_ACTIVE_SERVICE=PASS",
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
    assert metrics.read_text(errors="strict").splitlines() == METRICS, "wrong role-draft scenario receipt"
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
        "scope": "ROLE_DRAFT_ACTUAL_SYNTHETIC_DEVICE_ONLY",
        "status": "SCOPED_CURRENT_DEVICE_GATE_PASS",
        "method": METHOD,
        "exact_test_count": 1,
        "whole_display_visual_review": "REQUIRED",
        "device_geometry": [width, height],
        "actual_stage_receipt": METRICS,
        "evidence_sha256": digests,
        "instrumentation_sha256": runner_digest,
        "actual_role_draft_cancel_confirm": "PASS",
        "actual_stale_and_removed_local_voice_rejection": "PASS",
        "actual_manual_default_reset": "PASS",
        "actual_missing_book_read_only": "PASS",
        "actual_synthetic_scope_cleanup": "PASS",
        "outer_role_edit_activity": "NOT_EVALUATED",
        "short_viewport_ime_miuix_eink": "NOT_EVALUATED",
        "real_provider_or_audio": "NOT_EVALUATED",
        "physical_phone_acceptance": "NOT_EVALUATED",
        "full_acceptance": "NOT_EVALUATED",
        "release_eligible": False,
    }


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit("usage: verify-role-draft-ux-device.py EVIDENCE_DIR INSTRUMENTATION_RECEIPT")
    try:
        print(json.dumps(verify(Path(sys.argv[1]), Path(sys.argv[2])), indent=2, sort_keys=True))
    except (AssertionError, OSError, ValueError, struct.error) as exc:
        print("ROLE_DRAFT_ACTUAL_NOT_PROVED:", exc, file=sys.stderr)
        sys.exit(2)
