#!/usr/bin/env python3
"""Host-only live proof. Run INSIDE the disposable namespace, not on user host."""
import ipaddress,os,pathlib,re,sys
def need(v,m):
    if not v:raise ValueError(m)
def ns(pid):return os.readlink('/proc/'+str(pid)+'/ns/net')
def exe(pid):return pathlib.Path(os.readlink('/proc/'+str(pid)+'/exe')).resolve()
def parent(pid):
    text=pathlib.Path('/proc/'+str(pid)+'/stat').read_text()
    return int(text.rsplit(')',1)[1].split()[1])
def unprivileged(pid):
    status=pathlib.Path('/proc/'+str(pid)+'/status').read_text()
    uid=re.search(r'^Uid:\s+(\d+)\s+(\d+)\s+(\d+)\s+(\d+)', status,re.M)
    caps=re.search(r'^CapEff:\s+([0-9A-Fa-f]+)',status,re.M)
    need(uid and caps and all(int(i)==os.getuid()!=0 for i in uid.groups()),'PRIVILEGED_SOCKET_PROCESS')
    need(int(caps[1],16)&((1<<12)|(1<<21))==0,'NETWORK_OR_NAMESPACE_ADMIN_CAPABILITY')
def descendant(pid,root):
    for _ in range(32):
        if pid==root:return True
        if pid<=1:return False
        pid=parent(pid)
    return False
def endpoint(value):
    # ss numeric forms only; reject any unknown/host-name endpoints.
    host=value.rsplit(':',1)[0].strip('[]')
    if host in ('*','0.0.0.0','::'):return 'wildcard'
    return 'local' if ipaddress.ip_address(host).is_loopback else 'external'
def main():
    evidence=pathlib.Path(sys.argv[1]);emu=int(sys.argv[2]);sdk=pathlib.Path(sys.argv[3]).resolve()
    home=pathlib.Path(sys.argv[4]).resolve();self_ns=ns('self')
    need(ns(emu)==self_ns and exe(emu).is_relative_to(sdk/'emulator'),'EMULATOR_NAMESPACE_OR_EXE')
    tcp= (evidence/'host-inet-sockets.txt').read_text().splitlines()
    need(0<len(tcp)<=256,'SOCKET_INVENTORY_EMPTY_OR_OVERSIZE')
    adb_candidates=set()
    for row in tcp:
        fields=row.split()
        if len(fields)>=6 and fields[0]=='tcp' and fields[1]=='LISTEN' and fields[4]=='127.0.0.1:5037':
            adb_candidates.update(map(int,re.findall(r'pid=(\d+)',row)))
    need(len(adb_candidates)==1,'ADB_SERVER_SOCKET_UNPROVED')
    adb=adb_candidates.pop()
    need(ns(adb)==self_ns and exe(adb)==(sdk/'platform-tools/adb').resolve(),'ADB_NAMESPACE_OR_EXE')
    unprivileged(emu);unprivileged(adb)
    all_pids={emu,adb}
    def verify_owner(row):
        pids=set(map(int,re.findall(r'pid=(\d+)',row)))
        need(pids,'SOCKET_OWNER_MISSING')
        for p in pids:
            need(ns(p)==self_ns and (descendant(p,emu) or descendant(p,adb)),'UNKNOWN_SOCKET_PROCESS')
            unprivileged(p)
        all_pids.update(pids)
    for row in tcp:
        fields=row.split()
        need(len(fields)>=6 and fields[0] in ('tcp','udp'),'UNKNOWN_SOCKET_FORMAT')
        state,local,peer=fields[1],endpoint(fields[4]),endpoint(fields[5])
        need(local=='local','NON_LOOPBACK_BIND')
        need(peer=='local' or peer=='wildcard' and state in ('LISTEN','UNCONN'),'NON_LOOPBACK_PEER')
        verify_owner(row)
    # Unix pathname sockets can cross namespaces. No foreign filesystem
    # broker may be present. Unnamed/abstract endpoints must have same-scope
    # peer-inode evidence (or no peer for listener), not simply be ignored.
    unix=(evidence/'host-unix-sockets.txt').read_text().splitlines()
    need(len(unix)<=256,'UNIX_SOCKET_OVERSIZE')
    known_inodes=set(); peers=[]
    for row in unix:
        f=row.split()
        need(len(f)>=8 and f[0] in ('u_str','u_dgr','u_seq') and f[5].isdecimal() and f[7].isdecimal(),
             'UNRECOGNIZED_UNIX_SOCKET_FORMAT')
        for path in (f[4],f[6]):
            if path.startswith('/'):
                need(pathlib.Path(path).resolve().is_relative_to(home),'FOREIGN_UNIX_SOCKET_PATH')
            else:need(path=='*' or path.startswith('@'),'UNRECOGNIZED_UNIX_SOCKET_PATH')
        verify_owner(row)
        known_inodes.add(f[5]);peers.append(f[7])
    need(all(p=='0' or p in known_inodes for p in peers),'UNVERIFIED_UNIX_SOCKET_PEER')
    # No network-proxy or externally selected ADB transport environment.
    need(not any(re.search(r'proxy|ADB_SERVER_SOCKET|ADB_SERVER_PORT',key,re.I) for key in os.environ),
         'PROXY_OR_EXTERNAL_ADB_ENV')
    rows={'self':self_ns,'emulator':ns(emu),'adb':ns(adb)}
    rows.update({f'child-{p}':ns(p) for p in all_pids-{emu,adb}})
    (evidence/'host-namespace.txt').write_text(''.join(f'{k}\t{v}\n' for k,v in rows.items()))
    (evidence/'host-no-unexpected-process-or-socket.txt').write_text('VERIFIED_BOUND_HOST_PROCESSES_ONLY_LOOPBACK_SOCKETS\n')
if __name__=='__main__':
    try:main()
    except (OSError,ValueError,IndexError) as e:
        print('HOLD_HOST_SOCKET_PROOF: '+str(e),file=sys.stderr);sys.exit(1)
