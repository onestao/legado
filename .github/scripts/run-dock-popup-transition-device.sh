#!/usr/bin/env bash
# Dedicated actual popup transition diagnostic only, NOT optical acceptance.
# Invoke after exact APK pair identity/install on isolated disposable emulator.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true ]]
[[ "${1:-}" =~ ^emulator-[0-9]+$ ]]
SERIAL="$1"
OUT="${2:?dedicated output directory required}"
# Explicit source-pinned V1 only; old two-argument invocation remains exact.
primary_args=()
crash_diagnostic=false
monitor_rc=0
if [[ "$#" == 4 ]]; then
    [[ "$3" == --primary-block-v1 && "$4" == --player-crash-diagnostic ]]
    [[ "${EXACT_TARGET_SCOPE:-}" == dock-popup-transition ]]
    primary_args=(--primary-block-v1)
    crash_diagnostic=true
elif [[ "$#" == 3 ]]; then
    [[ "$3" == --primary-block-v1 ]]
    primary_args=(--primary-block-v1)
else [[ "$#" == 2 ]]; fi
mkdir -p "$OUT"
PKG=io.legado.app.tts.test
ADB=(adb -s "$SERIAL")
shell() { timeout 15 "${ADB[@]}" shell "$@" | tr -d '\r'; }
[[ "$(shell getprop ro.kernel.qemu)" == 1 ]]
[[ "$(shell getprop ro.build.version.sdk)" == 36 ]]
[[ "$(shell am get-current-user)" == 0 ]]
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
installed_app="$(installed_sha "$PKG")"
installed_test="$(installed_sha "$PKG.test")"
[[ "$installed_app" == "$PREDICTIVE_APP_SHA256" && "$installed_test" == "$PREDICTIVE_TEST_SHA256" ]]
if [[ "$crash_diagnostic" == true ]]; then
    crash_boot_id="$(shell cat /proc/sys/kernel/random/boot_id)"
    crash_fingerprint="$(shell getprop ro.build.fingerprint)"
    [[ "$crash_boot_id" =~ ^[a-f0-9-]{36}$ && "$crash_fingerprint" =~ ^[A-Za-z0-9_./:=+-]+$ ]]
    test -f "${RUNNER_TEMP:?}/startup-pair-monitor.sh"
    source "$RUNNER_TEMP/startup-pair-monitor.sh"
