#!/usr/bin/env bash
# Targeted BookSource Activity actual predictive-back ownership only.
# Invoke after exact signed APK pair identity/install on fresh isolated API36 emulator.
# No paid provider, no full predictive-back or physical-phone acceptance claim.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${EXACT_TARGET_SCOPE:-}" == a10-book-source ]]
[[ "${1:-}" =~ ^emulator-[0-9]+$ ]]
SERIAL="$1"
OUT="${2:?dedicated output directory required}"
umask 077
[[ ! -e "$OUT" && ! -L "$OUT" ]]
mkdir "$OUT"
PKG=io.legado.app.tts.test
ADB=(adb -s "$SERIAL")
shell() { timeout 15 "${ADB[@]}" shell "$@" | tr -d '\r'; }
single_guest() {
    local listed
    listed="$(timeout 15 adb devices)" || return 1
    [[ "$(printf '%s\n' "$listed" | awk 'NR>1 && NF {print $1, $2}')" == "$SERIAL device" ]] || return 1
    [[ "$(shell getprop ro.kernel.qemu)" == 1 && "$(shell getprop ro.build.version.sdk)" == 36 && "$(shell am get-current-user)" == 0 && "$(shell am get-started-user-state 0)" == RUNNING_UNLOCKED ]]
}
single_guest
offline() {
    local r4 r6
    [[ "$(shell settings get global airplane_mode_on)" == 1 ]] || return 1
    r4="$(shell ip -4 route show default)" || return 1
    r6="$(shell ip -6 route show default)" || return 1
    [[ -z "$r4" && -z "$r6" ]]
}
offline
# Values come only from root's existing exact source/strict-artifact pin.
for sha in "${PREDICTIVE_SOURCE_COMMIT:?}" "${PREDICTIVE_SOURCE_TREE:?}"; do [[ "$sha" =~ ^[a-f0-9]{40}$ ]]; done
for sha in "${PREDICTIVE_APP_SHA256:?}" "${PREDICTIVE_TEST_SHA256:?}"; do [[ "$sha" =~ ^[a-f0-9]{64}$ ]]; done
[[ "${PREDICTIVE_SOURCE_CI_RUN_ID:?}" =~ ^[0-9]+$ ]]
[[ "${PREDICTIVE_APP_ARTIFACT_ID:?}" =~ ^[0-9]+$ && "${PREDICTIVE_TEST_ARTIFACT_ID:?}" =~ ^[0-9]+$ ]]
[[ "$(sha256sum "${VISUAL_APK:?}"|cut -d' ' -f1)" == "$PREDICTIVE_APP_SHA256" ]]
[[ "$(sha256sum "${VISUAL_TEST_APK:?}"|cut -d' ' -f1)" == "$PREDICTIVE_TEST_SHA256" ]]
installed_sha() {
    local pkg="$1" paths base
    paths="$(shell pm path "$pkg")" || return 1
    [[ "$(printf '%s\n' "$paths"|wc -l)" == 1 && "$paths" == package:* ]] || return 1
    base="${paths#package:}"
    [[ "$base" =~ ^/data/app/[A-Za-z0-9_./=~-]+/base\.apk$ ]] || return 1
    shell sha256sum "$base" | cut -d' ' -f1
}
fingerprint="$(shell getprop ro.build.fingerprint)"
boot="$(shell cat /proc/sys/kernel/random/boot_id)"
[[ "$boot" =~ ^[a-f0-9-]{36}$ ]]
[[ -n "$fingerprint" && "$fingerprint" =~ ^[A-Za-z0-9_./:=+-]+$ ]]
installed_app="$(installed_sha "$PKG")"
installed_test="$(installed_sha "$PKG.test")"
[[ "$installed_app" == "$PREDICTIVE_APP_SHA256" && "$installed_test" == "$PREDICTIVE_TEST_SHA256" ]]
{
    printf 'source_commit=%s\nsource_tree=%s\nsource_ci_run=%s\napp_artifact_id=%s\ntest_artifact_id=%s\n' "$PREDICTIVE_SOURCE_COMMIT" "$PREDICTIVE_SOURCE_TREE" "$PREDICTIVE_SOURCE_CI_RUN_ID" "$PREDICTIVE_APP_ARTIFACT_ID" "$PREDICTIVE_TEST_ARTIFACT_ID"
    printf 'app_apk_sha256=%s\ntest_apk_sha256=%s\ninstalled_app_sha256=%s\ninstalled_test_sha256=%s\n' "$PREDICTIVE_APP_SHA256" "$PREDICTIVE_TEST_SHA256" "$installed_app" "$installed_test"
    printf 'visual_run_id=%s\nvisual_run_attempt=%s\nserial=%s\nbuild_fingerprint=%s\nboot_id=%s\n' "${GITHUB_RUN_ID:?}" "${GITHUB_RUN_ATTEMPT:?}" "$SERIAL" "$fingerprint" "$boot"
} > "$OUT/run-identity.txt"
shell pm list instrumentation | grep -F "$PKG.test/androidx.test.runner.AndroidJUnitRunner (target=$PKG)"
# Exact guest identity is checked again before every device action, evidence
# read and restoration. No action when a serial, fingerprint, APK or owner differs.
identity() {
    single_guest && [[ "$(shell getprop ro.build.fingerprint)" == "$fingerprint" && "$(shell cat /proc/sys/kernel/random/boot_id)" == "$boot" ]] &&
        [[ "$(installed_sha "$PKG")" == "$installed_app" && "$(installed_sha "$PKG.test")" == "$installed_test" ]]
}
wakefulness() {
    python3 - "$SERIAL" <<'PY_A10_WAKE'
import os,re,runpy,selectors,subprocess,sys,time
serial=sys.argv[1]
assert re.fullmatch(r'emulator-\d+',serial)
scope=os.environ.get('EXACT_TARGET_SCOPE')
assert os.environ.get('GITHUB_ACTIONS')=='true' and scope=='a10-book-source'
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
PY_A10_WAKE
}
# AOSP KeyguardServiceDelegate.dump reports secure= and showing=. Do not
# dismiss a keyguard from the host, even if an unexpected overlay appears.
keyguard_clear() {
    local dump secure showing
    dump="$(shell dumpsys window policy)" || return 1
    secure="$(printf '%s\n' "$dump" | awk '/^[[:space:]]*secure=(true|false)$/ {sub(/^[[:space:]]*secure=/,"");print}')"
    showing="$(printf '%s\n' "$dump" | awk '/^[[:space:]]*showing=(true|false)$/ {sub(/^[[:space:]]*showing=/,"");print}')"
    [[ "$secure" == false && "$showing" == false ]]
}
identity && offline && keyguard_clear || exit 1
before="$(wakefulness)"
[[ "$before" == Awake ]]
printf '%s\n' "$before" > "$OUT/wakefulness-before.txt"
before_mode="$(shell settings get secure navigation_mode)"
[[ "$before_mode" =~ ^[012]$ ]]
shell cmd overlay list --user 0 android > "$OUT/overlays-before.txt"
mapfile -t old_nav < <(awk '/^\[x\] com\.android\.internal\.systemui\.navbar\.(gestural[^ ]*|twobutton|threebutton)$/ {print $2}' "$OUT/overlays-before.txt")
[[ "${#old_nav[@]}" == 1 ]]
old_nav="${old_nav[0]}"
target=com.android.internal.systemui.navbar.gestural
grep -Fx "[x] $target" "$OUT/overlays-before.txt" || grep -Fx "[ ] $target" "$OUT/overlays-before.txt"
scales=(window_animation_scale transition_animation_scale animator_duration_scale)
declare -A old_scales
for key in "${scales[@]}"; do
    old_scales[$key]="$(shell settings get global "$key")"
    [[ "${old_scales[$key]}" == null || "${old_scales[$key]}" =~ ^[0-9]+([.][0-9]+)?$ ]]
    printf '%s=%s\n' "$key" "${old_scales[$key]}"
