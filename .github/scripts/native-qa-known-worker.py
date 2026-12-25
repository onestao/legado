#!/usr/bin/env python3
"""Diagnostic lookup only for two exact native audio test workers.

Read only their fresh identity marker and the one exact recorded PID.
No process enumeration, command-line/environment access, signals, or kills.
"""
import os
import pathlib
import re
import stat
import sys

METHODS = {
    "io.legado.app.ui.book.audio.NativeAudioPlayerScreenTest.materialLightActualControlsAndCallbackScopes",
    "io.legado.app.ui.book.audio.NativeAudioPlayerScreenTest.miuixDarkActualControlsAndCallbackScopes",
}

def read_marker(workspace, out, method, head, began):
    workspace = workspace.resolve()
    expected = workspace/"compose-native-stage4-b-results"/method
    if method not in METHODS or not re.fullmatch(r"[0-9a-f]{40}",head) or out.resolve()!=expected:
        raise ValueError("wrong current invocation scope")
    marker = expected/"native-known-worker.tsv"
    st = marker.lstat()
    if not stat.S_ISREG(st.st_mode) or st.st_uid!=os.getuid() or not 0<st.st_size<=256 or st.st_mtime<began:
        raise ValueError("missing/stale/nonregular/wrong-owner identity marker")
    data=marker.read_text()
    match=re.fullmatch(r"([0-9a-f]{40})\t([^\t\n]+)\t([1-9][0-9]*)\t([0-9]+)\n",data)
    if not match or match[1]!=head or match[2]!=method:
        raise ValueError("wrong identity marker head or method")
    pid,ticks=int(match[3]),match[4]
    if pid<=1: raise ValueError("invalid worker PID")
    return pid,ticks

def verify_known_worker(workspace,pid,ticks):
    p=pathlib.Path("/proc")/str(pid)
    if p.stat().st_uid!=os.getuid() or pathlib.Path(os.readlink(p/"exe")).name!="java":
        raise ValueError("recorded worker not owned Java")
    cwd=pathlib.Path(os.readlink(p/"cwd")).resolve()
    if not cwd.is_relative_to(workspace.resolve()):
        raise ValueError("recorded worker outside exact checkout")
    state=(p/"stat").read_text().rsplit(")",1)[1].split()
    if state[0]=="Z" or state[19]!=ticks:
        raise ValueError("recorded worker start ticks changed or worker already ended")

def main():
    workspace,out,method,head,began=sys.argv[1:]
    workspace=pathlib.Path(workspace)
    try:
        pid,ticks=read_marker(workspace,pathlib.Path(out),method,head,int(began))
        verify_known_worker(workspace,pid,ticks)
        print(pid,ticks)
    except (OSError,ValueError,IndexError):
        # Do not emit private paths/argv or guess a different PID.
        print("Fresh exact worker identity unavailable or no longer verified",file=sys.stderr)
        raise SystemExit(1)

if __name__=="__main__":main()
