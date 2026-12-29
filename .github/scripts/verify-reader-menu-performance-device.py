#!/usr/bin/env python3
"""Two-open reader latency/pacing diagnostic; preserve the existing optical gates."""
import hashlib, json, math, runpy, sys
from pathlib import Path
BASE=Path(__file__).with_name('verify-reader-menu-opening-device.py')
M='io.legado.app.ui.book.read.ReaderMenuOpeningDeviceTest#actualNormalReaderPopupPerformanceTwoOpenings'
FIELDS={'vsyncNs','actualVsyncNs','firstDrawFrame','totalNs','layoutNs','drawNs','syncNs','commandNs','swapNs','gpuNs','deadlineNs'}
KEYS={'open','tapAnchorUptimeMs','tapAnchorNs','tapDispatchUptimeMs','tapDispatchNs','actualDownUptimeMs','actualDownNs','openingStartedMs','firstDrawMs','firstCommitMs','motionStartedMs','motionFinishedMs','mountStartMs','mountFinishedMs','firstComposeCommitMs','mountDetail','topMeasureMs','bottomMeasureMs','positivePlanMs','topNative','bottomNative','settledObservedMs','observedThroughNs','windowMetrics'}
NATIVE={'firstStartedNs','firstDurationNs','admittedStartedNs','admittedDurationNs','successfulCaptures','admittedCaptureCount'}
def number(x,lo=0,hi=None):
    assert type(x) is int and x>=lo and (hi is None or x<=hi)
    return x
def mount_attribution(detail,mount,mount_end,compose):
    # Independent attribution only. No optical, first draw or animation gate is changed.
    host=('constructStart','constructEnd','setContentStart','setContentEnd','attachStart','attachEnd')
    body=('themeEnter','contentEnter','styleInputsReady','appearanceReady','fontStart','fontsReady')
    assert isinstance(detail,dict) and set(detail)==set(host+body)
    def ordered(keys,lo,hi):
        values=[number(detail[k],lo,hi) for k in keys]
        assert values==sorted(values)
    ordered(host,mount,mount_end)
    ordered(body,mount,compose)
    assert detail['themeEnter']>=detail['setContentStart']
    def delta(a,b):return detail[b]-detail[a]
    return {'constructionMs':delta('constructStart','constructEnd'),
            'setContentWallMs':delta('setContentStart','setContentEnd'),
            'attachWallMs':delta('attachStart','attachEnd'),
            'themeEnterToContentEnterMs':delta('themeEnter','contentEnter'),
            'contentEnterToStyleInputsMs':delta('contentEnter','styleInputsReady'),
            'styleInputsToAppearanceMs':delta('styleInputsReady','appearanceReady'),
            'fontCallsWallMs':delta('fontStart','fontsReady'),
            'fontsReadyToFirstCommitMs':compose-detail['fontsReady'],
            'raw':detail,
            'scope':'FIRST_OBSERVED_STAGE_SPANS_OVERLAP_NOT_EXCLUSIVE_CPU'}
def distribution(values):
    if not values:return {'status':'UNAVAILABLE','count':0,'p50Ns':None,'p95Ns':None}
    a=sorted(values)
    return {'status':'OBSERVED','count':len(a),'p50Ns':a[max(0,math.ceil(.50*len(a))-1)],'p95Ns':a[max(0,math.ceil(.95*len(a))-1)]}
def pacing(rows,complete):
    available=[r for r in rows if r['totalNs']>=0 and r['deadlineNs']>0]
    return {'status':'OBSERVED' if rows and complete and len(available)==len(rows) else 'UNAVAILABLE_OR_PARTIAL',
            'sampleCount':len(rows),'deadlineSamples':len(available),
            'missedDeadlineCount':sum(r['totalNs']>=r['deadlineNs'] for r in available) if available else None,
            'firstDrawFrameCount':sum(r['firstDrawFrame']==1 for r in rows),
            'vsyncDelayNs':distribution([r['actualVsyncNs']-r['vsyncNs'] for r in rows if r['vsyncNs']>=0 and r['actualVsyncNs']>=r['vsyncNs']]),
            **{k:distribution([r[k] for r in rows if r[k]>=0]) for k in ('totalNs','layoutNs','drawNs','syncNs','commandNs','swapNs','gpuNs','deadlineNs') }}
