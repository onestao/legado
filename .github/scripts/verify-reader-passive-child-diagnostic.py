#!/usr/bin/env python3
"""R8 typed two-opening A/B diagnostic, never release acceptance."""
import hashlib,json,math,re,runpy,shutil,sys,tempfile
from pathlib import Path
HERE=Path(__file__).resolve().parent
METHOD='io.legado.app.ui.book.read.ReaderMenuOpeningDeviceTest#actualNormalReaderPopupPassiveChildDiagnosticTwoOpenings'
MODE={'control-v1','prepared-v1'}
SCOPE='R8_PASSIVE_CHILD_AB_V1_DIAGNOSTIC_ONLY'
PERF_SCOPE='R8_PASSIVE_CHILD_AB_V1_WINDOW_METRICS_DIAGNOSTIC_ONLY'
LATE={'FIRST_DISPLAY_TOP','FIRST_DISPLAY_BOTTOM','MOTION_INTERMEDIATES','EARLY_CAPTURE'}
ORIGINAL={'opening.json','performance.json','cleanup.txt'}|{f'open{i}-{s}.png' for i in (1,2) for s in ('closed','first','settled')}
def unique_dict(pairs):
    d={}
    for k,v in pairs:
        assert k not in d
        d[k]=v
    return d
def read_json(path):
    assert path.is_file() and not path.is_symlink() and 0<path.stat().st_size<=2097152
    return json.loads(path.read_text(),object_pairs_hook=unique_dict)
def integer(x,lo=0,hi=None):
    assert type(x) is int and x>=lo and (hi is None or x<=hi)
    return x
def truth(x):
    assert type(x) is bool
    return x
def transcript_status(path,marker):
    assert path.is_file() and not path.is_symlink() and 0<path.stat().st_size<=65536
    cls,method=METHOD.split('#');current={};events=[];summary=[];stack=''
    for line in path.read_text(errors='strict').splitlines():
        if line.startswith('INSTRUMENTATION_STATUS: '):
            k,sep,v=line.removeprefix('INSTRUMENTATION_STATUS: ').partition('=')
            assert k and sep and k not in current
            current[k]=v
        elif line.startswith('INSTRUMENTATION_STATUS_CODE: '):
            code=int(line.rsplit(' ',1)[1])
            assert code in (1,0,-2)
            assert current.get('class')==cls and current.get('test')==method
            assert current.get('numtests')=='1' and current.get('current')=='1' and current.get('id')=='AndroidJUnitRunner'
            if code==-2:stack=current.get('stack','')
            events.append(code);current={}
        elif re.fullmatch(r'OK \(\d+ tests?\)',line):
            assert line=='OK (1 test)' and not current
            summary.append('OK')
        elif line=='FAILURES!!!':
            summary.append('FAIL')
        elif re.fullmatch(r'Tests run: 1,\s+Failures: 1',line):
            summary.append('ONE_FAIL')
        elif line.startswith('INSTRUMENTATION_CODE: '):
            assert line=='INSTRUMENTATION_CODE: -1' and not current
            summary.append('END')
        elif line.startswith(('INSTRUMENTATION_FAILED','INSTRUMENTATION_ABORTED','INSTRUMENTATION_RESULT: shortMsg=','INSTRUMENTATION_RESULT: longMsg=')):
            raise AssertionError('unexpected runner failure')
    if marker:
        assert not current and events==[1,-2] and summary==['FAIL','ONE_FAIL','END']
        assert stack=='java.lang.AssertionError: '+marker
        return 'EXPECTED_DIAGNOSTIC_TERMINAL_FAILURE'
    assert not current and events==[1,0] and summary==['OK','END']
    return 'DIAGNOSTIC_RUNNER_COMPLETED'
