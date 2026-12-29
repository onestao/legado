#!/usr/bin/env bash
# Synthetic ReadMenu moved order ordinary Back, exact disposable device scope only. The unified workflow has
# already admitted/verified and installed this exact signed app/test pair.
# Never launch this wrapper on a real phone, account or online guest.
set -euo pipefail
[[ "$#" == 2 && -z "${PYTHONOPTIMIZE:-}" ]]
[[ "${GITHUB_ACTIONS:-}" == true ]]
[[ "${READMENU_R3_APPROVED_DISPOSABLE:-}" == cold-pristine-owned-no-user-data ]]
SCOPE="${EXACT_TARGET_SCOPE:?exact lane required}"
[[ "$SCOPE" == read-menu-move-r3 ]]
METHOD='io.legado.app.ui.book.read.config.ReadMenuMovedOrderDeviceTest#actualMovedOrderAndRecreation'
EXPECTED=1
EVIDENCE=read-menu-move-r3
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
[[ "${READMENU_R3_SIGNER_SHA256:?}" =~ ^[a-f0-9]{64}$ ]]
signer() {
    local cert
    cert="$(timeout 30 "${APKSIGNER:?}" verify --print-certs "$1" | sed -nE 's/^Signer #[0-9]+ certificate SHA-256 digest: ([a-f0-9]{64})$/\1/p')" || return 1
    [[ "$cert" =~ ^[a-f0-9]{64}$ ]] || return 1
    printf '%s' "$cert"
}
[[ "$(signer "$VISUAL_APK")" == "$READMENU_R3_SIGNER_SHA256" && "$(signer "$VISUAL_TEST_APK")" == "$READMENU_R3_SIGNER_SHA256" ]]
apk_pkg() {
    timeout 30 "${AAPT:?}" dump badging "$1" | sed -nE "s/^package: name='([^']+)'.*/\1/p"
}
[[ "$(apk_pkg "$VISUAL_APK")" == "$PKG" && "$(apk_pkg "$VISUAL_TEST_APK")" == "$PKG.test" ]]
apk_version="$(timeout 30 "${AAPT:?}" dump badging "$VISUAL_APK" | sed -nE "s/^package:.*versionCode='([0-9]+)'.*/\1/p")"
[[ "$apk_version" =~ ^[0-9]+$ ]]
[[ "$(git rev-parse HEAD)" == "$PREDICTIVE_SOURCE_COMMIT" && "$(git rev-parse HEAD^{tree})" == "$PREDICTIVE_SOURCE_TREE" ]]
[[ "$(git rev-parse HEAD:app/src/main/java/io/legado/app/ui/book/read/config/ReadMenuButtonManageActivity.kt)" == a481ee634129663a969f4bf4cc7a3ac4c0636254 ]]
[[ "$(git rev-parse HEAD:app/src/main/java/io/legado/app/ui/book/read/ReadMenuButtonConfig.kt)" == c896b553f898daa6b4dadb00ac8f40dae12d0d23 ]]
[[ "$(git rev-parse HEAD:app/src/main/java/io/legado/app/data/dao/ReadMenuCustomButtonDao.kt)" == 813c55995a42b6a6392d530b8118fc91a952dc65 ]]
[[ "$(git rev-parse HEAD:app/src/main/java/io/legado/app/ui/book/read/config/ReadMenuBackState.kt)" == ea9ebe42ebe18901d4e9ba1e465a8f929be4bc0e ]]
[[ "$(git rev-parse HEAD:app/src/androidTest/java/io/legado/app/ui/book/read/config/ReadMenuProtectedReturnDeviceTest.kt)" == 38d51b77da3b1825904932ce547c6ba23067d5f6 ]]
git diff --quiet HEAD -- && git diff --cached --quiet || exit 1
for path in .github/scripts/run-read-menu-move-r3-device.sh .github/scripts/verify-read-menu-move-r3-device.py app/src/androidTest/java/io/legado/app/ui/book/read/config/ReadMenuMovedOrderDeviceTest.kt; do
    [[ "$(git rev-parse "HEAD:$path")" == "$(git hash-object "$path")" ]]
