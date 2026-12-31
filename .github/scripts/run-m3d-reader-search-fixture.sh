#!/usr/bin/env bash
# Sourced ONLY by common inner runner, after verified fresh isolated API36
# test-pair install. Never install/launch any other package or read user data.
[[ ${M3D_FIXTURE:-} == reader-search && ${PKG:-} == io.legado.app.tts.test && ${GITHUB_ACTIONS:-} == true ]]
test "$METHOD" = 'io.legado.app.ui.book.read.ReaderSearchRouteDeviceTest#actualTxtAndUmdSearchRoutePhysicalOpticsAndStaleNavigation'
netns_isolated; offline
reader_owner=
reader_marker_owned=0
reader_marker_cleaned=0
reader_marker_cleanup_attempted=0
reader_output=files/visual-device-instrumentation/reader-search-route
# Reader-only diagnostics. The exact Kotlin requireOwner() guards and the
# common host namespace / guest-offline gates are NOT changed.
reader_hold() {
  printf 'HOLD_READER_PREFLIGHT: %s\n' "$1" | tee "$OUT/reader-preflight-error.txt" "$OUT/device-status.txt" >&2
  exit 1
}
reader_observe() {
  # Only call with a known nonsecret, scalar fixture property, never the nonce.
  printf '%s\t%s\t%s\n' "$1" "$2" "$3" | tee -a "$OUT/reader-preflight-checks.tsv"
}
reader_require() {
  local label=$1 expected=$2 actual=$3
  reader_observe "$label" "expected=$expected" "actual=$actual"
  [[ "$actual" == "$expected" ]] || reader_hold "$label did not match"
}
reader_read() {
  local value
  value=$(timeout 8 "${A[@]}" shell "$@" | tr -d '\r') || reader_hold "Cannot read guest preflight property ($*)"
  printf '%s' "$value"
}
reader_base_offline() {
  local stage=$1 serials abi route4 route6
  # Explicit per-check evidence before original strict offline() recheck.
  serials=$(timeout 8 adb devices | awk 'NR>1 && $2=="device" {print $1}') || reader_hold "$stage cannot enumerate devices"
  reader_require "$stage isolated emulator serial" "$SERIAL" "$serials"
  reader_require "$stage API" 36 "$(reader_read getprop ro.build.version.sdk)"
  reader_require "$stage emulator" 1 "$(reader_read getprop ro.kernel.qemu)"
  abi=$(reader_read getprop ro.product.cpu.abilist64)
  reader_observe "$stage ABI64" expected-x86_64 "$abi"
  grep -Eq '(^|,)x86_64(,|$)' <<< "$abi" || reader_hold "$stage unexpected ABI"
  reader_require "$stage airplane" 1 "$(reader_read settings get global airplane_mode_on)"
  route4=$(reader_read ip -4 route show default); route6=$(reader_read ip -6 route show default)
  reader_require "$stage IPv4 default route" '' "$route4"
  reader_require "$stage IPv6 default route" '' "$route6"
  reader_observe "$stage host namespace" required 'checking original gate'
  # Standalone invocation preserves errexit inside common offline().
  # Never wrap this function in || (would suppress inner test failures).
  offline
  reader_observe "$stage original offline gate" required PASS
}
reader_radio_values() {
  reader_wifi=$(reader_read settings get global wifi_on)
  reader_mobile=$(reader_read settings get global mobile_data)
}
reader_active_default() {
  # Only record the single default-network status line, not other guest data.
  timeout 12 "${A[@]}" shell dumpsys connectivity | tr -d '\r' | grep '^Active default network:' || reader_hold 'Cannot verify guest active default network'
}
reader_wifi_status() {
  timeout 8 "${A[@]}" shell cmd wifi status | tr -d '\r' | grep '^Wifi is ' || reader_hold 'Cannot verify Wi-Fi service enabled state'
}
reader_prepare_radios() {
  # Prior common boot already disabled both services and proved no routes.
  # Android can leave the global mobile_data key unset (per-subscription
  # user-data setting) even when actually offline. Official AOSP harnesses
  # prepare a disposable guest with settings put global mobile_data 0 plus
  # svc data disable. Do it only on actual nonzero/unset key, one action each.
  reader_base_offline before-radio-preparation
  reader_radio_values
  reader_observe 'initial wifi_on' expected-0 "$reader_wifi"
  reader_observe 'initial mobile_data' expected-0 "$reader_mobile"
  case "$reader_wifi" in 0|1|2|3|null) ;; *) reader_hold 'Unknown initial Wi-Fi setting';; esac
  case "$reader_mobile" in 0|1|null) ;; *) reader_hold 'Unknown initial mobile-data setting';; esac
  if [[ "$reader_mobile" != 0 ]]; then
    reader_observe 'mobile_data action' one-time 'settings 0 then real svc data disable'
    timeout 8 "${A[@]}" shell settings put global mobile_data 0 >> "$OUT/reader-radio-actions.txt" 2>&1 || reader_hold 'Cannot persist explicit mobile data off'
    timeout 8 "${A[@]}" shell svc data disable >> "$OUT/reader-radio-actions.txt" 2>&1 || reader_hold 'Cannot disable actual cellular data service'
  fi
  if [[ "$reader_wifi" != 0 ]]; then
    reader_observe 'wifi_on action' one-time 'real svc wifi disable then settings 0'
    timeout 8 "${A[@]}" shell svc wifi disable >> "$OUT/reader-radio-actions.txt" 2>&1 || reader_hold 'Cannot disable actual Wi-Fi service'
    timeout 8 "${A[@]}" shell settings put global wifi_on 0 >> "$OUT/reader-radio-actions.txt" 2>&1 || reader_hold 'Cannot persist explicit Wi-Fi off'
  fi
  # Allow the service transition to settle once, with read-only checks only.
  # No repeated writes, no airplane mode toggling, no route/security bypass.
  for _ in 1 2 3 4 5; do
    reader_radio_values
    wifi_state=$(reader_wifi_status)
    active_default=$(reader_active_default)
    reader_observe 'settling wifi_on' expected-0 "$reader_wifi"
    reader_observe 'settling mobile_data' expected-0 "$reader_mobile"
    reader_observe 'settling Wi-Fi service' expected-disabled "$wifi_state"
    reader_observe 'settling active default network' expected-none "$active_default"
    if [[ "$reader_wifi" == 0 && "$reader_mobile" == 0 && "$wifi_state" == 'Wifi is disabled' && "$active_default" == 'Active default network: none' ]]; then
      reader_base_offline after-radio-preparation
      return 0
    fi
    sleep 1
  done
  reader_hold 'Explicit radio-off keys/service/default network did not settle after the single bounded preparation'
}
reader_offline() {
  local stage=${1:-reader-offline-recheck} wifi_state active_default
  reader_base_offline "$stage"
  reader_radio_values
  reader_require "$stage wifi_on" 0 "$reader_wifi"
  reader_require "$stage mobile_data" 0 "$reader_mobile"
  wifi_state=$(reader_wifi_status); active_default=$(reader_active_default)
  reader_require "$stage actual Wi-Fi service" 'Wifi is disabled' "$wifi_state"
  reader_require "$stage active default network" 'Active default network: none' "$active_default"
}
reader_marker_cleanup() {
  # Only erase this exact synthetic marker if still equal to its generated
  # nonce. Never remove or overwrite an unexpected file, even on failure.
  if (( reader_marker_owned==0 || reader_marker_cleaned==1 )); then return 0; fi
  if (( reader_marker_cleanup_attempted==1 )); then return 1; fi
  reader_marker_cleanup_attempted=1
  local current
  if timeout 5 "${A[@]}" shell run-as "$PKG" test -L reader-search-route-owner >/dev/null 2>&1; then
    printf '%s\n' REFUSED_SYMLINK > "$OUT/reader-owner-cleanup.txt"; return 1
  fi
  current=$(timeout 5 "${A[@]}" exec-out run-as "$PKG" cat reader-search-route-owner 2>/dev/null) || {
    printf '%s\n' MARKER_UNREADABLE > "$OUT/reader-owner-cleanup.txt"; return 1; }
  if [[ "$current" != "$reader_owner" ]]; then printf '%s\n' REFUSED_UNKNOWN_MARKER > "$OUT/reader-owner-cleanup.txt"; return 1; fi
  timeout 5 "${A[@]}" shell run-as "$PKG" rm reader-search-route-owner >/dev/null 2>&1 || {
    printf '%s\n' MARKER_REMOVE_FAILED > "$OUT/reader-owner-cleanup.txt"; return 1; }
  timeout 5 "${A[@]}" shell run-as "$PKG" test '!' -e reader-search-route-owner >/dev/null 2>&1 || {
    printf '%s\n' MARKER_STILL_PRESENT > "$OUT/reader-owner-cleanup.txt"; return 1; }
  timeout 5 "${A[@]}" shell run-as "$PKG" test '!' -L reader-search-route-owner >/dev/null 2>&1 || {
    printf '%s\n' MARKER_SYMLINK_STILL_PRESENT > "$OUT/reader-owner-cleanup.txt"; return 1; }
  reader_marker_cleaned=1
  printf '%s\n' VERIFIED_SYNTHETIC_OWNER_MARKER_REMOVED > "$OUT/reader-owner-cleanup.txt"
}
collect_reader_evidence() {
  evidence_collected=1
  mkdir -p "$OUT/reader-search"
  local format f
  copy_fixture_file "$reader_output/summary.txt" "$OUT/reader-search/summary.txt" 262144 || true
  for format in txt umd; do
    mkdir -p "$OUT/reader-search/$format"
    for f in first-chapter-glass.png first-chapter-raw.png first-chapter-off.png \
             first-chapter-open-intermediate.png first-chapter-close-intermediate.png \
             second-chapter-glass.png second-chapter-raw.png second-chapter-off.png \
             third-chapter-opacity100.png lens-hold.png; do
      copy_fixture_file "$reader_output/$format/$f" "$OUT/reader-search/$format/$f" 16777216 || true
    done
    for f in first-chapter-open-motion.json first-chapter-close-motion.json raw-glass-solid.json \
             route-receipts.json movement-hold.txt result.txt lens-hold.json; do
      copy_fixture_file "$reader_output/$format/$f" "$OUT/reader-search/$format/$f" 262144 || true
    done
  done
  return 0
}
COLLECTOR=collect_reader_evidence
phase reader-owner-preflight
reader_prepare_radios
# The test itself checks fingerprint/model, actual target UID, animator state,
# no active TTS services, empty books, owner marker and offline route state.
fingerprint=$(reader_read getprop ro.build.fingerprint)
model=$(reader_read getprop ro.product.model)
reader_observe 'actual guest fingerprint' expected-generic-or-SDK-model "$fingerprint"
reader_observe 'actual guest model' expected-generic-or-SDK-model "$model"
printf 'model=%s\n' "$model" >> "$OUT/guest-identity.txt"
[[ "${fingerprint,,}" == *generic* || "${model,,}" == *sdk* ]] || reader_hold 'Actual guest fingerprint/model does not meet unchanged Kotlin contract'
uid=$(reader_read run-as "$PKG" id -u)
reader_observe 'target package UID' expected-10000-19999 "$uid"
[[ "$uid" =~ ^[0-9]+$ ]] || reader_hold 'Invalid target package UID'
((uid>=10000 && uid<=19999)) || reader_hold 'Target package UID outside required range'
app_root=$(reader_read run-as "$PKG" readlink -f .)
reader_observe 'target private root' required-exact "$app_root"
[[ "$app_root" == "/data/user/0/$PKG" || "$app_root" == "/data/data/$PKG" ]] || reader_hold 'Wrong target private root'
# Do not modify display/animation scale or pre-existing preferences.
anim=$(reader_read settings get global animator_duration_scale)
reader_observe 'animator setting' default-null-or-positive "$anim"
python3 - "$anim" <<'PYANIM'
import math,sys
# Actual prior API36 guest has no explicit setting (null), not zero.
# The Kotlin fixture itself enforces ValueAnimator.areAnimatorsEnabled().
s=sys.argv[1]
if s!='null':
    v=float(s); assert math.isfinite(v) and v>0