done > "$OUT/scales-before.txt"
GUEST=files/visual-device-instrumentation/predictive-book-source-a10
OWNER=predictive-book-source-a10-owner
token="$(python3 -c 'import secrets; print(secrets.token_hex(24))')"
[[ "$token" =~ ^[a-f0-9]{48}$ ]]
shell run-as "$PKG" test ! -e "$GUEST"
shell run-as "$PKG" test ! -e "$OWNER"
identity && offline && keyguard_clear || exit 1
shell "run-as $PKG sh -c 'umask 077; set -C; printf %s $token > $OWNER'"
owned() { identity && offline && [[ "$(shell run-as "$PKG" cat "$OWNER")" == "$token" ]]; }
restore() {
    local rc=$? failed=0 now='' restored=0 removed=0
    trap - EXIT INT TERM
    set +e
    if owned; then
        shell cmd overlay enable-exclusive --category --user 0 "$old_nav" || failed=1
        for key in "${scales[@]}"; do
            if [[ "${old_scales[$key]}" == null ]]; then
                shell settings delete global "$key" || failed=1
            else
                shell settings put global "$key" "${old_scales[$key]}" || failed=1
            fi
            [[ "$(shell settings get global "$key")" == "${old_scales[$key]}" ]] || failed=1
        done
        for _ in {1..15}; do
            now="$(shell settings get secure navigation_mode)"
            [[ "$now" == "$before_mode" ]] && break
            sleep 1
        done
        [[ "$now" == "$before_mode" ]] || failed=1
        shell cmd overlay list --user 0 android > "$OUT/overlays-restored.txt" || failed=1
        grep -Fx "[x] $old_nav" "$OUT/overlays-restored.txt" || failed=1
        offline && keyguard_clear || failed=1
        wakefulness > "$OUT/wakefulness-restored.txt" || failed=1
        [[ "$(cat "$OUT/wakefulness-restored.txt")" == Awake ]] || failed=1
        if [[ "$failed" == 0 ]] && owned; then
            restored=1
            shell run-as "$PKG" rm "$OWNER" && shell run-as "$PKG" test ! -e "$OWNER" && removed=1
            [[ "$removed" == 1 ]] || failed=1
        else failed=1
        fi
    else failed=1
    fi
    printf 'prior_mode=%s restored_mode=%s prior_overlay=%s restored_ok=%s owner_marker_removed=%s\n' "$before_mode" "$now" "$old_nav" "$restored" "$removed" > "$OUT/config-restoration.txt"
    [[ "$failed" == 0 ]] || exit 1
    exit "$rc"
}
trap restore EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
owned || exit 1
shell cmd overlay enable-exclusive --category --user 0 "$target"
for key in "${scales[@]}"; do shell settings put global "$key" 1; done
for _ in {1..15}; do
    [[ "$(shell settings get secure navigation_mode)" == 2 ]] && break
    sleep 1
