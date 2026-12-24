#!/usr/bin/env python3
"""Fail an APK build if the host's legacy cross-APK TTS binary ABI disappears.

Verify actual DEX class definitions and implemented public static method signatures,
not string occurrences, method references, JVM classfiles, or Kotlin reflection.
Uses only Python's standard library. Accepts APK(s) or a raw DEX for local probes.
"""
from __future__ import annotations

import argparse
import json
import re
import struct
import sys
import zipfile
from pathlib import Path

BASELINE = Path(__file__).with_name("legacy-tts-abi-baseline.json")
PUBLIC = 0x0001
STATIC = 0x0008
NATIVE = 0x0100
ABSTRACT = 0x0400


def fail(message: str) -> None:
    raise ValueError(message)


def load_baseline() -> dict[str, set[tuple[str, str]]]:
    raw = json.loads(BASELINE.read_text(encoding="utf-8"))["classes"]
    expected = {
        owner: {(item["name"], item["descriptor"]) for item in methods}
        for owner, methods in raw.items()
    }
    # An accidental empty/reduced baseline must not silently disable the gate.
    if len(expected) != 8 or sum(map(len, expected.values())) != 38:
        fail("Legacy TTS ABI baseline must contain exactly 8 classes / 38 unique methods")
    return expected


def dex_methods(data: bytes, expected_owners: set[str]) -> dict[str, set[tuple[str, str]]]:
    if len(data) < 112 or not re.fullmatch(rb"dex\n0(?:35|37|38|39|40)\x00", data[:8]):
        fail("Unsupported or malformed standard DEX header")

    def u32(offset: int) -> int:
        return struct.unpack_from("<I", data, offset)[0]

    def u16(offset: int) -> int:
        return struct.unpack_from("<H", data, offset)[0]

    def uleb(offset: int) -> tuple[int, int]:
        value = 0
        for shift in range(0, 35, 7):
            byte = data[offset]
            offset += 1
            value |= (byte & 127) << shift
            if byte < 128:
                return value, offset
        fail("Malformed DEX ULEB128")

    if u32(32) != len(data) or u32(36) != 112 or u32(40) != 0x12345678:
        fail("Unexpected DEX file size, header size, or endian marker")
    ns, so, nt, to, np, po, nf, fo, nm, mo, nc, co = struct.unpack_from("<12I", data, 56)
    for count, offset, width in ((ns, so, 4), (nt, to, 4), (np, po, 12),
                                 (nf, fo, 8), (nm, mo, 8), (nc, co, 32)):
        if count and (offset < 112 or offset + count * width > len(data)):
            fail("DEX ID/class table out of bounds")
    strings: dict[int, str] = {}

    def string(index: int) -> str:
        if index >= ns:
            fail("DEX string index out of bounds")
        if index not in strings:
            _, start = uleb(u32(so + 4 * index))
            # Relevant Java descriptors/names are ASCII. MUTF-8 in unrelated strings
            # cannot change their exact identity; invalid bytes never match the baseline.
            strings[index] = data[start:data.index(b"\0", start)].decode("utf-8", errors="replace")
        return strings[index]

    def typ(index: int) -> str:
        if index >= nt:
            fail("DEX type index out of bounds")
        return string(u32(to + 4 * index))

    def proto(index: int) -> str:
        if index >= np:
            fail("DEX proto index out of bounds")
        offset = po + index * 12
        ret = typ(u32(offset + 4))
        params = u32(offset + 8)
        args = "".join(typ(u16(params + 4 + 2 * j)) for j in range(u32(params))) if params else ""
        return f"({args}){ret}"

    def method(index: int) -> tuple[str, str, str]:
        if index >= nm:
            fail("DEX method index out of bounds")
        offset = mo + 8 * index
        return typ(u16(offset)), string(u32(offset + 4)), proto(u16(offset + 2))

    result: dict[str, set[tuple[str, str]]] = {}
    for i in range(nc):
        offset = co + i * 32
        owner = typ(u32(offset))
        if owner not in expected_owners:
            continue
        if owner in result:
            fail(f"Duplicate DEX class definition: {owner}")
        if not u32(offset + 4) & PUBLIC:
            fail(f"Legacy ABI class is not public: {owner}")
        cursor = u32(offset + 24)
        result[owner] = set()
        if not cursor:
            continue
        counts = []
        for _ in range(4):
            count, cursor = uleb(cursor)
            counts.append(count)
        # Skip static/instance field definitions, then read actual direct/virtual methods.
        for _ in range(counts[0] + counts[1]):
            _, cursor = uleb(cursor)
            _, cursor = uleb(cursor)
        for count in counts[2:]:
            index = 0
            for _ in range(count):
                delta, cursor = uleb(cursor)
                index += delta
                access, cursor = uleb(cursor)
                code_offset, cursor = uleb(cursor)
                defining_owner, name, descriptor = method(index)
                if defining_owner != owner:
                    fail(f"Malformed DEX method class owner: {defining_owner} vs {owner}")
                if access & (PUBLIC | STATIC) == PUBLIC | STATIC and not access & (NATIVE | ABSTRACT) and code_offset:
                    if code_offset < 112 or code_offset + 16 > len(data):
                        fail(f"Invalid DEX code item for {owner}.{name}")
                    result[owner].add((name, descriptor))
    return result


def inspect(path: Path, expected_owners: set[str]) -> dict[str, set[tuple[str, str]]]:
    if path.suffix.lower() == ".dex":
        return dex_methods(path.read_bytes(), expected_owners)
    found: dict[str, set[tuple[str, str]]] = {}
    with zipfile.ZipFile(path) as apk:
        dex_items = [item for item in apk.infolist() if re.fullmatch(r"classes(?:\d+)?\.dex", item.filename)]
        if not dex_items:
            fail("APK has no root classes*.dex entries")
        if len({item.filename for item in dex_items}) != len(dex_items):
            fail("APK contains duplicate DEX filenames")
        for item in dex_items:
            for owner, methods in dex_methods(apk.read(item), expected_owners).items():
                if owner in found:
                    fail(f"Duplicate legacy ABI class across APK DEX files: {owner}")
                found[owner] = methods
    return found


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("artifacts", nargs="+", type=Path)
    args = parser.parse_args()
    try:
        expected = load_baseline()
    except (OSError, ValueError, KeyError, TypeError) as error:
        print(f"FAIL: invalid baseline: {error}", file=sys.stderr)
        return 1
    failed = False
    for artifact in args.artifacts:
        try:
            actual = inspect(artifact, set(expected))
            missing_classes = sorted(set(expected) - actual.keys())
            missing_methods = sorted((owner, name, descriptor) for owner, methods in expected.items()
                                     for name, descriptor in methods - actual.get(owner, set()))
            if missing_classes or missing_methods:
                failed = True
                print(f"FAIL {artifact}: {len(missing_classes)} missing classes, {len(missing_methods)} missing methods", file=sys.stderr)
                for owner in missing_classes:
                    print(f"  class {owner}", file=sys.stderr)
                for owner, name, descriptor in missing_methods:
                    print(f"  method {owner}.{name}{descriptor}", file=sys.stderr)
            else:
                print(f"PASS {artifact}: 8 legacy ABI classes / 38 public static method implementations")
        except (OSError, ValueError, KeyError, IndexError, struct.error, zipfile.BadZipFile) as error:
            failed = True
            print(f"FAIL {artifact}: {error}", file=sys.stderr)
    return int(failed)


if __name__ == "__main__":
    sys.exit(main())
