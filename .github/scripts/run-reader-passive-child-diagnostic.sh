#!/usr/bin/env bash
# Synthetic reader popup performance diagnostic actual device scope only. The unified workflow has
# already admitted/verified and installed this exact signed app/test pair.
# Never launch this wrapper on a real phone, account or online guest.
set -euo pipefail
[[ "$#" == 2 && -z "${PYTHONOPTIMIZE:-}" ]]
[[ "${GITHUB_ACTIONS:-}" == true ]]
SCOPE="${EXACT_TARGET_SCOPE:?exact lane required}"
[[ "$SCOPE" == reader-menu-performance ]]
MODE="${R8_PASSIVE_CHILD_DIAGNOSTIC_MODE:?explicit R8 diagnostic mode required}"
[[ "$MODE" == control-v1 || "$MODE" == prepared-v1 ]]
METHOD='io.legado.app.ui.book.read.ReaderMenuOpeningDeviceTest#actualNormalReaderPopupPassiveChildDiagnosticTwoOpenings'
EXPECTED=10
EVIDENCE=reader-menu-performance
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
    [[ "$(shell getprop ro.kernel.qemu)" == 1 &&
       "$(shell getprop ro.build.version.sdk)" == 36 &&
       "$(shell am get-current-user)" == 0 &&
       "$(shell am get-started-user-state 0)" == RUNNING_UNLOCKED ]]
}
offline() {
    local r4 r6
    [[ "$(shell settings get global airplane_mode_on)" == 1 ]] || return 1
    r4="$(shell ip -4 route show default)" || return 1
    r6="$(shell ip -6 route show default)" || return 1
    [[ -z "$r4" && -z "$r6" ]]
}
single_guest && offline || exit 1
for sha in "${PREDICTIVE_SOURCE_COMMIT:?}" "${PREDICTIVE_SOURCE_TREE:?}"; do [[ "$sha" =~ ^[a-f0-9]{40}$ ]]; done
for sha in "${PREDICTIVE_APP_SHA256:?}" "${PREDICTIVE_TEST_SHA256:?}"; do [[ "$sha" =~ ^[a-f0-9]{64}$ ]]; done
for id in "${PREDICTIVE_SOURCE_CI_RUN_ID:?}" "${PREDICTIVE_APP_ARTIFACT_ID:?}" "${PREDICTIVE_TEST_ARTIFACT_ID:?}" "${GITHUB_RUN_ID:?}"; do [[ "$id" =~ ^[0-9]+$ ]]; done
[[ "${GITHUB_RUN_ATTEMPT:?}" == 1 ]]
[[ "$(sha256sum "${VISUAL_APK:?}"|cut -d' ' -f1)" == "$PREDICTIVE_APP_SHA256" ]]
[[ "$(sha256sum "${VISUAL_TEST_APK:?}"|cut -d' ' -f1)" == "$PREDICTIVE_TEST_SHA256" ]]
installed_sha() {
    local pkg="$1" paths base
    paths="$(shell pm path "$pkg")" || return 1
    [[ "$(printf '%s\n' "$paths"|wc -l)" == 1 && "$paths" == package:* ]] || return 1
    base="${paths#package:}"
    [[ "$base" =~ ^/data/app/[A-Za-z0-9_./=+~-]+/base\.apk$ ]] || return 1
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
    printf 'diagnostic_mode=%s\nmasked_effect=OFF\n' "$MODE"
    printf 'visual_run_id=%s\nvisual_run_attempt=%s\nserial=%s\nbuild_fingerprint=%s\nboot_id=%s\n' "$GITHUB_RUN_ID" "$GITHUB_RUN_ATTEMPT" "$SERIAL" "$fingerprint" "$boot"
} > "$OUT/run-identity.txt"
shell pm list instrumentation | grep -Fx "instrumentation:$PKG.test/androidx.test.runner.AndroidJUnitRunner (target=$PKG)"
# Verify the same disposable guest/pair around owned evidence and cleanup
# batches. No settings mutation or screen-unlock operation in this wrapper.
identity() {
    single_guest && [[ "$(shell getprop ro.build.fingerprint)" == "$fingerprint" &&
        "$(shell cat /proc/sys/kernel/random/boot_id)" == "$boot" ]] &&
        [[ "$(installed_sha "$PKG")" == "$installed_app" && "$(installed_sha "$PKG.test")" == "$installed_test" ]]
}
wakefulness() {
    python3 - "$SERIAL" <<'PY_OUTER_WAKE'
import os,re,runpy,selectors,subprocess,sys,time
serial=sys.argv[1]
assert re.fullmatch(r'emulator-\d+',serial)
assert os.environ.get('GITHUB_ACTIONS')=='true' and os.environ.get('EXACT_TARGET_SCOPE')=='reader-menu-performance'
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
PY_OUTER_WAKE
}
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
PARENT=files/visual-device-instrumentation
GUEST=$PARENT/$EVIDENCE
OWNER=reader-menu-performance-owner
token="$(python3 -c 'import secrets; print(secrets.token_hex(24))')"
[[ "$token" =~ ^[a-f0-9]{48}$ ]]
shell run-as "$PKG" test ! -e "$GUEST"
shell run-as "$PKG" test ! -L "$PARENT"
shell run-as "$PKG" test ! -L "$GUEST"
shell run-as "$PKG" test ! -e "$OWNER"
shell run-as "$PKG" test ! -L "$OWNER"
identity && offline && keyguard_clear || exit 1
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
shell "run-as $PKG sh -c 'umask 077; set -C; printf %s $token > $OWNER'"
owned() { identity && offline && shell run-as "$PKG" test -f "$OWNER" &&
    shell run-as "$PKG" test ! -L "$OWNER" && [[ "$(shell run-as "$PKG" stat -c %s "$OWNER")" == 48 && "$(shell run-as "$PKG" cat "$OWNER")" == "$token" ]]; }
