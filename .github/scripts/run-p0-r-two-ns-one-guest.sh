#!/usr/bin/env bash
set -euo pipefail
umask 077
[[ $GITHUB_ACTIONS == true && $PKG == io.legado.app.tts.test && $OWNER =~ ^[AB]$ ]]
OUT=$GUEST_OUT
[[ -d "$PRIVATE" && ! -L "$PRIVATE" && "$(stat -c %a "$PRIVATE")" == 700 ]]
[[ "$PRIVATE" != "$OUT" && "$PRIVATE" != "$OUT/"* && "$OUT" != "$PRIVATE/"* ]]
SERIAL=emulator-5554
A=(adb -s "$SERIAL")
AVD=p0_r_api36_$OWNER
ROOT=/data/user/0/$PKG
OWN=files/role-cache-v3-owned
MARK=files/role-cache-v3-host-owner
CLASS=io.legado.app.help.storage.RoleCacheIndependentRestoreDeviceTest
RUNNER=$PKG.test/androidx.test.runner.AndroidJUnitRunner
if [[ $OWNER == A ]];then METHOD=sourcePublish100RoleProofs;else METHOD=targetActivate100RoleProofsWithoutRecognition;fi
phase(){ printf '%s\n' "$1" | tee "$OUT/phase.txt"; }
fail(){ printf '%s\n' "$1" | tee "$OUT/hold.txt" >&2; exit 1; }
netns(){
  local links
  links=$(ip -o link show); test "$(wc -l <<< "$links")" = 1
  grep -Eq '^[0-9]+: lo:' <<< "$links"
  test -z "$(ip -4 route show)"; test -z "$(ip -6 route show)"
  # No host listener at the fixture's intentionally denied provider endpoint.
  test -z "$(ss -Hln 'sport = :1')"
}
run_as(){ timeout 15 "${A[@]}" shell run-as "$PKG" "$@" | tr -d '\r'; }
get(){ timeout 15 "${A[@]}" shell "$@" | tr -d '\r'; }
offline_base(){
  netns
  test "$(adb devices | awk 'NR>1 && NF>=2 {print $1":"$2}')" = "$SERIAL:device"
  test "$(get getprop ro.build.version.sdk)" = 36
  test "$(get getprop ro.kernel.qemu)" = 1
  grep -Eq '(^|,)x86_64(,|$)' <<< "$(get getprop ro.product.cpu.abilist64)"
  test "$(get settings get global airplane_mode_on)" = 1
  local r4 r6 forwards reverses
  r4=$(get ip -4 route show default); r6=$(get ip -6 route show default)
  test -z "$r4"; test -z "$r6"
  forwards=$(timeout 10 adb forward --list); reverses=$(timeout 10 "${A[@]}" reverse --list)
  test -z "$forwards"; test -z "$reverses"
}
offline(){
  offline_base
  test "$(get settings get global wifi_on)" = 0
  test "$(get settings get global mobile_data)" = 0
  grep -Fx 'Wifi is disabled' <<< "$(get cmd wifi status)"
  grep -Fx 'Active default network: none' <<< "$(get dumpsys connectivity)"
}
phase fresh-avd
netns
adb start-server
test -z "$(adb devices | awk 'NR>1 && NF>=2 {print $1}')"
test -z "$("$EMU" -list-avds)"
timeout 120 "$AVDM" create avd -n "$AVD" -p "$ANDROID_AVD_HOME/$AVD.avd" -k 'system-images;android-36;default;x86_64' --device pixel_2 <<< no > "$OUT/avdmanager.txt" 2>&1
cp "$ANDROID_AVD_HOME/$AVD.avd/config.ini" "$OUT/avd-config.ini"
python3 - "$OUT/avd-config.ini" <<'PY'
import pathlib,sys,os
p=pathlib.Path(sys.argv[1]); i=dict(s.split('=',1) for s in p.read_text().splitlines() if '=' in s and not s.startswith('#'))
sdk=pathlib.Path(os.environ['ANDROID_SDK_ROOT']).resolve(); actual=pathlib.Path(i['image.sysdir.1'])
assert (actual if actual.is_absolute() else sdk/actual).resolve()==(sdk/'system-images/android-36/default/x86_64').resolve()
assert i['abi.type']=='x86_64' and i['tag.id']=='default'
PY
test "$("$EMU" -list-avds)" = "$AVD"
"$EMU" -avd "$AVD" -port 5554 -no-window -no-audio -no-snapshot -wipe-data -no-boot-anim -gpu swiftshader -memory 3072 -cores 2 > "$PRIVATE/emulator-$OWNER.log" 2>&1 &
PID=$!
# Record exact child start time while it is alive. pidfd + same network
# namespace + original start time prevents an unrelated reused PID signal.
PID_START=$(python3 - "$PID" <<'PYSTART'
import pathlib,sys
print(pathlib.Path(f"/proc/{sys.argv[1]}/stat").read_text().rsplit(")",1)[1].split()[19])
PYSTART
)
signal_owned_child(){
  python3 - "$PID" "$PID_START" "$1" <<'PYSIGNAL'
import os,pathlib,signal,sys
pid=int(sys.argv[1]); start=sys.argv[2]; sig=getattr(signal,sys.argv[3])
try: fd=os.pidfd_open(pid,0)
except ProcessLookupError: raise SystemExit(0)
try:
    try:
        path=pathlib.Path(f"/proc/{pid}")
        if path.joinpath("stat").read_text().rsplit(")",1)[1].split()[19]!=start: raise SystemExit(0)
        a=os.stat(path/"ns/net"); b=os.stat("/proc/self/ns/net")
        assert (a.st_dev,a.st_ino)==(b.st_dev,b.st_ino)
        signal.pidfd_send_signal(fd,sig)
    except (ProcessLookupError,FileNotFoundError): pass
finally: os.close(fd)
PYSIGNAL
}
teardown(){
  local rc=$? method=already-exited wait_rc=0
  set +e
  # This is only the guest child receipt, NEVER a namespace cleanup PASS.
  # The root owner independently checks every process/listener and removes
  # this guest's home only after the namespace is actually empty.
  if kill -0 "$PID" 2>/dev/null; then
    method=console-then-term
    timeout 10 "${A[@]}" emu kill >/dev/null 2>&1
    signal_owned_child SIGTERM || { printf "%s\n" HOLD_CHILD_TERM_IDENTITY > "$OUT/guest-reap.txt"; exit 1; }
    for i in {1..10}; do kill -0 "$PID" 2>/dev/null || break; sleep 1; done
    if kill -0 "$PID" 2>/dev/null; then
      method=forced-owned-sigkill
      signal_owned_child SIGKILL || { printf "%s\n" HOLD_CHILD_KILL_IDENTITY > "$OUT/guest-reap.txt"; exit 1; }
    fi
  fi
  wait "$PID"; wait_rc=$?
  if [[ "$wait_rc" == 127 ]] || kill -0 "$PID" 2>/dev/null; then
    printf '%s\n' HOLD_EMULATOR_NOT_REAPED > "$OUT/guest-reap.txt"
    exit 1
  fi
  printf 'pid=%s\nstart_ticks=%s\nmethod=%s\nwait_rc=%s\nreaped=yes\n' "$PID" "$PID_START" "$method" "$wait_rc" > "$OUT/guest-reap.txt"
  timeout 10 adb kill-server
  printf 'adb_kill_exit=%s\n' "$?" > "$OUT/guest-adb-stop.txt"
  # Preserve method rc; a forced kill is NOT marked PASS here. Root has a
  # distinct mandatory namespace closure gate, irrespective of method rc.
  exit "$rc"
}
trap teardown EXIT
phase boot
timeout 240 bash -c 'until adb -s "$1" get-state 2>/dev/null | grep -qx device; do kill -0 "$2" || exit 1; sleep 2; done' _ "$SERIAL" "$PID"
timeout 240 bash "$OFFLINE_SCRIPT" "$PID" "$PRIVATE/emulator-$OWNER.log"
head -c 65536 "$PRIVATE/emulator-$OWNER.log" > "$OUT/emulator-boot.log"
phase offline-before-install
offline_base
for key in wifi_on mobile_data; do
  v=$(get settings get global "$key")
  case "$key:$v" in wifi_on:0|wifi_on:1|wifi_on:2|wifi_on:3|wifi_on:null|mobile_data:0|mobile_data:1|mobile_data:null) ;; *) fail "unexpected initial $key";; esac
  printf '%s=%s\n' "$key" "$v" >>"$OUT/radio-before.txt"