fi
same_crash_guest() {
    local listing
    listing="$(timeout 15 adb devices | awk 'NR>1 && NF {print $1" "$2}')" || return 1
    [[ "$listing" == "$SERIAL device" &&
       "$(shell cat /proc/sys/kernel/random/boot_id)" == "$crash_boot_id" &&
       "$(shell getprop ro.build.fingerprint)" == "$crash_fingerprint" &&
       "$(shell getprop ro.kernel.qemu)" == 1 && "$(shell getprop ro.build.version.sdk)" == 36 &&
       "$(shell am get-current-user)" == 0 &&
       "$(installed_sha "$PKG")" == "$PREDICTIVE_APP_SHA256" &&
       "$(installed_sha "$PKG.test")" == "$PREDICTIVE_TEST_SHA256" ]] && offline
}
{
    printf 'source_commit=%s\nsource_tree=%s\nsource_ci_run=%s\napp_artifact_id=%s\ntest_artifact_id=%s\n' "$PREDICTIVE_SOURCE_COMMIT" "$PREDICTIVE_SOURCE_TREE" "$PREDICTIVE_SOURCE_CI_RUN_ID" "$PREDICTIVE_APP_ARTIFACT_ID" "$PREDICTIVE_TEST_ARTIFACT_ID"
    printf 'app_apk_sha256=%s\ntest_apk_sha256=%s\ninstalled_app_sha256=%s\ninstalled_test_sha256=%s\n' "$PREDICTIVE_APP_SHA256" "$PREDICTIVE_TEST_SHA256" "$installed_app" "$installed_test"
    printf 'visual_run_id=%s\nvisual_run_attempt=%s\nserial=%s\nbuild_fingerprint=%s\n' "${GITHUB_RUN_ID:?}" "${GITHUB_RUN_ATTEMPT:?}" "$SERIAL" "$(shell getprop ro.build.fingerprint)"
} > "$OUT/run-identity.txt"
shell pm list instrumentation | grep -F "$PKG.test/androidx.test.runner.AndroidJUnitRunner (target=$PKG)"
# Record exact baseline and whether a size/density override existed.
before_size="$(shell wm size)"
before_density="$(shell wm density)"
parse_display() {
    local kind="$1" value="$2" pattern="$3"
    local physical override
    physical="$(printf '%s\n' "$value"|sed -nE "s/^Physical $kind: ($pattern)$/\1/p")"
    override="$(printf '%s\n' "$value"|sed -nE "s/^Override $kind: ($pattern)$/\1/p")"
    [[ "$physical" =~ ^$pattern$ ]] || return 1
    [[ -z "$override" || "$override" =~ ^$pattern$ ]] || return 1
    if [[ -n "$override" ]]; then
        [[ "$(printf '%s\n' "$value"|wc -l)" == 2 ]] || return 1
    else
        [[ "$(printf '%s\n' "$value"|wc -l)" == 1 ]] || return 1
    fi
    printf '%s\n' "$override"
}
old_size="$(parse_display size "$before_size" '[0-9]+x[0-9]+')"
old_density="$(parse_display density "$before_density" '[0-9]+')"
printf '%s\n' "$before_size" > "$OUT/wm-size-before.txt"
printf '%s\n' "$before_density" > "$OUT/wm-density-before.txt"
restore() {
    local rc=$? failed=0 now_size='' now_density=''
    trap - EXIT INT TERM
    set +e
    if [[ "$crash_diagnostic" == true ]]; then
        # The monitor finalizes exit-info before any fixture force-stop or
        # display restoration, including early aborts during instrumentation.
        if [[ -n "${PLAYER_CRASH_MONITOR_PID:-}" && "${PLAYER_CRASH_MONITOR_FINISHED:-0}" != 1 ]]; then
            player_crash_diag_finish "$rc" || monitor_rc=1
        fi
        if ! same_crash_guest; then
            printf '%s\n' 'display_override_restored=0' > "$OUT/config-restoration.txt"
            if [[ "$rc" == 0 ]]; then exit 1; else exit "$rc"; fi
        fi
    fi
    shell am force-stop "$PKG.test" || failed=1
    shell am force-stop "$PKG" || failed=1
    if [[ -n "$old_size" ]]; then shell wm size "$old_size" || failed=1
    else shell wm size reset || failed=1; fi
    if [[ -n "$old_density" ]]; then shell wm density "$old_density" || failed=1
    else shell wm density reset || failed=1; fi
    now_size="$(shell wm size)" || failed=1
    now_density="$(shell wm density)" || failed=1
    printf '%s\n' "$now_size" > "$OUT/wm-size-restored.txt"
    printf '%s\n' "$now_density" > "$OUT/wm-density-restored.txt"
    [[ "$now_size" == "$before_size" && "$now_density" == "$before_density" ]] || failed=1
    offline || failed=1
    printf 'display_override_restored=%s\n' "$((1-failed))" > "$OUT/config-restoration.txt"
    [[ "$failed" == 0 ]] || exit 1
    if [[ "$crash_diagnostic" == true && "$monitor_rc" != 0 && "$rc" == 0 ]]; then exit 1; fi
    exit "$rc"
}
trap restore EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
shell am force-stop "$PKG.test"
shell am force-stop "$PKG"
shell wm size 1440x3168
shell wm density 560
size_now="$(shell wm size)"
density_now="$(shell wm density)"
size_override="$(parse_display size "$size_now" '[0-9]+x[0-9]+')"
density_override="$(parse_display density "$density_now" '[0-9]+')"
[[ "$size_override" == 1440x3168 || ( -z "$size_override" && "$size_now" == "Physical size: 1440x3168" ) ]]
[[ "$density_override" == 560 || ( -z "$density_override" && "$density_now" == "Physical density: 560" ) ]]
printf '%s\n' "$size_now" > "$OUT/wm-size-target.txt"
printf '%s\n' "$density_now" > "$OUT/wm-density-target.txt"
offline
GUEST=files/visual-device-instrumentation/dock-popup-transition
timeout 15 "${ADB[@]}" shell run-as "$PKG" test ! -e "$GUEST"
METHOD=io.legado.app.ui.book.read.PlayerRawOpticsDeviceTest#ttsMiuixLightActualDockPopupTransitionDiagnostic
if [[ "$crash_diagnostic" == true ]]; then
    same_crash_guest
    player_crash_diag_start "$SERIAL"
