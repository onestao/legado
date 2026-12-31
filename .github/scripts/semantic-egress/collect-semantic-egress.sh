#!/usr/bin/env bash
# Source ONLY in exact preinstall disposable runner after existing source/image
# qualification, host namespace construction, radio preparation and unique ADB.
# This function collects read-only facts; never changes a route/radio or installs.
semantic_no_external_egress() (
  set -euo pipefail
  [[ ${SEMANTIC_EPHEMERAL_GATE:-} == 1 && ${GITHUB_ACTIONS:-} == true &&
     ${PKG:-} == io.legado.app.tts.test && ${SERIAL:-} == emulator-5554 &&
     ${M3D_FIXTURE:-} =~ ^(p0-b-legacy|player-lease045)$ ]]
  [[ ${PID:-} =~ ^[0-9]+$ && -n ${ANDROID_SDK_ROOT:-} && -d "$OUT" && ! -L "$OUT" ]]
  umask 077
  here=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
  evidence=$(mktemp -d "$OUT/semantic-no-egress.XXXXXX")
  trap 'rc=$?; if ((rc!=0)); then printf "%s\n" HOLD_SEMANTIC_NO_EGRESS_NOT_PROVED > "$evidence/status.txt"; fi' EXIT
  # Parent offline() retains all its main-table/host/serial/radio airplane checks.
  # Invoke this function standalone, not as an if/|| predicate (errexit).
  # The historical stricter all-table-no-default guard is NOT invoked here,
  # nor changed. The result is a separate non-release diagnostic only.
  offline
  cp "$OUT/sdk-image-sha256.txt" "$evidence/image-sha256.txt"
  # The existing parent must have already cryptographically verified image.
  bounded() {
    local name=$1; shift
    local tmp="$evidence/$name"
    timeout 12 "$@" | head -c 65537 > "$tmp" || return 1
    [[ $(wc -c < "$tmp") -le 65536 ]]
  }
  guest() { local n=$1;shift; bounded "$n" "${A[@]}" shell "$@"; sed -i 's/\r$//' "$evidence/$n"; }
  serials=$(timeout 8 adb devices | awk 'NR>1 && $2=="device"{print $1}') || exit 1
  [[ "$serials" == "$SERIAL" ]]
  guest fingerprint.txt getprop ro.build.fingerprint
  guest guest-api.txt getprop ro.build.version.sdk
  guest guest-qemu.txt getprop ro.kernel.qemu
  guest guest-abi64.txt getprop ro.product.cpu.abilist64
  guest guest-user.txt am get-current-user
  guest guest-boot-id.txt cat /proc/sys/kernel/random/boot_id
  [[ $(cat "$evidence/guest-boot-id.txt") == "${SEMANTIC_BOOT_ID:-${mig_boot:-${player_boot:-MISSING}}}" ]]
  guest radio-airplane.txt settings get global airplane_mode_on
  guest radio-wifi.txt settings get global wifi_on
  guest radio-mobile.txt settings get global mobile_data
  # Record only actual service/default predicates, not unrelated connectivity data.
  wifi_status=$(timeout 8 "${A[@]}" shell cmd wifi status | head -c 65537 | tr -d '\r') || exit 1
  connectivity=$(timeout 12 "${A[@]}" shell dumpsys connectivity | head -c 65537 | tr -d '\r') || exit 1
  ((${#wifi_status}<=65536 && ${#connectivity}<=65536))
  grep '^Wifi is ' <<< "$wifi_status" > "$evidence/radio-wifi-state.txt" || exit 1
  grep '^Active default network:' <<< "$connectivity" > "$evidence/radio-active-default.txt" || exit 1
  [[ $(wc -l < "$evidence/radio-wifi-state.txt") == 1 && $(wc -l < "$evidence/radio-active-default.txt") == 1 ]]
  unset wifi_status connectivity
  bounded adb-forward.txt adb forward --list
  bounded adb-reverse.txt "${A[@]}" reverse --list
  guest guest-addresses.txt ip -o addr show
  guest guest-ipv4-routes.txt ip -4 route show table all
  guest guest-ipv6-routes.txt ip -6 route show table all
  # This alternative is only for a known literal-gate HOLD, not for silently
  # replacing or calling the original assertion successful.
  grep -Eq '^([a-z]+ )?default([[:space:]]|$)' "$evidence/guest-ipv4-routes.txt" "$evidence/guest-ipv6-routes.txt"
  printf '%s\n' HOLD_LITERAL_ALL_TABLE_DEFAULT_PRESENT > "$evidence/literal-route-gate-status.txt"
  guest guest-ipv4-rules.txt ip -4 rule show
  guest guest-ipv6-rules.txt ip -6 rule show
  # Prefer supported iproute2 JSON kernel link-info. A command failure is not
  # success; fallback requires a previously vetted, staged exact binary.
  if bounded guest-links-ip-json.json "${A[@]}" shell ip -j -d link show 2>"$evidence/link-command.err"; then
    [[ $(wc -c < "$evidence/guest-links-ip-json.json") -le 65536 ]]
    # Nonempty exact JSON list with required link kind or fallback probe.
    if ! python3 - "$evidence/guest-links-ip-json.json" <<'PY'
import json,sys
x=json.load(open(sys.argv[1])); assert isinstance(x,list) and any(
    a.get('ifname')=='dummy0' and a.get('linkinfo',{}).get('info_kind')=='dummy' for a in x)
PY
    then : > "$evidence/link-probe-required.txt"; fi
  else : > "$evidence/link-probe-required.txt"; fi
  if [[ -e "$evidence/link-probe-required.txt" ]]; then
    # No push/chmod/root/other guest mutation in this diagnostic. Root may
    # separately stage reviewed synthetic probe only in disposable guest.
    [[ ${SEMANTIC_PROBE_OWNED:-0} == 1 && ${SEMANTIC_PROBE_GUEST_PATH:-} == /data/local/tmp/read-link-kind.x86_64 &&
       ${SEMANTIC_PROBE_SHA256:-} =~ ^[a-f0-9]{64}$ &&
       -f "${SEMANTIC_PROBE_HOST_PATH:-MISSING}" && ! -L "$SEMANTIC_PROBE_HOST_PATH" ]]
    [[ $(cat "$OUT/semantic-probe-source-sha256.txt") == 16928ffacad6754e65f2d738483499292fa70a13c6383202c6a19fe7560d54d1 &&
       $(sha256sum "$SEMANTIC_PROBE_HOST_PATH" | awk '{print $1}') == "$SEMANTIC_PROBE_SHA256" ]]
    timeout 8 "${A[@]}" shell test -f "$SEMANTIC_PROBE_GUEST_PATH"
    [[ $(timeout 8 "${A[@]}" shell readlink -f "$SEMANTIC_PROBE_GUEST_PATH" | tr -d '\r') == "$SEMANTIC_PROBE_GUEST_PATH" ]]
    guest link-probe-sha256.txt sha256sum "$SEMANTIC_PROBE_GUEST_PATH"
    [[ $(awk '{print $1}' "$evidence/link-probe-sha256.txt") == "$SEMANTIC_PROBE_SHA256" ]]
    guest guest-links-netlink.tsv "$SEMANTIC_PROBE_GUEST_PATH"
  fi
  bounded host-links.txt ip -o link show
  bounded host-addresses.txt ip -o addr show
  bounded host-ipv4-routes.txt ip -4 route show table all
  bounded host-ipv6-routes.txt ip -6 route show table all
  bounded host-ipv4-rules.txt ip -4 rule show
  bounded host-ipv6-rules.txt ip -6 rule show
  bounded host-inet-sockets.txt ss -H -a -n -t -u -p
  bounded host-unix-sockets.txt ss -H -a -n -x -p
  python3 "$here/verify-host-sockets.py" "$evidence" "$PID" "$ANDROID_SDK_ROOT" "$HOME"
  python3 "$here/verify-semantic-egress.py" "$evidence" | tee "$evidence/status.txt"
)
