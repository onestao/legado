#!/usr/bin/env bash
# Candidate host wrapper only. Invoke after exact APK pair identity/install,
# base strict artifacts preserved, on the SAME disposable GitHub runner emulator.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true ]]
[[ "${1:-}" =~ ^emulator-[0-9]+$ ]]
SERIAL="$1"
OUT="${2:?dedicated output directory required}"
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
{
    printf 'source_commit=%s\nsource_tree=%s\nsource_ci_run=%s\napp_artifact_id=%s\ntest_artifact_id=%s\n' "$PREDICTIVE_SOURCE_COMMIT" "$PREDICTIVE_SOURCE_TREE" "$PREDICTIVE_SOURCE_CI_RUN_ID" "$PREDICTIVE_APP_ARTIFACT_ID" "$PREDICTIVE_TEST_ARTIFACT_ID"
    printf 'app_apk_sha256=%s\ntest_apk_sha256=%s\ninstalled_app_sha256=%s\ninstalled_test_sha256=%s\n' "$PREDICTIVE_APP_SHA256" "$PREDICTIVE_TEST_SHA256" "$installed_app" "$installed_test"
    printf 'visual_run_id=%s\nvisual_run_attempt=%s\nserial=%s\nbuild_fingerprint=%s\n' "${GITHUB_RUN_ID:?}" "${GITHUB_RUN_ATTEMPT:?}" "$SERIAL" "$(shell getprop ro.build.fingerprint)"
} > "$OUT/run-identity.txt"
shell pm list instrumentation | grep -F "$PKG.test/androidx.test.runner.AndroidJUnitRunner (target=$PKG)"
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
restore() {
    local rc=$? failed=0 now=''
    trap - EXIT INT TERM
    set +e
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
    offline || failed=1
    printf 'prior_mode=%s restored_mode=%s prior_overlay=%s restored_ok=%s\n' "$before_mode" "$now" "$old_nav" "$((1-failed))" > "$OUT/config-restoration.txt"
    [[ "$failed" == 0 ]] || exit 1
    exit "$rc"
}
trap restore EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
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
# Never accept stale evidence from an earlier run in the same guest.
timeout 15 "${ADB[@]}" shell run-as "$PKG" test ! -e files/visual-device-instrumentation/predictive-reader-rule
METHOD=io.legado.app.ui.book.read.config.ReaderRuleBackDeviceTest#actualReaderRuleRootsModalSearchAndPhysicalBack
set +e
timeout --kill-after=15 345 "${ADB[@]}" shell -T am instrument -w -r -e class "$METHOD" -e reader_rule_back_fixture disposable-emulator-only "$PKG.test/androidx.test.runner.AndroidJUnitRunner" </dev/null | tr -d '\r' | tee "$OUT/instrumentation-predictive-reader-rule.txt"
status=("${PIPESTATUS[@]}")
set -e
printf '%s\n' "${status[@]}" > "$OUT/instrumentation-predictive-reader-rule.txt.exit"
if [[ "${status[0]}" != 0 ]]; then
    timeout 15 "${ADB[@]}" shell am force-stop "$PKG.test" || true
    timeout 15 "${ADB[@]}" shell am force-stop "$PKG" || true
fi
mkdir -p "$OUT/predictive-reader-rule"
files=(paragraph-parent-before.png paragraph-before.png paragraph-before-window.pb paragraph-held.png paragraph-held-window.pb paragraph-reversed.png paragraph-reversed-window.pb paragraph-cancelled.png paragraph-cancelled-window.pb paragraph-commit-held.png paragraph-commit-held-window.pb paragraph-return.png paragraph-return-window.pb highlight-parent-before.png highlight-before.png highlight-before-window.pb highlight-held.png highlight-held-window.pb highlight-reversed.png highlight-reversed-window.pb highlight-cancelled.png highlight-cancelled-window.pb highlight-commit-held.png highlight-commit-held-window.pb highlight-return.png highlight-return-window.pb metrics.txt)
missing=0
for name in "${files[@]}"; do
    if timeout 15 "${ADB[@]}" shell run-as "$PKG" test -f "files/visual-device-instrumentation/predictive-reader-rule/$name"; then
        timeout 15 "${ADB[@]}" exec-out run-as "$PKG" cat "files/visual-device-instrumentation/predictive-reader-rule/$name" > "$OUT/predictive-reader-rule/$name" || missing=1
        [[ -s "$OUT/predictive-reader-rule/$name" ]] || missing=1
    else missing=1
    fi
done
(
    cd "$OUT/predictive-reader-rule"
    for name in "${files[@]}"; do [[ ! -s "$name" ]] || sha256sum "$name"; done
) > "$OUT/evidence-sha256.txt"
[[ "${status[0]}" == 0 && "${status[1]}" == 0 && "${status[2]}" == 0 && "$missing" == 0 ]]
# Reject unexpected guest output rather than ignoring files not copied.
shell run-as "$PKG" ls -1 files/visual-device-instrumentation/predictive-reader-rule | LC_ALL=C sort > "$OUT/guest-evidence-files.txt"
printf '%s\n' "${files[@]}" | LC_ALL=C sort > "$OUT/expected-evidence-files.txt"
cmp "$OUT/guest-evidence-files.txt" "$OUT/expected-evidence-files.txt"
offline
# Method inclusion, exact completed test count, no failed/ignored tests: use
# existing strict instrumentation parser in root verifier. Method log alone
# is not proof; separately decode and review held root actual display.

# Exact ordered AndroidJUnitRunner receipt and independent WindowManager/PNG gate.
python3 .github/scripts/verify-reader-rule-predictive-device.py "$OUT/predictive-reader-rule" "$OUT/instrumentation-predictive-reader-rule.txt" > "$OUT/wm-reader-rule-gate.json"
