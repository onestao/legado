#!/usr/bin/env bash
# Run ONLY inside disposable host network namespace; no upstream interface.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${PKG:-} == io.legado.app.tts.test ]]
PKG=io.legado.app.tts.test
M3D_FIXTURE=${M3D_FIXTURE:-home}
case "$M3D_FIXTURE" in
  home) METHOD=io.legado.app.ui.main.MainChromeInteractiveDeviceTest#commonHomeNativeProducerPixelSignal; AVD=m3d_home_api36 ;;
  reader-search) METHOD=io.legado.app.ui.book.read.ReaderSearchRouteDeviceTest#actualTxtAndUmdSearchRoutePhysicalOpticsAndStaleNavigation; AVD=m3d_reader_search_api36 ;;
  *) exit 1 ;;
esac
SERIAL=emulator-5554
export ANDROID_SERIAL="$SERIAL"
A=(adb -s "$SERIAL")
phase() { printf '%s\n' "$1" | tee "$OUT/phase.txt"; }
# Verify inherited isolation from inside too, before starting any subprocess.
netns_isolated() {
  local links r4 r6
  links=$(ip -o link show)
  test "$(wc -l <<< "$links")" = 1
  grep -Eq '^[0-9]+: lo:' <<< "$links"
  r4=$(ip -4 route show); test -z "$r4"
  r6=$(ip -6 route show); test -z "$r6"
}
netns_isolated
phase avd-provisioning
adb start-server
[[ -z $(adb devices | awk 'NR>1 && NF>=2 {print $1}') ]]
# Actual package must be recognized by AVD manager; no synthetic package.xml.
timeout 120 "$AVDM" create avd -n "$AVD" -p "$ANDROID_AVD_HOME/$AVD.avd" -k 'system-images;android-36;default;x86_64' --device pixel_2 <<< no 2>&1 | tee "$OUT/avdmanager-create.txt"
# Validate actual official tool's generated image reference; reject unknown fallback.
cp "$ANDROID_AVD_HOME/$AVD.avd/config.ini" "$OUT/avd-config.ini"
python3 - "$OUT/avd-config.ini" <<'PY2'
import os,pathlib,sys
raw=pathlib.Path(sys.argv[1]).read_text()
ini=dict(x.split('=',1) for x in raw.splitlines() if '=' in x and not x.startswith('#'))
sdk=pathlib.Path(os.environ['ANDROID_SDK_ROOT']).resolve()
expected=(sdk/'system-images/android-36/default/x86_64').resolve()
actual=pathlib.Path(ini['image.sysdir.1'])
assert (actual if actual.is_absolute() else sdk/actual).resolve()==expected
assert ini.get('abi.type')=='x86_64'
assert ini.get('tag.id')=='default'
print('Official avdmanager selected',expected)
PY2
# A genuine tool-generated package.xml, if auto-migrated from source.properties, is evidence only.
P="$ANDROID_SDK_ROOT/system-images/android-36/default/x86_64/package.xml"
if test -f "$P"; then cp "$P" "$OUT/sdk-generated-package.xml"; fi
"$EMU" -list-avds | grep -Fx "$AVD"
"$EMU" -avd "$AVD" -port 5554 -no-window -no-audio -no-snapshot -wipe-data -no-boot-anim -gpu swiftshader -memory 3072 -cores 2 > "$OUT/emulator.log" 2>&1 &
PID=$!
fixture_started=0
evidence_collected=0
evidence_bytes=0
COLLECTOR=collect_home_evidence
stop_owned_pair() {
  # Only the exact fresh signed test target, never an unrelated process/device.
  timeout 8 "${A[@]}" shell am force-stop "$PKG.test" >/dev/null 2>&1 || true
  timeout 8 "${A[@]}" shell am force-stop "$PKG" >/dev/null 2>&1 || true
}
valid_png() {
  python3 - "$1" <<'PYPNG'
import pathlib,struct,sys,zlib
b=pathlib.Path(sys.argv[1]).read_bytes()
assert b[:8]==b'\x89PNG\r\n\x1a\n'
off=8;chunks=[]
while off<len(b):
    n,typ=struct.unpack('>I4s',b[off:off+8])
    payload=b[off+8:off+8+n]
    crc=struct.unpack('>I',b[off+8+n:off+12+n])[0]
    assert zlib.crc32(typ+payload)==crc
    chunks.append(typ)
    if typ==b'IHDR':
        w,h=struct.unpack('>II',payload[:8]); assert 0<w<=4096 and 0<h<=4096
    off+=12+n
assert chunks[0]==b'IHDR' and b'IDAT' in chunks and chunks[-1]==b'IEND' and off==len(b)
PYPNG
}
copy_fixture_file() {
  # The caller constructs ONLY static fixture allowlist paths. No listing or
  # recursive pull. Every copied byte stays in the fresh test package.
  local rel=$1 dst=$2 limit=$3 root target sz tmp
  case "$rel" in files/visual-device-instrumentation/g1-main/*|files/visual-device-instrumentation/reader-search-route/*) ;; *) return 1;; esac
  [[ "$rel" != *..* && "$dst" == "$OUT/"* && "$dst" != *..* ]] || return 1
  root=$(timeout 3 "${A[@]}" shell run-as "$PKG" readlink -f . 2>/dev/null | tr -d '\r') || {
    printf 'RUN_AS_UNAVAILABLE\t%s\n' "$rel" >> "$OUT/fixture-evidence-index.tsv"; return 0; }
  [[ "$root" == "/data/user/0/$PKG" || "$root" == "/data/data/$PKG" ]] || {
    printf 'UNEXPECTED_APP_ROOT\t%s\n' "$rel" >> "$OUT/fixture-evidence-index.tsv"; return 0; }
  if ! timeout 3 "${A[@]}" shell run-as "$PKG" test -f "$rel" >/dev/null 2>&1; then
    printf 'ABSENT\t%s\n' "$rel" >> "$OUT/fixture-evidence-index.tsv"; return 0
  fi
  target=$(timeout 3 "${A[@]}" shell run-as "$PKG" readlink -f "$rel" 2>/dev/null | tr -d '\r') || true
  if [[ "$target" != "$root/$rel" ]]; then printf 'REJECTED_PATH\t%s\n' "$rel" >> "$OUT/fixture-evidence-index.tsv"; return 0; fi
  sz=$(timeout 3 "${A[@]}" shell run-as "$PKG" stat -c %s "$rel" 2>/dev/null | tr -d '\r') || true
  if [[ ! "$sz" =~ ^[0-9]+$ ]] || (( sz<=0 || sz>limit || evidence_bytes+sz>67108864 )); then
    printf 'REJECTED_SIZE\t%s\n' "$rel" >> "$OUT/fixture-evidence-index.tsv"; return 0
  fi
  mkdir -p "$(dirname "$dst")"; tmp="$dst.partial"
  if ! timeout 12 "${A[@]}" exec-out run-as "$PKG" cat "$rel" | head -c "$((limit+1))" > "$tmp"; then
    printf 'COPY_FAILED\t%s\n' "$rel" >> "$OUT/fixture-evidence-index.tsv"; rm -f "$tmp"; return 0
  fi
  if [[ "$(stat -c %s "$tmp")" != "$sz" ]] || { [[ "$dst" == *.png ]] && ! valid_png "$tmp" >/dev/null 2>&1; }; then
    printf 'INVALID_OR_INCOMPLETE\t%s\n' "$rel" >> "$OUT/fixture-evidence-index.tsv"; rm -f "$tmp"; return 0
  fi
  mv "$tmp" "$dst"; evidence_bytes=$((evidence_bytes+sz))
  printf 'COPIED\t%s\t%s\n' "$rel" "$sz" >> "$OUT/fixture-evidence-index.tsv"
}
collect_home_evidence() {
  # Always retain fixture-created valid PNGs before testing instrument exit
  # status or destroying the guest; failure evidence never implies a PASS.
  evidence_collected=1
  mkdir -p "$OUT/pixelcopy" "$OUT/pixelcopy-failures"
  timeout 10 "${A[@]}" logcat -d -t 4000 -s LegadoG1Main:I '*:S' > "$OUT/main-chrome-logcat.txt" 2>/dev/null || true
  local profile c n
  for profile in both top-off dock-off; do for c in blue red; do
    n="native-common-home-$profile-$c.png"
    copy_fixture_file "files/visual-device-instrumentation/g1-main/$n" "$OUT/pixelcopy/$n" 16777216 || true
  done; done
  # New keyed observer captures exactly one of these named failure frames
  # from the live MainActivity before test teardown. Never enumerate arbitrary files.
  for c in initial both-config both-blue both-red top-off-config top-off-blue top-off-red dock-off-config dock-off-blue dock-off-red; do
    n="native-common-home-failure-$c.png"
    copy_fixture_file "files/visual-device-instrumentation/g1-main/$n" "$OUT/pixelcopy-failures/$n" 16777216 || true
  done
  return 0
}
cleanup() {
  if ((fixture_started==1 && evidence_collected==0)); then
    stop_owned_pair
    "$COLLECTOR" || true
  fi
  if declare -F reader_marker_cleanup >/dev/null; then reader_marker_cleanup || true; fi
  if [[ "$M3D_FIXTURE" == home ]] && ! test -s "$OUT/main-chrome-logcat.txt"; then
    timeout 10 "${A[@]}" logcat -d -t 4000 -s LegadoG1Main:I '*:S' > "$OUT/failure-logcat.txt" 2>/dev/null || true
  fi
  "${A[@]}" emu kill >/dev/null 2>&1 || true
  kill "$PID" 2>/dev/null || true
  adb kill-server >/dev/null 2>&1 || true
}
trap cleanup EXIT
phase guest-boot
timeout 240 bash -c 'until adb -s "$1" get-state 2>/dev/null | grep -qx device; do kill -0 "$2" || exit 1; sleep 2; done' _ "$SERIAL" "$PID"
# Existing script accepts exact PID + log and requires GITHUB_ACTIONS/PKG.
timeout 240 bash "$OFFLINE_SCRIPT" "$PID" "$OUT/emulator.log"
offline() {
  test "$("${A[@]}" shell settings get global airplane_mode_on | tr -d '\r')" = 1
  local route4 route6
  route4=$("${A[@]}" shell ip -4 route show default | tr -d '\r'); test -z "$route4"
  route6=$("${A[@]}" shell ip -6 route show default | tr -d '\r'); test -z "$route6"
  test "$(adb devices | awk 'NR>1 && $2=="device" {print $1}')" = "$SERIAL"
  test "$("${A[@]}" shell getprop ro.build.version.sdk | tr -d '\r')" = 36
  test "$("${A[@]}" shell getprop ro.kernel.qemu | tr -d '\r')" = 1
  grep -Eq '(^|,)x86_64(,|$)' <<< "$("${A[@]}" shell getprop ro.product.cpu.abilist64 | tr -d '\r')"
  netns_isolated
}
phase offline-pre-install
offline
"${A[@]}" shell ip -4 route show table all > "$OUT/guest-ipv4-before.txt"
"${A[@]}" shell ip -6 route show table all > "$OUT/guest-ipv6-before.txt"
packages=$("${A[@]}" shell pm list packages)
grep -E '^package:io\.legado\.app(\.|$)' <<< "$packages" > "$OUT/existing-legado-packages.txt" || true
test ! -s "$OUT/existing-legado-packages.txt"
for prop in ro.build.version.sdk ro.build.fingerprint ro.product.cpu.abilist64 ro.kernel.qemu ro.hardware.egl; do
  printf '%s=' "$prop"; "${A[@]}" shell getprop "$prop" | tr -d '\r'
done | tee "$OUT/guest-identity.txt"
"${A[@]}" shell dumpsys SurfaceFlinger > "$OUT/surfaceflinger.txt"
"${A[@]}" shell dumpsys connectivity > "$OUT/guest-connectivity-before.txt"
"${A[@]}" shell settings get global animator_duration_scale > "$OUT/animation-scale.txt"
"${A[@]}" shell input keyevent 82
phase install-exact-pair
offline
"${A[@]}" install "$APP" | tee "$OUT/install-app.txt"; grep -Fx Success "$OUT/install-app.txt"
"${A[@]}" install "$TEST" | tee "$OUT/install-test.txt"; grep -Fx Success "$OUT/install-test.txt"
for kind in app test; do
  if [[ $kind == app ]]; then p=$PKG; sha=$APP_SHA; else p=$PKG.test; sha=$TEST_SHA; fi
  installed=$("${A[@]}" shell pm path "$p" | tr -d '\r')
  [[ $installed == package:* && $(grep -c '^package:' <<< "$installed") == 1 ]]
  apk=${installed#package:}; [[ $apk == /data/app/*/base.apk ]]
  got=$("${A[@]}" shell sha256sum "$apk" | tr -d '\r' | awk '{print $1}')
  test "$got" = "$sha"
  printf '%s %s\n' "$p" "$got" | tee "$OUT/$kind-installed-sha256.txt"
  "${A[@]}" shell dumpsys package "$p" > "$OUT/$kind-installed-package.txt"
