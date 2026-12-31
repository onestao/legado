#!/usr/bin/env bash
# Separate preinstall diagnostic: no app APK install, no instrumentation.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${PKG:-} == io.legado.app.tts.test ]]
PKG=io.legado.app.tts.test
[[ ${M3D_FIXTURE:-} == p0-b-legacy && ${SEMANTIC_DIAGNOSTIC_ONLY:-} == 1 ]]
[[ "${EXPECTED_NETNS:-}" =~ ^net:\[[0-9]+\]$ && "${ROOT_NETNS:-}" =~ ^net:\[[0-9]+\]$ && "$ROOT_NETNS" != "$EXPECTED_NETNS" ]]
test "$(readlink /proc/self/ns/net)" = "$EXPECTED_NETNS"
AVD=p0_b_legacy_api36
SERIAL=emulator-5554
export ANDROID_SERIAL="$SERIAL"
A=(adb -s "$SERIAL")
phase() { printf '%s\n' "$1" | tee "$OUT/phase.txt"; }
# Verify inherited isolation from inside too, before starting any subprocess.
netns_isolated() {
  test "$(readlink /proc/self/ns/net)" = "$EXPECTED_NETNS"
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
cleanup() {
  local rc=$?
  set +e
  if declare -F semantic_probe_cleanup >/dev/null;then
    semantic_probe_cleanup || { printf "%s\n" HOLD_SEMANTIC_PROBE_CLEANUP_FAILED > "$OUT/semantic-diagnostic-status.txt"; rc=1; }
  fi
  if [[ -n "$raw" ]];then rm -f -- "$raw" || rc=1;fi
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

phase semantic-offline-preinstall
offline
# Source *unchanged* historical functions for read-only observation and literal
# predicate. Do not invoke or shadow its exiting preinstall/migration test.
source "$(dirname "${BASH_SOURCE[0]}")/run-p0-b-legacy-fixture.sh"
GATE_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)
printf '%s\n' HOLD_SEMANTIC_NO_EGRESS_NOT_PROVED > "$OUT/semantic-diagnostic-status.txt"
mig_fp=$(mig_read getprop ro.build.fingerprint)
mig_boot=$(mig_read cat /proc/sys/kernel/random/boot_id)
[[ "$mig_fp" == Android/sdk_phone64_x86_64/emu64x:16/BE2A.250530.026.D1/13818094:userdebug/test-keys ]]
[[ "$mig_boot" =~ ^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$ ]]
printf '%s\n' "$mig_fp" > "$OUT/actual-fingerprint.txt"
printf '%s\n' "$mig_boot" > "$OUT/boot-id.txt"
test "$(mig_read am get-current-user)" = 0
timeout 8 "${A[@]}" shell input keyevent 82 >/dev/null
test "$(mig_read am get-started-user-state 0)" = RUNNING_UNLOCKED
mig_snapshot before
# Real service calls only; no settings write as substitute for actual radio
# predicates, and no route/interface mutation.
timeout 8 "${A[@]}" shell svc wifi disable >/dev/null
timeout 8 "${A[@]}" shell svc data disable >/dev/null
settled=0
for attempt in {1..5};do
    mig_snapshot "settle-$attempt"
    if [[ "$mig_snapshot_radio" == 1 ]];then settled=1; break;fi
    ((attempt==5)) || sleep 1
done
test "$settled" = 1
# The old gate must still fail on actual all-table default. This lane is not
# a retry of that old acceptance contract and never records a literal PASS.
test "$mig_snapshot_default" = 1
printf '%s\n' HOLD_LITERAL_ALL_TABLE_DEFAULT_PRESENT > "$OUT/device-status.txt"
printf '%s\n' HOLD_MIGRATION_DEFAULT_ROUTE_PRESENT > "$OUT/migration-hold.txt"
# No installed application prerequisite. Record only exact package-prefix
# absence; no arbitrary private data pull, no owner marker, no method call.
packages=$(timeout 12 "${A[@]}" shell pm list packages | tr -d '\r')
grep -E '^package:io\.legado\.app(\.|$)' <<< "$packages" > "$OUT/existing-legado-packages.txt" || true
test ! -s "$OUT/existing-legado-packages.txt"
unset packages
SEMANTIC_EPHEMERAL_GATE=1
SEMANTIC_BOOT_ID=$mig_boot
source "$GATE_DIR/semantic-egress/stage-semantic-probe.sh"
source "$GATE_DIR/semantic-egress/collect-semantic-egress.sh"
phase semantic-probe-preinstall-only
# One independent bounded inventory preserves every supported observation
# even if another required predicate is unavailable. Diagnostic observations
# cannot authorize anything: semantic_no_external_egress re-reads live facts.
D=$(mktemp -d "$OUT/semantic-independent-inventory.XXXXXX")
inventory() {
    local name=$1 rc=0; shift
    if timeout 12 "$@" 2>"$D/$name.stderr" | head -c 65537 > "$D/$name.txt";then
        [[ "$(wc -c < "$D/$name.txt")" -le 65536 ]] || rc=1
    else rc=1;fi
    # Bound stderr retained as well (synthetic device only).
    if [[ "$(wc -c < "$D/$name.stderr")" -gt 65536 ]];then
        head -c 65536 "$D/$name.stderr" > "$D/$name.stderr.bounded"
        mv "$D/$name.stderr.bounded" "$D/$name.stderr"
        rc=1
    fi
    printf '%s\t%s\n' "$name" "$rc" >> "$D/status.tsv"
}
inventory guest-ipv4-rules "${A[@]}" shell ip -4 rule show
inventory guest-ipv6-rules "${A[@]}" shell ip -6 rule show
inventory guest-link-json "${A[@]}" shell ip -j -d link show
inventory guest-addresses "${A[@]}" shell ip -o addr show
inventory guest-ipv4-routes "${A[@]}" shell ip -4 route show table all
inventory guest-ipv6-routes "${A[@]}" shell ip -6 route show table all
inventory guest-ip-ordinary-links "${A[@]}" shell ip -o link show
inventory host-ipv4-rules ip -4 rule show
inventory host-ipv6-rules ip -6 rule show
inventory host-inet-sockets ss -H -a -n -t -u -p
inventory host-unix-sockets ss -H -a -n -x -p
inventory adb-forward adb forward --list
inventory adb-reverse "${A[@]}" reverse --list
semantic_probe_if_needed
semantic_no_external_egress
# Also bind every actual semantic host proof to the *outer* newly created
# namespace. A shared but wrong namespace is not accepted.
for evidence in "$OUT"/semantic-no-egress.*;do
    test "$(awk -F '\t' '$1=="self" {print $2}' "$evidence/host-namespace.txt")" = "$EXPECTED_NETNS"
    grep -Fx VERIFIED_SEMANTIC_NO_EXTERNAL_EGRESS_WITH_KERNEL_DUMMY_SINK_NOT_LITERAL_NO_DEFAULT "$evidence/status.txt"
done
semantic_probe_cleanup
printf '%s\n' PREINSTALL_ONLY_NO_APK_INSTALL_OR_INSTRUMENTATION > "$OUT/semantic-inner-scope.txt"
printf '%s\n' VERIFIED_SEMANTIC_NO_EXTERNAL_EGRESS_WITH_KERNEL_DUMMY_SINK_NOT_LITERAL_NO_DEFAULT > "$OUT/semantic-diagnostic-status.txt"
exit 0
