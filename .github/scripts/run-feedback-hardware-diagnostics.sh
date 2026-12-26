#!/usr/bin/env bash
# Exact-source selected targeted real feedback cases. Never user data; no paid APIs.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${1:-}" =~ ^emulator-[0-9]+$ ]]
SERIAL="$1"
OUT="${2:?dedicated output directory required}"
mkdir -p "$OUT"
PKG=io.legado.app.tts.test
ADB=(adb -s "$SERIAL")
shell() { timeout 15 "${ADB[@]}" shell "$@" | tr -d '\r'; }
[[ "$(shell getprop ro.kernel.qemu)" == 1 && "$(shell getprop ro.build.version.sdk)" == 36 && "$(shell am get-current-user)" == 0 ]]
offline() {
    local airplane r4 r6
    airplane="$(shell settings get global airplane_mode_on)" || return 1
    r4="$(shell ip -4 route show default)" || return 1
    r6="$(shell ip -6 route show default)" || return 1
    [[ "$airplane" == 1 && -z "$r4" && -z "$r6" ]]
}
offline
[[ "$(sha256sum "${VISUAL_APK:?}"|cut -d' ' -f1)" == "${PREDICTIVE_APP_SHA256:?}" ]]
[[ "$(sha256sum "${VISUAL_TEST_APK:?}"|cut -d' ' -f1)" == "${PREDICTIVE_TEST_SHA256:?}" ]]
installed_hash() {
    local paths base
    paths="$(shell pm path "$1")"
    [[ "$(printf '%s\n' "$paths"|wc -l)" == 1 && "$paths" == package:* ]]
    base="${paths#package:}"
    [[ "$base" =~ ^/data/app/[A-Za-z0-9_./=~-]+/base\.apk$ ]]
    shell sha256sum "$base" | cut -d' ' -f1
}
[[ "$(installed_hash "$PKG")" == "$PREDICTIVE_APP_SHA256" && "$(installed_hash "$PKG.test")" == "$PREDICTIVE_TEST_SHA256" ]]
printf 'source=%s\nsource_tree=%s\nsource_run=%s\napp_sha=%s\ntest_sha=%s\nvisual_run=%s\nattempt=%s\n' "${PREDICTIVE_SOURCE_COMMIT:?}" "${PREDICTIVE_SOURCE_TREE:?}" "${PREDICTIVE_SOURCE_CI_RUN_ID:?}" "$PREDICTIVE_APP_SHA256" "$PREDICTIVE_TEST_SHA256" "${GITHUB_RUN_ID:?}" "${GITHUB_RUN_ATTEMPT:?}" > "$OUT/identity.txt"
fresh() {
    offline || return 1
    timeout 15 "${ADB[@]}" shell am force-stop "$PKG.test" || return 1
    timeout 15 "${ADB[@]}" shell am force-stop "$PKG" || return 1
    timeout 30 "${ADB[@]}" shell pm clear "$PKG" | tr -d '\r' | grep -Fx Success || return 1
    "${ADB[@]}" logcat -c
}
overall=0
case_run() {
    local label="$1" method="$2" flag="$3" dir="$4"; shift 4
    local folder="$OUT/$label"; mkdir -p "$folder"
    if ! fresh; then printf 'NOT_RUN: fresh disposable fixture failed\n' > "$folder/result.txt"; overall=1; return; fi
    local -a args=()
    if [[ -n "$flag" ]];then args=(-e "$flag" disposable-emulator-only);fi
    set +e
    timeout --kill-after=15 240 "${ADB[@]}" shell -T am instrument -w -r -e class "$method" "${args[@]}" "$PKG.test/androidx.test.runner.AndroidJUnitRunner" </dev/null | tr -d '\r' | tee "$folder/instrumentation.txt"
    local -a rc=("${PIPESTATUS[@]}")
    set -e
    printf '%s\n' "${rc[@]}" > "$folder/instrumentation.exit"
    timeout 15 "${ADB[@]}" logcat -d -t 1000 > "$folder/logcat.txt" || true
    local missing=0 file
    for file in "$@"; do
        if timeout 15 "${ADB[@]}" shell run-as "$PKG" test -f "files/visual-device-instrumentation/$dir/$file";then
            timeout 15 "${ADB[@]}" exec-out run-as "$PKG" cat "files/visual-device-instrumentation/$dir/$file" > "$folder/$file" || missing=1
            [[ -s "$folder/$file" ]] || missing=1
        else missing=1; fi
    done
    if [[ "${rc[*]}" == "0 0 0" && "$missing" == 0 ]] &&
       grep -Fxq 'OK (1 test)' "$folder/instrumentation.txt" &&
       grep -Fxq 'INSTRUMENTATION_CODE: -1' "$folder/instrumentation.txt" &&
       ! grep -Eq 'INSTRUMENTATION_STATUS_CODE: -[1-9]' "$folder/instrumentation.txt";then
        printf 'METHOD_AND_EVIDENCE_PASS (read metrics for diagnostic scope; no blanket hardware or phone acceptance)\n' > "$folder/result.txt"
    else
        printf 'FAIL_OR_NOT_PROVED case_exit=%s missing=%s\n' "${rc[*]}" "$missing" > "$folder/result.txt"; overall=1
    fi
}
case_run rounded-dock 'io.legado.app.ui.book.read.PlayerRawOpticsDeviceTest#ttsMiuixLightActualRoundedDockAndSheetContinuity' '' player-optics \
    rounded-dock-MIUIX-light-scene-a.png rounded-dock-MIUIX-light-scene-a-idle.png rounded-dock-MIUIX-light-scene-b.png rounded-dock-MIUIX-light-role-open.png rounded-dock-MIUIX-light-role-open-changed.png rounded-dock-MIUIX-light-catalog-open.png rounded-dock-MIUIX-light-catalog-open-changed.png rounded-dock-MIUIX-light-closed.png rounded-dock-MIUIX-light-default-low39-scene-a.png rounded-dock-MIUIX-light-default-low39-scene-a-idle.png rounded-dock-MIUIX-light-default-low39-scene-b.png rounded-dock-MIUIX-light-metrics.txt
