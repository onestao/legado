#!/usr/bin/env bash
# Exact offline synthetic in-reader PCM/role receipt fixture only, no real provider or device.
# Unified host has already verified and installed the exact signed app/test pair.
set -euo pipefail
[[ "$#" == 2 && -z "${PYTHONOPTIMIZE:-}" ]]
[[ "${GITHUB_ACTIONS:-}" == true && "${EXACT_TARGET_SCOPE:-}" == player-role-speaking ]]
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
    printf 'visual_run_id=%s\nvisual_run_attempt=%s\nserial=%s\nbuild_fingerprint=%s\nboot_id=%s\n' "$GITHUB_RUN_ID" "$GITHUB_RUN_ATTEMPT" "$SERIAL" "$fingerprint" "$boot"
} > "$OUT/run-identity.txt"
shell pm list instrumentation | grep -Fx "instrumentation:$PKG.test/androidx.test.runner.AndroidJUnitRunner (target=$PKG)"
# Verify the same disposable guest/pair around owned evidence and cleanup
# batches. Only scoped notification/battery prerequisites may change on a
# positively identified single-user disposable emulator; no overlay grant or unlock.
identity() {
    single_guest && [[ "$(shell getprop ro.build.fingerprint)" == "$fingerprint" &&
        "$(shell cat /proc/sys/kernel/random/boot_id)" == "$boot" ]] &&
        [[ "$(installed_sha "$PKG")" == "$installed_app" && "$(installed_sha "$PKG.test")" == "$installed_test" ]]
}
wakefulness() {
    python3 - "$SERIAL" <<'PY_ROLE_SPEAKING_WAKE'
import os,re,runpy,selectors,subprocess,sys,time
serial=sys.argv[1]
assert re.fullmatch(r'emulator-\d+',serial)
assert os.environ.get('GITHUB_ACTIONS')=='true' and os.environ.get('EXACT_TARGET_SCOPE')=='player-role-speaking'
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
PY_ROLE_SPEAKING_WAKE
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
GUEST=files/visual-device-instrumentation/player-role-speaking
OWNER=player-role-speaking-fixture-owner
token="$(python3 -c 'import secrets; print(secrets.token_hex(24))')"
[[ "$token" =~ ^[a-f0-9]{48}$ ]]
shell run-as "$PKG" test ! -e "$GUEST"
shell run-as "$PKG" test ! -L "$GUEST"
shell run-as "$PKG" test ! -e "$OWNER"
shell run-as "$PKG" test ! -L "$OWNER"
identity && offline && keyguard_clear || exit 1
shell "run-as $PKG sh -c 'umask 077; set -C; printf %s $token > $OWNER'"
owned() { identity && offline && shell run-as "$PKG" test -f "$OWNER" &&
    shell run-as "$PKG" test ! -L "$OWNER" && [[ "$(shell run-as "$PKG" cat "$OWNER")" == "$token" ]]; }
evidence_removed=0
notify_before=
battery_before=
notify_mutation_armed=0
battery_mutation_armed=0
permission_snapshot_ready=0
PERMISSION_PROOF="$OUT/service-permission-prerequisites.txt"
PERMISSION_DIAGNOSTIC="$OUT/service-permission-diagnostic.txt"
# Fixed, typed stage/status values only. Never log raw user listings, dumps,
# package lists, ownership tokens or unrestricted exception strings.
diag() { printf '%s=%s\n' "$1" "$2" >> "$PERMISSION_DIAGNOSTIC"; }
one_user() {
    local listing rows
    listing="$(shell pm list users 2>/dev/null)" || return 11
    rows="$(printf '%s\n' "$listing" | grep -E '^[[:space:]]*UserInfo\{' || true)"
    [[ "$(printf '%s\n' "$rows"|wc -l)" == 1 && "$rows" =~ ^[[:space:]]*UserInfo\{0: ]] || return 12
}
diag_gate() {
    local phase="$1"
    shift
    if "$@"; then diag "$phase" PASS
    else diag "$phase" REJECTED; return 1; fi
}
diag_user_gate() {
    local phase="$1" rc
    if one_user; then diag "$phase" PASS
    else
        rc=$?
        if [[ "$rc" == 11 ]]; then diag "$phase" READ_FAILED
        else diag "$phase" NOT_EXACT_USER0; fi
        return 1
    fi
}
# Read only the exact package's user-0 POST_NOTIFICATIONS state. A missing
# runtime row on a fresh target-36 package is normalized to denied/no flags;
# any unexpected section/shape fails closed. Never emit the package dump.
notification_state() {
    local dump
    dump="$(shell dumpsys package "$PKG" 2>/dev/null)" || return 11
    printf '%s\n' "$dump" | python3 -c '
import re,sys
pkg=sys.argv[1]
text=sys.stdin.read()
assert 0 < len(text) <= 1048576
lines=text.splitlines()
headers=[i for i,x in enumerate(lines) if re.fullmatch(r"  Package \["+re.escape(pkg)+r"\] \([0-9a-f]+\):",x)]
assert len(headers)==1
i=headers[0]+1
block=[]
while i<len(lines) and lines[i].startswith("    "):
    block.append(lines[i]); i+=1
assert block.count("    requested permissions:")==1
assert block.count("      android.permission.POST_NOTIFICATIONS")==1
assert block.count("      android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS")==1
users=[x for x in block if re.match(r"^    User \d+:",x)]
assert len(users)==1 and re.match(r"^    User 0: .*\binstalled=true\b",users[0])
runtime=[i for i,x in enumerate(block) if x=="      runtime permissions:"]
assert len(runtime)<=1
entries=[(i,x) for i,x in enumerate(block) if re.match(r"^\s+android\.permission\.POST_NOTIFICATIONS:",x)]
assert len(entries)<=1
if not entries:
    print("false|")
else:
    j,row=entries[0]
    assert runtime and j>runtime[0] and all(x.startswith("        ") for x in block[runtime[0]+1:j+1])
    m=re.fullmatch(r"        android\.permission\.POST_NOTIFICATIONS: granted=(true|false), flags=\[((?:[A-Z_]+(?: *\| *[A-Z_]+)*)?)\]",row)
    assert m
    flags="".join(m.group(2).split())
    assert len(flags.split("|"))==len(set(flags.split("|")))
    print(m.group(1)+"|"+flags)
' "$PKG" 2>/dev/null || return 12
}
# Only the two AOSP informational PermissionController-managed sensitivity
# metadata flags are compatible with a previously denied disposable fixture.
# Any fixed, user-decision or unknown flag remains forbidden.
notification_prior_class() {
    case "$1" in
        'true|'|'true|USER_SENSITIVE_WHEN_GRANTED'|'true|USER_SENSITIVE_WHEN_DENIED'|\
        'true|USER_SENSITIVE_WHEN_GRANTED|USER_SENSITIVE_WHEN_DENIED'|\
        'true|USER_SENSITIVE_WHEN_DENIED|USER_SENSITIVE_WHEN_GRANTED')
            printf '%s\n' ALREADY_GRANTED ;;
        'false|') printf '%s\n' DENIED_EMPTY ;;
        'false|USER_SENSITIVE_WHEN_GRANTED'|'false|USER_SENSITIVE_WHEN_DENIED'|\
        'false|USER_SENSITIVE_WHEN_GRANTED|USER_SENSITIVE_WHEN_DENIED'|\
        'false|USER_SENSITIVE_WHEN_DENIED|USER_SENSITIVE_WHEN_GRANTED')
            printf '%s\n' DENIED_SENSITIVITY_ONLY ;;
        *) printf '%s\n' REJECTED_PROTECTED_OR_UNKNOWN ;;
    esac
}
# Query exact *user* power whitelist membership, cross-check the full listing
# only in memory. A test APK must not be in either system allowlist.
battery_state() {
    local listing direct from_list rc
    local tracing="${1:-silent}"
    battery_diag() {
        if [[ "$tracing" == prior ]]; then diag "$1" "$2"; fi
    }
    if listing="$(shell cmd deviceidle whitelist 2>/dev/null)"; then
        battery_diag battery_list_read PASS || return 16
    else battery_diag battery_list_read READ_FAILED; return 11; fi
    if direct="$(shell cmd deviceidle whitelist "=$PKG" 2>/dev/null)"; then
        battery_diag battery_direct_read PASS || return 16
    else battery_diag battery_direct_read READ_FAILED; return 12; fi
    if [[ "$direct" == true || "$direct" == false ]]; then
        battery_diag battery_direct_shape PASS || return 16
    else battery_diag battery_direct_shape REJECTED; return 13; fi
    if [[ -z "$listing" ]]; then battery_diag battery_list_shape EMPTY_LIST; return 14; fi
    if from_list="$(printf '%s\n' "$listing" | awk -F, -v pkg="$PKG" '
        BEGIN { rows=0; users=0; bad=0; system_target=0 }
        NF==3 && $1 ~ /^(system-excidle|system|user)$/ && $2 ~ /^[A-Za-z0-9_.]+$/ && $3 ~ /^[0-9]+$/ {
            rows++
            if($2==pkg){ if($1=="user") users++; else system_target=1 }
            next
        }
        {bad=1}
        END {
            if(system_target) exit 21
            if(bad) exit 22
            if(rows==0) exit 23
            if(users>1) exit 24
            print users==1?"true":"false"
        }
    ' 2>/dev/null)"; then
        battery_diag battery_list_shape PASS || return 16
    else
        rc=$?
        case "$rc" in
            21) battery_diag battery_list_shape SYSTEM_TARGET_PRESENT ;;
            22) battery_diag battery_list_shape MALFORMED_ROWS ;;
            23) battery_diag battery_list_shape EMPTY_LIST ;;
            24) battery_diag battery_list_shape DUPLICATE_TARGET ;;
            *) battery_diag battery_list_shape REJECTED ;;
        esac
        return 14
    fi
    if [[ "$direct" == "$from_list" ]]; then
        battery_diag battery_agreement PASS || return 16
    else battery_diag battery_agreement MISMATCH; return 15; fi
    printf '%s\n' "$direct"
}
restore_service_permissions() {
    local failed=0 current after_n=UNAVAILABLE after_b=UNAVAILABLE
    [[ "$permission_snapshot_ready" == 1 ]] || return 1
    if owned && one_user; then
        if [[ "$battery_mutation_armed" == 1 ]]; then
            current="$(battery_state)" || { current=UNAVAILABLE; failed=1; }
            if [[ "$current" == true ]]; then
                if owned && one_user; then
                    shell cmd deviceidle whitelist "-$PKG" >/dev/null || failed=1
                else failed=1; fi
            elif [[ "$current" != false ]]; then failed=1; fi
        fi
        if [[ "$notify_mutation_armed" == 1 ]]; then
            current="$(notification_state)" || { current=UNAVAILABLE; failed=1; }
            if [[ "$current" == "true|${notify_before#*|}" ]]; then
                if owned && one_user; then
                    shell pm revoke --user 0 "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null || failed=1
                else failed=1; fi
            elif [[ "$current" != "$notify_before" ]]; then failed=1; fi
        fi
        if owned && one_user; then
            after_n="$(notification_state)" || { after_n=UNAVAILABLE; failed=1; }
            after_b="$(battery_state)" || { after_b=UNAVAILABLE; failed=1; }
        else failed=1; fi
    else failed=1; fi
    [[ "$after_n" == "$notify_before" && "$after_b" == "$battery_before" ]] || failed=1
    printf 'notification_mutation_armed=%s\nbattery_mutation_armed=%s\nnotification_after=%s\nbattery_user_allowlist_after=%s\nrestored=%s\n' \
        "$notify_mutation_armed" "$battery_mutation_armed" "$after_n" "$after_b" "$((1-failed))" >> "$PERMISSION_PROOF"
    [[ "$failed" == 0 ]]
}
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
        restore_service_permissions || failed=1
        if owned; then
            shell run-as "$PKG" rm "$OWNER" && shell run-as "$PKG" test ! -e "$OWNER" && removed=1
            [[ "$removed" == 1 ]] || failed=1
        else failed=1
        fi
    else failed=1
    fi
    printf 'exact_owned_evidence_removed=%s\nsame_guest_pair_verified=%s\noffline_verified=%s\nowner_marker_removed=%s\n' "$evidence_removed" "$same" "$off" "$removed" > "$OUT/host-cleanup.txt"
    # On a failed test, partial exact known evidence remains in the guest
    # (and is copied below if owned), and cannot satisfy a PASS cleanup.
    [[ "$failed" == 0 && "$evidence_removed" == 1 ]] || exit 1
    exit "$rc"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
