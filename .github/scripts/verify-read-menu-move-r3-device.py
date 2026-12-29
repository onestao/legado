#!/usr/bin/env python3
"""Exact scoped synthetic moved-order receipt verifier; never a device test."""
import hashlib
import json
import pathlib
import re
import sys

METHOD_CLASS = "io.legado.app.ui.book.read.config.ReadMenuMovedOrderDeviceTest"
METHOD = "actualMovedOrderAndRecreation"
FIRST = ["search","autoPage","replaceRule","nightTheme","characters","paragraphRules","bubble","readAssistant","aiSummary"]
SECOND = ["catalog","readAloud","readStyle","setting"]
def digest(s): return hashlib.sha256(s.encode("utf-8")).hexdigest()
def ref(id): return dict(type="builtin",id=id,titleOverride="",iconPath="",nightIconPath="")
def layout(first): return dict(firstRow=[ref(x) for x in first],secondRow=[ref(x) for x in SECOND])
def semantic(first):
    def frame(v):return str(len(v))+":"+v
    def row(ids):return frame(str(len(ids)))+"".join("".join(frame(v) for v in ref(id).values()) for id in ids)
    return digest(row(first)+row(SECOND))
MOVED=[FIRST[1],FIRST[0]]+FIRST[2:]
BASE_ORDER=semantic(FIRST)
MOVE_ORDER=semantic(MOVED)
ABSENT=digest("absent")
BASE_RAW=digest("present:"+json.dumps(layout(FIRST),ensure_ascii=False,indent=2))
MOVE_RAW=digest("present:"+json.dumps(layout(MOVED),ensure_ascii=False,indent=2))
EXPECTED={
    "READ_MENU_MOVE_R3":"PASS","TARGET_IDS":"search,autoPage",
    "BASE_ORDER_SHA256":BASE_ORDER,
    "MOVE_INTERMEDIATE_SHA256":MOVE_ORDER,"MOVE_SAVED_SHA256":MOVE_ORDER,
    "MOVE_HELD_RAW_SHA256":ABSENT,"MOVE_RAW_SAVED_SHA256":MOVE_RAW,
    "REVERSE_INTERMEDIATE_SHA256":BASE_ORDER,"REVERSE_SAVED_SHA256":BASE_ORDER,
    "REVERSE_HELD_RAW_SHA256":MOVE_RAW,"REVERSE_RAW_SAVED_SHA256":BASE_RAW,
    "REPEAT_INTERMEDIATE_SHA256":MOVE_ORDER,"REPEAT_SAVED_SHA256":MOVE_ORDER,
    "REPEAT_HELD_RAW_SHA256":BASE_RAW,"REPEAT_RAW_SAVED_SHA256":MOVE_RAW,
    "RECREATE_SAVED_SHA256":MOVE_ORDER,"CANCEL_SAVED_SHA256":MOVE_ORDER,
    "CONFIRM_SAVED_SHA256":BASE_ORDER,"RAW_BEFORE_SHA256":ABSENT,"RAW_AFTER_SHA256":ABSENT,
    "DAO_BEFORE_COUNT":"0","DAO_AFTER_COUNT":"0",
    "PHYSICAL_MOVED_RELEASE":"PASS","PHYSICAL_MOVED_BACK_SETTLES":"PASS",
    "DISTINCT_ACTIVITY_RECREATION_ROW_1":"PASS","RESET_NEGATIVE_POSITIVE":"PASS",
    "CUSTOM_CROSSSTORE_ROTATION_NATIVE_ACTIVE_DRAG_RECREATE":"NOT_EVALUATED",
}
def require(condition, why):
    if not condition:
        raise ValueError(why)

def regular(path, limit):
    require(path.is_file() and not path.is_symlink() and 0 < path.stat().st_size <= limit,
            "bounded regular evidence required")
    return path.read_bytes()

def verify(root, transcript, owner_hash):
    require(root.is_dir() and not root.is_symlink(), "evidence directory")
    require({p.name for p in root.iterdir()} == {"metrics.txt"}, "exact receipt inventory")
    raw = regular(root / "metrics.txt", 4096)
    fields = {}
    for line in raw.decode("ascii", "strict").splitlines():
        require(line.count("=")==1,"invalid receipt field")
        key,value=line.split("=",1)
        require(key not in fields,"duplicate receipt field")
        fields[key]=value
    require(set(fields)==set(EXPECTED)|{"OWNER_SHA256"},"exact receipt schema")
    require(all(fields[k]==v for k,v in EXPECTED.items()),"actual observed order/raw/route mismatch")
    require(re.fullmatch(r"[0-9a-f]{64}",owner_hash) and fields["OWNER_SHA256"]==owner_hash,"wrong owner receipt")
    run = regular(transcript, 65536)
    lines = run.decode("utf8", "strict").splitlines()
    status_fields, codes, terminals, chronology = {}, [], [], []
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
            chronology.append("status:"+codes[-1])
            status_fields.clear()
        elif line.startswith("INSTRUMENTATION_CODE: "):
            terminals.append(line.rsplit(" ", 1)[1])
            chronology.append("terminal:"+terminals[-1])
        elif line == "OK (1 test)":
            chronology.append("OK")
    require(chronology==["status:1","status:0","OK","terminal:-1"],"wrong instrumentation chronology")
    require(not status_fields and codes == ["1", "0"] and terminals == ["-1"]
            and lines.count("OK (1 test)") == 1, "exact method did not pass")
    require(not any(re.search(r"FAILURES!!!|INSTRUMENTATION_FAILED|shortMsg=|Process crashed|INSTRUMENTATION_ABORTED", x)
                    for x in lines), "instrumentation error")
    return {
        "status":"SCOPED_RECEIPT_VALID_CLEANUP_PENDING",
        "scope":"read-menu-move-r3",
        "method":METHOD_CLASS+"#"+METHOD,
        "receipt_sha256":hashlib.sha256(raw).hexdigest(),
        "instrumentation_sha256":hashlib.sha256(run).hexdigest(),
        "baseline_order_sha256":BASE_ORDER,"moved_order_sha256":MOVE_ORDER,
        "raw_before_sha256":ABSENT,"raw_after_sha256":ABSENT,
        "custom_dao_counts":[0,0],
        "ordinary_move_release_and_back_settlement":"PASS",
        "settled_activity_recreation":"PASS","actual_reset_cancel_confirm":"PASS",
        "physical_rotation":"NOT_EVALUATED","native_predictive":"NOT_EVALUATED",
        "custom_crossstore":"NOT_EVALUATED","active_drag_recreation":"NOT_EVALUATED",
        "disk_durability_process_restore":"NOT_EVALUATED","release_ready":False,
    }
if __name__=="__main__":
    require(len(sys.argv)==4,"usage: evidence-dir transcript owner-hash")
    print(json.dumps(verify(pathlib.Path(sys.argv[1]),pathlib.Path(sys.argv[2]),sys.argv[3]),indent=2))
