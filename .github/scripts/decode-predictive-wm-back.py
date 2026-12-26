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

def decode_initial_idle(data, expected_focused_app):
    """Only callers at the first pre-gesture snapshot may use this exception.

    Android 16 r3 WMS.dumpDebugLocked always calls BackNavigationController.
    ProtoOutputStream omits default false/0/empty values, and endObjectImpl
    omits an empty single message. No field 12 can therefore be legitimate
    before any back has occurred, but must never count as active evidence.
    AOSP: refs/tags/android-16.0.0_r3, core/java/android/util/proto/
    ProtoOutputStream.java; services/core/java/com/android/server/wm/
    WindowManagerService.java, BackNavigationController.java; core/proto/
    android/server/windowmanagerservice.proto.
    """
    if not 0 < len(data) <= 16*1024*1024:
        raise ValueError("unexpected dump size")
    entries=list(fields(data))
    if any(number==12 for number,_,_ in entries):
        return decode(data)  # Preserve all original field-12 checks.

    # The exception is restricted to a complete, known Android 16 WMS
    # envelope, with exact focused Activity and valid window frames.
    kinds={1:2,2:2,3:2,4:2,5:2,6:0,7:0,8:0,9:0,10:0,11:0}
    root={}
    for number,kind,value in entries:
        if number not in kinds or number in root or kind!=kinds[number]:
            raise ValueError("invalid initial-idle WMS envelope")
        if number in (6,10,11) and value not in (0,1):
            raise ValueError("invalid initial-idle WMS bool")
        if number in (7,8,9) and not (0 <= value <= 0x7fffffff or
                                      0xffffffff80000000 <= value <= 0xffffffffffffffff):
            raise ValueError("invalid initial-idle WMS int32")
        if kind==2 and not value:
            raise ValueError("empty initial-idle WMS field")
        root[number]=value
    if not {1,2,3,4,11}.issubset(root) or root[11]!=1:
        raise ValueError("incomplete initial-idle WMS envelope")
    # Validate nested wire framing, not just length. A real hierarchy
    # includes exactly one nonempty RootWindowContainer.window_container.
    if not list(fields(root[1])):
        raise ValueError("missing initial-idle WMS policy")
    containers=[(kind,value) for number,kind,value in fields(root[2]) if number==1]
    if len(containers)!=1 or containers[0][0]!=2 or not list(fields(containers[0][1])):
        raise ValueError("missing initial-idle WMS hierarchy")

    def identifier(data):
        values={}
        for number,kind,value in fields(data):
            if number not in (1,2,3) or number in values or kind!=(2 if number==3 else 0):
                raise ValueError("invalid initial-idle WMS identifier")
            if number in (1,2) and not (0 <= value <= 0x7fffffff or
                                        0xffffffff80000000 <= value <= 0xffffffffffffffff):
                raise ValueError("invalid initial-idle WMS identifier int32")
            values[number]=value
        if not values.get(1) or not values.get(3):
            raise ValueError("incomplete initial-idle WMS identifier")
        return values[3].decode("utf-8",errors="strict")

    if root[4].decode("utf-8",errors="strict")!=expected_focused_app or identifier(root[3])!=expected_focused_app:
        raise ValueError("unexpected initial-idle WMS focus")
    if 5 in root:
        identifier(root[5])
    return {"back_navigation_serialized":False, "animation_in_progress":False,
            "animation_running":False}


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
    # Empty single field 12 is legal only via the explicit initial-idle
    # helper with a valid WMS root and exact expected focus. Synthetic
    # envelope verifies framing and authorization, never visual proof.
    def msg(number,payload):
        assert number<16 and len(payload)<128
        return bytes([(number<<3)|2,len(payload)])+payload
    focus=b"fixture/Activity"
    policy=msg(1,b"\x08\x01")
    hierarchy=msg(2,msg(1,b"\x08\x01"))
    window=msg(3,b"\x08\x01"+msg(3,focus))
    app=msg(4,focus)
    valid=b"\x58\x01"
    initial=policy+hierarchy+window+app+valid
    assert decode_initial_idle(initial,focus.decode())==dict(
        back_navigation_serialized=False,animation_in_progress=False,animation_running=False)
    assert decode_initial_idle(initial+bytes([98,len(payload)])+payload,focus.decode())==d
    bad_cases=(b"",initial[:-1],hierarchy+window+app+valid,policy+window+app+valid,
               policy+hierarchy+app+valid,policy+hierarchy+window+valid,
               policy+hierarchy+window+app,initial+valid,initial+b"\x60\x01",
               initial+b"\x68\x01",initial+bytes([98,len(payload)])+payload+bytes([98,len(payload)])+payload,
               policy+msg(2,b"\x0a\x01\xff")+window+app+valid,
               policy+msg(2,msg(1,b""))+window+app+valid,
               msg(1,b"\xff")+hierarchy+window+app+valid,
               policy+hierarchy+msg(3,b"\x08\x01"+msg(3,b"wrong"))+app+valid,
               policy+hierarchy+window+msg(4,b"wrong")+valid,
               policy+hierarchy+window+app+b"\x58\x00",
               policy+hierarchy+window+app+b"\x58\x02",
               initial+msg(5,b"\x08\x01"))
    for bad in bad_cases:
        try: decode_initial_idle(bad,focus.decode())
        except ValueError: pass
        else: raise AssertionError("invalid initial-idle WMS accepted")
    try: decode(initial)
    except ValueError: pass
    else: raise AssertionError("implicit missing-field acceptance")
    try: decode_initial_idle(initial,"fixture/Wrong")
    except ValueError: pass
    else: raise AssertionError("wrong exact initial-idle focus accepted")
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
