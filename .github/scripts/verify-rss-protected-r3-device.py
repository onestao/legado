#!/usr/bin/env python3
"""Exact one-method device receipt verifier. Never an Android or predictive test itself."""
import hashlib
import json
import pathlib
import re
import sys

METHOD_CLASS = "io.legado.app.ui.rss.article.RssProtectedReturnDeviceTest"
METHOD = "actualProtectedRssReturn"
EXPECTED = {
    "RSS_R3": "PASS",
    "GLOBAL_RECORDS": "2",
    "ORIGIN_A_RECORDS": "1",
    "A2_CACHED_ROW": "1",
    "B_CANARY": "1",
    "CLEANUP_COUNTS": "4,0,0",
    "STOCK_CANONICAL_ROWS": "4",
    "INIT_ASSET_SHA256": "9c9b13b43b68e139fded720c8a7c16ca1e46d3f7aca954131d9f1b72dd581537",
    "INIT_RSS_VERSION": "6",
    "MODE_PREFS_RESTORED": "1",
    "ORDINARY_BACK": "PASS",
    "TOOLBAR_TOUCH": "PASS",
    "IME_DRAFT_RETURN": "PASS",
    "ABA_ROUTE_IDENTITY": "PASS",
    "INVALID_RECONSTRUCTION": "PASS",
    "OLD_CONFIRMATION_BACK_AND_ROUTE_REPLACEMENT": "PASS",
    "STALE_POSITIVE_VALID_POSITIVE_NETWORK_PAGING_NATIVE_PROCESS_RESTORE": "NOT_EVALUATED",
}

def require(condition, why):
    if not condition:
        raise ValueError(why)

def regular(path, limit):
    require(path.is_file() and not path.is_symlink() and 0 < path.stat().st_size <= limit,
            "bounded regular evidence required")
    return path.read_bytes()

def verify(root, transcript, owner_hash, apk_version):
    require(root.is_dir() and not root.is_symlink(), "evidence directory")
    require({p.name for p in root.iterdir()} == {"receipt.txt"}, "exact receipt inventory")
    raw = regular(root / "receipt.txt", 4096)
    fields = {}
    for line in raw.decode("ascii", "strict").splitlines():
        require(line.count("=") == 1, "invalid receipt field")
        key, val = line.split("=", 1)
        require(key not in fields, "duplicate receipt field")
        fields[key] = val
    require(set(fields) == set(EXPECTED) | {"BEFORE_SHA256", "AFTER_SHA256", "OWNER_SHA256",
                                                "STOCK_BEFORE_SHA256", "STOCK_AFTER_SHA256",
                                                "MODE_BEFORE_SHA256", "MODE_AFTER_SHA256",
                                                "INIT_APP_VERSION", "INIT_READY_SHA256", "INIT_SEED_SHA256"}, "exact receipt schema")
    require(all(fields[k] == v for k, v in EXPECTED.items()), "receipt value mismatch")
    require(re.fullmatch(r"[0-9a-f]{64}", owner_hash) and fields["OWNER_SHA256"] == owner_hash, "wrong owner receipt")
    before, after = fields["BEFORE_SHA256"], fields["AFTER_SHA256"]
    require(re.fullmatch(r"[0-9a-f]{64}", before) and before != "0" * 64 and before == after,
            "inventory changed or invalid hash")
    stock_before, stock_after = fields["STOCK_BEFORE_SHA256"], fields["STOCK_AFTER_SHA256"]
    mode_before, mode_after = fields["MODE_BEFORE_SHA256"], fields["MODE_AFTER_SHA256"]
    for first, last, label in ((stock_before, stock_after, "raw stock"), (mode_before, mode_after, "raw mode prefs")):
        require(re.fullmatch(r"[0-9a-f]{64}", first) and first != "0" * 64 and first == last,
                f"{label} changed or invalid hash")
    require(re.fullmatch(r"[1-9][0-9]*", apk_version) and fields["INIT_APP_VERSION"] == apk_version,
            "exact signed app version required")
    require(fields["INIT_READY_SHA256"] == stock_before == fields["INIT_SEED_SHA256"],
            "initial read-only and pre-seed stock snapshots changed")
    require(len({before, stock_before, mode_before}) == 3, "distinct inventory domains required")
    run = regular(transcript, 65536)
    lines = run.decode("utf8", "strict").splitlines()
    status_fields, codes, terminals = {}, [], []
    for line in lines:
        if line.startswith("INSTRUMENTATION_STATUS: "):
            kv = line[len("INSTRUMENTATION_STATUS: "):].split("=", 1)
            if len(kv) == 2 and kv[0] in ("class", "test", "current", "numtests"):
                require(kv[0] not in status_fields, "duplicate instrumentation status")
                status_fields[kv[0]] = kv[1]
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            require(status_fields == {"class": METHOD_CLASS, "test": METHOD, "current": "1", "numtests": "1"},
                    "wrong test identity")
            codes.append(line.rsplit(" ", 1)[1])
            status_fields.clear()
        elif line.startswith("INSTRUMENTATION_CODE: "):
            terminals.append(line.rsplit(" ", 1)[1])
    require(not status_fields and codes == ["1", "0"] and terminals == ["-1"]
            and lines.count("OK (1 test)") == 1, "exact method did not pass")
    require(not any(re.search(r"FAILURES!!!|INSTRUMENTATION_FAILED|shortMsg=|Process crashed|INSTRUMENTATION_ABORTED", x)
                    for x in lines), "instrumentation error")
    return {
        "status": "SCOPED_RECEIPT_VALID_CLEANUP_PENDING",
        "scope": "rss-protected-r3",
        "method": METHOD_CLASS + "#" + METHOD,
        "test_count": 1,
        "receipt_sha256": hashlib.sha256(raw).hexdigest(),
        "instrumentation_sha256": hashlib.sha256(run).hexdigest(),
        "inventory_before_sha256": before,
        "inventory_after_sha256": after,
        "global_records": 2, "origin_a_records": 1, "cached_a2_rows": 1, "b_canary": 1,
        "cleanup_counts": [4, 0, 0],
        "stock_before_sha256": stock_before,
        "stock_after_sha256": stock_after,
        "stock_canonical_rows": 4,
        "initial_read_only_ready_sha256": fields["INIT_READY_SHA256"],
        "pre_seed_ready_sha256": fields["INIT_SEED_SHA256"],
        "initialized_app_version": apk_version,
        "initialized_rss_version": 6,
        "bundled_rss_asset_sha256": fields["INIT_ASSET_SHA256"],
        "mode_before_sha256": mode_before,
        "mode_after_sha256": mode_after,
        "mode_prefs_restored": True,
        "ordinary_protected_return": "PASS",
        "actual_global_and_origin_handlers": "PASS",
        "physical_key_and_toolbar_touch": "PASS",
        "native_predictive_acceptance": "NOT_EVALUATED",
        "stale_positive_actual_dispatch": "NOT_EVALUATED",
        "destructive_positive": "NOT_EVALUATED",
        "network_paging": "NOT_EVALUATED",
        "framework_process_restore": "NOT_EVALUATED",
        "full_release_acceptance": "NOT_EVALUATED",
        "release_ready": False,
    }
if __name__ == "__main__":
    require(len(sys.argv) == 5, "usage: evidence-dir transcript owner-hash apk-version")
    print(json.dumps(verify(pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2]), sys.argv[3], sys.argv[4]), indent=2))