done
grep -F 'primaryCpuAbi=x86_64' "$OUT/app-installed-package.txt"
grep -Eq 'DEBUGGABLE' "$OUT/app-installed-package.txt"
"${A[@]}" shell pm list instrumentation | tr -d '\r' | tee "$OUT/instrumentation-list.txt" | grep -F "instrumentation:$PKG.test/androidx.test.runner.AndroidJUnitRunner (target=$PKG)"
# Reader fixture uses this SAME verified installation/bootstrap, but its own
# exact method, owner marker, evidence set, and acceptance. Workflow gives it
# a second independent disposable hosted runner/guest.
if [[ "$M3D_FIXTURE" == reader-search ]]; then
  source "$(dirname "${BASH_SOURCE[0]}")/run-m3d-reader-search-fixture.sh"
  exit 0
fi
# Cold target launch only through exact instrumentation; no am start, monkey, or prior user data.
phase offline-instrumentation
offline; "${A[@]}" logcat -c
fixture_started=1
set +e
timeout 600 "${A[@]}" shell am instrument -w -r -e class "$METHOD" -e legadoCommonHomeMaterialFixture true \
  "$PKG.test/androidx.test.runner.AndroidJUnitRunner" 2>&1 | tee "$OUT/instrumentation.txt"
rcs=("${PIPESTATUS[@]}")
set -e
printf '%s\n' "${rcs[@]}" > "$OUT/instrumentation.exit"
if [[ "${rcs[0]}" != 0 || "${rcs[1]}" != 0 ]]; then stop_owned_pair; fi
# Collect before any assertion can trigger cleanup.
collect_home_evidence
test "${rcs[0]}" = 0; test "${rcs[1]}" = 0
tr -d '\r' < "$OUT/instrumentation.txt" > "$OUT/instrumentation-normalized.txt"
F=$OUT/instrumentation-normalized.txt
grep -Fx 'OK (1 test)' "$F"
grep -Fx 'INSTRUMENTATION_CODE: -1' "$F"
if grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_STATUS_CODE: -[1-9]' "$F"; then exit 1; fi
test "$(grep -c '^INSTRUMENTATION_STATUS: test=commonHomeNativeProducerPixelSignal$' "$F")" = 2
test "$(grep -c '^INSTRUMENTATION_STATUS_CODE: 1$' "$F")" = 1
test "$(grep -c '^INSTRUMENTATION_STATUS_CODE: 0$' "$F")" = 1
phase pixelcopy-evidence
for profile in both top-off dock-off; do for c in blue red; do
  n="native-common-home-$profile-$c.png"
  grep -F "AFTER PixelCopy $n result=0" "$OUT/main-chrome-logcat.txt"
  grep -F "SAVED snapshot $n" "$OUT/main-chrome-logcat.txt"
  test -s "$OUT/pixelcopy/$n"
