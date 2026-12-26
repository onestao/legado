#!/usr/bin/env bash
# Real, resource-backed Robolectric tests of the migrated Activities. Each
# method gets an isolated Gradle Test worker, not an emulator/GPU claim.
set -euo pipefail
test "$R2_TEST_PUSH" = true
test -x "${JAVA_HOME}/bin/java"
test -x "${NATIVE_QA_JAVA_HOME}/bin/java"
test -x "${NATIVE_QA_JAVA_HOME}/bin/jcmd"
# Default is the unchanged exact 18-method Stage2/3 gate. Other groups are
# explicit new gates, never arbitrary filters or a way to skip existing methods.
test "$#" -le 1
GROUP="${1:-stage2}"
if [ "${GITHUB_REF_NAME}" != compose ]; then
  [[ "${GITHUB_REF_NAME}" = compose-preview || "${GITHUB_REF_NAME}" = compose-preview/* ]]
  python3 .github/scripts/compose-tier.py allow-group "${COMPOSE_TIER_PLAN:?missing verified scoped plan}" "$GROUP"
fi
case "$GROUP" in
  stage2) EXPECTED=18 ;;
  stage4-a) EXPECTED=8 ;;
  stage4-b) EXPECTED=11 ;;
  stage4-c) EXPECTED=12 ;;
  stage4-d) EXPECTED=8 ;;
  stage4-e) EXPECTED=9 ;;
  stage6-a) EXPECTED=6 ;;
  stage6-b) EXPECTED=6 ;;
  stage6-c) EXPECTED=5 ;;
  stage6-d) EXPECTED=6 ;;
  stage6-e) EXPECTED=5 ;;
  stage6-f) EXPECTED=3 ;;
  reader-glass) EXPECTED=7 ;;
  appearance-ui) EXPECTED=13 ;;
  appearance-policy) EXPECTED=10 ;;
  ai-batch-ui) EXPECTED=4 ;;
  provider-preset-ui) EXPECTED=3 ;;
  provider-preset-policy) EXPECTED=13 ;;
  player-catalog-ui) EXPECTED=3 ;;
  engine-archive-ui) EXPECTED=2 ;;
  player-underlap-ui) EXPECTED=3 ;;
  predictive-binding) EXPECTED=8 ;;
  predictive-main) EXPECTED=4 ;;
  predictive-player) EXPECTED=2 ;;
  role-popup-ui) EXPECTED=3 ;;
  predictive-rate) EXPECTED=3 ;;
  predictive-search) EXPECTED=5 ;;
  *) echo "Unknown native gate $GROUP" >&2; exit 2 ;;
esac
RESULT_BASENAME="compose-native-$GROUP-results"
test ! -e "$RESULT_BASENAME" # never accept stale PNG/XML from a prior invocation
mkdir "$RESULT_BASENAME"
RESULT_DIR="$PWD/$RESULT_BASENAME"
if [ "$GROUP" != stage2 ]; then
  test "$(git rev-parse HEAD)" = "$GITHUB_SHA"
fi
test -d "$RESULT_DIR"
"$JAVA_HOME/bin/java" -version 2>&1 | tee "$RESULT_DIR/gradle-java.txt"
"$NATIVE_QA_JAVA_HOME/bin/java" -version 2>&1 | tee "$RESULT_DIR/test-java.txt"
grep -Eq 'version "17([."]|$)' "$RESULT_DIR/gradle-java.txt"
grep -Eq 'version "21([."]|$)' "$RESULT_DIR/test-java.txt"
printf 'head=%s\nversion_code=%s\nversion_name=%sdebug\nabi=%s\nresources=true\n' \
  "$GITHUB_SHA" "$R2_VERSION_CODE" "$R2_VERSION_NAME" arm64-v8a > "$RESULT_DIR/identity.txt"
if [ "$GROUP" != stage2 ]; then printf 'gate=%s\n' "$GROUP" >> "$RESULT_DIR/identity.txt"; fi
python3 .github/scripts/compose-parallel-gate.py identity "$RESULT_DIR/run-identity.json"

# All exact methods reviewed in stage 2. The existing source names are the
# contract: renaming/removing a method must fail, never turn into a skip.
prefix=io.legado.app.ui.book.read.config
METHODS=(
  NativeBgmManagementMigrationTest.materialActualBgmRoomAndScope
  NativeBgmManagementMigrationTest.miuixActualBgmRoomAndScope
  NativeHighlightRuleManageComposeTest.materialManagement
  NativeHighlightRuleManageComposeTest.miuixManagement
  NativeHighlightRuleManageComposeTest.narrowMaterialManagement
  NativeHighlightRuleManageComposeTest.narrowMiuixManagement
  NativeHighlightRuleManageComposeTest.materialFilteredDrag
  NativeHighlightRuleManageComposeTest.miuixFilteredDrag
  NativeHighlightRuleManageComposeTest.materialRecreatedQuery
  NativeParagraphRuleManageComposeTest.materialWideGestureAndBookOrder
  NativeParagraphRuleManageComposeTest.miuixWideGestureAndBookOrder
  NativeParagraphRuleManageComposeTest.materialCompactLoginInMore
  NativeParagraphRuleManageComposeTest.miuixCompactLoginInMore
  NativeParagraphRuleManageComposeTest.materialRecreateKeepsBookScope
  io.legado.app.ui.config.NativeAiProviderDefaultManagementTest.materialActualDefaultAndOrder
  io.legado.app.ui.config.NativeAiProviderDefaultManagementTest.materialActualMultiModelChoice
  io.legado.app.ui.config.NativeAiProviderDefaultManagementTest.miuixActualDefaultAndOrder
  io.legado.app.help.storage.NativeAiProviderBackupRoundTripTest.actualZipRestoresOrderDefaultAndExplicitFollowOverTargetOverride
)
if [ "$GROUP" != stage2 ]; then
  listing="$(python3 .github/scripts/compose-qa-verify.py methods "$GROUP")"
  mapfile -t METHODS <<< "$listing"
fi
# Modern full only: the exact XML-only archive method is independently
# executed in Stage5 shard two using the same resource-backed JDK21 test task.
# Historical/default stage2 still runs 18 and keeps its prior artifact shape.
if [ "$GROUP" = stage2 ] && [ "${COMPOSE_FULL_DEDUP:-0}" = 1 ]; then
  test "$GITHUB_REF_NAME" = compose
  method=io.legado.app.help.storage.NativeAiProviderBackupRoundTripTest.actualZipRestoresOrderDefaultAndExplicitFollowOverTargetOverride
  test "${METHODS[-1]}" = "$method"
  unset 'METHODS[-1]'
  EXPECTED=17
  printf '%s\n' "$method" > "$RESULT_DIR/stage5-dedup-ref.txt"
fi
test "${#METHODS[@]}" = "$EXPECTED"
test "$(printf '%s\n' "${METHODS[@]}" | sort -u | wc -l | tr -d '[:space:]')" = "$EXPECTED"
XML_DIR="$PWD/app/build/test-results/testAppDebugUnitTest"
# Scope standard-stream logging to this one test task, so synthetic fixture
# checkpoints written/flushed by the native tests reach the live log. Avoid
# global --info (which can log arbitrary Gradle process arguments).
cat > "$RESULT_DIR/native-test-logging.gradle" <<'GRADLE_INIT'
allprojects {
    tasks.withType(org.gradle.api.tasks.testing.Test).configureEach { task ->
        if (task.project.path == ':app' && task.name == 'testAppDebugUnitTest') {
            task.testLogging {
                events 'started', 'passed', 'failed', 'skipped', 'standardOut', 'standardError'
                showStandardStreams = true
            }
        }
    }
}
GRADLE_INIT
# Explicit single app test task and same build identity as the delivered APK.
# Changing --tests and preview output plus removing that task's prior XML
# prevents stale result reuse. Reuse the Gradle daemon/configuration/compiled
# inputs; the Test task launches a fresh worker for each distinct invocation.
ARGS=(
  :app:testAppDebugUnitTest
  --init-script "$RESULT_DIR/native-test-logging.gradle"
  --no-build-cache -Pkotlin.incremental=false
  -PnativeQaResources=true
  "-Porg.gradle.java.installations.paths=$NATIVE_QA_JAVA_HOME"
  --daemon --max-workers=2 --stacktrace
  -Pabi=arm64-v8a
  "-PVERSION_NAME=$R2_VERSION_NAME"
  "-PVERSION_CODE=$R2_VERSION_CODE"
  -PRELEASE_STORE_FILE=ci-debug.keystore
  "-PRELEASE_STORE_PASSWORD=${NATIVE_QA_TEST_SIGNING:?missing disposable test keystore configuration}"
  "-PRELEASE_KEY_ALIAS=$NATIVE_QA_TEST_SIGNING"
  "-PRELEASE_KEY_PASSWORD=$NATIVE_QA_TEST_SIGNING"
  -Dorg.gradle.jvmargs="-XX:+UseParallelGC -Xmx4g -Xms256m -XX:MaxMetaspaceSize=768m -Dfile.encoding=UTF-8"
)
# Main shell opt-in belongs only to predictive-main exact methods.
# Predictive groups use the same resource/JDK21 profile and one fresh worker per method.
if [[ "$GROUP" == predictive-* ]]; then
  if [ "$GROUP" = predictive-main ]; then ARGS+=(-PnativeQaMainShell=true)
  else ARGS+=(-PnativeQaMainShell=false); fi
  python3 .github/scripts/compose-parallel-gate.py predictive-profile "$RESULT_DIR/execution-profile.json" "$GROUP"
fi
# On GitHub's disposable runner, recognize only Java Gradle Test Executor
# workers owned by this uid and running inside this exact checkout. Do not
# print process command lines, environment or application data. Record start
# ticks, and use a Linux pidfd for signals so PID reuse cannot hit another job.
worker_processes() {
  python3 - "$PWD" "$@" <<'PY_WORKERS'
import os, pathlib, signal, sys
workspace=pathlib.Path(sys.argv[1]).resolve()
def identity(pid):
    path=pathlib.Path('/proc')/str(pid)
    try:
        if path.stat().st_uid != os.getuid(): return None
        if pathlib.Path(os.readlink(path/'exe')).name != 'java': return None
        cwd=pathlib.Path(os.readlink(path/'cwd')).resolve()
        if not cwd.is_relative_to(workspace): return None
        args=(path/'cmdline').read_bytes().split(b'\0')
        if not any(a in (b'worker.org.gradle.process.internal.worker.GradleWorkerMain',
                         b'org.gradle.process.internal.worker.GradleWorkerMain') for a in args): return None
        if not any(a.startswith(b'Gradle Test Executor ') for a in args): return None
        stat=(path/'stat').read_text().rsplit(')',1)[1].split()
        if stat[0]=='Z': return None
        return stat[19]
    except (OSError,ValueError,IndexError): return None
if len(sys.argv)>2:
    action,pid,ticks=sys.argv[2:]; pid=int(pid)
    if action not in ('TERM','KILL'): raise SystemExit(2)
    if identity(pid)!=ticks: raise SystemExit(0)
    try:
        fd=os.pidfd_open(pid)
        try:
            if identity(pid)==ticks: signal.pidfd_send_signal(fd,getattr(signal,'SIG'+action))
        finally: os.close(fd)
    except ProcessLookupError: pass
else:
    for path in pathlib.Path('/proc').iterdir():
        if path.name.isdecimal():
            ticks=identity(int(path.name))
            if ticks: print(path.name,ticks)
PY_WORKERS
}

# Observe current method only. At most one bounded Thread.print; no heap dump,
# command line or environment. The stack capture starts before GNU timeout.
watch_worker() {
  local out="$1" deadline="$2" began="$3" method="$4" now worker pid ticks
  local dumped=0 exact_audio=0 first=""
  if [ "$GROUP" = stage4-b ] && [[ "$method" = io.legado.app.ui.book.audio.NativeAudioPlayerScreenTest.materialLightActualControlsAndCallbackScopes || "$method" = io.legado.app.ui.book.audio.NativeAudioPlayerScreenTest.miuixDarkActualControlsAndCallbackScopes ]]; then
    exact_audio=1
  fi
  while [ ! -e "$out/gradle-finished" ]; do
    worker=""
    if [ "$exact_audio" = 0 ]; then
      worker="$(worker_processes)"
      if [ -n "$worker" ] && [ ! -e "$out/worker-seen.txt" ]; then
        printf 'Observed exact checkout Gradle Test Executor PID/start ticks (not argv):\n%s\n' "$worker" > "$out/worker-seen.txt"
      fi
    fi
    now=$(date +%s)
    if [ "$dumped" = 0 ] && [ "$((now-began))" -ge "$((deadline-12))" ]; then
      dumped=1
      if [ "$exact_audio" = 1 ]; then
        # Only the known PID recorded by this exact method; no broad process
        # scan or new termination action. Revalidate immediately before jcmd.
        if first="$(python3 .github/scripts/native-qa-known-worker.py "$PWD" "$out" "$method" "$GITHUB_SHA" "$began" 2>"$out/known-worker-diagnostic.txt")" &&
            [ "$first" = "$(python3 .github/scripts/native-qa-known-worker.py "$PWD" "$out" "$method" "$GITHUB_SHA" "$began" 2>>"$out/known-worker-diagnostic.txt")" ]; then
          read -r pid ticks <<< "$first"
          printf 'Verified exact method worker PID/start ticks: %s\n' "$first" >> "$out/known-worker-diagnostic.txt"
          timeout --signal=TERM --kill-after=2 7s "$NATIVE_QA_JAVA_HOME/bin/jcmd" "$pid" Thread.print -l > "$out/thread-dump.txt" 2>&1 || true
        else
          printf 'Fresh exact method worker identity unavailable; no diagnostic attach.\n' > "$out/thread-dump.txt"
        fi
      elif [ -n "$worker" ] && [ "$(wc -l <<< "$worker")" = 1 ]; then
        read -r pid ticks <<< "$worker"
        if grep -Fxq "$pid $ticks" <<< "$(worker_processes)"; then
          timeout --signal=TERM --kill-after=2 7s "$NATIVE_QA_JAVA_HOME/bin/jcmd" "$pid" Thread.print -l             > "$out/thread-dump.txt" 2>&1 || true
        fi
      else
        printf 'No unique verified current Gradle Test Executor at watchdog deadline.\n' > "$out/thread-dump.txt"
      fi
    fi
    sleep 1
  done
}

# A timed-out Gradle client may leave its daemon/test worker alive. Stop the
# job's Gradle daemon and verify every matching worker exited before running
# another method. Only signal still-matching PID/start ticks, never killall.
cleanup_after_abort() {
  local out="$1" stopping=0 workers row pid ticks n
  timeout --signal=TERM --kill-after=3 12s ./gradlew --stop > "$out/gradle-stop.log" 2>&1 || stopping=$?
  for n in 1 2 3; do
    workers="$(worker_processes)" || return 1; [ -z "$workers" ] && break
    sleep 1
  done
  workers="$(worker_processes)" || return 1
  if [ -n "$workers" ]; then
    while read -r pid ticks; do worker_processes TERM "$pid" "$ticks" || return 1; done <<< "$workers"
    for n in 1 2 3; do
      workers="$(worker_processes)" || return 1; [ -z "$workers" ] && break
      sleep 1
    done
  fi
  workers="$(worker_processes)" || return 1
  if [ -n "$workers" ]; then
    while read -r pid ticks; do worker_processes KILL "$pid" "$ticks" || return 1; done <<< "$workers"
    for n in 1 2 3; do
      workers="$(worker_processes)" || return 1; [ -z "$workers" ] && break
      sleep 1
    done
  fi
  workers="$(worker_processes)" || return 1
  printf 'gradle_stop_exit=%s\nremaining_current_checkout_workers=%s\n' "$stopping" "$(grep -c . <<< "$workers" || true)" > "$out/cleanup.txt"
  [ "$stopping" = 0 ] && [ -z "$workers" ]
}

printf 'method\tgradle_exit\tverification_exit\twall_seconds\toutcome\n' > "$RESULT_DIR/matrix.tsv"
failed=0; block_remaining=""; ran=0
for item in "${METHODS[@]}"; do
  out="$RESULT_DIR/$item"
  mkdir -p "$out"/{xml,previews}
  if [ -n "$block_remaining" ]; then
    printf '%s\tNOT_RUN\tNOT_RUN\t0\t%s\n' "$item" "$block_remaining" >> "$RESULT_DIR/matrix.tsv"
    continue
  fi
  # Any prior worker is an infrastructure blocker, not a belonging method
  # process. Don't touch an unaccounted worker or let it write new test XML.
  if ! prior_workers="$(worker_processes)" || [ -n "$prior_workers" ]; then
    block_remaining=NOT_RUN_WORKER_NOT_CLEAN
    failed=1
    printf '%s\tNOT_RUN\tNOT_RUN\t0\t%s\n' "$item" "$block_remaining" >> "$RESULT_DIR/matrix.tsv"
    continue
  fi
  test "$XML_DIR" = "$PWD/app/build/test-results/testAppDebugUnitTest"
  if [ -d "$XML_DIR" ]; then
    find "$XML_DIR" -maxdepth 1 -type f -name 'TEST-*.xml' -delete
  fi
  class="${item%.*}"
  method="${item##*.}"
  deadline=150
  if [[ "$class" == io.legado.app.* ]]; then
    qualified_class="$class"
    # Added methods use already-compiled inputs; keep the existing 50-minute gate.
    deadline=120
  else
    qualified_class="$prefix.$class"
  fi
  if [ "$ran" = 0 ]; then deadline=360; fi
  started=$(date +%s)
  # Redirect rather than leave a tee pipe open after a hung child times out.
  # A separate reader follows the file while the current launcher is alive.
  : > "$out/gradle.log"
  timeout --signal=TERM --kill-after=15 "${deadline}s" ./gradlew "${ARGS[@]}"     "-PnativeQaPreviewDir=$out/previews" --tests "$qualified_class.$method" > "$out/gradle.log" 2>&1 &
  launcher=$!
  tail --pid="$launcher" --sleep-interval=1 -n +1 -f "$out/gradle.log" &
  log_reader=$!
  watch_worker "$out" "$deadline" "$started" "$qualified_class.$method" &
  watchdog=$!
  if wait "$launcher"; then gradle_status=0; else gradle_status=$?; fi
  touch "$out/gradle-finished"
  watchdog_status=0
  wait "$watchdog" || watchdog_status=$?
  # tail follows only this exact timeout launcher, never the Gradle daemon.
  wait "$log_reader" || tail -n 60 "$out/gradle.log"
  cleanup_ok=1
  after_workers=""
  after_workers="$(worker_processes)" || cleanup_ok=0
  # Normal failure still has fresh XML. Aborted/missing-XML workers could
  # leave the daemon busy or finish writing old reports after next method.
  if [ "$gradle_status" = 124 ] || [ "$gradle_status" = 137 ] ||
      [ -n "$after_workers" ] ||
      [ -z "$(find "$XML_DIR" -maxdepth 1 -type f -name 'TEST-*.xml' -print -quit 2>/dev/null || true)" ]; then
    cleanup_after_abort "$out" || cleanup_ok=0
  fi
  # Never count reports left from a previous method. Capture diagnostics even
  # when the worker fails, times out or produces screenshots before failure.
  if [ -d "$XML_DIR" ]; then find "$XML_DIR" -maxdepth 1 -type f -name 'TEST-*.xml' -exec cp {} "$out/xml/" \;; fi
  set +e
  python3 .github/scripts/compose-qa-verify.py native "$out" "$qualified_class" "$method" "$GROUP" 2>&1 | tee "$out/verification.txt"
  verified=("${PIPESTATUS[@]}")
  set -e
  verify_status="${verified[0]}"
  if [ "${verified[1]}" != 0 ] && [ "$verify_status" = 0 ]; then verify_status="${verified[1]}"; fi
  worker_or_rendered=0
  if [ -s "$out/worker-seen.txt" ] || python3 - "$out" <<'PY_EVIDENCE'
from pathlib import Path
import sys
for f in (Path(sys.argv[1])/'previews').glob('*.png'):
    if f.stat().st_size>1000 and f.read_bytes()[:8]==b'\x89PNG\r\n\x1a\n': sys.exit(0)
sys.exit(1)
PY_EVIDENCE
  then worker_or_rendered=1; fi
  outcome=PASS
  if [ "$cleanup_ok" != 1 ] || [ "$watchdog_status" != 0 ]; then
    outcome=CLEANUP_FAILED
    block_remaining=NOT_RUN_WORKER_NOT_CLEAN
  elif [ "$verify_status" = 3 ]; then
    if [ "$worker_or_rendered" = 1 ]; then
      if [ "$gradle_status" = 124 ] || [ "$gradle_status" = 137 ]; then outcome=TIMEOUT_NO_XML
      else outcome=WORKER_NO_XML; fi
      # Actual native work occurred; this test fails, but unrelated methods
      # still run after the verified cleanup. Never confuse a PNG with PASS.
    elif [ "$gradle_status" != 0 ] &&
        grep -Eq '^> Task .* FAILED$|(^|[[:space:]])(Could not resolve|Could not determine|Could not configure|Could not install|Could not initialize|Could not start|SDK location not found|Java installation not found)' "$out/gradle.log"; then
      outcome=SETUP_FAILED
      block_remaining=NOT_RUN_SETUP_FAILED
    elif { [ "$gradle_status" = 124 ] || [ "$gradle_status" = 137 ]; } &&
        ! grep -Eq '^> Task :app:testAppDebugUnitTest([[:space:]]|$)' "$out/gradle.log" &&
        grep -Eq '^> Task |^> Configure project |^Starting a Gradle Daemon' "$out/gradle.log"; then
      outcome=SETUP_TIMEOUT
      block_remaining=NOT_RUN_SETUP_TIMEOUT
    else outcome=NO_XML_UNCLASSIFIED; fi
  elif [ "$gradle_status" = 124 ] || [ "$gradle_status" = 137 ]; then outcome=TIMEOUT
  elif [ "$gradle_status" != 0 ] || [ "$verify_status" != 0 ]; then outcome=TEST_FAILED
  fi
  printf '%s\t%s\t%s\t%ss\t%s\n' "$item" "$gradle_status" "$verify_status" "$(($(date +%s)-started))" "$outcome" >> "$RESULT_DIR/matrix.tsv"
  ran=$((ran+1))
  if [ "$outcome" != PASS ]; then failed=1; fi
done
cat "$RESULT_DIR/matrix.tsv"
test "$ran" = "$EXPECTED"
test "$failed" = 0
