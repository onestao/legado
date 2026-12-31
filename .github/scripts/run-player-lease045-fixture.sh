#!/usr/bin/env bash
# Sourced before either APK is installed, on exact qualified fresh image.
# Future source admission must independently match the exact immutable official image alternative.
[[ ${M3D_FIXTURE:-} == player-lease045 && ${PKG:-} == io.legado.app.tts.test && ${GITHUB_ACTIONS:-} == true ]]
umask 077
player_hold(){ printf '%s\n' "$1" | tee "$OUT/player-hold.txt" "$OUT/device-status.txt" >&2; exit 1; }
player_read(){ local v; v=$(timeout 8 "${A[@]}" shell "$@" | tr -d '\r') || player_hold HOLD_PLAYER_READ_FAILED; printf '%s' "$v"; }
player_offline(){
  local r4 r6 forward reverse
  offline
  test "$(player_read am get-current-user)" = 0
  test "$(player_read cat /proc/sys/kernel/random/boot_id)" = "$player_boot"
  test "$(player_read getprop ro.build.fingerprint)" = "$player_fp"
  test "$(player_read settings get global wifi_on)" = 0
  test "$(player_read settings get global mobile_data)" = 0
  grep -Fx 'Wifi is disabled' <<< "$(player_read cmd wifi status)"
  grep -Fx 'Active default network: none' <<< "$(player_read dumpsys connectivity)"
  r4=$(player_read ip -4 route show table all)
  r6=$(player_read ip -6 route show table all)
  if grep -Eq '^[[:space:]]*default[[:space:]]' <<< "$r4"$'\n'"$r6"; then player_hold HOLD_PLAYER_DEFAULT_ROUTE_PRESENT;fi
  forward=$(timeout 8 adb forward --list) || player_hold HOLD_PLAYER_FORWARD_CHECK_FAILED
  reverse=$(timeout 8 "${A[@]}" reverse --list) || player_hold HOLD_PLAYER_REVERSE_CHECK_FAILED
  test -z "$forward";test -z "$reverse"
}
player_preinstall(){
  phase player-fingerprint-before-install
  offline
  player_fp=$(player_read getprop ro.build.fingerprint)
  player_boot=$(player_read cat /proc/sys/kernel/random/boot_id)
  [[ "$player_fp" =~ ^[A-Za-z0-9_./:-]{1,256}$ ]] || player_hold HOLD_PLAYER_INVALID_FINGERPRINT
  [[ "$player_boot" =~ ^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$ ]] || player_hold HOLD_PLAYER_INVALID_BOOT_ID
  printf '%s\n' "$player_fp" > "$OUT/actual-fingerprint.txt"
  printf '%s\n' "$player_boot" > "$OUT/boot-id.txt"
  # Exact proposed test-source admission, never a fingerprint spoof:
  # old supported sdk_gphone/generic OR the one verified immutable AOSP image.
  [[ ${player_fp,,} == *sdk_gphone* || ${player_fp,,} == *generic* ||
      "$player_fp" == "Android/sdk_phone64_x86_64/emu64x:16/BE2A.250530.026.D1/13818094:userdebug/test-keys" ]] ||
      player_hold HOLD_INCOMPATIBLE_ACTUAL_FINGERPRINT
  test "$(player_read am get-current-user)" = 0 || player_hold HOLD_PLAYER_NONZERO_USER
  timeout 8 "${A[@]}" shell input keyevent 82 >/dev/null
  test "$(player_read am get-started-user-state 0)" = RUNNING_UNLOCKED || player_hold HOLD_PLAYER_USER_NOT_UNLOCKED
  for key in wifi_on mobile_data; do
    v=$(player_read settings get global "$key")
    case "$key:$v" in wifi_on:0|wifi_on:1|wifi_on:2|wifi_on:3|wifi_on:null|mobile_data:0|mobile_data:1|mobile_data:null) ;; *) player_hold HOLD_PLAYER_UNKNOWN_RADIO;; esac
    printf '%s=%s\n' "$key" "$v" >> "$OUT/radio-before.txt"
    if [[ "$v" != 0 ]];then
      if [[ "$key" == wifi_on ]];then
        timeout 8 "${A[@]}" shell svc wifi disable >/dev/null
        timeout 8 "${A[@]}" shell settings put global wifi_on 0 >/dev/null
      else
        timeout 8 "${A[@]}" shell settings put global mobile_data 0 >/dev/null
        timeout 8 "${A[@]}" shell svc data disable >/dev/null
      fi
    fi
  done
  settled=0
  for _ in {1..5}; do
    if [[ "$(player_read settings get global wifi_on)" == 0 && "$(player_read settings get global mobile_data)" == 0 ]] &&
       grep -Fx 'Wifi is disabled' <<< "$(player_read cmd wifi status)" >/dev/null &&
       grep -Fx 'Active default network: none' <<< "$(player_read dumpsys connectivity)" >/dev/null; then settled=1;break;fi
    sleep 1
  done
  test "$settled" = 1 || player_hold HOLD_PLAYER_RADIO_STATE
  player_offline
  printf 'wifi_on=0\nmobile_data=0\nairplane=1\nnetwork=none\nno_forward_reverse\n' > "$OUT/radio-accepted.txt"
}
player_animation_changed=0
player_restore_animation(){
  if ((player_animation_changed==0)); then return 0;fi
  if [[ "$player_old_animation" == null ]]; then
    timeout 8 "${A[@]}" shell settings delete global animator_duration_scale >/dev/null || return 1
  else
    timeout 8 "${A[@]}" shell settings put global animator_duration_scale "$player_old_animation" >/dev/null || return 1
  fi
  local now
  now=$(timeout 8 "${A[@]}" shell settings get global animator_duration_scale | tr -d '\r') || return 1
  [[ "$now" == "$player_old_animation" ]] || return 1
  printf '%s\n' VERIFIED_ORIGINAL_ANIMATOR_SCALE_RESTORED > "$OUT/animator-restoration.txt"
  player_animation_changed=0
}
# Static filenames only. The path includes the synthetic owner nonce, which
# is never written to public evidence, stdout, copy index or logcat.
player_copy(){
  local name=$1 limit=$2 dst=$3 rel canon sz tmp
  case "$name" in
    lease-metrics.txt|dock-stable.png|dock-stable-repeat.png|chapter-sheet-stable.png|chapter-sheet-cancelled.png|chapter-sheet-committed-dock.png|rate-modal-stable.png|rate-closed-dock.png|dock-real-text-scrolled.png) ;;
    *) return 1 ;;
  esac
  rel="$fixture_dir/$name"
  if ! timeout 8 "${A[@]}" shell run-as "$PKG" test -e "$rel" >/dev/null 2>&1;then
    printf '%s\t%s\n' "$name" ABSENT >> "$OUT/evidence-index.tsv";return 0
  fi
  if ! timeout 8 "${A[@]}" shell run-as "$PKG" test -f "$rel" >/dev/null 2>&1 ||
     ! timeout 8 "${A[@]}" shell run-as "$PKG" test '!' -L "$rel" >/dev/null 2>&1; then return 1;fi
  canon=$(timeout 8 "${A[@]}" shell run-as "$PKG" readlink -f "$rel" 2>/dev/null | tr -d '\r') || return 1
  [[ "$canon" == "$root/$rel" ]] || return 1
  sz=$(timeout 8 "${A[@]}" shell run-as "$PKG" stat -c %s "$rel" 2>/dev/null | tr -d '\r') || return 1
  [[ "$sz" =~ ^[0-9]+$ ]] && ((sz>0 && sz<=limit && copied_bytes+sz<=67108864)) || return 1
  # Metrics raw temp is private. PNGs are exact named synthetic frames only.
  tmp=$(mktemp "$HOME/player045-copy.XXXXXX")
  if ! timeout 20 "${A[@]}" exec-out run-as "$PKG" cat "$rel" 2>/dev/null | head -c "$((limit+1))" > "$tmp";then rm -f "$tmp";return 1;fi
  [[ "$(stat -c %s "$tmp")" == "$sz" ]] || { rm -f "$tmp";return 1; }
  if [[ "$name" == *.png ]]; then
    python3 "$(dirname "${BASH_SOURCE[0]}")/verify-player-lease045.py" pngonly "$tmp" >/dev/null 2>&1 || { rm -f "$tmp";return 1; }
  fi
  mv "$tmp" "$dst"
  copied_bytes=$((copied_bytes+sz))
  printf '%s\t%s\t%s\n' "$name" COPIED "$sz" >> "$OUT/evidence-index.tsv"
}
player_test(){
  phase player-lease-owner
  player_offline
  uid=$(player_read run-as "$PKG" id -u)
  [[ "$uid" =~ ^[0-9]+$ ]] && ((uid>=10000 && uid<=19999)) || player_hold HOLD_PLAYER_UID
  root=$(player_read run-as "$PKG" readlink -f .)
  [[ "$root" == "/data/user/0/$PKG" || "$root" == "/data/data/$PKG" ]] || player_hold HOLD_PLAYER_PRIVATE_ROOT
  marker=native-player-lease-fixture-owner
  nonce=$(python3 -c 'import secrets;print(secrets.token_hex(24))')
  [[ "$nonce" =~ ^[0-9a-f]{48}$ ]]
  fixture_dir="files/native-player-lease-$nonce"
  if timeout 8 "${A[@]}" shell run-as "$PKG" test -e files >/dev/null 2>&1;then
    test "$(player_read run-as "$PKG" readlink -f files)" = "$root/files" || player_hold HOLD_PLAYER_FILES_CANONICAL
  fi
  timeout 8 "${A[@]}" shell run-as "$PKG" test '!' -L files >/dev/null 2>&1 || player_hold HOLD_PLAYER_FILES_SYMLINK
  for rel in "$marker" "$fixture_dir";do
    timeout 8 "${A[@]}" shell run-as "$PKG" test '!' -e "$rel" >/dev/null 2>&1 || player_hold HOLD_EXISTING_PLAYER_FIXTURE
    timeout 8 "${A[@]}" shell run-as "$PKG" test '!' -L "$rel" >/dev/null 2>&1 || player_hold HOLD_PLAYER_FIXTURE_SYMLINK
  done
  printf '%s' "$nonce" | timeout 10 "${A[@]}" shell -T "run-as $PKG sh -c 'umask 077; test ! -e $marker && test ! -L $marker && cat > $marker'" >/dev/null 2>&1 || player_hold HOLD_PLAYER_MARKER_CREATE
  test "$(player_read run-as "$PKG" readlink -f "$marker")" = "$root/$marker"
  test "$(player_read run-as "$PKG" stat -c %s "$marker")" = 48
  test "$(timeout 8 "${A[@]}" exec-out run-as "$PKG" cat "$marker" 2>/dev/null)" = "$nonce"
  printf 'UID=%s; exact synthetic 48-byte marker and absent output directory verified; nonce not retained\n' "$uid" > "$OUT/owner-verified.txt"
  # The test requires explicit positive animator scale (null is interpreted as
  # zero by its own Kotlin Settings.getFloat fallback). The fresh guest only.
  player_old_animation=$(player_read settings get global animator_duration_scale)
  [[ "$player_old_animation" == null || "$player_old_animation" =~ ^[0-9]+([.][0-9]+)?$ ]] || player_hold HOLD_PLAYER_UNKNOWN_ANIMATOR
  printf '%s\n' "$player_old_animation" > "$OUT/animator-before.txt"
  if [[ ! "$player_old_animation" =~ ^[1-9][0-9]*(\.[0-9]+)?$ && ! "$player_old_animation" =~ ^0\.[0-9]*[1-9][0-9]*$ ]];then
    player_animation_changed=1
    timeout 8 "${A[@]}" shell settings put global animator_duration_scale 1 >/dev/null
  fi
  scale=$(player_read settings get global animator_duration_scale)
  python3 - "$scale" <<'PY'
import math,sys
v=float(sys.argv[1]); assert math.isfinite(v) and v>0
PY
  printf '%s\n' "$scale" > "$OUT/animator-active.txt"
  player_offline
  phase player-exact-method
  raw=$(mktemp "$HOME/player045-raw.XXXXXX")
  metrics_raw=$(mktemp "$HOME/player045-metrics.XXXXXX")
  rm -f "$metrics_raw"
  set +e
  (ulimit -f 2048; timeout 900 "${A[@]}" shell am instrument -w -r -e class "$METHOD" \
      -e player_lease_fixture disposable-emulator-only -e player_lease_owner "$nonce" \
      -e player_lease_fingerprint "$player_fp" \
      "$PKG.test/androidx.test.runner.AndroidJUnitRunner" > "$raw" 2>&1)
  rc=$?
  set -e
  printf '%s\n' "$rc" > "$OUT/instrumentation.exit"
  mkdir "$OUT/player-lease045"
  optional_raw=$(mktemp "$HOME/player045-scroll.XXXXXX"); rm -f "$optional_raw"
  copied_bytes=0
  copy_failed=0
  # Partial failure evidence is still static and sanitized. No guest listing,
  # no raw book/prefs/DB/nonce. No source TXT pull.
  player_copy lease-metrics.txt 262144 "$metrics_raw" || copy_failed=1
  for name in dock-stable.png dock-stable-repeat.png chapter-sheet-stable.png chapter-sheet-cancelled.png chapter-sheet-committed-dock.png rate-modal-stable.png rate-closed-dock.png;do
    player_copy "$name" 16777216 "$OUT/player-lease045/$name" || copy_failed=1
  done
  player_copy dock-real-text-scrolled.png 16777216 "$optional_raw" || copy_failed=1
  set +e
  python3 "$(dirname "${BASH_SOURCE[0]}")/verify-player-lease045.py" "$raw" "$rc" "$metrics_raw" "$OUT" "$copy_failed" "$optional_raw"
  verifier_rc=$?
  set -e
  rm -f -- "$raw" "$metrics_raw" "$optional_raw";raw=;metrics_raw=;optional_raw=
  player_offline
  printf '%s\n' POST_INSTRUMENTATION_OFFLINE_VERIFIED > "$OUT/offline-after.txt"
  test "$verifier_rc" = 0
  test "$(timeout 8 "${A[@]}" exec-out run-as "$PKG" cat "$marker" 2>/dev/null)" = "$nonce"
  player_restore_animation
  player_offline
  printf '%s\n' PLAYER_045_STABLE_MACHINE_WITNESS_COMPLETE > "$OUT/inner-status.txt"
}