done
[[ "$(shell settings get secure navigation_mode)" == 2 ]]
shell cmd overlay list --user 0 android > "$OUT/overlays-gestural.txt"
grep -Fx "[x] $target" "$OUT/overlays-gestural.txt"
for key in "${scales[@]}"; do
    observed="$(shell settings get global "$key")"
    [[ "$observed" =~ ^1(\.0+)?$ ]]
    printf '%s=%s\n' "$key" "$observed"
done > "$OUT/scales-gestural.txt"
offline
owned && keyguard_clear || exit 1
[[ "$(wakefulness)" == Awake ]]
# Never accept stale evidence from an earlier run in the same guest.
timeout 15 "${ADB[@]}" shell run-as "$PKG" test ! -e files/visual-device-instrumentation/predictive-book-source-a10
METHOD=io.legado.app.ui.main.MainChromeInteractiveDeviceTest#actualBookSourceDynamicPredictiveBack
set +e
timeout --kill-after=15 390 "${ADB[@]}" shell -T am instrument -w -r -e class "$METHOD" -e legadoPredictiveBookSourceA10Fixture true "$PKG.test/androidx.test.runner.AndroidJUnitRunner" </dev/null | tr -d '\r' | tee "$OUT/instrumentation-predictive-book-source-a10.txt"
status=("${PIPESTATUS[@]}")
set -e
printf '%s\n' "${status[@]}" > "$OUT/instrumentation-predictive-book-source-a10.txt.exit"
if [[ "${status[0]}" != 0 ]] && owned; then
    timeout 15 "${ADB[@]}" shell am force-stop "$PKG.test" || true
    timeout 15 "${ADB[@]}" shell am force-stop "$PKG" || true