PYANIM
timeout 5 "${A[@]}" shell run-as "$PKG" test '!' -e reader-search-route-owner || reader_hold 'Existing marker or marker check failed'
timeout 5 "${A[@]}" shell run-as "$PKG" test '!' -L reader-search-route-owner || reader_hold 'Existing marker symlink or marker check failed'
reader_observe 'owner marker absent and nonsymlink' required PASS
reader_owner=$(python3 -c 'import secrets; print(secrets.token_hex(24))')
[[ "$reader_owner" =~ ^[a-f0-9]{48}$ ]] || reader_hold 'Synthetic nonce generation failed'
# Cold app process not started. Only create exact private marker via run-as.
# Never put the actual nonce into diagnostics.
reader_marker_owned=1
printf '%s' "$reader_owner" | timeout 10 "${A[@]}" shell -T "run-as $PKG sh -c 'umask 077; test ! -e reader-search-route-owner && test ! -L reader-search-route-owner && cat > reader-search-route-owner'" || reader_hold 'Cannot create isolated marker'
reader_require 'owner marker bytes' 48 "$(reader_read run-as "$PKG" stat -c %s reader-search-route-owner)"
reader_require 'owner marker canonical file' "$app_root/reader-search-route-owner" "$(reader_read run-as "$PKG" readlink -f reader-search-route-owner)"
test "$(timeout 5 "${A[@]}" exec-out run-as "$PKG" cat reader-search-route-owner)" = "$reader_owner" || reader_hold 'Marker nonce readback mismatch'
reader_observe 'owner nonce readback' required PASS
printf 'UID=%s, synthetic marker created in exact private target root, bytes=48. Nonce not retained.\n' "$uid" > "$OUT/reader-owner-verified.txt"
phase reader-offline-instrumentation
reader_offline before-instrumentation
fixture_started=1
set +e
timeout 600 "${A[@]}" shell am instrument -w -r -e class "$METHOD" \
  -e reader_search_fixture disposable-emulator-only -e reader_search_owner "$reader_owner" \
  "$PKG.test/androidx.test.runner.AndroidJUnitRunner" 2>&1 | tee "$OUT/instrumentation.txt"
