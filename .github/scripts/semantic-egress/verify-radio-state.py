#!/usr/bin/env python3
"""Exact single-modem fresh synthetic emulator service-state proof; unsupported = HOLD."""
import pathlib,re,sys
MAX=4*1024*1024
def need(v,m):
    if not v:raise ValueError(m)
def read(p):
    b=pathlib.Path(p).read_bytes()
    need(0<len(b)<=MAX,'DUMP_EMPTY_OR_OVERSIZE')
    t=b.decode('utf-8',errors='strict')
    need(not re.search(r'permission denial|can.t find service|dump timeout|dumpsys.*timed out',t,re.I),'DUMP_UNAVAILABLE')
    return t.splitlines()
def unique_fields(rows,keys):
    result={}
    for key in keys:
        vals=[m.group(1) for r in rows if (m:=re.fullmatch(r'\s*'+re.escape(key)+r'\s*=\s*(.*?)\s*',r))]
        need(len(vals)==1,'FIELD_UNOBSERVED_OR_DUPLICATED:'+key)
        result[key]=vals[0]
    return result
def validate(phone,registry,mode):
    p=read(phone); r=read(registry)
    # Phone service DataSettingsManager dump only. Don't match toString or logs.
    headers=[(i,len(x)-len(x.lstrip()),m.group(1)) for i,x in enumerate(p)
             if (m:=re.fullmatch(r'\s*DataSettingsManager-(\d+):\s*',x))]
    need(len(headers)==1 and headers[0][2]=='0','DIRECT_SINGLE_MODEM_SERVICE_NOT_OBSERVED')
    i,indent,_=headers[0]; end=len(p)
    for j,x in enumerate(p[i+1:],i+1):
        if x.strip() and len(x)-len(x.lstrip())<=indent:end=j;break
    keys=('mIsDataEnabled','isDataEnabled(internet)','isUserDataEnabled')
    service=unique_fields(p[i+1:end],keys)
    need(all(v in ('true','false') for v in service.values()),'UNRECOGNIZED_SERVICE_BOOLEAN')
    # Registry is supplementary cache, never authoritative on its own.
    starts=[i for i,x in enumerate(r) if x.strip()=='last known state:']
    need(len(starts)==1,'REGISTRY_STATE_UNOBSERVED')
    a=starts[0]; ends=[i for i in range(a+1,len(r)) if r[i].strip()=='local logs:']
    need(len(ends)>=1,'REGISTRY_SECTION_UNOBSERVED')
    block=r[a+1:ends[0]]
    phones=[m.group(1) for x in block if (m:=re.fullmatch(r'\s*Phone Id=(\d+)\s*',x))]
    need(phones==['0'],'REGISTRY_SINGLE_MODEM_NOT_OBSERVED')
    k=('mUserMobileDataState','mDataConnectionState','mIsDataEnabled','mRadioPowerState','mPreciseDataConnectionStates')
    cached=unique_fields(block,k)
    need(cached['mUserMobileDataState'] in ('true','false') and cached['mIsDataEnabled'] in ('true','false'),'REGISTRY_BOOLEAN_UNOBSERVED')
    need(cached['mRadioPowerState'] in ('0','1','2') and cached['mDataConnectionState'] in ('-1','0','1','2','3','4','5'),'REGISTRY_ENUM_UNOBSERVED')
    print('modem=0')
    for k,v in service.items():print('service.'+k+'='+v)
    for k,v in cached.items():
        # Avoid retaining arbitrary connection payloads, even on synthetic guest.
        print('registry.'+k+'='+(('empty' if v=='{}' else 'nonempty') if k=='mPreciseDataConnectionStates' else v))
    if mode=='shape':return 'SOURCE_SHAPE_OBSERVED_NOT_OFF_PROOF'
    need(mode=='off','INVALID_MODE')
    need(all(v=='false' for v in service.values()),'DIRECT_SERVICE_DATA_NOT_DISABLED')
    need(cached=={'mUserMobileDataState':'false','mDataConnectionState':'0','mIsDataEnabled':'false',
        'mRadioPowerState':'0','mPreciseDataConnectionStates':'{}'},'REGISTRY_DATA_OR_RADIO_NOT_PROVED_OFF')
    return 'VERIFIED_SINGLE_MODEM_DIRECT_DATA_OFF_AND_REGISTRY_DISCONNECTED_RADIO_OFF'
if __name__=='__main__':
    try:print(validate(sys.argv[1],sys.argv[2],sys.argv[3]))
    except (ValueError,OSError,IndexError,UnicodeError) as e:
        print('HOLD_RADIO_SERVICE_PROOF:'+str(e),file=sys.stderr);sys.exit(1)