display_restored=0
evidence_removed=0
cleanup() {
    local rc=$? failed=0 removed=0 same=0 off=0
    trap - EXIT INT TERM
    set +e
    # Never remove anything from an unidentified or online replacement guest.
    if owned; then
        same=1
        off=1
        keyguard_clear || failed=1
        wakefulness > "$OUT/wakefulness-after.txt" || failed=1
        [[ "$(cat "$OUT/wakefulness-after.txt")" == Awake ]] || failed=1
        if owned && keyguard_clear; then
            # Restore only the exact pre-existing size/density on the same offline guest.
            if [[ -n "$old_size" ]]; then shell wm size "$old_size" || failed=1
            else shell wm size reset || failed=1; fi
            if [[ -n "$old_density" ]]; then shell wm density "$old_density" || failed=1
            else shell wm density reset || failed=1; fi
            now_size="$(shell wm size)" || failed=1
            now_density="$(shell wm density)" || failed=1
            printf '%s\n' "$now_size" > "$OUT/wm-size-restored.txt"
            printf '%s\n' "$now_density" > "$OUT/wm-density-restored.txt"
            [[ "$now_size" == "$before_size" && "$now_density" == "$before_density" ]] && display_restored=1 || failed=1
            if owned; then shell run-as "$PKG" rm "$OWNER" && shell run-as "$PKG" test ! -e "$OWNER" && removed=1; else failed=1; fi
            [[ "$removed" == 1 ]] || failed=1
        else failed=1
        fi
    else failed=1
    fi
    printf 'display_override_restored=%s\n' "$display_restored" > "$OUT/config-restoration.txt"
    printf 'exact_owned_evidence_removed=%s\nsame_guest_pair_verified=%s\noffline_verified=%s\nowner_marker_removed=%s\n' "$evidence_removed" "$same" "$off" "$removed" > "$OUT/host-cleanup.txt"
    # On a failed test, partial exact known evidence remains in the guest
    # (and is copied below if owned), and cannot satisfy a PASS cleanup.
    [[ "$failed" == 0 && "$evidence_removed" == 1 ]] || exit 1
    exit "$rc"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
owned && keyguard_clear || exit 1
[[ "$(wakefulness)" == Awake ]]
shell run-as "$PKG" test ! -e "$GUEST"
shell run-as "$PKG" test ! -L "$PARENT"
shell run-as "$PKG" test ! -L "$GUEST"
owned && keyguard_clear || exit 1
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
owned && keyguard_clear || exit 1

set +e
timeout --kill-after=15 480 "${ADB[@]}" shell -T am instrument -w -r \
    -e class "$METHOD" -e reader_opening_fixture disposable-emulator-only -e reader_performance_owner "$token" -e reader_performance_passive_child "$MODE" \
    "$PKG.test/androidx.test.runner.AndroidJUnitRunner" </dev/null | tr -d '\r' | tee "$OUT/instrumentation-$SCOPE.txt"
status=("${PIPESTATUS[@]}")
set -e
[[ "${#status[@]}" == 3 ]]
printf '%s\n' "${status[@]}" > "$OUT/instrumentation-$SCOPE.txt.exit"
if [[ "${status[0]}" != 0 ]] && owned; then
    # Only timed-out/failed runner on the exact fixture packages; no broad
    # process or unrelated device operation.
    timeout 15 "${ADB[@]}" shell am force-stop "$PKG.test" || true
    timeout 15 "${ADB[@]}" shell am force-stop "$PKG" || true
fi
owned || exit 1
mkdir "$OUT/$EVIDENCE"
files=(open1-closed.png open1-first.png open1-settled.png open2-closed.png open2-first.png open2-settled.png opening.json performance.json passive-child-diagnostic.json cleanup.txt)
[[ "${#files[@]}" == "$EXPECTED" ]]
printf '%s\n' "${files[@]}" | LC_ALL=C sort > "$OUT/expected-guest-inventory.txt"
missing=0
shell run-as "$PKG" test ! -L "$PARENT"
shell run-as "$PKG" test ! -L "$GUEST" || exit 1
if shell run-as "$PKG" test -d "$GUEST" && shell run-as "$PKG" test ! -L "$PARENT"
shell run-as "$PKG" test ! -L "$GUEST"; then
    shell run-as "$PKG" ls -1a "$GUEST" | grep -vxE '\.\.?$' | LC_ALL=C sort > "$OUT/actual-guest-inventory.txt" || missing=1
else
    : > "$OUT/actual-guest-inventory.txt"
    missing=1
fi
# Pull only fixed known fixture evidence, never an unexpected file or a
# broader app hierarchy/log/archive capture. Keep partial files on failure.
for name in "${files[@]}"; do
    if timeout 15 "${ADB[@]}" shell run-as "$PKG" test -f "$GUEST/$name" &&
       timeout 15 "${ADB[@]}" shell run-as "$PKG" test ! -L "$GUEST/$name"; then
        size="$(shell run-as "$PKG" stat -c %s "$GUEST/$name")" || { missing=1; continue; }
        limit=25165824
        case "$name" in
            cleanup.txt) limit=4096 ;;
            opening.json|performance.json|passive-child-diagnostic.json) limit=2097152 ;;
            *.png) limit=25165824 ;;
            *) exit 1 ;;
        esac
        if [[ "$size" =~ ^[0-9]+$ && "${#size}" -le 8 ]] && (( size > 0 && size <= limit )); then
            timeout 15 "${ADB[@]}" exec-out run-as "$PKG" cat "$GUEST/$name" > "$OUT/$EVIDENCE/$name" || missing=1
            [[ "$(stat -c %s "$OUT/$EVIDENCE/$name")" == "$size" ]] || missing=1
        else
            printf 'invalid bounded fixture evidence size: %s\n' "$name" >&2
            missing=1
        fi
    else missing=1
    fi
