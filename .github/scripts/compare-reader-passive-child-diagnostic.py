#!/usr/bin/env python3
"""Pair only exact signed R8 debug diagnostic artifacts; no causal/release claim."""
from pathlib import Path
import hashlib,json,re,runpy,sys
SCOPE='reader-menu-performance'
D_SCOPE='R8_PASSIVE_CHILD_AB_V1_DIAGNOSTIC_ONLY'
KNOWN={'opening.json','performance.json','cleanup.txt','passive-child-diagnostic.json'}|{f'open{i}-{s}.png' for i in (1,2) for s in ('closed','first','settled')}
FIXED=('source_commit','source_tree','source_ci_run','app_artifact_id','test_artifact_id','app_apk_sha256','test_apk_sha256','installed_app_sha256','installed_test_sha256','build_fingerprint')
def unique(pairs):
    result={}
    for k,v in pairs:
        assert k not in result;result[k]=v
    return result
def sha(p):return hashlib.sha256(p.read_bytes()).hexdigest()
def read(p,limit):
    assert p.is_file() and not p.is_symlink() and 0<p.stat().st_size<=limit
    return p.read_text()
def ascii_receipt(p,limit):
    assert p.is_file() and not p.is_symlink() and 0<p.stat().st_size<=limit
    return p.read_bytes().decode('ascii','strict')
def display_receipt(text,kind,pattern):
    m=re.fullmatch(r'Physical '+kind+r': ('+pattern+r')\n(?:Override '+kind+r': ('+pattern+r')\n)?',text)
    assert m
    return m.group(2) or m.group(1)
def host_boundary(root,d,recomputed_ok):
    """Only exact owned-fixture wrapper receipts; never infer cleanup from app test."""
    unknown={'status':'HOST_RECEIPT_UNKNOWN','scopedPass':False}
    try:
        # The wrapper's outer exit receipt is produced by the parent workflow,
        # not by the tested app or the inner verifier. Bind exact lane path.
        assert root.name==SCOPE+'-target' and not root.parent.is_symlink()
        outer=ascii_receipt(root.parent/(SCOPE+'-wrapper.exit'),16)
        assert re.fullmatch(r'(?:0|[1-9][0-9]{0,2})\n',outer)
        wrapper_exit=int(outer);assert wrapper_exit<=255
        instr=ascii_receipt(root/f'instrumentation-{SCOPE}.txt.exit',32)
        assert re.fullmatch(r'(?:(?:0|[1-9][0-9]{0,2})\n){3}',instr)
        instr_exit=list(map(int,instr.splitlines()));assert all(x<=255 for x in instr_exit)
        cleanup=ascii_receipt(root/'host-cleanup.txt',256)
        m=re.fullmatch(r'exact_owned_evidence_removed=([01])\nsame_guest_pair_verified=([01])\noffline_verified=([01])\nowner_marker_removed=([01])\n',cleanup)
        assert m
        removed,same,offline,owner=map(int,m.groups())
        restore=ascii_receipt(root/'config-restoration.txt',64)
        assert restore in ('display_override_restored=0\n','display_override_restored=1\n')
        awake_before=ascii_receipt(root/'wakefulness-before.txt',64)
        awake_after=ascii_receipt(root/'wakefulness-after.txt',64)
        before_size=ascii_receipt(root/'wm-size-before.txt',256);after_size=ascii_receipt(root/'wm-size-restored.txt',256)
        before_density=ascii_receipt(root/'wm-density-before.txt',256);after_density=ascii_receipt(root/'wm-density-restored.txt',256)
        display_receipt(before_size,'size',r'[0-9]+x[0-9]+')
        display_receipt(after_size,'size',r'[0-9]+x[0-9]+')
        display_receipt(before_density,'density',r'[0-9]+')
        display_receipt(after_density,'density',r'[0-9]+')
        target_size=display_receipt(ascii_receipt(root/'wm-size-target.txt',256),'size',r'[0-9]+x[0-9]+')
        target_density=display_receipt(ascii_receipt(root/'wm-density-target.txt',256),'density',r'[0-9]+')
        expected=''.join(n+'\n' for n in sorted(KNOWN))
        inventory_ok=(ascii_receipt(root/'expected-guest-inventory.txt',4096)==expected and
            ascii_receipt(root/'actual-guest-inventory.txt',4096)==expected)
        outer_hashes={}
        for line in ascii_receipt(root/'evidence-sha256.txt',4096).splitlines():
            match=re.fullmatch(r'([a-f0-9]{64})  ([a-z0-9.-]+)',line);assert match
            digest,name=match.groups();assert name in KNOWN and name not in outer_hashes
            outer_hashes[name]=digest
        hashes_ok=(set(outer_hashes)==KNOWN and outer_hashes==d['evidence_sha256'])
        reasons=[]
        if instr_exit!=[0,0,0]:reasons.append('INSTRUMENTATION_PIPE_FAILED')
        if (same,offline,owner)!=(1,1,1):reasons.append('GUEST_OWNER_OFFLINE_CLEANUP_FAILED')
        restored=restore=='display_override_restored=1\n' and before_size==after_size and before_density==after_density
        if not restored:reasons.append('DISPLAY_NOT_RESTORED')
        awake=awake_before==awake_after=='Awake\n'
        if not awake:reasons.append('AWAKE_NOT_VERIFIED')
        if target_size!='1440x3168' or target_density!='560':reasons.append('WRONG_TARGET_DISPLAY')
        if not inventory_ok or not hashes_ok:reasons.append('WRAPPER_INVENTORY_OR_HASH_MISMATCH')
        complete=(recomputed_ok is True and d['status']=='DIAGNOSTIC_ONLY_COMPLETE' and d['runner']=='DIAGNOSTIC_RUNNER_COMPLETED')
        late=(recomputed_ok is False and d['status']=='DIAGNOSTIC_ONLY_STRICT_GATE_OR_STRUCTURE_UNAVAILABLE' and
            d['runner']=='EXPECTED_DIAGNOSTIC_TERMINAL_FAILURE' and any(r['strictLateFailures'] for r in d['rows']))
        if complete and not reasons and wrapper_exit==0 and removed==1:status='SCOPED_HOST_CLEANUP_PASS'
        elif late and not reasons and wrapper_exit==1 and removed==0:status='EXPECTED_LATE_DIAGNOSTIC_FAILURE_RETAINED_EVIDENCE'
        else:
            status='OTHER_HOST_OR_TERMINAL_FAILURE'
            if not (complete and wrapper_exit==0 and removed==1 or late and wrapper_exit==1 and removed==0):
                reasons.append('WRAPPER_EXIT_CLEANUP_OR_TERMINAL_MISMATCH')
        return {'status':status,'scopedPass':status=='SCOPED_HOST_CLEANUP_PASS',
            'reasons':reasons,'wrapperExit':wrapper_exit,'instrumentationExit':instr_exit,
            'sameGuestPairVerified':same==1,'offlineVerified':offline==1,'ownerMarkerRemoved':owner==1,
            'exactOwnedEvidenceRemoved':removed==1,'displayRestored':restored,'awakeVerified':awake,
            'wrapperInventoryAndHashesVerified':inventory_ok and hashes_ok}
    except (AssertionError,OSError,ValueError,TypeError,KeyError,UnicodeError):
        return unknown
