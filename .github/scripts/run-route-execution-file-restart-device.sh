#!/usr/bin/env bash
# Dedicated V3 synthetic FILE/Room/process-restart fixture only. No main DB,
# user role, actual provider/credential/charge, UI, or network outside loopback.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${1:-}" =~ ^emulator-[0-9]+$ ]]
SERIAL="$1"; OUT="${2:?dedicated output directory required}"
umask 077
[[ ! -e "$OUT" && ! -L "$OUT" ]]
DIAGNOSTIC="$OUT.preflight.txt"
[[ ! -e "$DIAGNOSTIC" && ! -L "$DIAGNOSTIC" ]]
phase=FIXTURE_DIRECTORY
preflight_failure() {
    local rc=$?
    trap - EXIT
    printf 'status=FAILED\nphase=%s\nexit=%s\n' "$phase" "$rc" > "$DIAGNOSTIC" || true
    exit "$rc"
}
trap preflight_failure EXIT
mkdir "$OUT"
PKG=io.legado.app.tts.test
OWNER=route-execution-fixture-owner
DB=databases/legado_route_execution.db
CACHE=cache/route-execution-fixture-cache
GUEST=files/route-execution-fixture-results
ADB=(adb -s "$SERIAL")
shell() { timeout 15 "${ADB[@]}" shell "$@" | tr -d '\r'; }
single_guest() {
    local rows
    rows="$(timeout 15 adb devices)" || return 1
    [[ "$(printf '%s\n' "$rows"|awk 'NR>1&&NF{print $1,$2}')" == "$SERIAL device" ]] || return 1
    [[ "$(shell getprop ro.kernel.qemu)" == 1 && "$(shell getprop ro.build.version.sdk)" == 36 && "$(shell am get-current-user)" == 0 ]]
}
offline() {
    local r4 r6
    [[ "$(shell settings get global airplane_mode_on)" == 1 ]] || return 1
    r4="$(shell ip -4 route show default)" || return 1
    r6="$(shell ip -6 route show default)" || return 1
    [[ -z "$r4" && -z "$r6" ]]
}
phase=GUEST_IDENTITY
single_guest || exit 1
phase=OFFLINE
offline || exit 1
phase=USER_UNLOCKED
[[ "$(shell am get-started-user-state 0)" == RUNNING_UNLOCKED ]] || exit 1
phase=SOURCE_METADATA
for sha in "${PREDICTIVE_SOURCE_COMMIT:?}" "${PREDICTIVE_SOURCE_TREE:?}"; do [[ "$sha" =~ ^[0-9a-f]{40}$ ]]; done
for sha in "${PREDICTIVE_APP_SHA256:?}" "${PREDICTIVE_TEST_SHA256:?}"; do [[ "$sha" =~ ^[0-9a-f]{64}$ ]]; done
[[ "${PREDICTIVE_SOURCE_CI_RUN_ID:?}" =~ ^[0-9]+$ ]]
[[ "${PREDICTIVE_APP_ARTIFACT_ID:?}" =~ ^[0-9]+$ && "${PREDICTIVE_TEST_ARTIFACT_ID:?}" =~ ^[0-9]+$ ]]
phase=HOST_APP_HASH
[[ "$(sha256sum "${VISUAL_APK:?}"|cut -d' ' -f1)" == "$PREDICTIVE_APP_SHA256" ]]
phase=HOST_TEST_HASH
[[ "$(sha256sum "${VISUAL_TEST_APK:?}"|cut -d' ' -f1)" == "$PREDICTIVE_TEST_SHA256" ]]
installed_sha() {
    local package="$1" paths base
    paths="$(shell pm path "$package")" || return 1
    [[ "$(printf '%s\n' "$paths"|wc -l)" == 1 && "$paths" == package:* ]] || return 1
    base="${paths#package:}"
    [[ "$base" =~ ^/data/app/[A-Za-z0-9_./=+~-]+/base\.apk$ ]] || return 1
    shell sha256sum "$base" | cut -d' ' -f1
}
phase=FINGERPRINT_BOOT
fingerprint="$(shell getprop ro.build.fingerprint)"
boot="$(shell cat /proc/sys/kernel/random/boot_id)"
[[ "$fingerprint" =~ ^[A-Za-z0-9_./:=+-]+$ && "$boot" =~ ^[a-f0-9-]{36}$ ]]
phase=INSTALLED_APP_HASH
app_sha="$(installed_sha "$PKG")"
phase=INSTALLED_TEST_HASH
test_sha="$(installed_sha "$PKG.test")"
phase=INSTALLED_PAIR_COMPARE
[[ "$app_sha" == "$PREDICTIVE_APP_SHA256" && "$test_sha" == "$PREDICTIVE_TEST_SHA256" ]]
identity() {
    single_guest && offline && [[ "$(shell am get-started-user-state 0)" == RUNNING_UNLOCKED ]] &&
    [[ "$(shell getprop ro.build.fingerprint)" == "$fingerprint" && "$(shell cat /proc/sys/kernel/random/boot_id)" == "$boot" ]] &&
    [[ "$(installed_sha "$PKG")" == "$app_sha" && "$(installed_sha "$PKG.test")" == "$test_sha" ]]
}
phase=INITIAL_EXACT_IDENTITY
identity || exit 1
phase=INSTRUMENTATION_REGISTRATION
instrumentation="$(shell pm list instrumentation "$PKG")"
[[ "$instrumentation" == "instrumentation:$PKG.test/androidx.test.runner.AndroidJUnitRunner (target=$PKG)" ]]
# Reject prior data before ever creating the owner. No pm clear or main DB access.
phase=STALE_FIXTURE_ABSENCE
shell "run-as $PKG sh -c 'set -eu; for p in databases cache files; do test ! -L \"\$p\"; done; for p in $OWNER $DB $DB-wal $DB-shm $DB-journal $CACHE $GUEST; do test ! -e \"\$p\"; test ! -L \"\$p\"; done'"
phase=OWNER_TOKEN_GENERATE
token="$(python3 -c 'import secrets;print(secrets.token_hex(24))')"
[[ "$token" =~ ^[a-f0-9]{48}$ ]]
owner_sha="$(printf %s "$token"|sha256sum|cut -d' ' -f1)"
phase=OWNER_PRECREATE_IDENTITY
identity || exit 1
phase=OWNER_ATOMIC_CREATE
shell "run-as $PKG sh -c 'umask 077; set -C; printf %s $token > $OWNER'"
marker_exact() {
    local record hash path
    record="$(shell "run-as $PKG sh -c 'test -f $OWNER && test ! -L $OWNER && test \"\$(wc -c < $OWNER)\" = 48 && sha256sum $OWNER'")" || return 1
    [[ "$record" != *$'\n'* ]] || return 1
    read -r hash path <<< "$record"
    [[ "$hash" == "$owner_sha" && "$path" == "$OWNER" ]]
}
owned() { identity && marker_exact; }
owned_shell() { owned && shell "$@"; }
stop_owned() {
    owned_shell am force-stop "$PKG.test" &&
    owned_shell am force-stop "$PKG" &&
    owned_shell "if pidof $PKG >/dev/null 2>&1 || pidof $PKG.test >/dev/null 2>&1; then exit 1; fi"
}
db_cache_absent() {
    owned_shell "run-as $PKG sh -c 'set -eu; for p in $DB $DB-wal $DB-shm $DB-journal $CACHE; do test ! -e \"\$p\"; test ! -L \"\$p\"; done'"
}
pull_receipt() {
    local name="$1" hash path
    [[ "$name" =~ ^(file-cache|file-failures|restart-prepare|restart-recover|restart-state)\.json$ ]]
    owned || return 1
    owned_shell "run-as $PKG sh -c 'test -f $GUEST/$name && test ! -L $GUEST && test ! -L $GUEST/$name && test \"\$(wc -c < $GUEST/$name)\" -le 16384'" || return 1
    timeout 15 "${ADB[@]}" exec-out run-as "$PKG" cat "$GUEST/$name" > "$OUT/$name" || return 1
    [[ -s "$OUT/$name" ]] || return 1
    read -r hash path <<< "$(owned_shell run-as "$PKG" sha256sum "$GUEST/$name")" || return 1
    [[ "$path" == "$GUEST/$name" && "$hash" == "$(sha256sum "$OUT/$name"|cut -d' ' -f1)" ]]
}
cleanup() {
    local rc=$? failed=0 stopped=0 files_removed=0 marker_removed=0 offline_ok=0
    trap - EXIT INT TERM
    set +e
    if owned && stop_owned; then
        stopped=1
        # Each parent and each actual file must be non-symlink. Only these
        # initially absent fixture files may be removed; unknown children
        # stop cleanup, never recursively delete the application.
        if owned_shell "run-as $PKG sh -c 'set -eu
          for p in databases cache files; do test ! -L \"\$p\"; done
          for p in $DB $DB-wal $DB-shm $DB-journal; do
            test ! -L \"\$p\"; if test -e \"\$p\"; then test -f \"\$p\"; rm \"\$p\"; fi
          done
          for d in $CACHE $GUEST; do
            test ! -L \"\$d\"
            if test -e \"\$d\"; then
              test -d \"\$d\"
              for f in \"\$d\"/* \"\$d\"/.[!.]* \"\$d\"/..?*; do
                if test ! -e \"\$f\" && test ! -L \"\$f\"; then continue; fi
                test ! -L \"\$f\"; test -f \"\$f\"
                n=\"\$(basename \"\$f\")\"
                if test \"\$d\" = $CACHE; then
                  printf \"%s\\n\" \"\$n\" | grep -Eq \"^([0-9a-f]{64}\\.wav|\\.speak-[0-9]+\\.part)$\"
                else
                  printf \"%s\\n\" \"\$n\" | grep -Eq \"^(file-cache|file-failures|restart-prepare|restart-recover|restart-state)\\.json$\"
                fi
              done
              for f in \"\$d\"/* \"\$d\"/.[!.]* \"\$d\"/..?*; do
                if test ! -e \"\$f\" && test ! -L \"\$f\"; then continue; fi
                test ! -L \"\$f\"; test -f \"\$f\"; rm \"\$f\"
              done
              rmdir \"\$d\"
            fi
          done
          for p in $DB $DB-wal $DB-shm $DB-journal $CACHE $GUEST; do test ! -e \"\$p\"; test ! -L \"\$p\"; done'"; then
            files_removed=1
            if owned_shell run-as "$PKG" rm "$OWNER" && identity &&
                shell "run-as $PKG sh -c 'test ! -e $OWNER && test ! -L $OWNER'"; then
                marker_removed=1
            else failed=1; fi
        else failed=1; fi
    else failed=1; fi
    if identity; then offline_ok=1; else failed=1; fi
    printf 'exact_fixture_stopped=%s\nexact_fixture_files_removed=%s\nowner_marker_removed=%s\noffline_identity_verified=%s\n' \
        "$stopped" "$files_removed" "$marker_removed" "$offline_ok" > "$OUT/cleanup.txt"
    if [[ "$rc" != 0 ]]; then exit "$rc"; fi
    [[ "$failed" == 0 ]] || exit 1
    python3 .github/scripts/verify-route-execution-file-restart-device.py "$OUT" > "$OUT/final-gate.json"
    exit $?
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
printf 'status=PASS\nphase=PRETRAP_COMPLETE\nexit=0\n' > "$DIAGNOSTIC"
owned || exit 1
{
    printf 'source_commit=%s\nsource_tree=%s\nsource_ci_run=%s\napp_artifact_id=%s\ntest_artifact_id=%s\n' "$PREDICTIVE_SOURCE_COMMIT" "$PREDICTIVE_SOURCE_TREE" "$PREDICTIVE_SOURCE_CI_RUN_ID" "$PREDICTIVE_APP_ARTIFACT_ID" "$PREDICTIVE_TEST_ARTIFACT_ID"
    printf 'app_apk_sha256=%s\ntest_apk_sha256=%s\ninstalled_app_sha256=%s\ninstalled_test_sha256=%s\n' "$PREDICTIVE_APP_SHA256" "$PREDICTIVE_TEST_SHA256" "$app_sha" "$test_sha"
    printf 'visual_run_id=%s\nvisual_run_attempt=%s\nserial=%s\nbuild_fingerprint=%s\nboot_id=%s\nowner_digest=%s\n' "${GITHUB_RUN_ID:?}" "${GITHUB_RUN_ATTEMPT:?}" "$SERIAL" "$fingerprint" "$boot" "$owner_sha"
} > "$OUT/run-identity.txt"
RUNNER=androidx.test.runner.AndroidJUnitRunner
BASE=io.legado.app.help.readaloud.speech
REPO_CLASS=$BASE.RouteExecutionRepositoryDeviceTest
FILE_CLASS=$BASE.RouteExecutionFileAndRestartDeviceTest
run_methods() {
    local label="$1" classes="$2" status
    [[ "$label" =~ ^(repository|files|prepare|recover)$ ]]
    owned || return 1
    set +e
    timeout --kill-after=15 345 "${ADB[@]}" shell -T am instrument -w -r -e class "$classes" \
        -e route_execution_owner "$token" -e route_execution_fingerprint "$fingerprint" \
        -e route_execution_boot "$boot" "$PKG.test/$RUNNER" </dev/null | tr -d '\r' | tee "$OUT/$label.instrumentation.txt" >/dev/null
    status=("${PIPESTATUS[@]}")
    set -e
    printf '%s\n' "${status[@]}" > "$OUT/$label.instrumentation.txt.exit"
    [[ "${status[0]}" == 0 && "${status[1]}" == 0 && "${status[2]}" == 0 ]]
    python3 .github/scripts/verify-route-execution-file-restart-device.py --runner "$label" "$OUT/$label.instrumentation.txt"
    owned
}
run_methods repository "$REPO_CLASS"
db_cache_absent
owned_shell "run-as $PKG sh -c 'test ! -e $GUEST && test ! -L $GUEST'"
run_methods files "$FILE_CLASS#actualFileCacheHitWritesOneGetAndSettlesOnce,$FILE_CLASS#actualMalformedTruncatedRedirectRetainHoldsAndNeverResend"
db_cache_absent
pull_receipt file-cache.json
pull_receipt file-failures.json
run_methods prepare "$FILE_CLASS#actualPreparePersistedUnknownHoldAndTerminalReceipt"
pull_receipt restart-prepare.json
pull_receipt restart-state.json
owned_shell "run-as $PKG sh -c 'test -f $DB && test ! -L $DB'"
marker_before="$(sha256sum "$OUT/restart-state.json"|cut -d' ' -f1)"
# PREPARE and RECOVER are distinct actual Android process invocations.
# Force-stop only verified exact disposable packages, then verify no PID
# remains and the opaque durable marker/DB survive unchanged in this boot.
stop_owned
owned || exit 1
owned_shell "run-as $PKG sh -c 'test -f $DB && test ! -L $DB && test -f $GUEST/restart-state.json && test ! -L $GUEST/restart-state.json'"
marker_after="$(owned_shell run-as "$PKG" sha256sum "$GUEST/restart-state.json"|cut -d' ' -f1)"
[[ "$marker_before" == "$marker_after" ]]
printf 'forced_stop=1\npid_absent_after_stop=1\nsame_boot=1\nmarker_sha_before=%s\nmarker_sha_after=%s\n' "$marker_before" "$marker_after" > "$OUT/restart-boundary.txt"
run_methods recover "$FILE_CLASS#actualRecoverInNewProcessRetainsHoldAndIdempotentReceipt"
pull_receipt restart-recover.json
db_cache_absent
owned_shell "run-as $PKG sh -c 'test ! -e $GUEST/restart-state.json && test ! -L $GUEST/restart-state.json'"
owned_shell run-as "$PKG" ls -1 "$GUEST" | LC_ALL=C sort > "$OUT/guest-receipts.txt"
printf '%s\n' file-cache.json file-failures.json restart-prepare.json restart-recover.json | LC_ALL=C sort > "$OUT/expected-guest-receipts.txt"
cmp "$OUT/guest-receipts.txt" "$OUT/expected-guest-receipts.txt"
(
    cd "$OUT"
    sha256sum file-cache.json file-failures.json restart-prepare.json restart-state.json restart-recover.json
) > "$OUT/evidence-sha256.txt"