rcs=("${PIPESTATUS[@]}")
set -e
printf '%s\n' "${rcs[@]}" > "$OUT/instrumentation.exit"
if [[ "${rcs[0]}" != 0 || "${rcs[1]}" != 0 ]]; then stop_owned_pair; fi
collect_reader_evidence
test "${rcs[0]}" = 0; test "${rcs[1]}" = 0
tr -d '\r' < "$OUT/instrumentation.txt" > "$OUT/instrumentation-normalized.txt"
F=$OUT/instrumentation-normalized.txt
grep -Fx 'OK (1 test)' "$F"; grep -Fx 'INSTRUMENTATION_CODE: -1' "$F"
if grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_STATUS_CODE: -[1-9]' "$F"; then exit 1; fi
test "$(grep -c '^INSTRUMENTATION_STATUS: test=actualTxtAndUmdSearchRoutePhysicalOpticsAndStaleNavigation$' "$F")" = 2
test "$(grep -c '^INSTRUMENTATION_STATUS: class=io.legado.app.ui.book.read.ReaderSearchRouteDeviceTest$' "$F")" = 2
test "$(grep -c '^INSTRUMENTATION_STATUS_CODE: 1$' "$F")" = 1
test "$(grep -c '^INSTRUMENTATION_STATUS_CODE: 0$' "$F")" = 1
phase reader-physical-evidence
python3 - "$OUT/reader-search" <<'PYREADER' | tee "$OUT/reader-physical-verification.txt"
import pathlib,json,sys,math,struct,zlib
p=pathlib.Path(sys.argv[1])
assert (p/'summary.txt').read_text()=='TXT_AND_UMD_ACTUAL_SEARCH_ROUTE_PASS\n'
expected_labels=['first-chapter-current-glass','first-chapter-off','same-page-match','second-chapter-current-glass','second-chapter-off','rapid-latest-cross-chapter','late-callback-window-complete','opacity100','opacity100-real-previous']
expected_png={'first-chapter-glass.png','first-chapter-raw.png','first-chapter-off.png','first-chapter-open-intermediate.png','first-chapter-close-intermediate.png','second-chapter-glass.png','second-chapter-raw.png','second-chapter-off.png','third-chapter-opacity100.png'}
for fmt in ('txt','umd'):
    d=p/fmt
    assert (d/'result.txt').read_text()=='ACTUAL_SEARCH_ROUTE_PHYSICAL_GATE_PASS\n'
    assert not (d/'movement-hold.txt').exists()
    pics=list(d.glob('*.png'))
    assert {x.name for x in pics}==expected_png
    sizes=set()
    for f in pics:
        b=f.read_bytes(); assert b[:8]==b'\x89PNG\r\n\x1a\n'; off=8; chunks=[]
        while off<len(b):
            n,typ=struct.unpack('>I4s',b[off:off+8]); payload=b[off+8:off+8+n]
            crc=struct.unpack('>I',b[off+8+n:off+12+n])[0]; assert zlib.crc32(typ+payload)==crc
            chunks.append(typ)
            if typ==b'IHDR': sizes.add(struct.unpack('>II',payload[:8]))
            off+=12+n
        assert off==len(b) and chunks[0]==b'IHDR' and b'IDAT' in chunks and chunks[-1]==b'IEND'
    assert len(sizes)==1
    rows=json.loads((d/'route-receipts.json').read_text())
    assert [r['label'] for r in rows]==expected_labels
    for r in rows:
        assert r['currentResult'] is True and r['selectedPageIsActual'] is True and r['selectedTextExact'] is True
        if r['label'] in {'first-chapter-off','second-chapter-off','opacity100','opacity100-real-previous'}:
            assert r['nativePixels']==0
        else:
            assert r['nativePixels']>0 and r['nativeCaptures']>0 and r['currentLease'] is True
    assert rows[2]['extra']['priorGenerationRejected'] is True
    assert rows[5]['extra']['pendingLeaseWasNull'] is True and rows[5]['extra']['oldMaterialRevoked'] is True
    assert rows[6]['extra']['stable1000ms'] is True
    o=json.loads((d/'raw-glass-solid.json').read_text())
    rd,gd,rf,gf,cor=[o[k] for k in ('rawChapterDelta','glassChapterDelta','rawFineEdge','glassFineEdge','signedSourceCorrelation')]
    assert all(math.isfinite(v) for v in (rd,gd,rf,gf,cor))
    assert o['samples']>500 and o['cells']>=6 and rd>2 and rf>2 and gd>.35 and cor>.25 and gf<rf*.85 and gf/rf<(gd/rd)*.75
    for move in ('open','close'):
        m=json.loads((d/f'first-chapter-{move}-motion.json').read_text())
        assert m['topRatio']<.35 and m['bottomRatio']>.45 and m['bodyDelta']<2.5
        assert m['nearbyPreparedCommits']>0 and len(m['revisions'])==m['nearbyPreparedCommits'] and all(v>=0 for v in m['revisions'])
        assert m['captureEndMs']>=m['captureStartMs']
    print(fmt,'actual route/scroll optical and movement evidence PASS',sizes,o)
PYREADER
(cd "$OUT/reader-search" && find . -type f \( -name '*.png' -o -name '*.json' -o -name '*.txt' \) -print0 | sort -z | xargs -0 sha256sum > SHA256SUMS)
reader_offline after-instrumentation
reader_marker_cleanup
"${A[@]}" shell ip -4 route show table all > "$OUT/guest-ipv4-after.txt"
"${A[@]}" shell ip -6 route show table all > "$OUT/guest-ipv6-after.txt"
printf '%s\n' PASS_READER_SEARCH_INNER_ONLY > "$OUT/inner-status.txt"
