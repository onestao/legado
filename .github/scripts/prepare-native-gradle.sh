#!/usr/bin/env bash
# Retry exactly once on the known transient KSP plugin-resolution failure,
# never a test, compilation failure, or gate result. Do not change versions.
set -euo pipefail
log="$(mktemp "${RUNNER_TEMP:-/tmp}/native-gradle-prepare.XXXXXX")"
trap 'rm -f "$log"' EXIT
set +e
./gradlew "$@" 2>&1 | tee "$log"
status=${PIPESTATUS[0]}
set -e
if (( status == 0 )); then exit 0; fi
if ! grep -Fq "UnknownPluginException: Plugin [id: 'com.google.devtools.ksp', version: '2.3.7', apply: false] was not found" "$log"; then
  exit "$status"
fi
if grep -Eq '^> Task .* FAILED$|^e: .*\.kt:' "$log"; then
  exit "$status"
fi
echo 'Retrying native resource preparation once after KSP plugin-resolution failure; versions unchanged.'
sleep 10
./gradlew "$@" --refresh-dependencies
