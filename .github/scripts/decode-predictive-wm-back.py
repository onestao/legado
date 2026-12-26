#!/usr/bin/env python3
"""Diagnostic extract only; never substitutes for examining actual display PNGs.
Schema: AOSP android16-release WindowManagerServiceDumpProto field 12
BackNavigationProto fields 1 bool, 2 int32, 3 bool, 4 string, 5 bool.
"""
import json, sys
from pathlib import Path

def varint(data, pos):
    v = 0
    for shift in range(0,70,7):
        if pos >= len(data):
            raise ValueError("truncated varint")
        b = data[pos]
        pos += 1
        if shift == 63 and b > 1:
            raise ValueError("varint overflow")
        v |= (b & 127) << shift
        if b < 128:
            return v, pos
    raise ValueError("varint too long")

def fields(data):
    pos = 0
    while pos < len(data):
        key, pos = varint(data,pos)
        number, kind = key >> 3, key & 7
        if number == 0:
            raise ValueError("zero field")
        if kind == 0:
            value,pos = varint(data,pos)
        elif kind in (1,5):
            n = 8 if kind == 1 else 4
            value=data[pos:pos+n]; pos += n
            if len(value)!=n:
                raise ValueError("truncated fixed field")
        elif kind == 2:
            n,pos=varint(data,pos)
            if n > len(data)-pos:
                raise ValueError("truncated length field")
            value=data[pos:pos+n]; pos+=n
        else:
            raise ValueError("unsupported wire type %s" % kind)
        yield number,kind,value

def decode(data):
    if not 0 < len(data) <= 16*1024*1024:
        raise ValueError("unexpected dump size")
    back = [(kind,value) for number,kind,value in fields(data) if number==12]
    if len(back)!=1 or back[0][0]!=2:
        raise ValueError("missing or duplicate WindowManagerServiceDumpProto.back_navigation")
    names={1:"animation_in_progress",2:"last_back_type",3:"show_wallpaper",4:"main_open_activity",5:"animation_running"}
    result={}
    for number,kind,value in fields(back[0][1]):
        name=names.get(number)
        if name is None:
            continue
        if name in result:
            raise ValueError("duplicate field "+name)
        if number==4:
            if kind!=2: raise ValueError("invalid activity field")
            value=value.decode("utf-8",errors="strict")
        elif number==2:
            if kind!=0: raise ValueError("invalid type field")
            value=value & 0xffffffff
            if value>=0x80000000: value-=0x100000000
        else:
            if kind!=0 or value not in (0,1): raise ValueError("invalid bool field")
            value=bool(value)
        result[name]=value
    return result

def gate(directory,home):
    names=("root-before","root-held","root-cancelled","launcher-after")
    data={name:decode((directory/(name+"-window.pb")).read_bytes()) for name in names}
    held=data["root-held"]
    # Missing bool means protobuf default false, not positive evidence.
    gate_pass=(held.get("animation_in_progress") is True and held.get("animation_running") is True
        and held.get("last_back_type")==1 and home in held.get("main_open_activity","")
        and all(not data[n].get("animation_in_progress",False) for n in ("root-before","root-cancelled","launcher-after")))
    print(json.dumps({"os_server_home_animation_gate": "PASS" if gate_pass else "NOT_PROVED",
        "whole_display_launcher_visual_review": "REQUIRED", "decoded":data},indent=2))
    return gate_pass

def selftest():
    # Tiny synthetic wire fixture to prove decoder only, not device behavior.
    payload=bytes([8,1,16,1,24,1,34,4])+b"home"+bytes([40,1])
    d=decode(bytes([98,len(payload)])+payload)
    assert d==dict(animation_in_progress=True,last_back_type=1,show_wallpaper=True,main_open_activity="home",animation_running=True)
    for bad in (b"",bytes([98,255]),bytes([98,2,8,2]),bytes([0])):
        try: decode(bad)
        except ValueError: pass
        else: raise AssertionError("bad wire accepted")
    print("Synthetic decoder fixtures PASS (not device evidence)")
if __name__=="__main__":
    if len(sys.argv)==2 and sys.argv[1]=="--selftest":
        selftest()
    elif len(sys.argv)==3:
        try: sys.exit(0 if gate(Path(sys.argv[1]),sys.argv[2]) else 2)
        except (ValueError,OSError) as exc:
            print("OS_SERVER_HOME_ANIMATION_NOT_PROVED:",exc,file=sys.stderr)
            sys.exit(2)
    else:
        sys.exit("usage: decode-wm-back.py EVIDENCE_DIR HOME_PACKAGE | --selftest")