case_run reader-menu 'io.legado.app.ui.book.read.ReaderMenuOpticsDeviceDiagnosticTest#actualNativeReaderMenuAndCapsuleMeasuredAdmissionAndPixelCopy' reader_menu_fixture reader-menu \
    actual-text-menu-closed.png actual-text-menu-and-capsule.png actual-text-independent-top-off.png actual-text-both-low.png actual-text-both-off.png unobscured-a.png unobscured-b.png high-a.png high-b.png medium-a.png medium-b.png off-a.png off-b.png metrics.txt admission-log.txt
case_run reader-full-back 'io.legado.app.ui.book.read.NativeReaderPlayerBackDeviceTest#actualNativeExpandedPanelBackRevealCancelCommitAndExternalStopLease' reader_back_fixture reader-player-back \
    full.png progress-60.png progress-100.png progress-reverse-25.png cancelled.png metrics.txt
if fresh; then
    mkdir -p "$OUT/settings-back"
    set +e
    bash .github/scripts/run-settings-predictive-device.sh "$SERIAL" "$OUT/settings-back" > "$OUT/settings-back/wrapper.log" 2>&1
    code=$?
    set -e
    printf '%s\n' "$code" > "$OUT/settings-back/wrapper.exit"
    if [[ "$code" == 0 ]]; then printf 'OS_CROSS_ACTIVITY_METHOD_AND_PROTO_PASS; whole display held review required\n' > "$OUT/settings-back/result.txt"; else printf 'FAIL_OR_NOT_PROVED\n' > "$OUT/settings-back/result.txt"; overall=1; fi
else
    mkdir -p "$OUT/settings-back";printf 'NOT_RUN: fresh disposable fixture failed\n' > "$OUT/settings-back/result.txt";overall=1