done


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
    printf 'signer_sha256=%s\n' "$READMENU_R3_SIGNER_SHA256"
    printf 'visual_run_id=%s\nvisual_run_attempt=%s\nserial=%s\nbuild_fingerprint=%s\nboot_id=%s\n' "$GITHUB_RUN_ID" "$GITHUB_RUN_ATTEMPT" "$SERIAL" "$fingerprint" "$boot"
} > "$OUT/run-identity.txt"
app_uid="$(shell run-as "$PKG" id -u)"
test_uid="$(shell pm list packages -U "$PKG.test" | sed -nE "s/^package:io\.legado\.app\.tts\.test\.test uid:([0-9]+)$/\1/p")"
[[ "$app_uid" =~ ^[0-9]+$ && "$test_uid" =~ ^[0-9]+$ ]]
(( app_uid >= 10000 && app_uid <= 19999 && test_uid >= 10000 && test_uid <= 19999 && app_uid != test_uid ))
printf 'app_uid=%s\ntest_uid=%s\n' "$app_uid" "$test_uid" >> "$OUT/run-identity.txt"
shell pm list instrumentation | grep -Fx "instrumentation:$PKG.test/androidx.test.runner.AndroidJUnitRunner (target=$PKG)"
# Verify the same disposable guest/pair around owned evidence and cleanup
# batches. No settings mutation or screen-unlock operation in this wrapper.
identity() {
    single_guest && [[ "$(shell getprop ro.build.fingerprint)" == "$fingerprint" &&
        "$(shell cat /proc/sys/kernel/random/boot_id)" == "$boot" ]] &&
        [[ "$(installed_sha "$PKG")" == "$installed_app" && "$(installed_sha "$PKG.test")" == "$installed_test" &&
        "$(shell run-as "$PKG" id -u)" == "$app_uid" && "$(shell pm list packages -U "$PKG.test" | sed -nE "s/^package:io\.legado\.app\.tts\.test\.test uid:([0-9]+)$/\1/p")" == "$test_uid" ]]
}
wakefulness() {
    python3 - "$SERIAL" <<'PY_OUTER_WAKE'
import os,re,runpy,selectors,subprocess,sys,time
serial=sys.argv[1]
assert re.fullmatch(r'emulator-\d+',serial)
assert os.environ.get('GITHUB_ACTIONS')=='true' and os.environ.get('EXACT_TARGET_SCOPE')=='read-menu-move-r3'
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
# Require external approved preparation, completed normal initialization and cold app (actual normal onboarding only).
# Read only these numeric markers, never the entire preferences file or app data.
# A full process list stays in the guest; return a bounded fixed verdict only.
cold_app() {
    [[ "$(shell "names=\$(ps -A -o NAME) || exit 1; if printf '%s\n' \"\$names\" | grep -Eq '^io\\.legado\\.app\\.tts\\.test([:.].*)?$'; then printf busy; else printf cold; fi")" == cold ]]
}
cold_app || exit 1
markers_exact() {
    shell run-as "$PKG" test -f shared_prefs/local.xml || return 1
    shell run-as "$PKG" test ! -L shared_prefs || return 1
    shell run-as "$PKG" test ! -L shared_prefs/local.xml || return 1
    local_version="$(shell "run-as $PKG sed -nE 's/^[[:space:]]*<long name=\"appVersionCode\" value=\"([0-9]+)\"[[:space:]]*\/>[[:space:]]*$/\1/p' shared_prefs/local.xml")" || return 1
    rss_version="$(shell "run-as $PKG sed -nE 's/^[[:space:]]*<int name=\"rssSourceVersion\" value=\"([0-9]+)\"[[:space:]]*\/>[[:space:]]*$/\1/p' shared_prefs/local.xml")" || return 1
    [[ "$local_version" =~ ^[0-9]+$ && "$rss_version" =~ ^[0-9]+$ ]] || return 1
    [[ "$local_version" == "$apk_version" && "$rss_version" == 6 ]]
}
raw_key_absent() {
    local pref="shared_prefs/${PKG}_preferences.xml"
    shell run-as "$PKG" test -f "$pref" &&
    shell run-as "$PKG" test ! -L "$pref" &&
    shell run-as "$PKG" test ! -L shared_prefs &&
    shell run-as "$PKG" test ! -e "$pref.bak" &&
    shell run-as "$PKG" test ! -L "$pref.bak" &&
    [[ "$(shell "run-as $PKG sh -c 'grep -q name=.readMenuButtonLayout. $pref; code=\$?; if [ \$code = 1 ]; then printf absent; elif [ \$code = 0 ]; then printf present; else exit 2; fi'")" == absent ]]
}
markers_exact && raw_key_absent || exit 1
printf 'apk_version=%s\npreinitialized_app_version=%s\npreinitialized_rss_version=%s\nraw_key_before=absent\n' "$apk_version" "$local_version" "$rss_version" >> "$OUT/run-identity.txt"
PARENT=files
GUEST=$PARENT/read-menu-move-r3-evidence
OWNER=read-menu-move-fixture-owner
token="$(python3 -c 'import secrets; print(secrets.token_hex(24))')"
[[ "$token" =~ ^[a-f0-9]{48}$ ]]
owner_hash="$(printf %s "$token" | sha256sum | cut -d' ' -f1)"
printf 'owner_sha256=%s\n' "$owner_hash" >> "$OUT/run-identity.txt"
shell run-as "$PKG" test ! -e "$GUEST"
shell run-as "$PKG" test ! -L "$PARENT"
shell run-as "$PKG" test ! -L "$GUEST"
shell run-as "$PKG" test ! -e "$OWNER"
shell run-as "$PKG" test ! -L "$OWNER"
identity && offline && keyguard_clear || exit 1
shell "run-as $PKG sh -c 'umask 077; set -C; printf %s $token > $OWNER'"
owned() { identity && offline && shell run-as "$PKG" test -f "$OWNER" &&
    shell run-as "$PKG" test ! -L "$OWNER" && [[ "$(shell run-as "$PKG" stat -c %s "$OWNER")" == 48 && "$(shell run-as "$PKG" cat "$OWNER")" == "$token" ]]; }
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
        # Retain owner marker on failed or interrupted run: disposable guest
        # is quarantined and must not be reused as pristine.
        if [[ "$rc" == 0 && "$evidence_removed" == 1 && "$failed" == 0 ]] && owned; then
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
owned && keyguard_clear || exit 1
[[ "$(wakefulness)" == Awake ]]
shell run-as "$PKG" test ! -e "$GUEST"
shell run-as "$PKG" test ! -L "$PARENT"
shell run-as "$PKG" test ! -L "$GUEST"

cold_app && markers_exact && raw_key_absent && owned && offline || exit 1
set +e
timeout --kill-after=15 480 "${ADB[@]}" shell -T am instrument -w -r \
    -e class "$METHOD" -e legadoReadMenuMoveFixture disposable-emulator-only -e legadoReadMenuMoveOwner "$token" \
    "$PKG.test/androidx.test.runner.AndroidJUnitRunner" </dev/null | tr -d '\r' | head -c 65537 > "$OUT/instrumentation-$SCOPE.txt"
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
files=(metrics.txt)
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
[[ "$(stat -c %s "$OUT/instrumentation-$SCOPE.txt")" -le 65536 ]] || exit 1
# Pull only fixed known fixture evidence, never an unexpected file or a
# broader app hierarchy/log/archive capture. Keep partial files on failure.
for name in "${files[@]}"; do
    owned || exit 1
    if timeout 15 "${ADB[@]}" shell run-as "$PKG" test -f "$GUEST/$name" &&
       timeout 15 "${ADB[@]}" shell run-as "$PKG" test ! -L "$GUEST/$name"; then
        size="$(shell run-as "$PKG" stat -c %s "$GUEST/$name")" || { missing=1; continue; }
        limit=25165824
        case "$name" in
            metrics.txt) limit=4096 ;;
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
[[ "${status[0]}" == 0 && "${status[1]}" == 0 && "${status[2]}" == 0 && "$missing" == 0 ]]
cmp "$OUT/expected-guest-inventory.txt" "$OUT/actual-guest-inventory.txt"
python3 .github/scripts/verify-read-menu-move-r3-device.py "$OUT/$EVIDENCE" "$OUT/instrumentation-$SCOPE.txt" "$owner_hash" > "$OUT/$SCOPE-gate.json"
[[ "$(wc -l < "$OUT/evidence-sha256.txt")" == "$EXPECTED" ]]
(cd "$OUT/$EVIDENCE" && sha256sum -c ../evidence-sha256.txt)
# Exact owned guest inventory deletion on PASS only, no recursive removal.
owned || exit 1
shell run-as "$PKG" test ! -L "$PARENT"
shell run-as "$PKG" test ! -L "$GUEST"
shell run-as "$PKG" ls -1a "$GUEST" | grep -vxE '\.\.?$' | LC_ALL=C sort | cmp - "$OUT/expected-guest-inventory.txt"
for name in "${files[@]}"; do
    owned || exit 1
    shell run-as "$PKG" test -f "$GUEST/$name"
    shell run-as "$PKG" test ! -L "$GUEST/$name"
    [[ "$(shell run-as "$PKG" sha256sum "$GUEST/$name"|cut -d' ' -f1)" == "$(sha256sum "$OUT/$EVIDENCE/$name"|cut -d' ' -f1)" ]]
    shell run-as "$PKG" rm "$GUEST/$name"
done
shell run-as "$PKG" rmdir "$GUEST"
shell run-as "$PKG" test ! -e "$GUEST"
shell run-as "$PKG" test ! -L "$PARENT"
shell run-as "$PKG" test ! -L "$GUEST"
owned && raw_key_absent || exit 1
printf 'raw_key_after=absent\n' >> "$OUT/run-identity.txt"
evidence_removed=1