printf 'schema=R5_HOST_PERMISSION_PREREQUISITES_V3\n' > "$PERMISSION_DIAGNOSTIC"
diag_gate initial_owner owned || exit 1
diag_gate initial_keyguard keyguard_clear || exit 1
if [[ "$(wakefulness)" == Awake ]]; then diag initial_wakefulness PASS
else diag initial_wakefulness REJECTED; exit 1; fi
if shell run-as "$PKG" test ! -e "$GUEST" && shell run-as "$PKG" test ! -L "$GUEST"; then
    diag initial_guest_absence PASS
else diag initial_guest_absence REJECTED; exit 1; fi
# BaseService asks notification and battery permissions on every creation.
# Admit only the documented fixture prerequisites after identity and owner
# proof; leave all other permissions, app ops, and system settings untouched.
diag_gate prior_owner owned || exit 1
diag_gate prior_keyguard keyguard_clear || exit 1
diag_user_gate single_user || exit 1
if notify_before="$(notification_state)"; then
    diag notification_read PASS
    diag notification_parse PASS
else
    rc=$?
    if [[ "$rc" == 11 ]]; then diag notification_read READ_FAILED
    else diag notification_read PASS; diag notification_parse SHAPE_REJECTED; fi
    exit 1
fi
battery_before="$(battery_state prior)" || exit 1
notify_class="$(notification_prior_class "$notify_before")"
diag notification_prior_class "$notify_class"
if [[ "$notify_class" != REJECTED_PROTECTED_OR_UNKNOWN &&
      ( "$battery_before" == false || "$battery_before" == true ) ]]; then
    diag prior_state_policy PASS