done; done
python3 - "$OUT" <<'PY' | tee "$OUT/pixelcopy-dominance-verification.txt"
import pathlib,re,struct,sys,zlib
p=pathlib.Path(sys.argv[1]); s=(p/'main-chrome-logcat.txt').read_text(); expected={'both','top-off','dock-off'}
pat=r'(both|top-off|dock-off) RGB dominance delta body/top/dock=\(([^,]+), ([^,]+), ([^)]+)\) red=\(([^,]+), ([^,]+), ([^)]+)\) blue=\(([^,]+), ([^,]+), ([^)]+)\)'
rows=re.findall(pat,s)
assert len(rows)==3 and {x[0] for x in rows}==expected
for name,*numbers in rows:
    body,top,dock,rbody,rtop,rdock,bbody,btop,bdock=map(float,numbers)
    assert rbody>220 and bbody<-220 and body>440
    assert abs(body-(rbody-bbody))<.01 and abs(top-(rtop-btop))<.01 and abs(dock-(rdock-bdock))<.01
    # These are the test's exact bounds, except additional script consistency.
    assert (abs(top)<5 if name=='top-off' else 15<top<=480)
    assert (abs(dock)<5 if name=='dock-off' else 15<dock<=480)
    print(name,body,top,dock)
files=list((p/'pixelcopy').glob('*.png'))
assert len(files)==6
sizes=set()
for f in files:
    b=f.read_bytes()
    assert b[:8]==b'\x89PNG\r\n\x1a\n'
    off=8; chunks=[]
    while off<len(b):
        n,typ=struct.unpack('>I4s',b[off:off+8]); payload=b[off+8:off+8+n]
        crc=struct.unpack('>I',b[off+8+n:off+12+n])[0]
        assert zlib.crc32(typ+payload)==crc
        chunks.append(typ)
        if typ==b'IHDR':
            w,h=struct.unpack('>II',payload[:8]); assert w>0 and h>0
            sizes.add((w,h))
        off+=12+n
    assert chunks[0]==b'IHDR' and b'IDAT' in chunks and chunks[-1]==b'IEND' and off==len(b)
assert len(sizes)==1
print('PixelCopy image dimensions',sizes)
PY
(cd "$OUT/pixelcopy" && sha256sum *.png > SHA256SUMS)
offline
"${A[@]}" shell ip -4 route show table all > "$OUT/guest-ipv4-after.txt"
"${A[@]}" shell ip -6 route show table all > "$OUT/guest-ipv6-after.txt"
printf '%s\n' PASS_HOME_PIXELCOPY_INNER_ONLY > "$OUT/inner-status.txt"