fi
if fresh; then
    mkdir -p "$OUT/ordinary-back"
    set +e
    bash .github/scripts/run-ordinary-predictive-device.sh "$SERIAL" "$OUT/ordinary-back" > "$OUT/ordinary-back/wrapper.log" 2>&1
    code=$?
    set -e
    printf '%s\n' "$code" > "$OUT/ordinary-back/wrapper.exit"
    if [[ "$code" == 0 ]]; then printf 'OS_CROSS_ACTIVITY_METHOD_AND_PROTO_PASS; whole display held review required\n' > "$OUT/ordinary-back/result.txt"; else printf 'FAIL_OR_NOT_PROVED\n' > "$OUT/ordinary-back/result.txt"; overall=1; fi
else
    mkdir -p "$OUT/ordinary-back";printf 'NOT_RUN: fresh disposable fixture failed\n' > "$OUT/ordinary-back/result.txt";overall=1
fi
# ChoiceDialog is real composited pixels but synthetic AndroidX dispatcher, not OS input.
# Establish system scale BEFORE the disposable app/test starts and restore it.
choice_scale="$(shell settings get global animator_duration_scale)"
mkdir -p "$OUT/choice-dialog-back"
if [[ "$choice_scale" == null || "$choice_scale" =~ ^[0-9]+([.][0-9]+)?$ ]]; then
    set +e
    (
        set -euo pipefail
        restore_choice_scale() {
            local rc=$? restored=0
            trap - EXIT
            set +e
            if [[ "$choice_scale" == null ]]; then shell settings delete global animator_duration_scale || restored=1
            else shell settings put global animator_duration_scale "$choice_scale" || restored=1; fi
            [[ "$(shell settings get global animator_duration_scale)" == "$choice_scale" ]] || restored=1
            printf 'prior_scale=%s restored_ok=%s\n' "$choice_scale" "$((1-restored))" > "$OUT/choice-dialog-back/scale-restored.txt"
            [[ "$restored" == 0 ]] || exit 1
            exit "$rc"
        }
        trap restore_choice_scale EXIT
        shell settings put global animator_duration_scale 1
        [[ "$(shell settings get global animator_duration_scale)" =~ ^1(\.0+)?$ ]]
        printf 'scale_before_process=1\n' > "$OUT/choice-dialog-back/scale-before-process.txt"
        overall=0
        case_run choice-dialog-back 'io.legado.app.ui.widget.compose.ChoiceDialogPredictiveBackDeviceTest#actualChoiceDialogRevealReverseCancelAndCommitOnRetainedSettings' reader_back_fixture choice-dialog-back \
            retained-settings.png dialog-full.png dialog-progress60.png dialog-progress100.png dialog-reverse25.png dialog-cancelled.png dialog-committed.png metrics.txt
        if [[ "$overall" == 0 ]]; then
            log="$OUT/choice-dialog-back/instrumentation.txt"
            [[ "$(grep -Fxc 'INSTRUMENTATION_STATUS: test=actualChoiceDialogRevealReverseCancelAndCommitOnRetainedSettings' "$log")" == 2 ]]
            [[ "$(grep -Fxc 'INSTRUMENTATION_STATUS: class=io.legado.app.ui.widget.compose.ChoiceDialogPredictiveBackDeviceTest' "$log")" == 2 ]]
            [[ "$(grep -Fxc 'INSTRUMENTATION_STATUS_CODE: 1' "$log")" == 1 ]]
            [[ "$(grep -Fxc 'INSTRUMENTATION_STATUS_CODE: 0' "$log")" == 1 ]]
            grep -Fq 'commitHeldTransform=true' "$OUT/choice-dialog-back/metrics.txt"
        fi
        exit "$overall"
    )
    choice_code=$?
    set -e
    [[ "$choice_code" == 0 ]] || overall=1
else
    printf 'NOT_RUN: invalid animation scale receipt\n' > "$OUT/choice-dialog-back/result.txt"
    overall=1
fi
printf 'feedback_cases_exit=%s; reader admission and actual pixel proof must be adjudicated separately\n' "$overall" > "$OUT/summary.txt"
exit "$overall"
