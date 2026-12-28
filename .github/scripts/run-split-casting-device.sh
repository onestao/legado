#!/usr/bin/env bash
set -euo pipefail
test "$GITHUB_ACTIONS" = true && test "$PKG" = io.legado.app.tts.test
# Exact CLI-selected named lane. Runner retains existing owned guest constraints.
case "${1:-}" in
  DEFAULT_ALL) method=actualDefaultAllVerifiedUngroupedPreviewApplyUndoPreservesOwnedBindings; files=(01-preview.png 02-applied.png 03-undo-preview.png 04-restored.png result.json);;
  PRIORITY_EXCLUSION) method=actualPriorityExclusionAndAutoReassignmentPreserveProtectedBindings; files=(03-auto-preview.png 04-auto-applied.png 05-auto-restored.png result.json);;
  RECOMMENDATION) method=actualOptionalRecommendationPreviewAndCreatePreservesOwnedBindings; files=(01-pool-preview.png 02-pool-created.png result.json);;
  *) exit 2;;
esac
export CASTING_CASE="$1" CASTING_METHOD="$method"
# New independent guest scopes are matched one-to-one to the named method.
# Historical casting-ui remains a separately pinned strict host scope.
case "${EXACT_TARGET_SCOPE:-}:$CASTING_CASE" in
  casting-default:DEFAULT_ALL|casting-priority:PRIORITY_EXCLUSION|casting-recommendation:RECOMMENDATION|casting-ui:DEFAULT_ALL|casting-ui:PRIORITY_EXCLUSION|casting-ui:RECOMMENDATION) ;;
  *) exit 2;;
