#!/usr/bin/env python3
"""Strict bounded evidence verifier for actual ordinary manager Back; no native or picker claim."""
import hashlib, json, pathlib, re, struct, sys, zlib
M='io.legado.app.ui.book.read.config.ReadMenuProtectedReturnDeviceTest'
T='actualOrdinaryProtectedReturnNoMove'
METRICS='''READ_MENU_PROTECTED_R2=PASS
ACTUAL_MANAGER_DIRECT_LAUNCH=PASS
PROTECTED_CALLBACK_ENABLED=PASS
PHYSICAL_LONG_PRESS_NO_MOVE_RELEASE=PASS
PHYSICAL_LONG_PRESS_BACK_CANCEL_SAME_ACTIVITY=PASS
ACTUAL_OWN_ADD_DIALOG_BACK_RETAINED=PASS
ACTUAL_TOOLBAR_CLEAN_FINISH=PASS
RAW_LAYOUT_ABSENT_DEFAULT_ROWS_UNCHANGED_CUSTOM_DAO_EMPTY=PASS
ACTUAL_FIRST_DEFAULT_ADAPTER_ROW_UNCHANGED=PASS
OFFLINE_OWNER=PASS
MOVED_ORDER_PICKER_ROTATION_CROSSSTORE_NATIVE_SETTINGS_ROUTE=NOT_EVALUATED
'''
PNGS=('manager-before','no-move-after','drag-back-after','add-dialog','dialog-back-after')
def require(v, why):
    if not v: raise ValueError(why)
def regular(p, maximum):
    require(p.is_file() and not p.is_symlink() and 0<p.stat().st_size<=maximum,'invalid bounded evidence file')
    return p.read_bytes()
def png(data):
    require(data.startswith(b'\x89PNG\r\n\x1a\n'),'png signature')
    n=8; shape=None; idat=False; end=False
    while n<len(data):
        require(n+12<=len(data),'truncated png chunk')
        length,kind=struct.unpack('>I4s',data[n:n+8]); stop=n+12+length
        require(stop<=len(data),'truncated png contents')
        body=data[n+8:stop-4]
        require(zlib.crc32(kind+body)==struct.unpack('>I',data[stop-4:stop])[0],'png crc')
        if shape is None:
            require(kind==b'IHDR' and length==13,'png IHDR')
            w,h=struct.unpack('>II',body[:8]);require(320<=w<=4096 and 480<=h<=8192,'screen geometry');shape=(w,h)
        elif kind==b'IHDR':raise ValueError('duplicate IHDR')
        if kind==b'IDAT':idat=True
        if kind==b'IEND':
            require(length==0 and stop==len(data),'png terminal');end=True;break
        n=stop
    require(shape and idat and end,'incomplete PNG')
    return shape

def verify(root,transcript):
    require(root.is_dir() and not root.is_symlink(),'evidence directory')
    require({p.name for p in root.iterdir()}=={'metrics.txt',*(s+'.png' for s in PNGS)},'exact evidence inventory')
    require(regular(root/'metrics.txt',4096)==METRICS.encode(),'exact device metrics')
    sizes=[png(regular(root/(s+'.png'),25165824)) for s in PNGS];require(len(set(sizes))==1,'screen geometry changed')
    lines=regular(transcript,65536).decode('utf8','strict').splitlines()
    # State-machine: each status bundle must carry exact class/test/current/numtests.
    fields={}; statuses=[]; terminals=[]
    for line in lines:
        if line.startswith('INSTRUMENTATION_STATUS: '):
            kv=line[len('INSTRUMENTATION_STATUS: '):].split('=',1)
            if len(kv)==2 and kv[0] in ('class','test','current','numtests'):
                require(kv[0] not in fields,'duplicate status field');fields[kv[0]]=kv[1]
        elif line.startswith('INSTRUMENTATION_STATUS_CODE: '):
            require(fields=={'class':M,'test':T,'current':'1','numtests':'1'},'wrong method identity')
            statuses.append(line.rsplit(' ',1)[1]);fields={}
        elif line.startswith('INSTRUMENTATION_CODE: '):terminals.append(line.rsplit(' ',1)[1])
    require(not fields and statuses==['1','0'] and terminals==['-1'] and lines.count('OK (1 test)')==1,'exact method did not pass')
    require(not any(re.search(r'FAILURES!!!|INSTRUMENTATION_FAILED|shortMsg=|Process crashed|INSTRUMENTATION_ABORTED',s) for s in lines),'failure marker')
    return {'status':'SCOPED_CURRENT_DEVICE_GATE_PASS','scope':'read-menu-protected-r2','method':M+'#'+T,'test_count':1,
            'evidence_sha256':{p.name:hashlib.sha256(regular(p,25165824)).hexdigest() for p in sorted(root.iterdir())},
            'instrumentation_sha256':hashlib.sha256(regular(transcript,65536)).hexdigest(),
            'full_release_acceptance':'NOT_EVALUATED','physical_predictive_acceptance':'NOT_EVALUATED','provider_acceptance':'NOT_EVALUATED',
            'release_ready':False,'whole_display_visual_review':'REQUIRED','ordinary_protected_return':'PASS','actual_manager_direct_launch':True,'physical_touch_and_key':True,'no_move_or_write':True,
            'native_predictive_acceptance':'NOT_EVALUATED','settings_route_moved_order_picker_rotation_crossstore':'NOT_EVALUATED',
            'screen_size':list(sizes[0]),'whole_display_manual_review':'REQUIRED','exact_test_methods':1,'exact_evidence_files':6}
if __name__=='__main__':
    require(len(sys.argv)==3,'usage');print(json.dumps(verify(pathlib.Path(sys.argv[1]),pathlib.Path(sys.argv[2])),indent=2))
