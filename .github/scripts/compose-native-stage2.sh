#!/usr/bin/env bash
# Real, resource-backed Robolectric tests of the migrated Activities. Each
# method gets an isolated Gradle Test worker, not an emulator/GPU claim.
set -euo pipefail
test "${GITHUB_REF_NAME}" = compose
test "$R2_TEST_PUSH" = true
test -x "${JAVA_HOME}/bin/java"
test -x "${NATIVE_QA_JAVA_HOME}/bin/java"
mkdir -p compose-native-stage2-results
RESULT_DIR="$PWD/compose-native-stage2-results"
test -d "$RESULT_DIR"
"$JAVA_HOME/bin/java" -version 2>&1 | tee "$RESULT_DIR/gradle-java.txt"
"$NATIVE_QA_JAVA_HOME/bin/java" -version 2>&1 | tee "$RESULT_DIR/test-java.txt"
grep -Eq 'version "17([."]|$)' "$RESULT_DIR/gradle-java.txt"
grep -Eq 'version "21([."]|$)' "$RESULT_DIR/test-java.txt"
printf 'head=%s\nversion_code=%s\nversion_name=%sdebug\nabi=%s\nresources=true\n' \
  "$GITHUB_SHA" "$R2_VERSION_CODE" "$R2_VERSION_NAME" arm64-v8a > "$RESULT_DIR/identity.txt"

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
)
XML_DIR="$PWD/app/build/test-results/testAppDebugUnitTest"
# Explicit single app test task and same build identity as the delivered APK.
# Changing --tests and preview output plus removing that task's prior XML
# prevents stale result reuse. Reuse the Gradle daemon/configuration/compiled
# inputs; the Test task launches a fresh worker for each distinct invocation.
ARGS=(
  :app:testAppDebugUnitTest
  --no-build-cache -Pkotlin.incremental=false
  -PnativeQaResources=true
  "-Porg.gradle.java.installations.paths=$NATIVE_QA_JAVA_HOME"
  --daemon --max-workers=2 --stacktrace
  -Pabi=arm64-v8a
  "-PVERSION_NAME=$R2_VERSION_NAME"
  "-PVERSION_CODE=$R2_VERSION_CODE"
  -PRELEASE_STORE_FILE=ci-debug.keystore
  -PRELEASE_STORE_PASSWORD=legado-ci-debug
  -PRELEASE_KEY_ALIAS=legado-ci-debug
  -PRELEASE_KEY_PASSWORD=legado-ci-debug
  -Dorg.gradle.jvmargs="-XX:+UseParallelGC -Xmx4g -Xms256m -XX:MaxMetaspaceSize=768m -Dfile.encoding=UTF-8"
)
printf 'method\tgradle_exit\tverification_exit\twall_seconds\n' > "$RESULT_DIR/matrix.tsv"
failed=0; no_xml=0; ran=0
for item in "${METHODS[@]}"; do
  out="$RESULT_DIR/$item"
  mkdir -p "$out"/{xml,previews}
  if [ "$no_xml" = 1 ]; then
    printf '%s\tNOT_RUN\tNOT_RUN\t0\n' "$item" >> "$RESULT_DIR/matrix.tsv"
    continue
  fi
  test "$XML_DIR" = "$PWD/app/build/test-results/testAppDebugUnitTest"
  # Disposable, precisely named CI result directory only (no build caches).
  if [ -d "$XML_DIR" ]; then
    find "$XML_DIR" -maxdepth 1 -type f -name 'TEST-*.xml' -delete
  fi
  class="${item%.*}"
  method="${item##*.}"
  deadline=150
  if [ "$ran" = 0 ]; then deadline=360; fi
  started=$(date +%s)
  set +e
  timeout --signal=TERM --kill-after=15 "${deadline}s" ./gradlew "${ARGS[@]}" \
    "-PnativeQaPreviewDir=$out/previews" --tests "$prefix.$item" 2>&1 | tee "$out/gradle.log"
  status=("${PIPESTATUS[@]}")
  set -e
  gradle_status="${status[0]}"
  if [ "${status[1]}" != 0 ] && [ "$gradle_status" = 0 ]; then gradle_status="${status[1]}"; fi
  # Never count reports left from a previous method. Capture diagnostics even
  # when the worker fails, times out or produces screenshots before failure.
  if [ -d "$XML_DIR" ]; then find "$XML_DIR" -maxdepth 1 -type f -name 'TEST-*.xml' -exec cp {} "$out/xml/" \;; fi
  set +e
  python3 - "$out" "$prefix.$class" "$method" <<'PY' | tee "$out/verification.txt"
import pathlib, sys, xml.etree.ElementTree as ET
folder, expected_class, expected_method = pathlib.Path(sys.argv[1]), sys.argv[2], sys.argv[3]
reports=sorted((folder/'xml').glob('TEST-*.xml'))
if not reports:
    print('FAIL: no fresh JUnit XML, see actual Gradle log')
    sys.exit(3)
tests=[]
for report in reports:
    root=ET.parse(report).getroot()
    tests.extend(root.iter('testcase'))
    for key in ('failures','errors','skipped'):
        if int(root.attrib.get(key,'0')) != 0:
            print('FAIL:',report.name,key,root.attrib[key])
            sys.exit(1)
if len(tests) != 1:
    print('FAIL: expected exactly one executed test, actual',len(tests))
    sys.exit(1)
test=tests[0]
if test.get('classname') != expected_class or test.get('name') != expected_method:
    print('FAIL: unexpected testcase',test.attrib)
    sys.exit(1)
if any(test.find(tag) is not None for tag in ('failure','error','skipped')):
    print('FAIL: failed/error/skipped/assumption')
    sys.exit(1)
images=sorted((folder/'previews').glob('*.png'))
# Actual Activity draw screenshots are part of the native gate, not optional.
if not images:
    print('FAIL: no actual PNG evidence')
    sys.exit(1)
for image in images:
    data=image.read_bytes()
    if not data.startswith(b'\x89PNG\r\n\x1a\n') or len(data)<=1000:
        print('FAIL: invalid screenshot',image.name)
        sys.exit(1)
print('PASS exact executed method',expected_class,expected_method,'screenshots',len(images))
PY
  verified=("${PIPESTATUS[@]}")
  set -e
  verify_status="${verified[0]}"
  if [ "${verified[1]}" != 0 ] && [ "$verify_status" = 0 ]; then verify_status="${verified[1]}"; fi
  printf '%s\t%s\t%s\t%ss\n' "$item" "$gradle_status" "$verify_status" "$(($(date +%s)-started))" >> "$RESULT_DIR/matrix.tsv"
  ran=$((ran+1))
  if [ "$gradle_status" != 0 ] || [ "$verify_status" != 0 ]; then failed=1; fi
  # Missing XML indicates setup/compilation/infrastructure failure: do not
  # waste another 13 invocations until that cause has been reviewed.
  if [ "$verify_status" = 3 ]; then no_xml=1; fi
done
cat "$RESULT_DIR/matrix.tsv"
test "$ran" = 14
test "$failed" = 0
