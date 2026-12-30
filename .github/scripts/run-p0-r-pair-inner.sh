#!/usr/bin/env bash
# Only invoked by the isolated host runner; both guests separately created.
set -euo pipefail
umask 077
[[ $GITHUB_ACTIONS == true && $PKG == io.legado.app.tts.test ]]
GATE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)
SERIAL=emulator-5554
export ANDROID_SERIAL=$SERIAL
A=(adb -s "$SERIAL")
netns() {
  local links
  links=$(ip -o link show)
  test "$(wc -l <<< "$links")" = 1
  grep -Eq '^[0-9]+: lo:' <<< "$links"
  test -z "$(ip -4 route show)"
  test -z "$(ip -6 route show)"
}
netns
base=$(mktemp -d "$HOME/p0-r-private-XXXXXX")
trap 'rm -rf -- "$base"' EXIT
for OWNER in A B; do
  export OWNER
  export ROOT_OUT="$OUT"
  export GUEST_OUT="$OUT/$OWNER"
  mkdir "$GUEST_OUT"
  netns
  # AVD/user/emulator homes cannot be reused; no data image cloning or snapshots.
  export ANDROID_USER_HOME="$base/$OWNER"
  export ANDROID_EMULATOR_HOME="$base/$OWNER"
  export ANDROID_AVD_HOME="$base/$OWNER/avd"
  mkdir -p "$ANDROID_AVD_HOME"
  export PRIVATE="$base"
  bash "$GATE/run-p0-r-one-guest.sh"
  netns
  # Confirm exact processes gone, no listening guest/ADB endpoints before B.
  ! pgrep -u "$(id -u)" -f "^$EMU .*p0_r_api36_$OWNER" >/dev/null
  test ! -e "$ANDROID_USER_HOME"
done
test "$(cat "$OUT/A/boot-id.txt")" != "$(cat "$OUT/B/boot-id.txt")"
test "$(cat "$OUT/A/status.txt")" = SOURCE_COMPLETE
test "$(cat "$OUT/B/status.txt")" = TARGET_100_CURRENT_COMPLETE
printf '%s\n' PASS_P0_R_PAIR_INNER_ONLY > "$OUT/inner-status.txt"