def structural(row,d,mode):
    assert set(row)=={'open','epoch','structure','strictLateFailures','strictOpeningRecorded','closedAndUnmounted','sameReaderPage'}
    assert row['closedAndUnmounted'] is True and row['sameReaderPage'] is True
    assert integer(row['open'],1,2)==integer(d['open'],1,2) and integer(row['epoch'],1)==integer(d['first']['epoch'],1)
    f=d['first'];stage=d['stagesAtFirst'];proof=stage['drawProof'];insets=proof['insets']
    start=integer(f['startedMs']);first=integer(f['firstVisibleMs'],start,start+1500)
    assert f['phase']=='GLASS' and f['withheld'] is False and f['fallbackReason'] is None
    assert f['firstVisible']['topReady'] is True and f['firstVisible']['bottomReady'] is True
    assert integer(f['firstVisibleTopRevision'])==integer(f['firstVisibleBottomRevision'])
    assert integer(stage['topAdmittedReadyMs'],start,start+1000)<=first
    assert integer(stage['bottomAdmittedReadyMs'],start,start+1000)<=first
    plan=integer(stage['positivePlanMs'],start,first)
    assert integer(proof['paletteEpoch'],1)==row['epoch']
    assert integer(proof['topReadyMs'],plan,start+1000)<=first
    assert integer(proof['bottomReadyMs'],plan,start+1000)<=first
    safe_top=integer(insets['rootTop'])+integer(insets['insetTop'],1)
    safe_bottom=integer(insets['rootBottom'])-integer(insets['insetBottom'],1)
    assert safe_top<safe_bottom and safe_top<=insets['topTop']<insets['topBottom']<=safe_bottom
    assert safe_top<=insets['bottomTop']<insets['bottomBottom']<=safe_bottom
    ta=integer(proof['topSize']['width'],1)*integer(proof['topSize']['height'],1)
    ba=integer(proof['bottomSize']['width'],1)*integer(proof['bottomSize']['height'],1)
    expected_top=max(4,min(999996,int(1_000_000*ta/(ta+ba))))
    assert integer(proof['topPixels'],4,1_000_000)==expected_top and integer(proof['bottomPixels'],4,1_000_000)==1_000_000-expected_top
    for slot in ('top','bottom'):
        integer(proof[slot]['pixels'],1,proof[slot+'Pixels'])
        integer(proof[slot]['captures'],1)
        integer(proof[slot]['revision'])
    struct=row['structure'];assert set(struct)=={'layoutCalls','ambiguous','slots','structureStatus'}
    layout_calls=integer(struct['layoutCalls'],0,8);ambiguous=truth(struct['ambiguous'])
    assert set(struct['slots'])=={'top','bottom'}
    valid=[];observed=[]
    for slot,r in struct['slots'].items():
        assert set(r)=={'prepared','first'}
        p=r['prepared'];q=r['first']
        if p is not None:
            # A non-null prebind sample requires an actual eligible global
            # layout callback, never a claimed prepared slot with zero calls.
            if layout_calls==0:ambiguous=True
            assert set(p)=={'atMs','width','height','windowTop'}
            integer(p['atMs'],start,first)
            integer(p['width'],1,1440);integer(p['height'],1,3168);integer(p['windowTop'],0,3168)
        if q is None:
            valid.append(False);observed.append(False);continue
        assert set(q)=={'atMs','width','height','windowTop','passiveChild','samePreparedHost','samePreparedChild','exactPlaced','currentRecording','pixels','captures','revision'}
        integer(q['atMs'],first,d['exactMotionCommitMs']);integer(q['width'],1,1440);integer(q['height'],1,3168);integer(q['windowTop'],0,3168)
        for k in ('passiveChild','samePreparedHost','samePreparedChild','exactPlaced','currentRecording'):truth(q[k])
        integer(q['pixels'],0,1_000_000);integer(q['captures'],0)
        if q['revision'] is not None:integer(q['revision'])
        size=proof[slot+'Size'];rec=proof[slot]
        exact=q['exactPlaced'] and q['currentRecording'] and q['pixels']==rec['pixels']>0 and q['captures']==rec['captures']>0 and q['revision']==rec['revision']==f['firstVisible'+slot.title()+'Revision'] and q['width']==size['width'] and q['height']==size['height'] and q['windowTop']==insets[slot+'Top'] and q['windowTop']+q['height']==insets[slot+'Bottom']
        valid.append(exact)
        if mode=='control-v1':
            observed.append(exact and p is None and not q['passiveChild'] and not q['samePreparedHost'] and not q['samePreparedChild'])
        else:
            observed.append(layout_calls>=1 and exact and p is not None and q['passiveChild'] and q['samePreparedHost'] and q['samePreparedChild'] and p['atMs']<=plan<=q['atMs'] and all(p[k]==q[k] for k in ('width','height','windowTop')))
    known=not ambiguous and all(valid) and all(observed)
    status=('CONTROL_NO_PASSIVE' if mode=='control-v1' else 'BOTH_PREPARED_REUSED') if known else 'UNOBSERVED_OR_AMBIGUOUS'
    # Device's own status may be optimistic if the earlier proof wasn't
    # captured prior to exact positive plan. Host independently fails closed.
    assert struct['structureStatus'] in {'CONTROL_NO_PASSIVE','BOTH_PREPARED_REUSED','UNOBSERVED_OR_AMBIGUOUS'}
    if struct['structureStatus']!=status:
        assert status=='UNOBSERVED_OR_AMBIGUOUS'
    return status
