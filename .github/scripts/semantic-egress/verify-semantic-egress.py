#!/usr/bin/env python3
"""Validate read-only evidence for the separately reviewed semantic no-egress gate.
Never infer that the literal no-default gate passed. Unknown evidence HOLDs."""
import ipaddress, itertools, json, pathlib, re, sys

FINGERPRINT = "Android/sdk_phone64_x86_64/emu64x:16/BE2A.250530.026.D1/13818094:userdebug/test-keys"
IMAGE_HASH = "e1b9d9fb665001ef27b16e57d8762a2d54aec6bff617e17506edb8676667b9da"

class Hold(Exception): pass
def require(ok, what):
    if not ok: raise Hold(what)

def read(root, name, cap=65536):
    f=root/name
    require(f.is_file() and not f.is_symlink() and f.stat().st_size<=cap, 'MISSING_OR_OVERSIZE_'+name)
    return f.read_text(encoding='utf-8',errors='strict').strip()

def read_link(root):
    # Prefer actual kernel rtnetlink collector; optional supported iproute2 JSON.
    if (root/'guest-links-netlink.tsv').exists():
        rows=read(root,'guest-links-netlink.tsv').splitlines()
        require(rows and rows[0]=='RTM_GETLINK_COMPLETE_V1', 'INCOMPLETE_GETLINK')
        links=[]
        for row in rows[1:]:
            fields=row.split('\t')
            require(len(fields)==7, 'BAD_GETLINK_ROW')
            i,n,k,flags,master,link,netns=fields
            require(all(v.isdecimal() for v in (i,flags,master,link,netns)), 'BAD_GETLINK_NUMERIC')
            links.append((int(i),n,k,int(flags),int(master),int(link),int(netns)))
    else:
        rows=json.loads(read(root,'guest-links-ip-json.json'))
        require(type(rows) is list and len(rows)==2, 'BAD_LINK_JSON')
        links=[]
        for r in rows:
            require(type(r) is dict and type(r.get('ifindex')) is int and type(r.get('ifname')) is str and
                    type(r.get('flags')) is list, 'BAD_LINK_JSON')
            # Unknown relation attributes must never be accepted.
            require(not any(k in r for k in ('master','link_netnsid','link_netns_id','link','link_index')),
                    'LINK_RELATION_UNPROVED')
            info=r.get('linkinfo',{})
            require(type(info) is dict, 'BAD_LINK_INFO')
            k=info.get('info_kind','-')
            flags=(8 if 'LOOPBACK' in r['flags'] else 0)|(0x80 if 'NOARP' in r['flags'] else 0)|(1 if 'UP' in r['flags'] else 0)
            links.append((r['ifindex'],r['ifname'],k,flags,0,0,0))
    require(len(links)==2 and len({r[0] for r in links})==2 and {r[1] for r in links}=={'lo','dummy0'},
            'UNEXPECTED_GUEST_INTERFACES')
    for i,n,k,flags,master,link,netns in links:
        require(i>0 and master==0 and link in (0,i) and netns==0, 'LINK_NOT_STANDALONE')
        require(flags&1, 'LINK_NOT_UP')
        if n=='lo':
            require(k=='-' and flags&8, 'LOOPBACK_UNPROVED')
        else:
            require(k=='dummy' and flags&0x80 and not flags&8, 'KERNEL_DUMMY_KIND_UNPROVED')

