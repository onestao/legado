#!/usr/bin/env bash
# Targeted actual synthetic nonempty Search/Explore predictive Back only.
# Invoke after exact APK pair identity/install on an isolated disposable runner emulator.
# No real source/provider requests and no full optical or old Back suites.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true ]]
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
    [[ "$(shell getprop ro.kernel.qemu)" == 1 && "$(shell getprop ro.build.version.sdk)" == 36 && "$(shell am get-current-user)" == 0 ]]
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
[[ -n "$fingerprint" && "$fingerprint" =~ ^[A-Za-z0-9_./:=+-]+$ ]]
boot_id="$(shell cat /proc/sys/kernel/random/boot_id)"
[[ "$boot_id" =~ ^[a-f0-9-]{36}$ ]]
installed_app="$(installed_sha "$PKG")"
installed_test="$(installed_sha "$PKG.test")"
[[ "$installed_app" == "$PREDICTIVE_APP_SHA256" && "$installed_test" == "$PREDICTIVE_TEST_SHA256" ]]
{
    printf 'source_commit=%s\nsource_tree=%s\nsource_ci_run=%s\napp_artifact_id=%s\ntest_artifact_id=%s\n' "$PREDICTIVE_SOURCE_COMMIT" "$PREDICTIVE_SOURCE_TREE" "$PREDICTIVE_SOURCE_CI_RUN_ID" "$PREDICTIVE_APP_ARTIFACT_ID" "$PREDICTIVE_TEST_ARTIFACT_ID"
    printf 'app_apk_sha256=%s\ntest_apk_sha256=%s\ninstalled_app_sha256=%s\ninstalled_test_sha256=%s\n' "$PREDICTIVE_APP_SHA256" "$PREDICTIVE_TEST_SHA256" "$installed_app" "$installed_test"
    printf 'visual_run_id=%s\nvisual_run_attempt=%s\nserial=%s\nbuild_fingerprint=%s\nboot_id=%s\n' "${GITHUB_RUN_ID:?}" "${GITHUB_RUN_ATTEMPT:?}" "$SERIAL" "$fingerprint" "$boot_id"
} > "$OUT/run-identity.txt"
shell pm list instrumentation | grep -F "$PKG.test/androidx.test.runner.AndroidJUnitRunner (target=$PKG)"
# Exact guest identity is checked again before every device action, evidence
# read and restoration. No action when a serial, fingerprint, APK or owner differs.
identity() {
    single_guest && [[ "$(shell getprop ro.build.fingerprint)" == "$fingerprint" ]] && [[ "$(shell cat /proc/sys/kernel/random/boot_id)" == "$boot_id" ]] &&
        [[ "$(installed_sha "$PKG")" == "$installed_app" && "$(installed_sha "$PKG.test")" == "$installed_test" ]]
}
wakefulness() {
    if [[ "${A7_TYPED_PREFLIGHT:-0}" == 1 ]]; then
        python3 .github/scripts/a7-api36-preflight.py WAKE_ONLY "$SERIAL" "$RUNNER_TEMP/startup-app-monitor.py"
        return $?
    fi
    local dump
    dump="$(shell dumpsys power)" || return 1
    printf '%s\n' "$dump" | sed -nE 's/^[[:space:]]*mWakefulness=(Awake|Asleep|Dozing|Dreaming)$/\1/p'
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
identity && offline && keyguard_clear && [[ "$(shell am get-started-user-state 0)" == RUNNING_UNLOCKED ]] || exit 1

before_wake="$(wakefulness)"
[[ "$before_wake" == Awake ]]
# Same current source, APK pair, guest boot and visual run, not an earlier
# artifact. Future workflow writes provenance from the authoritative warm
# Main capture in this SAME installed guest, then calls this wrapper.
python3 - "${PREDICTIVE_WARM_MAIN_DIR:?exact current warm Main receipt required}" "$SERIAL" "$fingerprint" "$boot_id" <<'PY_WARM'
import hashlib,json,os,sys
from pathlib import Path
p=Path(sys.argv[1])
ready_path=p/"warm-main-readiness.json"
ready=json.loads(ready_path.read_text())
assert ready["component"]=="io.legado.app.tts.test/io.legado.app.ui.main.MainActivity"
assert ready["actual_visible_navigation"]==["Books","Me"]
for field,name in (("activity_receipt_sha256","warm-main-activities.txt"),
                   ("xml_sha256","warm-main.xml"),("screenshot_sha256","warm-main.png")):
    assert hashlib.sha256((p/name).read_bytes()).hexdigest()==ready[field]
expected={
 "source_commit":os.environ["PREDICTIVE_SOURCE_COMMIT"],"source_tree":os.environ["PREDICTIVE_SOURCE_TREE"],
 "source_ci_run":os.environ["PREDICTIVE_SOURCE_CI_RUN_ID"],"app_artifact_id":os.environ["PREDICTIVE_APP_ARTIFACT_ID"],
 "test_artifact_id":os.environ["PREDICTIVE_TEST_ARTIFACT_ID"],"app_apk_sha256":os.environ["PREDICTIVE_APP_SHA256"],
 "test_apk_sha256":os.environ["PREDICTIVE_TEST_SHA256"],"visual_run_id":os.environ["GITHUB_RUN_ID"],
 "visual_run_attempt":os.environ["GITHUB_RUN_ATTEMPT"],"serial":sys.argv[2],"build_fingerprint":sys.argv[3],
 "boot_id":sys.argv[4],"readiness_sha256":hashlib.sha256(ready_path.read_bytes()).hexdigest()
}
assert json.loads((p/"warm-main-provenance.json").read_text())==expected,"wrong exact current-run prewarm provenance"
PY_WARM
# Reject stale guest evidence and ownership before any settings mutation.
GUEST=files/visual-device-instrumentation/predictive-search-explore
OWNER=search-explore-back-fixture-owner
token="$(python3 -c 'import secrets; print(secrets.token_hex(24))')"
[[ "$token" =~ ^[a-f0-9]{48}$ ]]
owner_sha="$(printf %s "$token" | sha256sum | cut -d' ' -f1)"
[[ "$owner_sha" =~ ^[a-f0-9]{64}$ ]]
identity && offline && keyguard_clear && [[ "$(shell am get-started-user-state 0)" == RUNNING_UNLOCKED ]] || exit 1
shell run-as "$PKG" test ! -e "$GUEST"
shell run-as "$PKG" test ! -e "$OWNER"
shell run-as "$PKG" test ! -L "$OWNER"
identity && offline && keyguard_clear && [[ "$(shell am get-started-user-state 0)" == RUNNING_UNLOCKED ]] || exit 1
shell "run-as $PKG sh -c 'umask 077; set -C; printf %s $token > $OWNER'"
marker_exact() {
    local receipt hash path
    receipt="$(shell "run-as $PKG sh -c 'test -f $OWNER && test ! -L $OWNER && sha256sum $OWNER'")" || return 1
    [[ "$receipt" != *$'\n'* ]] || return 1
    read -r hash path <<< "$receipt"
    [[ "$hash" == "$owner_sha" && "$path" == "$OWNER" ]]
}
owned() { identity && marker_exact; }
safe_owned() { owned && offline && keyguard_clear && [[ "$(shell am get-started-user-state 0)" == RUNNING_UNLOCKED && "$(wakefulness)" == "$before_wake" ]] && marker_exact; }
owned_shell() { safe_owned && shell "$@"; }
config_touched=0
instrument_started=0
stopped=0
before_mode=''
old_nav=''
old_ime=''
scales=(window_animation_scale transition_animation_scale animator_duration_scale)
declare -A old_scales
stop_owned_fixture() {
    safe_owned && shell am force-stop "$PKG.test" &&
    safe_owned && shell am force-stop "$PKG" && { stopped=1; }
}
restore() {
    local rc=$? failed=0 identity_ok=0 offline_ok=0 restored=0 marker_removed=0 now='' ime_now=''
    trap - EXIT INT TERM
    set +e
    if safe_owned; then
        identity_ok=1
        if [[ "$rc" != 0 && "$stopped" == 0 && "$instrument_started" == 1 ]]; then
            stop_owned_fixture || failed=1
        fi
        if [[ "$config_touched" == 1 ]]; then
            owned_shell cmd overlay enable-exclusive --category --user 0 "$old_nav" || failed=1
            for key in "${scales[@]}"; do
                if [[ "${old_scales[$key]}" == null ]]; then
                    owned_shell settings delete global "$key" || failed=1
                else
                    owned_shell settings put global "$key" "${old_scales[$key]}" || failed=1
                fi
                [[ "$(owned_shell settings get global "$key")" == "${old_scales[$key]}" ]] || failed=1
            done
            if [[ "$old_ime" == null ]]; then
                owned_shell settings delete secure show_ime_with_hard_keyboard || failed=1
            else
                owned_shell settings put secure show_ime_with_hard_keyboard "$old_ime" || failed=1
            fi
            ime_now="$(owned_shell settings get secure show_ime_with_hard_keyboard)" || failed=1
            [[ "$ime_now" == "$old_ime" ]] || failed=1
            for _ in {1..15}; do
                now="$(owned_shell settings get secure navigation_mode)" || { failed=1;break; }
                [[ "$now" == "$before_mode" ]] && break
                sleep 1
            done
            [[ "$now" == "$before_mode" ]] || failed=1
            owned_shell cmd overlay list --user 0 android > "$OUT/overlays-restored.txt" || failed=1
            grep -Fx "[x] $old_nav" "$OUT/overlays-restored.txt" || failed=1
        fi
        [[ "$failed" == 0 ]] && { restored=1; }
        safe_owned && { offline_ok=1; } || failed=1
        if [[ "$restored" == 1 && "$offline_ok" == 1 ]] && safe_owned; then
            # Exact marker still owned immediately before removal. Afterwards
            # only absence is read, with full guest identity checked.
            shell "run-as $PKG sh -c 'test -f $OWNER && test ! -L $OWNER && test \"\$(sha256sum $OWNER | cut -d \" \" -f1)\" = $owner_sha && rm $OWNER'" && identity &&
                shell run-as "$PKG" test ! -e "$OWNER" && { marker_removed=1; } || failed=1
        else failed=1; fi
    else failed=1; fi
    [[ "$restored" == 1 && "$marker_removed" == 1 ]] || failed=1
    printf 'fixture_identity_verified=%s\noffline_verified=%s\nconfig_restored=%s\nowner_marker_removed=%s\nprior_mode=%s restored_mode=%s\nprior_ime=%s restored_ime=%s\n' "$identity_ok" "$offline_ok" "$restored" "$marker_removed" "$before_mode" "$now" "$old_ime" "$ime_now" > "$OUT/config-restoration.txt"
    if [[ "$failed" != 0 ]]; then
        [[ "$rc" != 0 ]] && exit "$rc"
        exit 1
    fi
    if [[ "$rc" == 0 ]]; then
        mv "$OUT/wm-search-explore-gate.pending.json" "$OUT/wm-search-explore-gate.json" || exit 1
    fi
    exit "$rc"
}
trap restore EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
safe_owned || exit 1
before_mode="$(owned_shell settings get secure navigation_mode)"
[[ "$before_mode" =~ ^[012]$ ]]
old_ime="$(owned_shell settings get secure show_ime_with_hard_keyboard)"
[[ "$old_ime" == null || "$old_ime" =~ ^[01]$ ]]
printf '%s\n' "$old_ime" > "$OUT/ime-before.txt"
owned_shell cmd overlay list --user 0 android > "$OUT/overlays-before.txt"
mapfile -t old_navs < <(awk '/^\[x\] com\.android\.internal\.systemui\.navbar\.(gestural[^ ]*|twobutton|threebutton)$/ {print $2}' "$OUT/overlays-before.txt")
[[ "${#old_navs[@]}" == 1 ]]
old_nav="${old_navs[0]}"
target=com.android.internal.systemui.navbar.gestural
grep -Fx "[x] $target" "$OUT/overlays-before.txt" || grep -Fx "[ ] $target" "$OUT/overlays-before.txt"
for key in "${scales[@]}"; do
    old_scales[$key]="$(owned_shell settings get global "$key")"
    [[ "${old_scales[$key]}" == null || "${old_scales[$key]}" =~ ^[0-9]+([.][0-9]+)?$ ]]
    printf '%s=%s\n' "$key" "${old_scales[$key]}"
done > "$OUT/scales-before.txt"
# All previous settings have been captured; any partial change is restored.
config_touched=1
owned_shell cmd overlay enable-exclusive --category --user 0 "$target"
for key in "${scales[@]}"; do owned_shell settings put global "$key" 1; done
for _ in {1..15}; do
    observed_mode="$(owned_shell settings get secure navigation_mode)"
    [[ "$observed_mode" == 2 ]] && break
    sleep 1
done
[[ "$observed_mode" == 2 ]]
owned_shell cmd overlay list --user 0 android > "$OUT/overlays-gestural.txt"
grep -Fx "[x] $target" "$OUT/overlays-gestural.txt"
for key in "${scales[@]}"; do
    observed="$(owned_shell settings get global "$key")"
    [[ "$observed" =~ ^1(\.0+)?$ ]]
    printf '%s=%s\n' "$key" "$observed"
done > "$OUT/scales-gestural.txt"
safe_owned
owned_shell run-as "$PKG" test ! -e "$GUEST"
METHOD=io.legado.app.ui.book.search.SearchExploreBackDeviceTest#actualSearchExploreLoadingAndPhysicalBack
safe_owned || exit 1
instrument_started=1
set +e
timeout --kill-after=15 345 "${ADB[@]}" shell -T am instrument -w -r -e class "$METHOD" -e search_explore_back_fixture disposable-emulator-only -e search_explore_back_owner "$token" -e search_explore_back_fingerprint "$fingerprint" "$PKG.test/androidx.test.runner.AndroidJUnitRunner" </dev/null | tr -d '\r' | tee "$OUT/instrumentation-predictive-search-explore.txt"
status=("${PIPESTATUS[@]}")
set -e
printf '%s\n' "${status[@]}" > "$OUT/instrumentation-predictive-search-explore.txt.exit"
if [[ "${status[0]}" != 0 ]]; then
    stop_owned_fixture || true
fi
mkdir -p "$OUT/predictive-search-explore"
files=(search-parent-before.png search-before.png search-before-window.pb search-held.png search-held-window.pb search-reversed.png search-reversed-window.pb search-cancelled.png search-cancelled-window.pb search-commit-held.png search-commit-held-window.pb search-return.png search-return-window.pb explore-parent-before.png explore-before.png explore-before-window.pb explore-held.png explore-held-window.pb explore-reversed.png explore-reversed-window.pb explore-cancelled.png explore-cancelled-window.pb explore-commit-held.png explore-commit-held-window.pb explore-return.png explore-return-window.pb metrics.txt)
missing=0
for name in "${files[@]}"; do
    if owned_shell run-as "$PKG" test -f "$GUEST/$name"; then
        safe_owned && timeout 15 "${ADB[@]}" exec-out run-as "$PKG" cat "$GUEST/$name" > "$OUT/predictive-search-explore/$name" || missing=1
        [[ -s "$OUT/predictive-search-explore/$name" ]] || missing=1
    else missing=1
    fi
done
(
    cd "$OUT/predictive-search-explore"
    for name in "${files[@]}"; do [[ ! -s "$name" ]] || sha256sum "$name"; done
) > "$OUT/evidence-sha256.txt"
for rc in "${status[@]}"; do [[ "$rc" == 0 ]] || exit "$rc"; done
[[ "$missing" == 0 ]]
# Reject unexpected guest output rather than ignoring files not copied.
owned_shell run-as "$PKG" ls -1 "$GUEST" | LC_ALL=C sort > "$OUT/guest-evidence-files.txt"
printf '%s\n' "${files[@]}" | LC_ALL=C sort > "$OUT/expected-evidence-files.txt"
cmp "$OUT/guest-evidence-files.txt" "$OUT/expected-evidence-files.txt"
(cd "$OUT/predictive-search-explore" && sha256sum -c ../evidence-sha256.txt)
safe_owned
# Method inclusion, exact completed test count, no failed/ignored tests: use
# existing strict instrumentation parser in root verifier. Method log alone
# is not proof; separately decode and review held root actual display.

# Exact ordered AndroidJUnitRunner receipt and independent WindowManager/PNG gate.
python3 .github/scripts/verify-search-explore-predictive-device.py "$OUT/predictive-search-explore" "$OUT/instrumentation-predictive-search-explore.txt" > "$OUT/wm-search-explore-gate.pending.json"