def late_failures(d,t):
    first=d['first'];motion=d['motionAtSettled']
    failed=[]
    for slot in ('top','bottom'):
        change=d['firstDisplayChange'][slot];n=integer(change['samples'],0,1440*3168);changed=integer(change['changed'],0,n)
        if not(n>100 and changed*10>=n):failed.append('FIRST_DISPLAY_'+slot.upper())
    start=integer(motion['startedMs']);end=integer(motion['finishedMs'])
    if not(integer(motion['intermediateUpdates'])>0 and end>start and end<=d['settledObservedMs'] and end-start<=1000):failed.append('MOTION_INTERMEDIATES')
    visible=[r for r in t['rows'] if r['preMs']>=d['tapMs'] and r['commitMs']>=first['firstVisibleMs'] and r['shown'] is True and isinstance(r['post'],dict) and r['post']['epoch']==first['epoch'] and r['post']['visibleDraws']>0]
    assert visible
    first_commit=visible[0]['commitMs'];draw=first['firstVisibleMs']
    if not(first_commit>=draw and d['firstCaptureStartMs']<=draw+500 and d['firstCaptureEndMs']>=first_commit):failed.append('EARLY_CAPTURE')
    return failed

def analyze_diagnostic(perf,opening):
    masked_effect=False
    assert set(perf)=={'scope','opens'} and perf['scope']==PERF_SCOPE
    assert len(perf['opens'])==len(opening['diagnostics'])==2
    results=[]
    for index,(o,d) in enumerate(zip(perf['opens'],opening['diagnostics']),1):
        b=d  # actual diagnostic receipts, not accepted opening rows
        assert set(o)==KEYS and integer(o['open'],1,2)==integer(b['open'],1,2)==integer(d['open'],1,2)==index
        anchor=number(o['tapAnchorUptimeMs']);nano=number(o['tapAnchorNs'],1)
        dispatch=number(o['tapDispatchUptimeMs'],anchor);dispatch_ns=number(o['tapDispatchNs'],nano)
        assert anchor==b['tapMs']==d['tapMs']
        # Millisecond timestamps use Android's monotonic uptime; anchor each
        # epoch to monotonic nanoTime. Boundary precision is <=2ms; omit
        # ambiguous border frames rather than classifying them as animation.
        assert abs((dispatch-anchor)*1_000_000-(dispatch_ns-nano))<=2_000_000
        down=number(o['actualDownUptimeMs'],dispatch);down_ns=number(o['actualDownNs'],dispatch_ns)
        assert abs((down-anchor)*1_000_000-(down_ns-nano))<=2_000_000
        def ns(ms):return nano+(ms-anchor)*1_000_000
        start=number(o['openingStartedMs'],down);first=number(o['firstDrawMs'],start,start+1500)
        commit=number(o['firstCommitMs'],first);motion_start=number(o['motionStartedMs'],commit)
        motion_end=number(o['motionFinishedMs'],motion_start+1);settled=number(o['settledObservedMs'],motion_end)
        assert start==b['first']['startedMs'] and first==b['first']['firstVisibleMs'] and commit==d['exactMotionCommitMs']
        assert motion_start==d['motionAtSettled']['startedMs'] and motion_end==d['motionAtSettled']['finishedMs'] and settled==d['settledObservedMs']
        mount=number(o['mountStartMs'],start,first);mount_end=number(o['mountFinishedMs'],mount,first)
        compose=number(o['firstComposeCommitMs'],mount,first)
        for k in ('topMeasureMs','bottomMeasureMs'):number(o[k],mount,first)
        plan=number(o['positivePlanMs'],max(o['topMeasureMs'],o['bottomMeasureMs']),first)
        stage=d['stagesAtFirst'];assert o['topMeasureMs']==stage['topMeasure']['atMs'] and o['bottomMeasureMs']==stage['bottomMeasure']['atMs'] and plan==stage['positivePlanMs']
        proof=stage['drawProof'];upper=ns(first)+2_000_000
        nt=native(o['topNative'],proof['top'],max(0,ns(start)-2_000_000),upper,masked_effect)
        nb=native(o['bottomNative'],proof['bottom'],max(0,ns(start)-2_000_000),upper,masked_effect)
        through=number(o['observedThroughNs'],ns(settled)-2_000_000)
        wm=o['windowMetrics'];assert set(wm)=={'drained','dropped','overflow','frames'} and type(wm['drained']) is bool
        dropped=number(wm['dropped']);overflow=number(wm['overflow']);rows=wm['frames'];assert isinstance(rows,list) and len(rows)<=120
        prior=-1
        for r in rows:
            assert set(r)==FIELDS
            t=number(r['vsyncNs'],-1);assert t==-1 or t>prior
            if t>=0:prior=t
            number(r['actualVsyncNs'],-1);number(r['firstDrawFrame'],-1,1)
            for k in FIELDS-{'vsyncNs','actualVsyncNs','firstDrawFrame'}:number(r[k],-1,60_000_000_000)
        complete=wm['drained'] and dropped==0 and overflow==0 and all(r['vsyncNs']>=0 for r in rows)
        pre=[r for r in rows if down_ns+2_000_000<=r['vsyncNs']<ns(commit)-2_000_000]
        anim=[r for r in rows if ns(motion_start)+2_000_000<=r['vsyncNs']<ns(motion_end)-2_000_000]
        # Post-commit gap and boundary frames are reported as excluded; only
        # actual Window metrics from complete phase windows inform pacing.
        results.append({'open':index,'kind':'COLD_FIRST' if index==1 else 'REOPEN_AFTER_UNMOUNT',
            'actualDownToFirstDrawMs':first-down,'actualDownToFirstCommitMs':commit-down,
            'dispatchToActualDownMs':down-dispatch,'actualDownToOpeningStartMs':start-down,'mountReturnMs':mount_end-mount,
            'mountToComposeMs':compose-mount,'mountAttribution':mount_attribution(o['mountDetail'],mount,mount_end,compose),'mountToTopMeasureMs':o['topMeasureMs']-mount,
            'mountToBottomMeasureMs':o['bottomMeasureMs']-mount,'positivePlanLatencyMs':plan-start,
            'commitToMotionStartMs':motion_start-commit,'motionDurationMs':motion_end-motion_start,
            'topNativeSuccessfulCpuRecord':nt,'bottomNativeSuccessfulCpuRecord':nb,
            'totalWindowSamples':len(rows),'dropCount':dropped,'overflowCount':overflow,'boundaryOrOtherSamples':len(rows)-len(pre)-len(anim),
            'beforeFirstCommit':pacing(pre,complete),'animationWindow':pacing(anim,complete)})
    return results