def collect(root,mode):
    assert root.is_dir() and not root.is_symlink()
    ident={}
    for line in read(root/'run-identity.txt',8192).splitlines():
        k,sep,v=line.partition('=');assert k and sep and v and k not in ident
        ident[k]=v
    assert ident['diagnostic_mode']==mode and ident['masked_effect']=='OFF' and ident['visual_run_attempt']=='1'
    assert re.fullmatch(r'emulator-[0-9]+',ident['serial']) and re.fullmatch(r'[a-f0-9-]{36}',ident['boot_id'])
    for k in ('source_ci_run','app_artifact_id','test_artifact_id','visual_run_id'):assert re.fullmatch(r'[0-9]+',ident[k])
    for k in ('source_commit','source_tree'):assert re.fullmatch(r'[a-f0-9]{40}',ident[k])
    for k in ('app_apk_sha256','test_apk_sha256','installed_app_sha256','installed_test_sha256'):assert re.fullmatch(r'[a-f0-9]{64}',ident[k])
    assert ident['app_apk_sha256']==ident['installed_app_sha256'] and ident['test_apk_sha256']==ident['installed_test_sha256']
    size=read(root/'wm-size-target.txt',256);density=read(root/'wm-density-target.txt',256)
    assert re.search(r'(?m)^(?:Physical|Override) size: 1440x3168$',size)
    assert re.search(r'(?m)^(?:Physical|Override) density: 560$',density)
    d=json.loads(read(root/f'{SCOPE}-r8-diagnostic.json',2097152),object_pairs_hook=unique)
    assert d['scope']==D_SCOPE and d['mode']==mode and d['fusedMask'] is False and d['release_ready'] is False
    assert d['status'] in {'DIAGNOSTIC_ONLY_COMPLETE','DIAGNOSTIC_ONLY_STRICT_GATE_OR_STRUCTURE_UNAVAILABLE'}
    assert len(d['rows'])==len(d['performance'])==2
    expected='CONTROL_NO_PASSIVE' if mode=='control-v1' else 'BOTH_PREPARED_REUSED'
    assert all(r['structureStatus']==expected and r['open']==i for i,r in enumerate(d['rows'],1))
    assert all(r['open']==i for i,r in enumerate(d['performance'],1))
    assert re.fullmatch(r'[a-f0-9]{64}',d['instrumentation_sha256'])
    transcript=root/f'instrumentation-{SCOPE}.txt'
    read(transcript,65536)
    assert sha(transcript)==d['instrumentation_sha256']
    evidence=root/SCOPE
    assert evidence.is_dir() and not evidence.is_symlink()
    assert set(d['evidence_sha256'])=={p.name for p in evidence.iterdir()}==KNOWN
    for name,digest in d['evidence_sha256'].items():
        p=evidence/name;assert p.is_file() and not p.is_symlink() and 0<p.stat().st_size<=25165824 and sha(p)==digest
    verify=runpy.run_path(str(Path(__file__).with_name('verify-reader-passive-child-diagnostic.py')))['verify']
    recomputed,recomputed_ok=verify(evidence,transcript,mode)
    assert recomputed==d
    boundary=host_boundary(root,d,recomputed_ok)
    return ident,(size,density),d,boundary