esac
out="visual-device-results/casting-ui/$CASTING_CASE"
test -d visual-device-results && test ! -L visual-device-results
if [[ ! -e visual-device-results/casting-ui ]]; then mkdir visual-device-results/casting-ui; fi
test -d visual-device-results/casting-ui && test ! -L visual-device-results/casting-ui
test ! -e "$out" && test ! -L "$out"
mkdir "$out"
umask 077
phase=SOLE_SERIAL_LIST
preflight_exit() {
  local rc=$?
  trap - EXIT
  printf 'status=FAILED\nphase=%s\nexit=%s\n' "$phase" "$rc" > "$out/host-stage.txt" || true
  exit "$rc"
}
trap preflight_exit EXIT
listing="$(timeout 15 adb devices)"
serial="$(printf '%s\n' "$listing" | awk 'NR>1 && NF {if(NF!=2){print "INVALID"}else{print $1,$2}}')"
[[ "$serial" =~ ^emulator-[0-9]+\ device$ ]]
serial="${serial% device}"
shell() { timeout 15 adb -s "$serial" shell "$@" | tr -d '\r'; }
single_offline_guest() {
  local listing r4 r6 d secure showing wake
  listing="$(timeout 15 adb devices)" || return 1
  [[ "$(printf '%s\n' "$listing" | awk 'NR>1 && NF {if(NF!=2){print "INVALID"}else{print $1,$2}}')" == "$serial device" ]] || return 1
  [[ "$(shell getprop ro.kernel.qemu)" == 1 && "$(shell getprop ro.build.version.sdk)" == 36 &&
     "$(shell am get-current-user)" == 0 && "$(shell am get-started-user-state 0)" == RUNNING_UNLOCKED &&
     "$(shell settings get global airplane_mode_on)" == 1 ]] || return 1
  d="$(shell dumpsys window policy)" || return 1
  secure="$(printf '%s\n' "$d" | awk '/^[[:space:]]*secure=(true|false)$/ {sub(/^[[:space:]]*secure=/,"");print}')"
  showing="$(printf '%s\n' "$d" | awk '/^[[:space:]]*showing=(true|false)$/ {sub(/^[[:space:]]*showing=/,"");print}')"
  # Typed authoritative API36 power proof. Text missing is allowed only when
  # the exact protobuf proves boot/system-ready stable Awake without contradiction.
  # This read-only gate does not use A7's scoped CLI or inject any input.
  wake="$(python3 - "$serial" <<'PY_CAST_WAKE'
import os,re,runpy,selectors,subprocess,sys,time
serial=sys.argv[1]
assert re.fullmatch(r'emulator-\d+',serial)
scope=os.environ.get('EXACT_TARGET_SCOPE')
mode=os.environ.get('CASTING_CASE')
assert os.environ.get('GITHUB_ACTIONS')=='true' and mode in ('DEFAULT_ALL','PRIORITY_EXCLUSION','RECOMMENDATION')
assert scope=='casting-ui' or scope=={'DEFAULT_ALL':'casting-default','PRIORITY_EXCLUSION':'casting-priority','RECOMMENDATION':'casting-recommendation'}[mode]
parser=runpy.run_path('.github/scripts/a7-api36-preflight.py')
def capture(args,limit,seconds=5):
    p=None
    try:
        p=subprocess.Popen(args,stdout=subprocess.PIPE,stderr=subprocess.DEVNULL)
        buf=bytearray();deadline=time.monotonic()+seconds
        with selectors.DefaultSelector() as sel:
            sel.register(p.stdout,selectors.EVENT_READ)
            while True:
                remaining=deadline-time.monotonic()
                if remaining<=0 or not sel.select(remaining):return None
                chunk=os.read(p.stdout.fileno(),min(8192,limit+1-len(buf)))
                if not chunk:break
                buf.extend(chunk)
                if len(buf)>limit:return None
        return bytes(buf) if p.wait(timeout=max(.1,deadline-time.monotonic()))==0 else None
    except (OSError,subprocess.SubprocessError):return None
    finally:
        if p is not None:
            if p.poll() is None:
                p.terminate()
                try:p.wait(timeout=1)
                except subprocess.TimeoutExpired:p.kill();p.wait(timeout=1)
            p.stdout.close()
proto=parser['power_proto'](capture(['adb','-s',serial,'exec-out','dumpsys','power','--proto'],1048576))
txt=parser['text_power'](capture(['adb','-s',serial,'shell','dumpsys','power'],262144))
ok,_=parser['wake_agreement'](proto,txt)
if ok:print('Awake')
sys.exit(0 if ok else 2)
PY_CAST_WAKE
)" || return 1
  [[ "$secure" == false && "$showing" == false && "$wake" == Awake ]] || return 1
  r4="$(shell ip -4 route show default)" || return 1
  r6="$(shell ip -6 route show default)" || return 1
  [[ -z "$r4" && -z "$r6" ]]
}
installed_sha() {
  local package="$1" path
  path="$(shell pm path "$package")" || return 1
  [[ "$path" =~ ^package:/data/app/[A-Za-z0-9_./=+~-]+/base\.apk$ ]] || return 1
  shell sha256sum "${path#package:}" | cut -d' ' -f1
}
phase=GUEST_READY
single_offline_guest || exit 1
phase=FINGERPRINT_BOOT
fingerprint="$(shell getprop ro.build.fingerprint)"
boot="$(shell cat /proc/sys/kernel/random/boot_id)"
[[ "$fingerprint" =~ ^[A-Za-z0-9_./:=+-]+$ && "$boot" =~ ^[a-f0-9-]{36}$ ]]
phase=EXACT_APK_PAIR
[[ "$(sha256sum "$VISUAL_APK" | cut -d' ' -f1)" == "$EXPECTED_APK_SHA256" ]]
[[ "$(sha256sum "$VISUAL_TEST_APK" | cut -d' ' -f1)" == "$DEVICE_TEST_APK_SHA256" ]]
[[ "$(installed_sha "$PKG")" == "$EXPECTED_APK_SHA256" ]]
same_guest_app() {
  single_offline_guest &&
    [[ "$(shell getprop ro.build.fingerprint)" == "$fingerprint" &&
       "$(shell cat /proc/sys/kernel/random/boot_id)" == "$boot" &&
       "$(installed_sha "$PKG")" == "$EXPECTED_APK_SHA256" ]]
}
same_guest_app || exit 1
timeout 90 adb -s "$serial" install -r "$VISUAL_TEST_APK" | tee "$out/instrumentation-install.txt"
grep -Fx Success "$out/instrumentation-install.txt"
exact_pair() {
  same_guest_app && [[ "$(installed_sha "$PKG.test")" == "$DEVICE_TEST_APK_SHA256" ]]
}
exact_pair || exit 1
phase=INSTRUMENTATION_REGISTRATION
registration="$(shell pm list instrumentation "$PKG")"
[[ "$registration" == "instrumentation:$PKG.test/androidx.test.runner.AndroidJUnitRunner (target=$PKG)" ]]
marker=knowledge-casting-ui-fixture-owner
guest=files/knowledge-casting-ui-target
phase=STALE_FIXTURE_ABSENCE
exact_pair || exit 1
shell "run-as $PKG sh -c 'set -eu; test ! -L files; test ! -e $marker; test ! -L $marker; test ! -e $guest; test ! -L $guest'"
token="$(python3 -c 'import secrets;print(secrets.token_hex(24))')"
[[ "$token" =~ ^[a-f0-9]{48}$ ]]
digest="$(printf %s "$token" | sha256sum | cut -d' ' -f1)"
phase=OWNER_CREATE
exact_pair || exit 1
shell "run-as $PKG sh -c 'set -euC; umask 077; printf %s $token > $marker'"
marker_exact() {
  local row hash path
  row="$(shell "run-as $PKG sh -c 'test -f $marker && test ! -L $marker && test \"\$(wc -c < $marker)\" = 48 && sha256sum $marker'")" || return 1
  [[ "$row" != *$'\n'* ]] || return 1
  read -r hash path <<< "$row"
  [[ "$hash" == "$digest" && "$path" == "$marker" ]]
}
owned() { exact_pair && marker_exact; }
owned_shell() { owned && shell "$@"; }
cleanup() {
  local rc=$? stopped=0 removed=0 owner_removed=0 same=0
  trap - EXIT INT TERM
  set +e
  if owned_shell am force-stop "$PKG.test" && owned_shell am force-stop "$PKG" &&
     owned_shell "if pidof $PKG >/dev/null 2>&1 || pidof $PKG.test >/dev/null 2>&1; then exit 1; fi"; then
    stopped=1
    if owned_shell "run-as $PKG sh -c 'set -eu; test ! -L files; test ! -L $guest
      if test -e $guest; then
        test -d $guest
        for f in $guest/* $guest/.[!.]* $guest/..?*; do
          if test ! -e \"\$f\" && test ! -L \"\$f\"; then continue; fi
          test -f \"\$f\"; test ! -L \"\$f\"
          case \"$CASTING_CASE:\$(basename \"\$f\")\" in DEFAULT_ALL:01-preview.png|DEFAULT_ALL:02-applied.png|DEFAULT_ALL:03-undo-preview.png|DEFAULT_ALL:04-restored.png|DEFAULT_ALL:result.json|DEFAULT_ALL:failure-stage.json|DEFAULT_ALL:pre-action-failure.json|DEFAULT_ALL:pre-action-failure.png|PRIORITY_EXCLUSION:03-auto-preview.png|PRIORITY_EXCLUSION:04-auto-applied.png|PRIORITY_EXCLUSION:05-auto-restored.png|PRIORITY_EXCLUSION:result.json|PRIORITY_EXCLUSION:failure-stage.json|PRIORITY_EXCLUSION:pre-action-failure.json|PRIORITY_EXCLUSION:pre-action-failure.png|RECOMMENDATION:01-pool-preview.png|RECOMMENDATION:02-pool-created.png|RECOMMENDATION:result.json|RECOMMENDATION:failure-stage.json|RECOMMENDATION:pre-action-failure.json|RECOMMENDATION:pre-action-failure.png) ;; *) exit 1;; esac
        done
        for f in $guest/*; do if test -e \"\$f\"; then rm \"\$f\"; fi; done
        rmdir $guest
      fi
      test ! -e $guest; test ! -L $guest'"; then
      removed=1
      if owned_shell run-as "$PKG" rm "$marker" && exact_pair &&
         shell "run-as $PKG sh -c 'test ! -e $marker && test ! -L $marker'"; then owner_removed=1; fi
    fi
  fi
  if exact_pair; then same=1; fi
  printf 'exact_fixture_stopped=%s\nexact_fixture_files_removed=%s\nowner_marker_removed=%s\noffline_identity_verified=%s\n' "$stopped" "$removed" "$owner_removed" "$same" > "$out/host-cleanup.txt"
  if [[ "$rc" != 0 ]]; then
    printf 'status=FAILED\nphase=%s\nexit=%s\n' "$phase" "$rc" > "$out/host-stage.txt"
    exit "$rc"
  fi
  if [[ "$stopped$removed$owner_removed$same" != 1111 ]]; then
    printf 'status=FAILED\nphase=CLEANUP\nexit=1\n' > "$out/host-stage.txt"
    exit 1
  fi
  printf 'status=PASS\nphase=COMPLETE\nexit=0\n' > "$out/host-stage.txt"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
phase=OWNER_VERIFY
owned || exit 1
{
  printf 'source_commit=%s\nsource_tree=%s\nsource_ci_run=%s\napp_artifact_id=%s\ntest_artifact_id=%s\n' "$BUILD_HEAD" "$(git rev-parse "$BUILD_HEAD^{tree}")" "$BUILD_RUN" "$BUILD_ARTIFACT_ID" "$DEVICE_TEST_ARTIFACT_ID"
  printf 'app_apk_sha256=%s\ntest_apk_sha256=%s\ninstalled_app_sha256=%s\ninstalled_test_sha256=%s\nvisual_run_id=%s\nvisual_run_attempt=%s\nserial=%s\nboot_id=%s\nbuild_fingerprint=%s\nowner_digest=%s\n' "$EXPECTED_APK_SHA256" "$DEVICE_TEST_APK_SHA256" "$(installed_sha "$PKG")" "$(installed_sha "$PKG.test")" "$GITHUB_RUN_ID" "$GITHUB_RUN_ATTEMPT" "$serial" "$boot" "$fingerprint" "$digest"
} > "$out/run-identity.txt"
phase=ACTUAL_TEST
class=io.legado.app.ui.book.character.KnowledgeCastingUiDeviceTest
test "$method" = "$CASTING_METHOD"
owned || exit 1
set +e
timeout --kill-after=15 345 adb -s "$serial" shell -T am instrument -w -r -e class "$class#$method" \
    -e casting_ui_fixture disposable-emulator-only -e casting_ui_owner "$token" \
    -e casting_ui_fingerprint "$fingerprint" "$PKG.test/androidx.test.runner.AndroidJUnitRunner" </dev/null | tr -d '\r' | head -c 131073 > "$RUNNER_TEMP/casting-instrumentation.txt"
codes=("${PIPESTATUS[@]}")
set -e
printf '%s\n' "${codes[@]}" > "$out/instrumentation.exit"
primary_rc=0
for rc in "${codes[@]}"; do if [[ "$rc" != 0 && "$primary_rc" == 0 ]]; then primary_rc="$rc"; fi; done
phase=STRICT_RUNNER_PROOF
set +e
python3 - "$RUNNER_TEMP/casting-instrumentation.txt" "$out/instrumentation-receipt.json" <<'PY_CAST_RUNNER'
import json,os,re,runpy,sys
from pathlib import Path
p=Path(sys.argv[1]); result=Path(sys.argv[2]); proof=runpy.run_path('.github/scripts/verify-route-execution-file-restart-device.py')
cls='io.legado.app.ui.book.character.KnowledgeCastingUiDeviceTest'
methods={'DEFAULT_ALL':'actualDefaultAllVerifiedUngroupedPreviewApplyUndoPreservesOwnedBindings',
         'PRIORITY_EXCLUSION':'actualPriorityExclusionAndAutoReassignmentPreserveProtectedBindings',
         'RECOMMENDATION':'actualOptionalRecommendationPreviewAndCreatePreservesOwnedBindings'}
method=methods[os.environ['CASTING_CASE']]
assert method==os.environ['CASTING_METHOD']
proof['verify_runner'].__globals__['METHODS']={'casting':(cls,{method})}
try:
    assert proof['verify_runner']('casting',p)==1
    lines=p.read_text().splitlines()
    minimal=[line for line in lines if line.startswith(('INSTRUMENTATION_STATUS: class=','INSTRUMENTATION_STATUS: current=',
              'INSTRUMENTATION_STATUS: id=','INSTRUMENTATION_STATUS: numtests=','INSTRUMENTATION_STATUS: test=',
              'INSTRUMENTATION_STATUS_CODE: ','INSTRUMENTATION_CODE: ')) or line=='OK (1 test)']
    evidence=result.with_name('instrumentation-proof.txt')
    evidence.write_text('\n'.join(minimal)+'\n')
    assert proof['verify_runner']('casting',evidence)==1
    result.write_text(json.dumps({'status':'PASS','class':cls,'method':method,'actualMethods':1,'orderedStartEnd':True},indent=2)+'\n')
except (AssertionError,OSError,ValueError,KeyError,TypeError,UnicodeError):
    evidence=result.with_name('instrumentation-proof.txt')
    if evidence.is_file():evidence.unlink()
    diag={'status':'REJECTED','scope':'ONLY_FIXED_RUNNER_CODES_AND_FIXTURE_FRAMES','statusCodes':[],'terminalCodes':[],
          'expectedClassSeen':False,'expectedMethodSeen':False,'fixtureFrames':[]}
    if p.is_file() and not p.is_symlink() and 0<p.stat().st_size<=131072:
        lines=p.read_bytes().decode('utf8','replace').splitlines()
        allowed={'-4','-3','-2','-1','0','1','2'}
        for line in lines:
            if line=='INSTRUMENTATION_STATUS: class='+cls:diag['expectedClassSeen']=True
            if line=='INSTRUMENTATION_STATUS: test='+method:diag['expectedMethodSeen']=True
            for prefix,key in (('INSTRUMENTATION_STATUS_CODE: ','statusCodes'),('INSTRUMENTATION_CODE: ','terminalCodes')):
                if line.startswith(prefix) and len(diag[key])<12:
                    code=line[len(prefix):];diag[key].append(int(code) if code in allowed else 'OTHER')
            # Never emit stack text, arbitrary method names, assertion message or fixture token.
            m=re.fullmatch(r'\s*at '+re.escape(cls)+r'\.([A-Za-z0-9_]+)\(KnowledgeCastingUiDeviceTest\.kt:(\d{1,4})\)',line)
            allowed_methods={method,'requireOwner','offline','waitFor','text','click','groupCheck','explicitGroup','capture','assertCastingOwner','finishOwnedCasting','writeOwnedFailureReceipt','rememberFailure','runOwnedCasting','awaitGroupChecked','clickDialog','scrollFind','scrollClick','clickNode','poolCheck','visibleGroupCheck','visiblePrioritySwitch','prioritySwitch','enablePriority','refreshPoolAndWait','stablePoolCheckbox'}
            allowed_methods|={'labelTouchObservation','exactViewport','revealTouch','stableTouchReceipt','physicalTap','checkboxTouchObservation','priorityTouchObservation','stablePrioritySwitch','scrollSwipeCandidates','physicalScroll','revealScroll','scrollPoolCounter','poolCounters','verifySingleAutoPreview','sourceViewport','sourceTrack','planSourceScroll','appendSourceTrace','revealOwnedSource','verifySourceScrollGeometry','injectOwnedScroll'}
            if m and m.group(1) in allowed_methods and 1<=int(m.group(2))<=1280 and len(diag['fixtureFrames'])<8:
                diag['fixtureFrames'].append({'method':m.group(1),'line':int(m.group(2))})
    result.with_name('instrumentation-failure-classified.json').write_text(json.dumps(diag,indent=2)+'\n')
    sys.exit(1)
PY_CAST_RUNNER
proof_rc=$?
set -e
if [[ "$primary_rc" != 0 || "$proof_rc" != 0 ]]; then
  set +e
  # A failing owned test can leave only the typed failure receipt.
  # Do not transfer raw stack, arbitrary text, token, or screenshots.
  if owned && owned_shell "run-as $PKG sh -c 'test ! -L files && test ! -L $guest && test -f $guest/failure-stage.json && test ! -L $guest/failure-stage.json && test \"\$(wc -c < $guest/failure-stage.json)\" -le 1024'"; then
    if owned && timeout 15 adb -s "$serial" exec-out run-as "$PKG" cat "$guest/failure-stage.json" | head -c 1025 > "$RUNNER_TEMP/casting-typed-failure.json"; then
      row="$(owned_shell run-as "$PKG" sha256sum "$guest/failure-stage.json")" || row=
      local_sha="$(sha256sum "$RUNNER_TEMP/casting-typed-failure.json" | cut -d' ' -f1)"
      if [[ "$row" == "$local_sha  $guest/failure-stage.json" || "$row" == "$local_sha $guest/failure-stage.json" ]]; then
        python3 - "$RUNNER_TEMP/casting-typed-failure.json" "$out/failure-stage-classified.json" <<'PY_CAST_TYPED' || true
import json,sys
from pathlib import Path
def unique(rows):
    out={}
    for k,v in rows:
        assert k not in out
        out[k]=v
    return out
try:
    p=Path(sys.argv[1]); assert p.is_file() and not p.is_symlink() and 0<p.stat().st_size<=1024
    value=json.loads(p.read_bytes(),object_pairs_hook=unique)
    phases={'OFFLINE_PREFLIGHT','OUTPUT_CREATE','FRESH_DATA','LOOPBACK_SETUP','BOOK_SEED','CATALOG_SEED','ROLE_SEED',
            'LIBRARY_LAUNCH','LIBRARY_READY','CAST_ENTRY','CAST_OWNER','GROUP_INITIAL','GROUP_DESELECT','GROUP_RESELECT',
            'PREVIEW_REQUEST','PREVIEW_READY','PREVIEW_SELECTION','PREVIEW_DB','PREVIEW_CAPTURE','APPLY_OPEN','APPLY_CONFIRM',
            'APPLY_RESULT','APPLY_DB','APPLY_CAPTURE','UNDO_OPEN','UNDO_PREVIEW_CAPTURE','UNDO_CONFIRM','UNDO_RESULT','UNDO_DB',
            'UNDO_CAPTURE','NO_SYNTHESIS','CLEANUP_ACTIVITY','CLEANUP_DATA','CLEANUP_OFFLINE','RESULT_WRITE'}
    if __import__('os').environ.get('CASTING_CASE') in ('PRIORITY_EXCLUSION','RECOMMENDATION'):
        phases|={'V3_POOL_OPEN','V3_POOL_SCOPE','V3_POOL_PREVIEW','V3_POOL_SAVE','V3_AUTO_SELECT','V3_EXCLUDE_FIRST_ACTION','V3_EXCLUDE_FIRST_STATE','V3_EXCLUDE_SECOND_ACTION','V3_EXCLUDE_SECOND_STATE',
                 'V3_ALL_POOL_PREVIEW','V3_AUTO_PREVIEW','V3_AUTO_APPLY','V3_AUTO_UNDO'}
    assert set(value)=={'phase','failureKind','cleanupState'}
    assert value['phase'] in phases and value['failureKind'] in {'ASSERTION','PRECONDITION','INTERRUPTED','TIMEOUT','EXCEPTION','ERROR'}
    assert value['cleanupState'] in {'NOT_STARTED','IN_PROGRESS','PASS','FAILED'}
    Path(sys.argv[2]).write_text(json.dumps({'status':'OWNED_TYPED_FAILURE',**value},indent=2)+'\n')
except (AssertionError,OSError,ValueError,KeyError,TypeError):
    sys.exit(1)
PY_CAST_TYPED
      fi
    fi
  fi
  if [[ ! -e "$out/failure-stage-classified.json" ]]; then printf '%s\n' '{"status":"UNAVAILABLE_OR_UNPROVED"}' > "$out/failure-stage-classified.json"; fi
  # Optional diagnostic only, never acceptance. Verified exact owned crop and redacted node geometry.
  for f in pre-action-failure.json pre-action-failure.png; do
    cap=32768; [[ "$f" == *.png ]] && cap=16777216
    if owned && owned_shell "run-as $PKG sh -c 'test ! -L files && test ! -L $guest && test -f $guest/$f && test ! -L $guest/$f && test \"\$(wc -c < $guest/$f)\" -le $cap'"; then
      tmp="$RUNNER_TEMP/casting-$CASTING_CASE-$f"
      if owned && timeout 20 adb -s "$serial" exec-out run-as "$PKG" cat "$guest/$f" | head -c "$((cap+1))" > "$tmp"; then
        row="$(owned_shell run-as "$PKG" sha256sum "$guest/$f")" || row=
        local_sha="$(sha256sum "$tmp" | cut -d' ' -f1)"
        if [[ -s "$tmp" && "$(wc -c < "$tmp")" -le "$cap" && ( "$row" == "$local_sha  $guest/$f" || "$row" == "$local_sha $guest/$f" ) ]]; then
          mv "$tmp" "$out/$f"
        fi
      fi
    fi
  done
  python3 - "$out" <<'PY_CAST_DIAG' || true
import json,re,runpy,struct,sys
from pathlib import Path
root=Path(sys.argv[1]);j=root/'pre-action-failure.json';p=root/'pre-action-failure.png'
def unique(rows):
    d={}
    for k,v in rows:
        assert k not in d
        d[k]=v
    return d
try:
    assert j.is_file() and not j.is_symlink()
    value=json.loads(j.read_bytes(),object_pairs_hook=unique)
    required={'phase','rootBounds','matchCount','matchingChains'}
    counter_fields={'expectedPoolCount','poolCounterCount','poolCounters'}
    trace_fields={'sourceRevealTrace'}
    assert set(value) in (required,required|counter_fields,required|trace_fields)
    typed=json.loads((root/'failure-stage-classified.json').read_bytes())
    assert typed.get('status')=='OWNED_TYPED_FAILURE' and value['phase']==typed['phase']
    def rect(s):
        assert type(s) is str and re.fullmatch(r'-?\d{1,5}( -?\d{1,5}){3}',s)
        return tuple(map(int,s.split()))
    x1,y1,x2,y2=rect(value['rootBounds'])
    assert 0<=x1<x2<=4096 and 0<=y1<y2<=4096
    assert type(value['matchCount']) is int and 0<=value['matchCount']<=4096
    chains=value['matchingChains'];assert type(chains) is list and len(chains)==min(value['matchCount'],8)
    flags={'visible','enabled','clickable','scrollable','sameWindow','checkable','checked','clickAction'}
    for chain in chains:
        assert type(chain) is list and 1<=len(chain)<=8
        for node in chain:
            assert set(node)==flags|{'bounds'} and all(type(node[k]) is bool for k in flags)
            rect(node['bounds'])
    if counter_fields<=set(value):
        import os
        assert os.environ.get('CASTING_CASE')=='DEFAULT_ALL' and value['phase']=='CAST_OWNER'
        assert type(value['expectedPoolCount']) is int and 2<=value['expectedPoolCount']<=99999
        assert type(value['poolCounterCount']) is int and 0<=value['poolCounterCount']<=4096
        samples=value['poolCounters']
        assert type(samples) is list and len(samples)==min(value['poolCounterCount'],8)
        for sample in samples:
            assert type(sample) is dict and set(sample)=={'available','excluded','bounds','sameWindow','visible'}
            assert type(sample['available']) is int and 0<=sample['available']<=99999
            assert type(sample['excluded']) is int and 0<=sample['excluded']<=99999
            assert type(sample['sameWindow']) is bool and type(sample['visible']) is bool
            rect(sample['bounds'])
    if trace_fields<=set(value):
        import os
        assert os.environ.get('CASTING_CASE')=='PRIORITY_EXCLUSION' and value['phase'] in {'V3_AUTO_SELECT','V3_EXCLUDE_FIRST_ACTION','V3_EXCLUDE_FIRST_STATE','V3_EXCLUDE_SECOND_ACTION','V3_EXCLUDE_SECOND_STATE','V3_ALL_POOL_PREVIEW'}
        trace=value['sourceRevealTrace'];assert type(trace) is list and 1<=len(trace)<=32
        for row in trace:
            assert type(row) is dict and all(type(row[k]) is int for k in ('mode','direction','outcome'))
            mode,direction,outcome=(row[k] for k in ('mode','direction','outcome'))
            basic={'mode','direction','outcome'}
            if mode==0:
                assert set(row)==basic and direction==0 and outcome in (0,5,6)
            else:
                assert mode in (1,2) and direction in (-1,1) and outcome in (0,2,3,4,5,7)
                assert set(row)==basic|{'viewport','x','fromY','toY'}
                a,b,c,d=rect(row['viewport']);assert x1<=a<c<=x2 and y1<=b<d<=y2
                assert all(type(row[k]) is int for k in ('x','fromY','toY')) and a<=row['x']<c and b<=row['fromY']<d and b<=row['toY']<d
                assert direction*(row['fromY']-row['toY'])>=80
    if p.exists():
        runpy.run_path('.github/scripts/compose-qa-verify.py')['validate_png'](p,True,exact_size=(x2-x1,y2-y1))
except Exception:
    j.unlink(missing_ok=True);p.unlink(missing_ok=True)
PY_CAST_DIAG
  set -e
  if [[ "$primary_rc" != 0 ]]; then exit "$primary_rc"; fi
  exit "$proof_rc"
fi
owned || exit 1
phase=EXACT_RECEIPT_TRANSFER
listing="$(owned_shell "run-as $PKG sh -c 'test -d $guest && test ! -L files && test ! -L $guest && ls -1a $guest'")"
expected_listing="$(printf '%s\n' . .. "${files[@]}")"
[[ "$listing" == "$expected_listing" ]]
for f in "${files[@]}"; do
  cap=16777216; if [[ "$f" == result.json ]]; then cap=16384; fi
  owned_shell "run-as $PKG sh -c 'test ! -L files && test ! -L $guest && test -f $guest/$f && test ! -L $guest/$f && test \"\$(wc -c < $guest/$f)\" -le $cap'"
  owned || exit 1
  timeout 20 adb -s "$serial" exec-out run-as "$PKG" cat "$guest/$f" | head -c "$((cap+1))" > "$out/$f"
  [[ -s "$out/$f" && "$(wc -c < "$out/$f")" -le "$cap" ]]
  row="$(owned_shell run-as "$PKG" sha256sum "$guest/$f")"
  [[ "$row" == "$(sha256sum "$out/$f" | cut -d' ' -f1)  $guest/$f" ]] ||
    [[ "$row" == "$(sha256sum "$out/$f" | cut -d' ' -f1) $guest/$f" ]]
done
phase=STRICT_RECEIPT_PROOF
python3 - "$out" <<'PY_CAST_RESULT'
import hashlib,json,os,runpy,sys
from pathlib import Path
root=Path(sys.argv[1]); validator=runpy.run_path('.github/scripts/compose-qa-verify.py')['validate_png']
def unique(rows):
    out={}
    for k,v in rows:
        assert k not in out
        out[k]=v
    return out
mode=os.environ['CASTING_CASE']
assert mode in ('DEFAULT_ALL','PRIORITY_EXCLUSION','RECOMMENDATION')
common={'loopbackConnections':0,'cleanup':True,'interactionPath':'PHYSICAL_TOUCH','accessibilityAction':'NOT_EVALUATED'}
if mode=='DEFAULT_ALL':
    expected={**common,'entry':'DEFAULT_ALL_VERIFIED_UNGROUPED','selectedGroupExplicitly':False,
              'noManagedGroups':True,'previewNoWrites':True,'roles':4,'applied':1,'restored':1,
              'otherBookUnchanged':True,'boundAndManualAndUnknownPreserved':True,'existingSeatReserved':True,'autoSource':True}
    files=['01-preview.png','02-applied.png','03-undo-preview.png','04-restored.png','result.json']
elif mode=='PRIORITY_EXCLUSION':
    expected={**common,'entry':'PRIORITY_EXCLUSION_AUTO_REASSIGN','allPoolWithoutEnabledGroups':True,
              'excludedVoicesRespected':True,'priorityFallbackUngrouped':True,'fixturePriorityGroupEnabled':True,
              'autoPreviewNoWrites':True,'appliedAuto':1,'restoredAuto':1,'protectedRolesPreserved':True,
              'otherBookUnchanged':True,'existingSeatReserved':True,'autoSource':True}
    files=['03-auto-preview.png','04-auto-applied.png','05-auto-restored.png','result.json']
else:
    expected={**common,'entry':'RECOMMENDATION_ONLY','sourceSelectionExplicit':True,'excludedSourcePreserved':True,
              'groupPreviewNoWrites':True,'createdDisabledGroups':1,'existingGroupsPreserved':True,
              'protectedRolesPreserved':True,'otherBookUnchanged':True}
    files=['01-pool-preview.png','02-pool-created.png','result.json']
result=json.loads((root/'result.json').read_bytes(),object_pairs_hook=unique)
if mode=='DEFAULT_ALL':
    count=result.get('expectedPoolCount')
    assert type(count) is int and 2<=count<=99999
    expected.update(expectedPoolCount=count,observedPoolCount=count,observedExcludedCount=0,verifiedFixtureRoutes=2)
assert set(result)==set(expected) and all(type(result[k]) is type(v) and result[k]==v for k,v in expected.items())
for name in files[:-1]:validator(root/name,True)
shas={name:hashlib.sha256((root/name).read_bytes()).hexdigest() for name in files}
(root/'evidence-sha256.json').write_text(json.dumps(shas,indent=2)+'\n')
gate={'status':'PASS','scope':'OWNED_SYNTHETIC_CASTING_'+mode+'_UI_ONLY',
      'actualMethod':True,'strictResult':True,'manualVisualReview':'PENDING','realProviderCharge':'NOT_EVALUATED',
      'pngsStructural':len(files)-1,'interactionPath':'PHYSICAL_TOUCH','accessibilityAction':'NOT_EVALUATED'}
if mode=='DEFAULT_ALL':
    gate.update(expectedPoolCount=count,observedPoolCount=result['observedPoolCount'],
                observedExcludedCount=result['observedExcludedCount'],verifiedFixtureRoutes=2)
(root/'actual-ui-gate.json').write_text(json.dumps(gate,indent=2)+'\n')
PY_CAST_RESULT
phase=FINAL_OWNER_CHECK
owned || exit 1