else diag prior_state_policy REJECTED; exit 1; fi
# Revalidate owner, guest and user after both reads and before writing any
# prior snapshot or arming mutation. No unknown state can reach a grant.
diag_gate snapshot_owner owned || exit 1
diag_gate snapshot_keyguard keyguard_clear || exit 1
diag_user_gate snapshot_single_user || exit 1
printf 'notification_before=%s\nbattery_user_allowlist_before=%s\n' "$notify_before" "$battery_before" > "$PERMISSION_PROOF"
permission_snapshot_ready=1
diag snapshot VERIFIED
if [[ "$notify_class" == DENIED_EMPTY || "$notify_class" == DENIED_SENSITIVITY_ONLY ]]; then
    owned && keyguard_clear && one_user || exit 1
    [[ "$(notification_state)" == "$notify_before" ]] || exit 1
    notify_mutation_armed=1
    shell pm grant --user 0 "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null
    [[ "$(notification_state)" == "true|${notify_before#*|}" ]] || exit 1
fi
if [[ "$battery_before" == false ]]; then
    owned && keyguard_clear && one_user || exit 1
    battery_mutation_armed=1
    shell cmd deviceidle whitelist "+$PKG" >/dev/null
fi
owned && keyguard_clear && one_user || exit 1
notify_admitted="$(notification_state)"
battery_admitted="$(battery_state)"
printf 'notification_admitted=%s\nbattery_user_allowlist_admitted=%s\n' "$notify_admitted" "$battery_admitted" >> "$PERMISSION_PROOF"
[[ "$notify_admitted" == "true|${notify_before#*|}" && "$battery_admitted" == true ]]
METHOD='io.legado.app.ui.book.read.PlayerRoleSpeakingDeviceTest#actualLocalPcmRoleSpeakingReceiptAndPlayerMarker'
set +e
timeout --kill-after=15 480 "${ADB[@]}" shell -T am instrument -w -r \
    -e class "$METHOD" -e legadoRoleSpeakingFixture disposable-emulator-only -e legadoRoleSpeakingOwner "$token" \
    "$PKG.test/androidx.test.runner.AndroidJUnitRunner" </dev/null | tr -d '\r' | tee "$OUT/instrumentation-player-role-speaking.txt"
