#!/usr/bin/env bash
# Run ONLY inside disposable host network namespace; no upstream interface.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${PKG:-} == io.legado.app.tts.test ]]
PKG=io.legado.app.tts.test
METHOD=io.legado.app.ui.main.MainChromeInteractiveDeviceTest#commonHomeNativeProducerPixelSignal
AVD=m3d_home_api36; SERIAL=emulator-5554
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
cleanup() {
  if ! test -s "$OUT/main-chrome-logcat.txt"; then
    "${A[@]}" logcat -d -t 4000 -s LegadoG1Main:I '*:S' > "$OUT/failure-logcat.txt" 2>/dev/null || true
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
# Cold target launch only through exact instrumentation; no am start, monkey, or prior user data.
phase offline-instrumentation
offline; "${A[@]}" logcat -c
set +e
timeout 600 "${A[@]}" shell am instrument -w -r -e class "$METHOD" -e legadoCommonHomeMaterialFixture true \
  "$PKG.test/androidx.test.runner.AndroidJUnitRunner" 2>&1 | tee "$OUT/instrumentation.txt"
rcs=("${PIPESTATUS[@]}")
set -e
printf '%s\n' "${rcs[@]}" > "$OUT/instrumentation.exit"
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
"${A[@]}" logcat -d -s LegadoG1Main:I '*:S' > "$OUT/main-chrome-logcat.txt"
mkdir "$OUT/pixelcopy"
for profile in both top-off dock-off; do for c in blue red; do
  n="native-common-home-$profile-$c.png"
  grep -F "AFTER PixelCopy $n result=0" "$OUT/main-chrome-logcat.txt"
  grep -F "SAVED snapshot $n" "$OUT/main-chrome-logcat.txt"
  "${A[@]}" exec-out run-as "$PKG" cat "files/visual-device-instrumentation/g1-main/$n" > "$OUT/pixelcopy/$n"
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
