#!/usr/bin/env bash
# Targeted synthetic cold next-role / actual local audio diagnostic only.
# Invoke after exact APK pair identity/install on an isolated disposable runner emulator.
# Only local synthetic role responses; no real provider, forced Doze or optical claim.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${EXACT_TARGET_SCOPE:-}" == role-cold-next ]]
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
    python3 - "$SERIAL" <<'PY_COLD_WAKE'
import os,re,runpy,selectors,subprocess,sys,time
serial=sys.argv[1]
assert re.fullmatch(r'emulator-\d+',serial)
scope=os.environ.get('EXACT_TARGET_SCOPE')
assert os.environ.get('GITHUB_ACTIONS')=='true' and scope=='role-cold-next'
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
PY_COLD_WAKE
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
GUEST=files/visual-device-instrumentation/readaloud-cold-next
OWNER=readaloud-cold-next-fixture-owner
token="$(python3 -c 'import secrets; print(secrets.token_hex(24))')"
[[ "$token" =~ ^[a-f0-9]{48}$ ]]
shell run-as "$PKG" test ! -e "$GUEST"
shell run-as "$PKG" test ! -e "$OWNER"
identity && offline && keyguard_clear || exit 1
# Atomic noclobber creation; a pre-existing marker is NEVER overwritten.
shell "run-as $PKG sh -c 'umask 077; set -C; printf %s $token > $OWNER'"
owned() {
    identity && offline && [[ "$(shell run-as "$PKG" cat "$OWNER")" == "$token" ]]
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
            if shell run-as "$PKG" test -d "$GUEST"; then
                guest_listing="$(shell run-as "$PKG" ls -1a "$GUEST")" || failed=1
                while IFS= read -r guest_file; do
                    case "$guest_file" in .|..|continuity.json|cleanup.txt) ;; *) failed=1;; esac
                done <<< "$guest_listing"
                if [[ "$failed" == 0 ]]; then
                    owned && shell "run-as $PKG sh -c 'test ! -L $GUEST && test ! -L $GUEST/continuity.json && test ! -L $GUEST/cleanup.txt && rm -f $GUEST/continuity.json $GUEST/cleanup.txt && rmdir $GUEST'" || failed=1
                fi
            elif shell run-as "$PKG" test -e "$GUEST"; then failed=1; fi
            if [[ "$failed" == 0 ]]; then owned && shell run-as "$PKG" rm "$OWNER" && shell run-as "$PKG" test ! -e "$OWNER" && { marker_removed=1; } || failed=1; fi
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
        mv "$OUT/readaloud-cold-next-diagnostic.pending.json" "$OUT/readaloud-cold-next-diagnostic.json" || exit 1
    fi
    exit "$rc"
}
trap restore EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
owned && offline && keyguard_clear || exit 1
METHOD=io.legado.app.model.ReadAloudColdNextDeviceTest#actualColdNextRolePrefetchAndNaturalHandoff
set +e
timeout --kill-after=15 480 "${ADB[@]}" shell -T am instrument -w -r -e class "$METHOD" -e readaloud_cold_next_fixture disposable-emulator-only -e readaloud_cold_next_owner "$token" "$PKG.test/androidx.test.runner.AndroidJUnitRunner" </dev/null | tr -d '\r' | tee "$OUT/instrumentation-readaloud-cold-next.txt"
status=("${PIPESTATUS[@]}")
set -e
printf '%s\n' "${status[@]}" > "$OUT/instrumentation-readaloud-cold-next.txt.exit"
if [[ "${status[0]}" != 0 ]]; then
    owned && shell am force-stop "$PKG.test" || true
    owned && shell am force-stop "$PKG" || true
fi
owned
test ! -e "$OUT/readaloud-cold-next"
mkdir "$OUT/readaloud-cold-next"
files=(continuity.json cleanup.txt)
missing=0
for name in "${files[@]}"; do
    cap=1048576; [[ "$name" == cleanup.txt ]] && cap=1024
    if owned && shell "run-as $PKG sh -c 'test ! -L files && test ! -L $GUEST && test -f $GUEST/$name && test ! -L $GUEST/$name && test \"\$(wc -c < $GUEST/$name)\" -le $cap'"; then
        owned && timeout 20 "${ADB[@]}" exec-out run-as "$PKG" cat "$GUEST/$name" | head -c "$((cap+1))" > "$OUT/readaloud-cold-next/$name" || missing=1
        remote="$(shell run-as "$PKG" sha256sum "$GUEST/$name")" || remote=
        local_sha="$(sha256sum "$OUT/readaloud-cold-next/$name" | cut -d' ' -f1)"
        [[ -s "$OUT/readaloud-cold-next/$name" && "$(wc -c < "$OUT/readaloud-cold-next/$name")" -le "$cap" && ( "$remote" == "$local_sha  $GUEST/$name" || "$remote" == "$local_sha $GUEST/$name" ) ]] || missing=1
    else missing=1
    fi
done
(
    cd "$OUT/readaloud-cold-next"
    for name in "${files[@]}"; do [[ ! -s "$name" ]] || sha256sum "$name"; done
) > "$OUT/evidence-sha256.txt"
for rc in "${status[@]}"; do [[ "$rc" == 0 ]] || exit "$rc"; done
[[ "$missing" == 0 ]]
owned || exit 1
shell run-as "$PKG" ls -1 "$GUEST" | LC_ALL=C sort > "$OUT/guest-evidence-files.txt"
printf '%s\n' "${files[@]}" | LC_ALL=C sort > "$OUT/expected-evidence-files.txt"
cmp "$OUT/guest-evidence-files.txt" "$OUT/expected-evidence-files.txt"
(cd "$OUT/readaloud-cold-next" && sha256sum -c ../evidence-sha256.txt)
owned && offline || exit 1
python3 .github/scripts/verify-readaloud-cold-next-device.py "$OUT/readaloud-cold-next" "$OUT/instrumentation-readaloud-cold-next.txt" > "$OUT/readaloud-cold-next-diagnostic.pending.json"