status=("${PIPESTATUS[@]}")
set -e
printf '%s\n' "${status[@]}" > "$OUT/instrumentation-player-role-speaking.txt.exit"
if [[ "${status[0]}" != 0 ]] && owned; then
    # Only timed-out/failed runner on the exact fixture packages; no broad
    # process or unrelated device operation.
    timeout 15 "${ADB[@]}" shell am force-stop "$PKG.test" || true
    timeout 15 "${ADB[@]}" shell am force-stop "$PKG" || true
fi
owned || exit 1
mkdir "$OUT/player-role-speaking"
files=(receipt.json cleanup.txt 01-playing-role.png 02-paused-role.png 03-resumed-role.png 04-narrator-no-marker.png)
printf '%s\n' "${files[@]}" | LC_ALL=C sort > "$OUT/expected-guest-inventory.txt"
missing=0
shell run-as "$PKG" test ! -L "$GUEST" || exit 1
if shell run-as "$PKG" test -d "$GUEST" && shell run-as "$PKG" test ! -L "$GUEST"; then
    shell run-as "$PKG" ls -1a "$GUEST" | grep -vxE '\.\.?$' | LC_ALL=C sort > "$OUT/actual-guest-inventory.txt" || missing=1
else
    : > "$OUT/actual-guest-inventory.txt"
    missing=1