def addresses(data,guest):
    aset=set()
    for line in data.splitlines():
        m=re.fullmatch(r'\d+:\s+(lo|dummy0)\s+(inet6?)\s+(\S+)\s+(.+)',line)
        require(m is not None,'UNEXPECTED_INTERFACE_OR_ADDRESS')
        interface,family,addr,tail=m.groups()
        require(not re.search(r'\b(tentative|dadfailed|deprecated)\b',tail),'ADDRESS_UNSETTLED')
        value=ipaddress.ip_interface(addr)
        require((family=='inet')==(value.version==4),'ADDRESS_FAMILY_MISMATCH')
        if interface=='lo':
            require(str(value) in ('127.0.0.1/8','::1/128') and 'scope host' in tail,
                    'UNEXPECTED_LOOPBACK_ADDRESS')
        else:
            require(guest and value.version==6 and value.ip.is_link_local and value.network.prefixlen==64
                    and 'scope link' in tail,'NON_LINKLOCAL_DUMMY_ADDRESS')
        require((interface,str(value)) not in aset,'DUPLICATE_ADDRESS')
        aset.add((interface,str(value)))
    require({('lo','127.0.0.1/8'),('lo','::1/128')}<=aset,'LOOPBACK_ADDRESS_MISSING')
    dummy={a for n,a in aset if n=='dummy0'}
    require(len(dummy)==(1 if guest else 0),'DUMMY_ADDRESS_MISSING_OR_UNEXPECTED')
    return str(ipaddress.ip_interface(next(iter(dummy))).ip) if dummy else None

def lines(data):
    return [' '.join(line.split()) for line in data.splitlines() if line.strip()]
def routes(v4,v6,dummy):
    e4={'local 127.0.0.0/8 dev lo table local proto kernel scope host src 127.0.0.1',
        'local 127.0.0.1 dev lo table local proto kernel scope host src 127.0.0.1',
        'broadcast 127.255.255.255 dev lo table local proto kernel scope link src 127.0.0.1'}
    e6={'local ::1 dev lo table local proto kernel metric 0 pref medium'}
    if dummy:
        e4.add('default dev dummy0 table 1002 proto static scope link')
        e6|={'fe80::/64 dev dummy0 table 1002 proto kernel metric 256 pref medium',
             'default dev dummy0 table 1002 proto static metric 1024 pref medium',
             f'local {dummy} dev dummy0 table local proto kernel metric 0 pref medium',
             'multicast ff00::/8 dev dummy0 table local proto kernel metric 256 pref medium'}
    require(len(lines(v4))==len(e4) and set(lines(v4))==e4, 'UNEXPECTED_IPV4_ROUTE')
    require(len(lines(v6))==len(e6) and set(lines(v6))==e6, 'UNEXPECTED_IPV6_ROUTE')

def rules(data,host):
    # Every observed routing table is present in separately verified all-table
    # dumps or empty. Only lookup (known built-in names or numeric table) or a
    # fail-closed reject action; deny NAT, goto, redirects/unknown tokens.
    rows=lines(data);require(1<=len(rows)<=128,'RULE_DUMP_MISSING_OR_OVERSIZE')
    known_tables={'local','main','default','legacy_system','legacy_network','local_network','dummy0'}
    allowed_selector=re.compile(r'^(from|to|fwmark|uidrange|iif|oif|suppress_prefixlength)$')
    table_names=set()
    for row in rows:
        m=re.fullmatch(r'\d+: (.+)',row)
        require(m is not None,'MALFORMED_ROUTING_RULE')
        parts=m.group(1).split()
        if parts[-1] in ('unreachable','prohibit','blackhole'):
            selectors=parts[:-1]
        else:
            require(len(parts)>=2 and parts[-2]=='lookup','UNEXPECTED_RULE_ACTION')
            table=parts[-1]
            require(table in known_tables or table.isdecimal() and int(table)<=0xffffffff,'UNRECOGNIZED_RULE_TABLE')
            table_names.add(table); selectors=parts[:-2]
        # Android fwmark hex/mask, UID range, from/to IPv4/v6/all; explicit
        # interface selectors must not name a nonexistent/external interface.
        require(len(selectors)%2==0,'UNEXPECTED_RULE_SELECTOR')
        for key,value in zip(selectors[::2],selectors[1::2]):
            require(allowed_selector.fullmatch(key) is not None,'UNRECOGNIZED_RULE_SELECTOR')
            if key in ('iif','oif'):
                require(value in ({'lo'} if host else {'lo','dummy0'}),'EXTERNAL_RULE_INTERFACE')
            elif key=='fwmark':
                require(re.fullmatch(r'0x[0-9a-fA-F]{1,8}(/0x[0-9a-fA-F]{1,8})?',value) is not None,'UNPARSEABLE_FWMARK')
            elif key=='uidrange':
                require(re.fullmatch(r'\d{1,10}-\d{1,10}',value) is not None,'UNPARSEABLE_UID_RANGE')
            elif key=='suppress_prefixlength':
                require(value.isdecimal() and 0<=int(value)<=128,'UNPARSEABLE_SUPPRESS')
            elif value!='all':
                ipaddress.ip_network(value,strict=False)
    require('local' in table_names,'LOCAL_RULE_MISSING')