done
# Set both actual radios and their explicit settings exactly once.
get svc wifi disable
get settings put global mobile_data 0
get svc data disable
get settings put global wifi_on 0
ok=0
for i in {1..5}; do if [[ $(get settings get global wifi_on) == 0 && $(get settings get global mobile_data) == 0 ]] && get cmd wifi status | grep -Fxq "Wifi is disabled" && get dumpsys connectivity | grep -Fx "Active default network: none" >/dev/null; then ok=1;break;fi;sleep 2;done
test "$ok" = 1 || fail 'Offline radio gate'
offline
printf 'wifi_on=0\nmobile_data=0\nairplane_mode_on=1\nactive_default_network=none\n' > "$OUT/radio-accepted.txt"
# AOSP API36 UserManagerServiceShellCommand has no is-user-unlocked
# command. ActivityManagerService.getStartedUserState queries the actual
# UserState; require the exact RUNNING_UNLOCKED result, never just success.
phase guest-user-preinstall
current_user=$(get am get-current-user) || fail 'Cannot read actual current user'
[[ "$current_user" =~ ^[0-9]+$ ]] || fail 'Unexpected current-user output'
printf 'current_user=%s\n' "$current_user" >> "$OUT/user-preinstall.txt"
test "$current_user" = 0 || fail 'Current user is not system user 0'
# Same normal input event as the previous owned fresh emulator. Do not set
# credentials, force unlock through privileged commands, or switch users.
get input keyevent 82 || fail 'Guest MENU input failed'
printf '%s\n' keyevent82=OK >> "$OUT/user-preinstall.txt"
unlocked=0
for _ in {1..5}; do
  state=$(get am get-started-user-state 0) || fail 'Cannot read actual started user state'
  case "$state" in
    RUNNING_UNLOCKED|BOOTING|RUNNING_LOCKED|RUNNING_UNLOCKING) ;;
    *) fail 'Unexpected or unavailable started user state' ;;
  esac
  printf 'user0_state=%s\n' "$state" >> "$OUT/user-preinstall.txt"
  if [[ "$state" == RUNNING_UNLOCKED ]]; then unlocked=1; break; fi
  sleep 2
