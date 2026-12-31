#!/usr/bin/env bash
# Run ONLY inside disposable host network namespace; no upstream interface.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${PKG:-} == io.legado.app.tts.test ]]
PKG=io.legado.app.tts.test
[[ ${M3D_FIXTURE:-} == player-lease045 ]]
AVD=player_lease045_api36
METHOD=io.legado.app.ui.book.read.NativeReaderPlayerLeaseDeviceTest#actualNativeReaderTextDockSheetModalLeaseAndStablePrimary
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
raw=
metrics_raw=
optional_raw=
cleanup() {
  local rc=$?
  set +e
  if [[ -n "$raw" ]];then rm -f -- "$raw" || rc=1;fi
  if [[ -n "$metrics_raw" ]];then rm -f -- "$metrics_raw" || rc=1;fi
  if [[ -n "$optional_raw" ]];then rm -f -- "$optional_raw" || rc=1;fi
  if declare -F player_restore_animation >/dev/null;then player_restore_animation || rc=1;fi
  timeout 8 "${A[@]}" emu kill >/dev/null 2>&1 || true
  kill "$PID" 2>/dev/null || true
  adb kill-server >/dev/null 2>&1 || true
  # Actual unknown/protected data is never erased; outer owner destroys
  # this single disposable guest and proves namespace removal.
  exit "$rc"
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
source "$(dirname "${BASH_SOURCE[0]}")/run-player-lease045-fixture.sh"
player_preinstall
packages=$("${A[@]}" shell pm list packages)
grep -E '^package:io\.legado\.app(\.|$)' <<< "$packages" > "$OUT/existing-legado-packages.txt" || true
test ! -s "$OUT/existing-legado-packages.txt"
for prop in ro.build.version.sdk ro.build.fingerprint ro.product.cpu.abilist64 ro.kernel.qemu ro.hardware.egl; do
  printf '%s=' "$prop"; "${A[@]}" shell getprop "$prop" | tr -d '\r'
done | tee "$OUT/guest-identity.txt"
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
player_test
exit 0
