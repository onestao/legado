#!/usr/bin/env bash
# Sourced before either APK is installed, on exact qualified fresh image.
# Batch11 test admits the independently verified exact official AOSP image.
[[ ${M3D_FIXTURE:-} == p0-b-legacy && ${PKG:-} == io.legado.app.tts.test && ${GITHUB_ACTIONS:-} == true ]]
umask 077
mig_hold(){ printf '%s\n' "$1" | tee "$OUT/migration-hold.txt" "$OUT/device-status.txt" >&2; exit 1; }
mig_read(){ local v; v=$(timeout 8 "${A[@]}" shell "$@" | tr -d '\r') || mig_hold HOLD_MIGRATION_READ_FAILED; printf '%s' "$v"; }
# The reader's actual fixture proved radio-off and no main-table default,
# but its retained evidence still had dummy0 defaults in table 1002.  Do not
# infer the route in this guest, whitelist it, or remove/filter a route.
# Observe actual all-table routes at the same time as the radio predicates.
mig_snapshot(){
  local label=$1 wifi mobile wifi_state active r4 r6 w c
  [[ "$label" =~ ^(before|settle-[1-5])$ ]] || mig_hold HOLD_MIGRATION_SNAPSHOT_LABEL
  wifi=$(mig_read settings get global wifi_on) || mig_hold HOLD_MIGRATION_READ_FAILED
  mobile=$(mig_read settings get global mobile_data) || mig_hold HOLD_MIGRATION_READ_FAILED
  w=$(mig_read cmd wifi status) || mig_hold HOLD_MIGRATION_READ_FAILED
  c=$(mig_read dumpsys connectivity) || mig_hold HOLD_MIGRATION_READ_FAILED
  wifi_state=$(grep '^Wifi is ' <<< "$w") || mig_hold HOLD_MIGRATION_RADIO_UNOBSERVED
  active=$(grep '^Active default network:' <<< "$c") || mig_hold HOLD_MIGRATION_RADIO_UNOBSERVED
  [[ "$wifi_state" != *$'\n'* && "$active" != *$'\n'* ]] || mig_hold HOLD_MIGRATION_RADIO_UNOBSERVED
  r4=$(mig_read ip -4 route show table all) || mig_hold HOLD_MIGRATION_READ_FAILED
  r6=$(mig_read ip -6 route show table all) || mig_hold HOLD_MIGRATION_READ_FAILED
  ((${#r4}<=65536 && ${#r6}<=65536)) || mig_hold HOLD_MIGRATION_ROUTE_OUTPUT_BOUND
  printf '%s\n' "$r4" > "$OUT/guest-ipv4-radio-$label.txt"
  printf '%s\n' "$r6" > "$OUT/guest-ipv6-radio-$label.txt"
  mig_snapshot_default=0
  # Explicit default in any routing table, including typed default routes,
  # is still a HOLD even if the interface is dummy or the route is unreachable.
  if grep -Eq '^[[:space:]]*([a-z]+[[:space:]]+)?default([[:space:]]|$)' <<< "$r4"$'\n'"$r6"; then
    mig_snapshot_default=1
  fi
  mig_snapshot_radio=0
  if [[ "$wifi" == 0 && "$mobile" == 0 && "$wifi_state" == 'Wifi is disabled' && "$active" == 'Active default network: none' ]]; then
    mig_snapshot_radio=1
  fi
  printf '%s\t%s\t%s\t%s\t%s\t%s\n' "$label" "$wifi" "$mobile" "$wifi_state" "$active" "${mig_snapshot_default}" >> "$OUT/radio-route-settle.tsv"
}
mig_route_hold_evidence(){
  # Read-only synthetic guest diagnostics; never change interfaces or rules.
  local v item name
  for item in link rule4 rule6; do
    case "$item" in
      link) v=$(mig_read ip -details link show) || return 1 ;;
      rule4) v=$(mig_read ip -4 rule show) || return 1 ;;
      rule6) v=$(mig_read ip -6 rule show) || return 1 ;;
    esac
    ((${#v}<=65536)) || return 1
    printf '%s\n' "$v" > "$OUT/guest-$item-at-route-hold.txt"
  done
}
mig_offline(){
  local r4 r6 forward reverse
  offline
  test "$(mig_read am get-current-user)" = 0
  test "$(mig_read cat /proc/sys/kernel/random/boot_id)" = "$mig_boot"
  test "$(mig_read getprop ro.build.fingerprint)" = "$mig_fp"
  test "$(mig_read settings get global wifi_on)" = 0
  test "$(mig_read settings get global mobile_data)" = 0
  grep -Fx 'Wifi is disabled' <<< "$(mig_read cmd wifi status)"
  grep -Fx 'Active default network: none' <<< "$(mig_read dumpsys connectivity)"
  r4=$(mig_read ip -4 route show table all)
  r6=$(mig_read ip -6 route show table all)
  if grep -Eq '^[[:space:]]*([a-z]+[[:space:]]+)?default([[:space:]]|$)' <<< "$r4"$'\n'"$r6"; then mig_hold HOLD_MIGRATION_DEFAULT_ROUTE_PRESENT;fi
  forward=$(timeout 8 adb forward --list) || mig_hold HOLD_MIGRATION_FORWARD_CHECK_FAILED
  reverse=$(timeout 8 "${A[@]}" reverse --list) || mig_hold HOLD_MIGRATION_REVERSE_CHECK_FAILED
  test -z "$forward";test -z "$reverse"
}
migration_preinstall(){
  phase migration-fingerprint-before-install
  offline
  mig_fp=$(mig_read getprop ro.build.fingerprint)
  mig_boot=$(mig_read cat /proc/sys/kernel/random/boot_id)
  [[ "$mig_fp" =~ ^[A-Za-z0-9_./:-]{1,256}$ ]] || mig_hold HOLD_MIGRATION_INVALID_FINGERPRINT
  [[ "$mig_boot" =~ ^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$ ]] || mig_hold HOLD_MIGRATION_INVALID_BOOT_ID
  printf '%s\n' "$mig_fp" > "$OUT/actual-fingerprint.txt"
  printf '%s\n' "$mig_boot" > "$OUT/boot-id.txt"
  # EXACT Batch11 Kotlin admission. No MODEL fallback or fingerprint modification.
  # A verified exact official fingerprint is admitted; any mismatch HOLDs before install.
  [[ ${mig_fp,,} == *sdk_gphone* || ${mig_fp,,} == *generic* || "$mig_fp" == "Android/sdk_phone64_x86_64/emu64x:16/BE2A.250530.026.D1/13818094:userdebug/test-keys" ]] || mig_hold HOLD_INCOMPATIBLE_ACTUAL_FINGERPRINT
  test "$(mig_read am get-current-user)" = 0 || mig_hold HOLD_MIGRATION_NONZERO_USER
  timeout 8 "${A[@]}" shell input keyevent 82 >/dev/null
  test "$(mig_read am get-started-user-state 0)" = RUNNING_UNLOCKED || mig_hold HOLD_MIGRATION_USER_NOT_UNLOCKED
  mig_snapshot before
  for key in wifi_on mobile_data; do
    v=$(mig_read settings get global "$key")
    case "$key:$v" in wifi_on:0|wifi_on:1|wifi_on:2|wifi_on:3|wifi_on:null|mobile_data:0|mobile_data:1|mobile_data:null) ;; *) mig_hold HOLD_MIGRATION_UNKNOWN_RADIO;; esac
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
  for attempt in {1..5}; do
    mig_snapshot "settle-$attempt"
    if [[ "$mig_snapshot_radio" == 1 && "$mig_snapshot_default" == 0 ]]; then settled=1;break;fi
    ((attempt==5)) || sleep 1
  done
  if [[ "$settled" != 1 ]]; then
    if [[ "$mig_snapshot_default" == 1 ]]; then
      mig_route_hold_evidence || printf '%s\n' 'HOLD_ROUTE_DIAGNOSTIC_INCOMPLETE' > "$OUT/route-diagnostic-status.txt"
      mig_hold HOLD_MIGRATION_DEFAULT_ROUTE_PRESENT
    fi
    mig_hold HOLD_MIGRATION_RADIO_STATE
  fi
  mig_offline
  printf 'wifi_on=0\nmobile_data=0\nairplane=1\nnetwork=none\nno_forward_reverse\n' > "$OUT/radio-accepted.txt"
}
migration_test(){
  phase migration-owner
  mig_offline
  uid=$(mig_read run-as "$PKG" id -u)
  [[ "$uid" =~ ^[0-9]+$ ]] && ((uid>=10000 && uid<=19999)) || mig_hold HOLD_MIGRATION_UID
  root=$(mig_read run-as "$PKG" readlink -f .)
  [[ "$root" == "/data/user/0/$PKG" || "$root" == "/data/data/$PKG" ]] || mig_hold HOLD_MIGRATION_PRIVATE_ROOT
  marker=knowledge-casting-migration-fixture-owner
  nonce=$(python3 -c 'import secrets; print(secrets.token_hex(24))')
  [[ "$nonce" =~ ^[a-f0-9]{48}$ ]]
  start="knowledge-casting-migration-$nonce.started"
  db="databases/casting-six-migration-$nonce"
  # Never list or read unrelated private files or the target app's own DB.
  # Known exact fixture names are checked for absence/non-symlink only.
  if timeout 8 "${A[@]}" shell run-as "$PKG" test -e databases >/dev/null 2>&1; then
    test "$(mig_read run-as "$PKG" readlink -f databases)" = "$root/databases" || mig_hold HOLD_MIGRATION_DATABASES_CANONICAL
  fi
  timeout 8 "${A[@]}" shell run-as "$PKG" test '!' -L databases >/dev/null 2>&1 || mig_hold HOLD_MIGRATION_DATABASES_SYMLINK
  for f in "$marker" "$start" "$db" "$db-wal" "$db-shm" "$db-journal"; do
    timeout 8 "${A[@]}" shell run-as "$PKG" test '!' -e "$f" >/dev/null 2>&1 || mig_hold HOLD_MIGRATION_FIXTURE_EXISTS
    timeout 8 "${A[@]}" shell run-as "$PKG" test '!' -L "$f" >/dev/null 2>&1 || mig_hold HOLD_MIGRATION_FIXTURE_SYMLINK
  done
  printf '%s' "$nonce" | timeout 10 "${A[@]}" shell -T "run-as $PKG sh -c 'umask 077; test ! -e $marker && test ! -L $marker && cat > $marker'" >/dev/null 2>&1 || mig_hold HOLD_MIGRATION_OWNER_CREATE
  test "$(mig_read run-as "$PKG" readlink -f "$marker")" = "$root/$marker"
  test "$(mig_read run-as "$PKG" stat -c %s "$marker")" = 48
  test "$(timeout 8 "${A[@]}" exec-out run-as "$PKG" cat "$marker" 2>/dev/null)" = "$nonce"
  printf 'UID=%s; regular exact 48-byte marker and unique DB/3 sidecars/start absence verified; nonce not retained\n' "$uid" > "$OUT/owner-verified.txt"
  mig_offline
  phase migration-exact-method
  raw=$(mktemp "$HOME/p0-b-migration-raw.XXXXXX")
  set +e
  (ulimit -f 2048; timeout 600 "${A[@]}" shell am instrument -w -r -e class "$METHOD" \
    -e casting_migration_fixture disposable-emulator-only -e casting_migration_owner "$nonce" \
    -e casting_migration_fingerprint "$mig_fp" \
    "$PKG.test/androidx.test.runner.AndroidJUnitRunner" > "$raw" 2>&1)
  rc=$?
  set -e
  printf '%s\n' "$rc" > "$OUT/instrumentation.exit"
  set +e
  python3 "$(dirname "${BASH_SOURCE[0]}")/verify-p0-b-legacy-method.py" "$raw" "$rc" "$OUT"
  receipt_rc=$?
  set -e
  rm -f -- "$raw";raw=
  mig_offline
  printf '%s\n' POST_INSTRUMENTATION_OFFLINE_VERIFIED > "$OUT/offline-after.txt"
  test "$receipt_rc" = 0
  # Only exact target synthetic marker/started file metadata, no DB extraction.
  timeout 8 "${A[@]}" shell run-as "$PKG" test -f "$start" >/dev/null 2>&1 || mig_hold HOLD_MIGRATION_START_NOT_CONSUMED
  timeout 8 "${A[@]}" shell run-as "$PKG" test '!' -L "$start" >/dev/null 2>&1 || mig_hold HOLD_MIGRATION_START_SYMLINK
  actual=$(timeout 8 "${A[@]}" shell run-as "$PKG" readlink -f "$start" 2>/dev/null | tr -d '\r') || mig_hold HOLD_MIGRATION_START_PATH
  test "$actual" = "$root/$start"
  test "$(timeout 8 "${A[@]}" shell run-as "$PKG" stat -c %s "$start" 2>/dev/null | tr -d '\r')" = 0
  test "$(timeout 8 "${A[@]}" exec-out run-as "$PKG" cat "$marker" 2>/dev/null)" = "$nonce"
  printf '%s\n' EXACT_SYNTHETIC_START_MARKER_CONSUMED > "$OUT/started-verified.txt"
  # Retain the fixture DB only in this owned disposable guest; no guest file pulls or DB deletion.
  printf '%s\n' P0_B_LEGACY_METHOD_PASS_INNER_ONLY > "$OUT/inner-status.txt"
}