done
test "$unlocked" = 1 || fail 'User 0 is not RUNNING_UNLOCKED'
current_user=$(get am get-current-user) || fail 'Cannot reread current user'
test "$current_user" = 0 || fail 'Current user changed during preinstall'
printf '%s\n' current_user_recheck=0 >> "$OUT/user-preinstall.txt"
fp=$(get getprop ro.build.fingerprint) || fail 'Cannot read guest fingerprint'
model=$(get getprop ro.product.model) || fail 'Cannot read guest model'
# Values are synthetic build identity only, never an owner nonce.
[[ -n "$fp" && -n "$model" && ${#fp} -le 256 && ${#model} -le 128 && "$fp" != *$'\n'* && "$model" != *$'\n'* ]] || fail 'Unexpected fingerprint/model output'
printf '%s\n' "$fp" "$model" >> "$OUT/guest-identity.txt"
[[ ${fp,,} == *generic* || ${model,,} == *sdk* ]] || fail 'Model/fingerprint predicate'
get cat /proc/sys/kernel/random/boot_id >"$OUT/boot-id.txt"
grep -Eq '^[a-f0-9-]{36}$' "$OUT/boot-id.txt"
if [[ $OWNER == B ]]; then test "$(cat "$ROOT_OUT/A/boot-id.txt")" != "$(cat "$OUT/boot-id.txt")"; fi
packages=$(get pm list packages)
if grep -Eq '^package:io\.legado\.app(\.|$)' <<< "$packages"; then fail 'Unexpected existing Legado package'; fi
phase install
offline
timeout 120 "${A[@]}" install "$APP" | tee "$OUT/install-app.txt";grep -Fx Success "$OUT/install-app.txt"
timeout 120 "${A[@]}" install "$TEST" | tee "$OUT/install-test.txt";grep -Fx Success "$OUT/install-test.txt"
for kind in app test; do
  if [[ $kind == app ]];then p=$PKG;sha=$APP_SHA;else p=$PKG.test;sha=$TEST_SHA;fi
  installed=$(get pm path "$p");[[ $installed == package:/data/app/*/base.apk && $(grep -c '^package:' <<< "$installed") == 1 ]]
  got=$(get sha256sum "${installed#package:}" | awk '{print $1}');test "$got" = "$sha"
  printf '%s %s\n' "$p" "$got" >"$OUT/$kind-installed-sha256.txt"
done
get dumpsys package "$PKG" | grep -E 'primaryCpuAbi=x86_64|DEBUGGABLE|versionCode=' > "$OUT/app-package-identity.txt"
grep -F 'primaryCpuAbi=x86_64' "$OUT/app-package-identity.txt";grep -F DEBUGGABLE "$OUT/app-package-identity.txt"
get pm list instrumentation | grep -Fx "instrumentation:$RUNNER (target=$PKG)" >"$OUT/instrumentation-identity.txt"
phase owner
offline
ROOT=$(run_as readlink -f .)
[[ $ROOT == /data/user/0/$PKG || $ROOT == /data/data/$PKG ]] || fail "Unexpected private root"
uid=$(run_as id -u); [[ $uid =~ ^[0-9]+$ ]] && ((uid>=10000 && uid<=19999))
printf 'uid=%s\nroot=%s\n' "$uid" "$ROOT" >"$OUT/owner-identity.txt"
# files may be newly created by run-as process; never modify any preexisting fixture.
if ! run_as test -d files;then run_as mkdir files;fi
test "$(run_as readlink -f files)" = "$ROOT/files"
run_as test '!' -e "$MARK";run_as test '!' -L "$MARK"
run_as test '!' -e "$OWN";run_as test '!' -L "$OWN"
run_as mkdir "$OWN"
test "$(run_as readlink -f "$OWN")" = "$ROOT/$OWN"
nonce=$(python3 -c 'import secrets;print(secrets.token_hex(24))')
[[ $nonce =~ ^[a-f0-9]{48}$ ]]
nonce_hash=$(printf "%s" "$nonce" | sha256sum | awk '{print $1}')
if [[ $OWNER == A ]];then printf "%s\n" "$nonce_hash" > "$PRIVATE/nonce-a-hash.private";else test "$nonce_hash" != "$(cat "$PRIVATE/nonce-a-hash.private")";fi
printf '%s:%s' "$nonce" "$OWNER" | timeout 15 "${A[@]}" shell -T "run-as $PKG sh -c 'umask 077; test ! -e $MARK && test ! -L $MARK && cat > $MARK'"
test "$(run_as readlink -f "$MARK")" = "$ROOT/$MARK"
test "$(run_as stat -c %s "$MARK")" = 50
test "$(timeout 10 "${A[@]}" exec-out run-as "$PKG" cat "$MARK")" = "$nonce:$OWNER"
args=()
validate_archive(){
  local rel=$1 sha=$2 bytes=$3
  test "$(run_as readlink -f "$rel")" = "$ROOT/$rel"
  run_as test -f "$rel";run_as test '!' -L "$rel"
  test "$(run_as stat -c %s "$rel")" = "$bytes"
  test "$(run_as sha256sum "$rel" | awk '{print $1}')" = "$sha"
}
if [[ $OWNER == B ]];then
  read -r sha bytes semantic < "$PRIVATE/source.identity"
  [[ $sha =~ ^[0-9a-f]{64}$ && $semantic =~ ^[0-9a-f]{64}$ && $bytes =~ ^[0-9]+$ ]] && ((bytes>0 && bytes<=67108864))
  test "$(stat -c %s "$PRIVATE/source.zip")" = "$bytes"
  test "$(sha256sum "$PRIVATE/source.zip" | awk '{print $1}')" = "$sha"
  run_as test '!' -e "$OWN/input.zip"
  timeout 120 "${A[@]}" shell -T "run-as $PKG sh -c 'umask 077; test ! -e $OWN/input.zip && test ! -L $OWN/input.zip && cat > $OWN/input.zip'" < "$PRIVATE/source.zip"
  validate_archive "$OWN/input.zip" "$sha" "$bytes"
  printf '%s %s\n' "$sha" "$bytes" >"$OUT/transfer-verified.txt"
  args=(-e role_cache_v3_expected_sha "$sha" -e role_cache_v3_semantic_sha "$semantic")
fi
phase instrument
offline
set +e
timeout 900 "${A[@]}" shell am instrument -w -r -e class "$CLASS#$METHOD" -e role_cache_v3_fixture disposable-emulator-only -e role_cache_v3_run "$nonce" -e role_cache_v3_owner "$OWNER" "${args[@]}" "$RUNNER" > "$PRIVATE/raw-$OWNER.txt" 2>&1
rc=$?
set -e
printf '%s\n' "$rc" >"$OUT/instrumentation.exit"
# Never publish raw output, decrypted data, or owner nonce. Only exact typed receipts.
set +e
python3 "$(dirname "${BASH_SOURCE[0]}")/verify-p0-r-receipts.py" "$OWNER" "$METHOD" "$rc" "$PRIVATE" "$OUT"
receipt_rc=$?
set -e
offline
printf "%s\n" POST_INSTRUMENTATION_OFFLINE_VERIFIED >"$OUT/offline-after.txt"
test "$receipt_rc" = 0
if [[ $OWNER == A ]];then
  read -r sha bytes semantic < "$PRIVATE/source.identity"
  validate_archive "$OWN/source.zip" "$sha" "$bytes"
  timeout 120 "${A[@]}" exec-out run-as "$PKG" cat "$OWN/source.zip" | head -c "$((bytes+1))" > "$PRIVATE/source.zip"
  test "$(stat -c %s "$PRIVATE/source.zip")" = "$bytes"
  test "$(sha256sum "$PRIVATE/source.zip" | awk '{print $1}')" = "$sha"
  # Check only outer container integrity, no extraction/decryption/logging names.
  timeout 90 python3 - "$PRIVATE/source.zip" <<'PY'
import zipfile,sys
with zipfile.ZipFile(sys.argv[1]) as z:
    a=z.infolist(); assert 0<len(a)<=10000 and sum(i.file_size for i in a)<=536870912
    assert z.testzip() is None
PY
  printf '%s %s CRC_OK\n' "$sha" "$bytes" >"$OUT/transfer-verified.txt"
fi
phase completed
