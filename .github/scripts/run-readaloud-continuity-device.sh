#!/usr/bin/env bash
# Targeted actual synthetic acoustic / screen-off continuity diagnostic only.
# Invoke after exact APK pair identity/install on an isolated disposable runner emulator.
# No real AI/provider traffic, no Doze forcing, no full optical or Back suites.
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
installed_app="$(installed_sha "$PKG")"
installed_test="$(installed_sha "$PKG.test")"
[[ "$installed_app" == "$PREDICTIVE_APP_SHA256" && "$installed_test" == "$PREDICTIVE_TEST_SHA256" ]]
{
    printf 'source_commit=%s\nsource_tree=%s\nsource_ci_run=%s\napp_artifact_id=%s\ntest_artifact_id=%s\n' "$PREDICTIVE_SOURCE_COMMIT" "$PREDICTIVE_SOURCE_TREE" "$PREDICTIVE_SOURCE_CI_RUN_ID" "$PREDICTIVE_APP_ARTIFACT_ID" "$PREDICTIVE_TEST_ARTIFACT_ID"
    printf 'app_apk_sha256=%s\ntest_apk_sha256=%s\ninstalled_app_sha256=%s\ninstalled_test_sha256=%s\n' "$PREDICTIVE_APP_SHA256" "$PREDICTIVE_TEST_SHA256" "$installed_app" "$installed_test"
    printf 'visual_run_id=%s\nvisual_run_attempt=%s\nserial=%s\nbuild_fingerprint=%s\n' "${GITHUB_RUN_ID:?}" "${GITHUB_RUN_ATTEMPT:?}" "$SERIAL" "$fingerprint"
} > "$OUT/run-identity.txt"
shell pm list instrumentation | grep -F "$PKG.test/androidx.test.runner.AndroidJUnitRunner (target=$PKG)"
# Exact guest identity is checked again before every device action, evidence
# read and restoration. No action when a serial, fingerprint, APK or owner differs.
identity() {
    single_guest && [[ "$(shell getprop ro.build.fingerprint)" == "$fingerprint" ]] &&
        [[ "$(installed_sha "$PKG")" == "$installed_app" && "$(installed_sha "$PKG.test")" == "$installed_test" ]]
}
wakefulness() {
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
identity && offline && keyguard_clear || exit 1
before="$(wakefulness)"
[[ "$before" == Awake ]]
printf '%s\n' "$before" > "$OUT/wakefulness-before.txt"
GUEST=files/visual-device-instrumentation/readaloud-continuity
OWNER=readaloud-continuity-fixture-owner
token="$(python3 -c 'import secrets; print(secrets.token_hex(24))')"
[[ "$token" =~ ^[a-f0-9]{48}$ ]]
shell run-as "$PKG" test ! -e "$GUEST"
shell run-as "$PKG" test ! -e "$OWNER"
identity && offline && keyguard_clear || exit 1
# Atomic noclobber creation; a pre-existing marker is NEVER overwritten.
shell "run-as $PKG sh -c 'umask 077; set -C; printf %s $token > $OWNER'"
owned() {
    identity && [[ "$(shell run-as "$PKG" cat "$OWNER")" == "$token" ]]
}
owned
restore() {
    local rc=$? failed=0 now='' identity_ok=0 offline_ok=0 restored=0 marker_removed=0
    trap - EXIT INT TERM
    set +e
    if owned; then
        identity_ok=1
        # On success the actual fixture already stopped its own service and
        # restored its state. On failure only its still-owned exact pair may
        # be stopped. Revalidate before each independent operation.
        if [[ "$rc" != 0 ]]; then
            owned && shell am force-stop "$PKG.test" || failed=1
            owned && shell am force-stop "$PKG" || failed=1
        fi
        if owned; then
            now="$(wakefulness)" || now=''
            if [[ "$now" != "$before" ]]; then
                owned && shell input keyevent 224 || failed=1
            fi
            for _ in $(seq 1 12); do
                owned || { failed=1; break; }
                now="$(wakefulness)" || now=''
                [[ "$now" == "$before" ]] && keyguard_clear && { restored=1; break; }
                sleep 1
            done
        else failed=1; fi
        owned && offline && { offline_ok=1; } || failed=1
        if owned && [[ "$restored" == 1 && "$offline_ok" == 1 ]]; then
            shell run-as "$PKG" rm "$OWNER" && shell run-as "$PKG" test ! -e "$OWNER" && { marker_removed=1; } || failed=1
        else failed=1; fi
    else failed=1; fi
    [[ "$restored" == 1 && "$marker_removed" == 1 ]] || failed=1
    printf '%s\n' "$now" > "$OUT/wakefulness-restored.txt"
    printf 'fixture_identity_verified=%s\noffline_verified=%s\nordinary_screen_restored=%s\nowner_marker_removed=%s\n' "$identity_ok" "$offline_ok" "$restored" "$marker_removed" > "$OUT/config-restoration.txt"
    # Preserve primary failure status. A restoration failure cannot emit PASS.
    if [[ "$failed" != 0 ]]; then
        [[ "$rc" != 0 ]] && exit "$rc"
        exit 1
    fi
    if [[ "$rc" == 0 ]]; then
        mv "$OUT/readaloud-continuity-diagnostic.pending.json" "$OUT/readaloud-continuity-diagnostic.json" || exit 1
    fi
    exit "$rc"
}
trap restore EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
owned && offline && keyguard_clear || exit 1
METHOD=io.legado.app.model.ReadAloudAcousticContinuityDeviceTest#actualLoopbackReadAloudContinuityDiagnostic
set +e
timeout --kill-after=15 480 "${ADB[@]}" shell -T am instrument -w -r -e class "$METHOD" -e readaloud_continuity_fixture disposable-emulator-only -e readaloud_continuity_owner "$token" "$PKG.test/androidx.test.runner.AndroidJUnitRunner" </dev/null | tr -d '\r' | tee "$OUT/instrumentation-readaloud-continuity.txt"
status=("${PIPESTATUS[@]}")
set -e
printf '%s\n' "${status[@]}" > "$OUT/instrumentation-readaloud-continuity.txt.exit"
if [[ "${status[0]}" != 0 ]]; then
    owned && shell am force-stop "$PKG.test" || true
    owned && shell am force-stop "$PKG" || true
fi
owned
test ! -e "$OUT/readaloud-continuity"
mkdir "$OUT/readaloud-continuity"
files=(continuity.json cleanup.txt)
missing=0
for name in "${files[@]}"; do
    if owned && timeout 15 "${ADB[@]}" shell run-as "$PKG" test -f "$GUEST/$name"; then
        owned && timeout 15 "${ADB[@]}" exec-out run-as "$PKG" cat "$GUEST/$name" > "$OUT/readaloud-continuity/$name" || missing=1
        [[ -s "$OUT/readaloud-continuity/$name" ]] || missing=1
    else missing=1
    fi
done
(
    cd "$OUT/readaloud-continuity"
    for name in "${files[@]}"; do [[ ! -s "$name" ]] || sha256sum "$name"; done
) > "$OUT/evidence-sha256.txt"
for rc in "${status[@]}"; do [[ "$rc" == 0 ]] || exit "$rc"; done
[[ "$missing" == 0 ]]
owned || exit 1
shell run-as "$PKG" ls -1 "$GUEST" | LC_ALL=C sort > "$OUT/guest-evidence-files.txt"
printf '%s\n' "${files[@]}" | LC_ALL=C sort > "$OUT/expected-evidence-files.txt"
cmp "$OUT/guest-evidence-files.txt" "$OUT/expected-evidence-files.txt"
(cd "$OUT/readaloud-continuity" && sha256sum -c ../evidence-sha256.txt)
owned && offline || exit 1
python3 .github/scripts/verify-readaloud-continuity-device.py "$OUT/readaloud-continuity" "$OUT/instrumentation-readaloud-continuity.txt" > "$OUT/readaloud-continuity-diagnostic.pending.json"