def verify(root,transcript,mode):
    assert mode in MODE and root.is_dir() and not root.is_symlink()
    assert {p.name for p in root.iterdir()}==ORIGINAL|{'passive-child-diagnostic.json'}
    for p in root.iterdir():assert p.is_file() and not p.is_symlink() and 0<p.stat().st_size<=25165824
    assert (root/'cleanup.txt').read_text()=='READER_OPENING_OFFLINE_SCOPED_CLEANUP=PASS\n'
    passive=read_json(root/'passive-child-diagnostic.json');opening=read_json(root/'opening.json');perf=read_json(root/'performance.json')
    assert set(passive)=={'scope','mode','fusedMask','fixtureComplete','opens'} and passive['scope']==SCOPE and passive['mode']==mode and passive['fusedMask'] is False and passive['fixtureComplete'] is True
    assert set(opening)=={'opens','frames','pendingCancellation','diagnostics'} and opening['pendingCancellation'] is None
    assert len(passive['opens'])==len(opening['frames'])==len(opening['diagnostics'])==2
    old=runpy.run_path(str(HERE/'verify-reader-menu-performance-device.py'))
    optical=runpy.run_path(str(HERE/'verify-reader-menu-opening-device.py'))
    # Independent metrics on failed late optical gates are only diagnostics.
    globals().update({k:old[k] for k in ('KEYS','FIELDS','number','native','mount_attribution','pacing')})
    rows=[];accepted=[];epochs=[];late_rejected=False;device_unknown=False;host_unknown=False
    for i,(r,d,t) in enumerate(zip(passive['opens'],opening['diagnostics'],opening['frames']),1):
        assert integer(r['open'],1,2)==integer(d['open'],1,2)==integer(t['open'],1,2)==i
        optical['healthy'](d['first']);epochs.append(r['epoch'])
        codes=late_failures(d,t)
        assert r['strictLateFailures']==codes and all(k in LATE for k in codes)
        assert r['strictOpeningRecorded'] is (not codes)
        if not codes:accepted.append(i)
        else:late_rejected=True
        structure=structural(r,d,mode)
        device_unknown|=r['structure']['structureStatus']=='UNOBSERVED_OR_AMBIGUOUS'
        host_unknown|=structure=='UNOBSERVED_OR_AMBIGUOUS'
        rows.append({'open':i,'structureStatus':structure,'strictLateFailures':codes})
    assert epochs[0]<epochs[1] and [integer(r['open'],1,2) for r in opening['opens']]==accepted
    marker='R8_PASSIVE_CHILD_STRICT_LATE_GATE_FAILURE' if late_rejected else ('R8_PASSIVE_CHILD_STRUCTURE_UNOBSERVED' if device_unknown else None)
    runner=transcript_status(transcript,marker)
    samples=analyze_diagnostic(perf,opening)
    # Validate the unchanged historic optical verifier on exact fixed inventory,
    # never manufacture accepted rows. Its full optical review remains required.
    gate='FAIL'
    with tempfile.TemporaryDirectory(prefix='r8-optical-exact-') as folder:
        dest=Path(folder)
        for name in ORIGINAL:shutil.copyfile(root/name,dest/name)
        try:
            optical['verify'](dest,performance_only=True,emit=False)
            gate='SCOPED_RECEIPTS_PASS_VISUAL_REVIEW_REQUIRED'
        except (AssertionError,OSError,ValueError,TypeError,KeyError):
            pass
    available=all(r[p]['status']=='OBSERVED' for r in samples for p in ('beforeFirstCommit','animationWindow'))
    ok=not late_rejected and not host_unknown and gate!='FAIL' and available and marker is None
    return {'status':'DIAGNOSTIC_ONLY_COMPLETE' if ok else 'DIAGNOSTIC_ONLY_STRICT_GATE_OR_STRUCTURE_UNAVAILABLE',
            'scope':SCOPE,'mode':mode,'method':METHOD,'fusedMask':False,'runner':runner,'rows':rows,
            'original_optical_receipts':gate,'window_metrics_status':'OBSERVED' if available else 'UNAVAILABLE_OR_PARTIAL',
            'performance':samples,'physical_display':'NOT_EVALUATED','whole_display_visual_review':'REQUIRED','release_ready':False,
            'evidence_sha256':{p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in sorted(root.iterdir())},
            'instrumentation_sha256':hashlib.sha256(transcript.read_bytes()).hexdigest()},ok
if __name__=='__main__':
    if len(sys.argv)!=4 or sys.flags.optimize:sys.exit(2)
    try:
        out,ok=verify(Path(sys.argv[1]),Path(sys.argv[2]),sys.argv[3]);print(json.dumps(out,indent=2));sys.exit(0 if ok else 2)
    except (AssertionError,OSError,ValueError,TypeError,KeyError,IndexError,AttributeError):
        print(json.dumps({'status':'DIAGNOSTIC_INCOMPLETE_OR_SCHEMA_UNKNOWN','scope':SCOPE,'release_ready':False}))
        sys.exit(2)