def validate(root):
    require(read(root,'literal-route-gate-status.txt')=='HOLD_LITERAL_ALL_TABLE_DEFAULT_PRESENT','LITERAL_GATE_NOT_RETAINED_AS_HOLD')
    require(read(root,'fingerprint.txt')==FINGERPRINT,'OFFICIAL_FINGERPRINT_MISMATCH')
    require(read(root,'image-sha256.txt').split()[0]==IMAGE_HASH,'OFFICIAL_IMAGE_SHA_MISMATCH')
    require(read(root,'guest-api.txt')=='36' and read(root,'guest-qemu.txt')=='1'
            and read(root,'guest-abi64.txt')=='x86_64' and read(root,'guest-user.txt')=='0',
            'GUEST_IDENTITY_MISMATCH')
    require(re.fullmatch(r'[a-f0-9-]{36}',read(root,'guest-boot-id.txt')) is not None,'INVALID_BOOT_ID')
    for name,want in [('airplane','1'),('wifi','0'),('mobile','0'),
                      ('wifi-state','Wifi is disabled'),('active-default','Active default network: none')]:
        require(read(root,'radio-'+name+'.txt')==want,'RADIO_OR_NETWORK_UNPROVED')
    for name in ('adb-forward.txt','adb-reverse.txt'):
        require(read(root,name)=='' ,'ADB_TUNNEL_PRESENT')
    require(read(root,'host-no-unexpected-process-or-socket.txt')=='VERIFIED_BOUND_HOST_PROCESSES_ONLY_LOOPBACK_SOCKETS',
            'HOST_SOCKET_PROOF_MISSING')
    ns=read(root,'host-namespace.txt').splitlines()
    require(len(ns)>=3 and all(re.fullmatch(r'[a-z0-9_-]+\tnet:\[\d+\]',r) for r in ns)
            and {r.split('\t')[0] for r in ns}>={'self','emulator','adb'}
            and len({r.split('\t')[1] for r in ns})==1,'HOST_NAMESPACE_MISMATCH')
    link=read(root,'host-links.txt')
    require(re.fullmatch(r'\d+: lo: [^\n]+',link) is not None,'HOST_EXTERNAL_LINK')
    addresses(read(root,'host-addresses.txt'),False)
    routes(read(root,'host-ipv4-routes.txt'),read(root,'host-ipv6-routes.txt'),None)
    rules(read(root,'host-ipv4-rules.txt'),True); rules(read(root,'host-ipv6-rules.txt'),True)
    read_link(root)
    dummy=addresses(read(root,'guest-addresses.txt'),True)
    routes(read(root,'guest-ipv4-routes.txt'),read(root,'guest-ipv6-routes.txt'),dummy)
    rules(read(root,'guest-ipv4-rules.txt'),False); rules(read(root,'guest-ipv6-rules.txt'),False)
    return 'VERIFIED_SEMANTIC_NO_EXTERNAL_EGRESS_WITH_KERNEL_DUMMY_SINK_NOT_LITERAL_NO_DEFAULT'
if __name__=='__main__':
    try: print(validate(pathlib.Path(sys.argv[1])))
    except (Hold,ValueError,TypeError,OSError,KeyError,IndexError) as e:
        print('HOLD_SEMANTIC_NO_EGRESS: '+str(e),file=sys.stderr);sys.exit(1)