def compare(control,prepared):
    a,display_a,c,ca=collect(control,'control-v1');b,display_b,p,pa=collect(prepared,'prepared-v1')
    assert all(a[k]==b[k] for k in FIXED) and display_a==display_b
    boundaries={'control':ca,'prepared':pa}
    admissible={'SCOPED_HOST_CLEANUP_PASS','EXPECTED_LATE_DIAGNOSTIC_FAILURE_RETAINED_EVIDENCE'}
    if ca['status'] not in admissible or pa['status'] not in admissible:
        return {'scope':D_SCOPE,'status':'PAIR_HOST_BOUNDARY_FAILED_OR_UNKNOWN','sameSignedPair':True,
            'bothScopedReceiptsPassed':False,'hostBoundary':boundaries,'releaseReady':False,
            'causalPerformanceImprovement':'NOT_ESTABLISHED','rows':[]}
    rows=[]
    for x,y in zip(c['performance'],p['performance']):
        assert x['open']==y['open']
        keys=('actualDownToFirstDrawMs','actualDownToFirstCommitMs','mountReturnMs','mountToComposeMs','mountToTopMeasureMs','mountToBottomMeasureMs','positivePlanLatencyMs','motionDurationMs')
        row={'open':x['open'],'kind':x['kind'],'observedDeltaMsPreparedMinusControl':{k:y[k]-x[k] for k in keys}}
        for phase in ('beforeFirstCommit','animationWindow'):
            row[phase]={}
            for field in ('layoutNs','totalNs','gpuNs'):
                m,n=x[phase][field],y[phase][field]
                row[phase][field+'P95DeltaNs']=(n['p95Ns']-m['p95Ns'] if x[phase]['status']==y[phase]['status']=='OBSERVED' and m['p95Ns'] is not None and n['p95Ns'] is not None else None)
        rows.append(row)
    both_scoped=(c['status']==p['status']=='DIAGNOSTIC_ONLY_COMPLETE' and ca['scopedPass'] and pa['scopedPass'])
    return {'scope':D_SCOPE,'status':'OBSERVED_PAIRED_DIAGNOSTIC_ONLY','sameSignedPair':True,'fusedMask':False,
        'bothScopedReceiptsPassed':both_scoped,'hostBoundary':boundaries,'releaseReady':False,'physicalDisplay':'NOT_EVALUATED',
        'causalPerformanceImprovement':'NOT_ESTABLISHED','measurementBoundary':'same signed pair and fixture fingerprint/config only; independent guest/host scheduling may differ',
        'bootIdsEqual':a.get('boot_id')==b.get('boot_id'),'rows':rows}
if __name__=='__main__':
    try:
        assert not sys.flags.optimize and len(sys.argv)==3
        result=compare(Path(sys.argv[1]),Path(sys.argv[2]))
        print(json.dumps(result,indent=2))
        sys.exit(0 if result['bothScopedReceiptsPassed'] else 2)
    except (AssertionError,OSError,ValueError,KeyError,TypeError,AttributeError):
        print(json.dumps({'scope':D_SCOPE,'status':'PAIR_IDENTITY_OR_STRUCTURE_UNKNOWN','releaseReady':False}))
        sys.exit(2)