fi
owned || exit 1
mkdir -p "$OUT/predictive-book-source-a10"
files=(metrics.txt a10-parent.png a10-parent-window.pb a10-menu-open.png a10-menu-dismissed.png a10-query-before.png a10-query-before-window.pb a10-query-held.png a10-query-held-window.pb a10-query-cancelled.png a10-query-commit-held.png a10-query-cleared.png a10-root-before.png a10-root-before-window.pb a10-root-reversed.png a10-root-reversed-window.pb a10-root-held.png a10-root-held-window.pb a10-root-cancelled.png a10-root-cancelled-window.pb a10-root-commit-held.png a10-root-commit-held-window.pb a10-root-return.png a10-root-return-window.pb a10-ime-before.png a10-ime-held.png a10-ime-hidden-query-retained.png a10-whitespace-query-cleared.png)
missing=0
for name in "${files[@]}"; do
    if timeout 15 "${ADB[@]}" shell run-as "$PKG" test -f "files/visual-device-instrumentation/predictive-book-source-a10/$name"; then
        timeout 15 "${ADB[@]}" exec-out run-as "$PKG" cat "files/visual-device-instrumentation/predictive-book-source-a10/$name" > "$OUT/predictive-book-source-a10/$name" || missing=1
        [[ -s "$OUT/predictive-book-source-a10/$name" ]] || missing=1
    else missing=1
    fi
done
(
    cd "$OUT/predictive-book-source-a10"
    for name in "${files[@]}"; do [[ ! -s "$name" ]] || sha256sum "$name"; done
) > "$OUT/evidence-sha256.txt"
[[ "${status[0]}" == 0 && "${status[1]}" == 0 && "${status[2]}" == 0 && "$missing" == 0 ]]
offline
# Method inclusion, exact completed test count, no failed/ignored tests: use
# existing strict instrumentation parser in root verifier. Method log alone
# is not proof; separately decode and review held root actual display.

# Exact successful AndroidJUnitRunner receipt and actual WindowManager cross-activity evidence.
grep -Fxq 'OK (1 test)' "$OUT/instrumentation-predictive-book-source-a10.txt"
grep -Fxq 'INSTRUMENTATION_CODE: -1' "$OUT/instrumentation-predictive-book-source-a10.txt"
! grep -Eq 'INSTRUMENTATION_STATUS_CODE: -[1-9]' "$OUT/instrumentation-predictive-book-source-a10.txt"
# Bind the exact observed test method and class to start and completed receipts.
[[ "$(grep -Fxc "INSTRUMENTATION_STATUS: test=${METHOD#*#}" "$OUT/instrumentation-predictive-book-source-a10.txt")" == 2 ]]
[[ "$(grep -Fxc "INSTRUMENTATION_STATUS: class=${METHOD%#*}" "$OUT/instrumentation-predictive-book-source-a10.txt")" == 2 ]]
[[ "$(grep -Fxc 'INSTRUMENTATION_STATUS_CODE: 1' "$OUT/instrumentation-predictive-book-source-a10.txt")" == 1 ]]
[[ "$(grep -Fxc 'INSTRUMENTATION_STATUS_CODE: 0' "$OUT/instrumentation-predictive-book-source-a10.txt")" == 1 ]]
python3 .github/scripts/verify-predictive-book-source-a10-device.py "$OUT/predictive-book-source-a10" "$OUT/instrumentation-predictive-book-source-a10.txt" > "$OUT/wm-book-source-a10-gate.json"

# Exact owned evidence inventory; no recursive or unverified file removal.
owned || exit 1
[[ "$(installed_sha "$PKG")" == "$PREDICTIVE_APP_SHA256" && "$(installed_sha "$PKG.test")" == "$PREDICTIVE_TEST_SHA256" ]]
dir=files/visual-device-instrumentation/predictive-book-source-a10
printf '%s\n' "${files[@]}" | LC_ALL=C sort > "$OUT/expected-guest-inventory.txt"
shell run-as "$PKG" ls -1a "$dir" | grep -vxE '\.\.?$' | LC_ALL=C sort > "$OUT/actual-guest-inventory.txt"
cmp "$OUT/expected-guest-inventory.txt" "$OUT/actual-guest-inventory.txt"
for name in "${files[@]}"; do
    shell run-as "$PKG" rm "$dir/$name"
done
shell run-as "$PKG" rmdir "$dir"
shell run-as "$PKG" test ! -e "$dir"
owned
offline
printf '%s\n' 'exact_owned_evidence_removed=1' 'same_guest_pair_verified=1' 'offline_verified=1' > "$OUT/host-cleanup.txt"
