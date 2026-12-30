"""Root-only cleanup of processes in an explicitly allocated disposable netns.
Never signal a process using a naked PID. pidfd pins the process identity;
verify network namespace inode after pinning and before signaling.
"""
import os, sys, pathlib, subprocess, signal, time, json
name, identity = sys.argv[1:]
assert name.startswith("p0-r-two-ns-") and "/" not in name and os.getuid()==0
ns = pathlib.Path("/run/netns") / name
def ident(p):
    s=os.stat(p)
    return f"{s.st_dev}:{s.st_ino}"
def pids():
    assert ident(ns)==identity
    result=subprocess.run(["ip","netns","pids",name],check=True,capture_output=True,text=True,timeout=5)
    values=result.stdout.split()
    assert all(v.isdecimal() and int(v)>1 for v in values)
    return sorted(set(map(int,values)))
assert ident(ns)==identity
assert ident("/proc/self/ns/net")!=identity
actions=[]
def signal_members(sig):
    for pid in pids():
        try:
            fd=os.pidfd_open(pid,0)
        except ProcessLookupError:
            continue
        try:
            try:
                # The pidfd prevents PID reuse. Membership is checked against
                # the exact allocated namespace immediately before action.
                if ident(f"/proc/{pid}/ns/net")!=identity:
                    raise RuntimeError("Namespace membership changed")
                signal.pidfd_send_signal(fd,sig)
                actions.append({"pid":pid,"signal":sig.name})
            except (ProcessLookupError,FileNotFoundError):
                continue
        finally:
            os.close(fd)
def settle(n):
    for _ in range(n):
        if not pids(): return True
        time.sleep(1)
    return not pids()
initial=pids()
if initial:
    signal_members(signal.SIGTERM)
    if not settle(5):
        signal_members(signal.SIGKILL)
        if not settle(5):
            print(json.dumps({"initialPids":initial,"signals":actions,"remainingPids":pids()}))
            raise SystemExit(1)
remaining=pids()
print(json.dumps({"initialPids":initial,"signals":actions,"remainingPids":remaining,"namespaceIdentity":identity}))
if remaining: raise SystemExit(1)