MASK_FIELDS={'firstMaskMode','firstMaskExtentPx','admittedMaskMode','admittedMaskExtentPx'}
def native(r,old,lo,hi,masked_effect=False):
    assert isinstance(r,dict) and set(r)==(NATIVE|MASK_FIELDS if masked_effect else NATIVE)
    first=number(r['firstStartedNs'],lo,hi);fd=number(r['firstDurationNs'],0,hi-lo)
    last=number(r['admittedStartedNs'],first,hi);ld=number(r['admittedDurationNs'],0,hi-lo)
    assert first+fd<=hi and last+ld<=hi
    assert number(r['successfulCaptures'],1)==r['admittedCaptureCount']==old['captures']
    if r['successfulCaptures']==1:assert first==last and fd==ld
    else:assert first+fd<=last
    if masked_effect:
        for prefix in ('first','admitted'):
            mode=r[prefix+'MaskMode'];extent=r[prefix+'MaskExtentPx']
            assert type(extent) in (int,float) and math.isfinite(extent) and 1<=extent<=1000
            assert mode in {'FUSED','ORIGINAL_SHORT_SPAN','ORIGINAL_CREATION_FAILED'}
            assert (mode=='ORIGINAL_SHORT_SPAN')==(extent<32)
        if r['successfulCaptures']==1:
            assert r['firstMaskMode']==r['admittedMaskMode'] and r['firstMaskExtentPx']==r['admittedMaskExtentPx']
    return r

def analyze(perf,opening,masked_effect=False):
    assert set(perf)=={'scope','opens'} and perf['scope']=='ACTUAL_TWO_OPENING_WINDOW_FRAME_METRICS_MOUNT_ATTRIBUTION_V1_DIAGNOSTIC_ONLY'
    assert len(perf['opens'])==len(opening['opens'])==len(opening['diagnostics'])==2
    results=[]
    for index,(o,b,d) in enumerate(zip(perf['opens'],opening['opens'],opening['diagnostics']),1):
        assert set(o)==KEYS and o['open']==b['open']==d['open']==index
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

def verify(root,transcript,masked_effect=False):
    root=Path(root);transcript=Path(transcript)
    assert not root.is_symlink() and root.is_dir() and not transcript.is_symlink() and 0<transcript.stat().st_size<=65536
    for p in root.iterdir():assert p.is_file() and not p.is_symlink() and 0<p.stat().st_size<=25165824
    optical=runpy.run_path(str(BASE));optical['verify_instrumentation'](transcript,performance_only=True)
    gate=optical['verify'](root,performance_only=True,emit=False)
    perf=json.loads((root/'performance.json').read_text(),object_pairs_hook=optical['unique_dict'])
    opening=json.loads((root/'opening.json').read_text(),object_pairs_hook=optical['unique_dict'])
    samples=analyze(perf,opening,masked_effect)
    available=all(r[p]['status']=='OBSERVED' for r in samples for p in ('beforeFirstCommit','animationWindow'))
    # No FUSED claim unless both actual openings admitted a fused slot. A
    # creation fallback can still pass optical baseline but not the experiment.
    effect_observed=masked_effect and all(any(o[k]['admittedMaskMode']=='FUSED' for k in
        ('topNativeSuccessfulCpuRecord','bottomNativeSuccessfulCpuRecord')) for o in samples)
    status=('SCOPED_MASKED_EFFECT_NOT_OBSERVED' if masked_effect and not effect_observed else
        'SCOPED_CURRENT_DEVICE_GATE_PASS' if available else 'SCOPED_OPTICAL_PASS_PERFORMANCE_UNAVAILABLE')
    return {'status':status,'scope':'reader-menu-performance','method':M,'test_count':1,
        **({'masked_effect_status':'OBSERVED' if effect_observed else 'NOT_OBSERVED',
            'masked_effect_precision':'BOUNDED_IDEAL_NOT_PIXEL_IDENTICAL'} if masked_effect else {}),
        'diagnosticOnly':True,'mount_attribution_version':1,'frame_pacing_status':'OBSERVED' if available else 'UNAVAILABLE_OR_PARTIAL',
        'measurementBoundary':'API36 disposable fixture; actual Window FrameMetrics, not physical handset; screenshot/trace observation overhead included',
        'clockBoundaryUncertaintyNs':2000000,'full_release_acceptance':'NOT_EVALUATED','physical_predictive_acceptance':'NOT_EVALUATED',
        'provider_acceptance':'NOT_EVALUATED','release_ready':False,'whole_display_visual_review':'REQUIRED',
        'optical_existing_scope':gate,'performance':samples,'evidence_sha256':{p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in sorted(root.iterdir())},
        'instrumentation_sha256':hashlib.sha256(transcript.read_bytes()).hexdigest()}
if __name__=='__main__':
    assert len(sys.argv)==3 or (len(sys.argv)==4 and sys.argv[3]=='--masked-effect-v1')
    print(json.dumps(verify(sys.argv[1],sys.argv[2],len(sys.argv)==4),indent=2))