fi
# Pull only fixed known fixture evidence, never an unexpected file or a
# broader app hierarchy/log/archive capture. Keep partial files on failure.
for name in "${files[@]}"; do
    if timeout 15 "${ADB[@]}" shell run-as "$PKG" test -f "$GUEST/$name" &&
        shell run-as "$PKG" test ! -L "$GUEST/$name"; then
        size="$(shell run-as "$PKG" stat -c %s "$GUEST/$name")" || { missing=1; continue; }
        limit=25165824
        case "$name" in
            receipt.json) limit=32768 ;;
            cleanup.txt) limit=4096 ;;
            *.png) limit=25165824 ;;
            *) exit 1 ;;
        esac
        if [[ "$size" =~ ^[0-9]+$ && "${#size}" -le 8 ]] && (( size > 0 && size <= limit )); then
            timeout 15 "${ADB[@]}" exec-out run-as "$PKG" cat "$GUEST/$name" > "$OUT/player-role-speaking/$name" || missing=1
            [[ "$(stat -c %s "$OUT/player-role-speaking/$name")" == "$size" ]] || missing=1
        else
            printf 'invalid bounded fixture evidence size: %s\n' "$name" >&2
            missing=1
        fi
    else missing=1
    fi
done
(
    cd "$OUT/player-role-speaking"
    for name in "${files[@]}"; do [[ ! -s "$name" ]] || sha256sum "$name"; done
) > "$OUT/evidence-sha256.txt"
owned || exit 1
[[ "${status[0]}" == 0 && "${status[1]}" == 0 && "${status[2]}" == 0 && "$missing" == 0 ]]
cmp "$OUT/expected-guest-inventory.txt" "$OUT/actual-guest-inventory.txt"
python3 .github/scripts/verify-player-role-speaking-device.py "$OUT/player-role-speaking" "$OUT/instrumentation-player-role-speaking.txt" > "$OUT/player-role-speaking-gate.json"
[[ "$(wc -l < "$OUT/evidence-sha256.txt")" == 6 ]]
(cd "$OUT/player-role-speaking" && sha256sum -c ../evidence-sha256.txt)
# Exact owned guest inventory deletion on PASS only, no recursive removal.
owned || exit 1
shell run-as "$PKG" test ! -L "$GUEST"
shell run-as "$PKG" ls -1a "$GUEST" | grep -vxE '\.\.?$' | LC_ALL=C sort | cmp - "$OUT/expected-guest-inventory.txt"
for name in "${files[@]}"; do
    shell run-as "$PKG" test -f "$GUEST/$name"
    shell run-as "$PKG" test ! -L "$GUEST/$name"
    shell run-as "$PKG" rm "$GUEST/$name"
done
shell run-as "$PKG" rmdir "$GUEST"
shell run-as "$PKG" test ! -e "$GUEST"
owned
evidence_removed=1