done
(
    cd "$OUT/$EVIDENCE"
    for name in "${files[@]}"; do [[ ! -s "$name" ]] || sha256sum "$name"; done
) > "$OUT/evidence-sha256.txt"
owned || exit 1
# Collect the distinct typed diagnostic even on a completed late-gate
# failure; never change original runner exit or permit cleanup as a pass.
[[ "${status[1]}" == 0 && "${status[2]}" == 0 && "$missing" == 0 ]]
cmp "$OUT/expected-guest-inventory.txt" "$OUT/actual-guest-inventory.txt"
set +e
python3 .github/scripts/verify-reader-passive-child-diagnostic.py "$OUT/$EVIDENCE" "$OUT/instrumentation-$SCOPE.txt" "$MODE" > "$OUT/$SCOPE-r8-diagnostic.json"
diagnostic_rc=$?
set -e
[[ "${status[0]}" == 0 && "$diagnostic_rc" == 0 ]]
[[ "$(wc -l < "$OUT/evidence-sha256.txt")" == "$EXPECTED" ]]
(cd "$OUT/$EVIDENCE" && sha256sum -c ../evidence-sha256.txt)
# Exact owned guest inventory deletion on PASS only, no recursive removal.
owned || exit 1
shell run-as "$PKG" test ! -L "$PARENT"
shell run-as "$PKG" test ! -L "$GUEST"
shell run-as "$PKG" ls -1a "$GUEST" | grep -vxE '\.\.?$' | LC_ALL=C sort | cmp - "$OUT/expected-guest-inventory.txt"
for name in "${files[@]}"; do
    shell run-as "$PKG" test -f "$GUEST/$name"
    shell run-as "$PKG" test ! -L "$GUEST/$name"
    shell run-as "$PKG" rm "$GUEST/$name"
done
shell run-as "$PKG" rmdir "$GUEST"
shell run-as "$PKG" test ! -e "$GUEST"
shell run-as "$PKG" test ! -L "$PARENT"
shell run-as "$PKG" test ! -L "$GUEST"
owned
evidence_removed=1
