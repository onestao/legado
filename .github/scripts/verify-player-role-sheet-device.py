#!/usr/bin/env python3
"""Exact actual role-sheet UI/Room synthetic scope. Injected occurrence state,
not real service/role-cache generation, provider, acoustic, or full acceptance.
"""
import hashlib
import json
import re
import runpy
import struct
import sys
from pathlib import Path

METHOD = "io.legado.app.ui.book.read.PlayerRoleSheetDeviceTest#actualChapterAllRoleSheetIndependentQueryScrollAndExactOwner"
PNG_NAMES = (
    "01-unrecognized", "02-all-fourteen", "03-chapter-seven", "04-chapter-query",
    "05-all-query", "06-all-restored", "07-other-owner",
)
METRICS = [
    "ROLE_SHEET_UI_DAO_INJECTED_CURRENT_OCCURRENCE_V1",
    "FOURTEEN_FULL_ROWS_AND_INDEPENDENT_ALL_SCROLL=PASS",
    "CHAPTER_OCCURRENCES_AND_INDEPENDENT_QUERIES=PASS",
    "ALL_SELECTED_REMOUNT_INDEPENDENT_RESTORE=PASS",
    "SAME_INDEX_FOREIGN_OWNER_REJECTED_OWNED_ROWS_UNCHANGED=PASS",
    "LIVE_SERVICE_SPEAKING_MARKER_NOT_EVALUATED",
    "REAL_PROVIDER_AUDIO_NOT_EVALUATED",
]
CLEANUP = ["owned_rows_removed=1", "owned_books_removed=1", "no_live_playback=1"]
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
    expected = {"metrics.txt", "cleanup.txt"} | {name + ".png" for name in PNG_NAMES}
    assert {f.name for f in path.iterdir()} == expected
    assert all(f.is_file() and not f.is_symlink() for f in path.iterdir())
    metrics = path / "metrics.txt"
    assert 0 < metrics.stat().st_size <= 4096
    assert metrics.read_text(errors="strict").splitlines() == METRICS, "wrong role-sheet scenario receipt"
    cleanup = path / "cleanup.txt"
    assert 0 < cleanup.stat().st_size <= 4096
    assert cleanup.read_text(errors="strict").splitlines() == CLEANUP, "wrong exact owned-row cleanup"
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
        "scope": "PLAYER_ROLE_SHEET_ACTUAL_UI_ROOM_INJECTED_OCCURRENCES_ONLY",
        "status": "SCOPED_CURRENT_DEVICE_GATE_PASS",
        "method": METHOD,
        "exact_test_count": 1,
        "whole_display_visual_review": "REQUIRED",
        "device_geometry": [width, height],
        "actual_stage_receipt": METRICS,
        "actual_cleanup_receipt": CLEANUP,
        "evidence_sha256": digests,
        "instrumentation_sha256": runner_digest,
        "actual_unconfirmed_chapter_no_library_fallback": "PASS",
        "actual_fourteen_rows_scroll_and_independent_queries": "PASS",
        "actual_chapter_membership_from_injected_exact_occurrence_receipt": "PASS",
        "actual_all_selected_remount_and_independent_restore": "PASS",
        "actual_same_index_foreign_owner_isolation": "PASS",
        "actual_owned_books_roles_relations_readback_unchanged_and_cleanup": "PASS",
        "actual_live_role_cache_build_and_generation": "NOT_EVALUATED",
        "actual_live_service_speaking_marker": "NOT_EVALUATED",
        "actual_live_service_acoustic_output": "NOT_EVALUATED",
        "actual_card_return_route": "NOT_EVALUATED",
        "real_provider_or_billing": "NOT_EVALUATED",
        "short_viewport_ime_miuix_eink": "NOT_EVALUATED",
        "physical_phone_acceptance": "NOT_EVALUATED",
        "full_acceptance": "NOT_EVALUATED",
        "release_eligible": False,
    }


if not __debug__:
    sys.exit("optimized Python is not a valid acceptance verifier")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit("usage: verify-player-role-sheet-device.py EVIDENCE_DIR INSTRUMENTATION_RECEIPT")
    try:
        print(json.dumps(verify(Path(sys.argv[1]), Path(sys.argv[2])), indent=2, sort_keys=True))
    except (AssertionError, OSError, ValueError, struct.error) as exc:
        print("PLAYER_ROLE_SHEET_ACTUAL_NOT_PROVED:", exc, file=sys.stderr)
        sys.exit(2)
