#!/usr/bin/env bash
# Separate TEST-ONLY lifecycle. Requires exact reviewed fresh guest, host
# namespace and OFFLINE radio proof from alternate runner; never source on
# a user's normal device. No route/interface mutation. The only guest mutation
# is the exact synthetic executable, and cleanup validates its bytes first.
semantic_probe_build_and_stage() {
  [[ ${SEMANTIC_EPHEMERAL_GATE:-} == 1 && ${GITHUB_ACTIONS:-} == true &&
     ${PKG:-} == io.legado.app.tts.test && ${SERIAL:-} == emulator-5554 &&
     ${M3D_FIXTURE:-} =~ ^(p0-b-legacy|player-lease045)$ ]] || return 1
  local here source srcsha fingerprint boot wifi mobile wifi_state active unique
  here=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd) || return 1
  source="$here/read-link-kind.c"
  srcsha=16928ffacad6754e65f2d738483499292fa70a13c6383202c6a19fe7560d54d1
  [[ $(sha256sum "$source" | awk '{print $1}') == "$srcsha" ]] || return 1
  # No data sent to user device. This read-only helper can be staged only on
  # exact ephemeral emulator after basic network/image identity admission.
  offline
  fingerprint=$(timeout 8 "${A[@]}" shell getprop ro.build.fingerprint | tr -d '\r') || return 1
  boot=$(timeout 8 "${A[@]}" shell cat /proc/sys/kernel/random/boot_id | tr -d '\r') || return 1
  wifi=$(timeout 8 "${A[@]}" shell settings get global wifi_on | tr -d '\r') || return 1
  mobile=$(timeout 8 "${A[@]}" shell settings get global mobile_data | tr -d '\r') || return 1
  wifi_state=$(timeout 8 "${A[@]}" shell cmd wifi status | tr -d '\r' | grep '^Wifi is ') || return 1
  active=$(timeout 12 "${A[@]}" shell dumpsys connectivity | tr -d '\r' | grep '^Active default network:') || return 1
  unique=$(timeout 8 adb devices | awk 'NR>1 && $2=="device"{print $1}') || return 1
  [[ "$fingerprint" == Android/sdk_phone64_x86_64/emu64x:16/BE2A.250530.026.D1/13818094:userdebug/test-keys &&
     "$boot" == "${SEMANTIC_BOOT_ID:-${mig_boot:-${player_boot:-MISSING}}}" && "$unique" == "$SERIAL" &&
     "$wifi" == 0 && "$mobile" == 0 && "$wifi_state" == 'Wifi is disabled' && "$active" == 'Active default network: none' ]] || return 1
  [[ $(awk 'NR==1{print $1}' "$OUT/sdk-image-sha256.txt") == e1b9d9fb665001ef27b16e57d8762a2d54aec6bff617e17506edb8676667b9da ]] || return 1
  local fwd rev
  fwd=$(timeout 8 adb forward --list) || return 1
  rev=$(timeout 8 "${A[@]}" reverse --list) || return 1
  [[ -z "$fwd" && -z "$rev" ]] || return 1
  local packages e
  packages=$(timeout 12 "${A[@]}" shell pm list packages) || return 1
  if grep -Eq '^package:io\.legado\.app(\.|$)' <<< "$packages"; then return 1; fi
  # Independently prove known host process/namespace/socket ownership BEFORE
  # staging even the read-only synthetic probe.
  e=$(mktemp -d "$OUT/semantic-probe-stage-host.XXXXXX") || return 1
  timeout 8 ss -H -a -n -t -u -p | head -c 65537 > "$e/host-inet-sockets.txt" || return 1
  timeout 8 ss -H -a -n -x -p | head -c 65537 > "$e/host-unix-sockets.txt" || return 1
  [[ $(wc -c < "$e/host-inet-sockets.txt") -le 65536 &&
     $(wc -c < "$e/host-unix-sockets.txt") -le 65536 ]] || return 1
  python3 "$here/verify-host-sockets.py" "$e" "$PID" "$ANDROID_SDK_ROOT" "$HOME" || return 1
  # Build only on the local runner. No download or arbitrary remote binary.
  SEMANTIC_PROBE_HOST_DIR=$(mktemp -d "$HOME/semantic-probe.XXXXXX") || return 1
  SEMANTIC_PROBE_HOST_PATH="$SEMANTIC_PROBE_HOST_DIR/read-link-kind.x86_64"
  gcc --version | head -1 > "$OUT/semantic-probe-compiler.txt"
  gcc -std=c11 -static -O2 -Wall -Wextra -Werror -fstack-protector-strong -D_FORTIFY_SOURCE=2     -Wl,-z,relro,-z,now -o "$SEMANTIC_PROBE_HOST_PATH" "$source" || return 1
  file "$SEMANTIC_PROBE_HOST_PATH" | grep -E 'ELF 64-bit .*x86-64.*statically linked' > "$OUT/semantic-probe-elf.txt" || return 1
  SEMANTIC_PROBE_SHA256=$(sha256sum "$SEMANTIC_PROBE_HOST_PATH" | awk '{print $1}') || return 1
  SEMANTIC_PROBE_GUEST_PATH=/data/local/tmp/read-link-kind.x86_64
  printf '%s\n' "$srcsha" > "$OUT/semantic-probe-source-sha256.txt"
  printf '%s\n' "$SEMANTIC_PROBE_SHA256" > "$OUT/semantic-probe-built-sha256.txt"
  # Refuse preexisting file or symlink, then push only this reviewed test file.
  timeout 8 "${A[@]}" shell test '!' -e "$SEMANTIC_PROBE_GUEST_PATH" || return 1
  timeout 8 "${A[@]}" shell test '!' -L "$SEMANTIC_PROBE_GUEST_PATH" || return 1
  timeout 12 "${A[@]}" push "$SEMANTIC_PROBE_HOST_PATH" "$SEMANTIC_PROBE_GUEST_PATH" || return 1
  # Exact SHA/canonical file before setting executable bit; unknown file is
  # never executed. On push failure, dispose of whole fresh guest.
  local got canonical
  got=$(timeout 8 "${A[@]}" shell sha256sum "$SEMANTIC_PROBE_GUEST_PATH" | tr -d '\r' | awk '{print $1}') || return 1
  canonical=$(timeout 8 "${A[@]}" shell readlink -f "$SEMANTIC_PROBE_GUEST_PATH" | tr -d '\r') || return 1
  [[ "$got" == "$SEMANTIC_PROBE_SHA256" && "$canonical" == "$SEMANTIC_PROBE_GUEST_PATH" ]] || return 1
  timeout 8 "${A[@]}" shell test -f "$SEMANTIC_PROBE_GUEST_PATH" || return 1
  timeout 8 "${A[@]}" shell test '!' -L "$SEMANTIC_PROBE_GUEST_PATH" || return 1
  SEMANTIC_PROBE_OWNED=1
  timeout 8 "${A[@]}" shell chmod 700 "$SEMANTIC_PROBE_GUEST_PATH" || return 1
}
semantic_probe_cleanup() {
  # Only owned exact synthetic file, with canonical path and same bytes.
  if [[ ${SEMANTIC_PROBE_OWNED:-0} == 1 ]];then
    local got canonical
    timeout 8 "${A[@]}" shell test -f "$SEMANTIC_PROBE_GUEST_PATH" || return 1
    timeout 8 "${A[@]}" shell test '!' -L "$SEMANTIC_PROBE_GUEST_PATH" || return 1
    got=$(timeout 8 "${A[@]}" shell sha256sum "$SEMANTIC_PROBE_GUEST_PATH" | tr -d '\r' | awk '{print $1}') || return 1
    canonical=$(timeout 8 "${A[@]}" shell readlink -f "$SEMANTIC_PROBE_GUEST_PATH" | tr -d '\r') || return 1
    [[ "$got" == "$SEMANTIC_PROBE_SHA256" && "$canonical" == "$SEMANTIC_PROBE_GUEST_PATH" ]] || return 1
    timeout 8 "${A[@]}" shell rm "$SEMANTIC_PROBE_GUEST_PATH" || return 1
    timeout 8 "${A[@]}" shell test '!' -e "$SEMANTIC_PROBE_GUEST_PATH" || return 1
    timeout 8 "${A[@]}" shell test '!' -L "$SEMANTIC_PROBE_GUEST_PATH" || return 1
    SEMANTIC_PROBE_OWNED=0
    printf '%s\n' VERIFIED_EXACT_SYNTHETIC_PROBE_REMOVED > "$OUT/semantic-probe-cleanup.txt"
  fi
  # Binary is local in a newly-created private runner folder under the existing
  # disposable HOME. Outer cleanup owns destruction of that exact HOME.
}

semantic_probe_if_needed() {
  # A supported actual JSON link-kind dump avoids staging anything.
  local here evidence
  here=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd) || return 1
  evidence=$(mktemp "$OUT/semantic-link-preflight.XXXXXX.json") || return 1
  if timeout 8 "${A[@]}" shell ip -j -d link show | head -c 65537 > "$evidence" &&
     [[ $(wc -c < "$evidence") -le 65536 ]] &&
     python3 - "$evidence" <<'PYJSON'
import json,sys
rows=json.load(open(sys.argv[1])); assert isinstance(rows,list)
assert any(r.get('ifname')=='dummy0' and r.get('linkinfo',{}).get('info_kind')=='dummy' for r in rows)
PYJSON
  then SEMANTIC_PROBE_OWNED=0; return 0; fi
  semantic_probe_build_and_stage
}