fi
set +e
timeout --kill-after=15 345 "${ADB[@]}" shell -T am instrument -w -r -e class "$METHOD" -e dock_transition_fixture disposable-emulator-only "$PKG.test/androidx.test.runner.AndroidJUnitRunner" </dev/null | tr -d '\r' | tee "$OUT/instrumentation-dock-popup-transition.txt"
status=("${PIPESTATUS[@]}")
set -e
printf '%s\n' "${status[@]}" > "$OUT/instrumentation-dock-popup-transition.txt.exit"
if [[ "$crash_diagnostic" == true ]]; then
    # No application stop, restore or other mutation before diagnostic exit
    # records have been captured. Preserve the original test gate regardless.
    player_crash_diag_finish "${status[0]}" || monitor_rc=1
    same_crash_guest
fi
if [[ "${status[0]}" != 0 ]]; then
    timeout 15 "${ADB[@]}" shell am force-stop "$PKG.test" || true
    timeout 15 "${ADB[@]}" shell am force-stop "$PKG" || true
fi
test ! -e "$OUT/dock-popup-transition"
mkdir "$OUT/dock-popup-transition"
files=(sheet-open-before.png sheet-open-early.png sheet-open-settled.png modal-open-before.png modal-open-early.png modal-open-settled.png modal-close-before.png modal-close-early.png modal-close-settled.png sheet-close-before.png sheet-close-early.png sheet-close-settled.png transition.json cleanup.txt)
missing=0
for name in "${files[@]}"; do
    if timeout 15 "${ADB[@]}" shell run-as "$PKG" test -f "$GUEST/$name"; then
        timeout 15 "${ADB[@]}" exec-out run-as "$PKG" cat "$GUEST/$name" > "$OUT/dock-popup-transition/$name" || missing=1
        [[ -s "$OUT/dock-popup-transition/$name" ]] || missing=1
    else missing=1
    fi
done
(
    cd "$OUT/dock-popup-transition"
    for name in "${files[@]}"; do [[ ! -s "$name" ]] || sha256sum "$name"; done
) > "$OUT/evidence-sha256.txt"
[[ "${status[0]}" == 0 && "${status[1]}" == 0 && "${status[2]}" == 0 && "$missing" == 0 ]]
shell run-as "$PKG" ls -1 "$GUEST" | LC_ALL=C sort > "$OUT/guest-evidence-files.txt"
printf '%s\n' "${files[@]}" | LC_ALL=C sort > "$OUT/expected-evidence-files.txt"
cmp "$OUT/guest-evidence-files.txt" "$OUT/expected-evidence-files.txt"
(cd "$OUT/dock-popup-transition" && sha256sum -c ../evidence-sha256.txt)
offline
[[ "$monitor_rc" == 0 ]]
python3 .github/scripts/verify-dock-popup-transition-device.py "$OUT/dock-popup-transition" "$OUT/instrumentation-dock-popup-transition.txt" "${primary_args[@]}" > "$OUT/dock-popup-transition-gate.json"
