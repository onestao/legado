#!/usr/bin/env bash
# Called under the existing 240s boot deadline, before any app install.
set -euo pipefail
test "${GITHUB_ACTIONS:-}" = true
test "${PKG:-}" = io.legado.app.tts.test
emulator_pid=$1
emulator_log=$2
alive() {
  kill -0 "$emulator_pid" 2>/dev/null || { echo 'Emulator exited before offline guest readiness' >&2; tail -n 100 "$emulator_log" >&2; exit 1; }
}
service_ready() {
  adb shell service check "$1" 2>/dev/null | tr -d '\r' | grep -Fxq "Service $1: found"
}
# An Android 16 guest can report boot_completed while the phone service is
# still registering. Don't start the application or relax network safety.
while :; do
  alive
  if [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ] &&
     service_ready phone && service_ready wifi && service_ready connectivity && service_ready package; then
    # Disable data while the phone service is present, before the airplane
    # transition. A service can still disappear between check and command.
    # Retry only that exact startup race, not other command failures.
    if result=$(adb shell svc data disable 2>&1); then
      printf '%s\n' "$result"
      break
    fi
    printf '%s\n' "$result" >&2
    if ! grep -Fq "Can't find service: phone" <<< "$result"; then exit 1; fi
  fi
  sleep 2
done
adb shell svc wifi disable
adb shell cmd connectivity airplane-mode enable
# Airplane transition and route removal are asynchronous. Require the actual
# offline state (same gates also remain immediately before APK installation).
while :; do
  alive
  airplane=$(adb shell settings get global airplane_mode_on | tr -d '\r')
  route4=$(adb shell ip -4 route show default | tr -d '\r')
  route6=$(adb shell ip -6 route show default | tr -d '\r')
  if [ "$airplane" = 1 ] && [ -z "$route4" ] && [ -z "$route6" ]; then
    printf '%s\n' 'Offline guest ready: airplane mode=1, IPv4/IPv6 default routes absent'
    break
  fi
  sleep 2
done
