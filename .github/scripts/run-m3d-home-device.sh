#!/usr/bin/env bash
# Source-only controlled runner. Caller proves successful integration artifact first.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${GITHUB_REPOSITORY:-} == onestao/legado ]]
export PKG=io.legado.app.tts.test
SDK_ROOT=${ANDROID_SDK_ROOT:-${ANDROID_HOME:?}}
APP=$(realpath "${1:?app APK}"); TEST=$(realpath "${2:?test APK}"); OUT=$(realpath -m "${3:?results}")
GATE_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)
mkdir -p "$OUT"; printf '%s\n' HOLD_OR_FAILURE_SEE_EVIDENCE > "$OUT/device-status.txt"
phase() { printf '%s\n' "$1" | tee "$OUT/phase.txt"; }
phase identity
: "${EXPECTED_SOURCE_SHA:?}" "${EXPECTED_TEST_SOURCE_BLOB:?}" "${EXPECTED_APP_SHA256:?}" "${EXPECTED_TEST_SHA256:?}" "${EXPECTED_APP_BYTES:?}" "${EXPECTED_TEST_BYTES:?}" "${EXPECTED_CERT_SHA256:?}"
[[ $EXPECTED_SOURCE_SHA =~ ^[0-9a-f]{40}$ && $EXPECTED_TEST_SOURCE_BLOB =~ ^[0-9a-f]{40}$ && $EXPECTED_APP_SHA256 =~ ^[0-9a-f]{64}$ && $EXPECTED_TEST_SHA256 =~ ^[0-9a-f]{64}$ ]]
# Existing repository's known CI-debug signer. Do not trust merely matching two arbitrary certificates.
test "$EXPECTED_CERT_SHA256" = d6441f18d3413a81c0e82e51f550c558c5d79213e921b02dec30bd3473d4f2b6
test "$(git rev-parse HEAD)" = "$EXPECTED_SOURCE_SHA"
test "$(git hash-object app/src/androidTest/java/io/legado/app/ui/main/MainChromeInteractiveDeviceTest.kt)" = "$EXPECTED_TEST_SOURCE_BLOB"
test "$(git hash-object .github/scripts/prepare-offline-guest.sh)" = 957337bbfe4dd952c1746b413d202f7556197755
git diff --quiet HEAD -- app/src/androidTest/java/io/legado/app/ui/main/MainChromeInteractiveDeviceTest.kt .github/scripts/prepare-offline-guest.sh
git rev-parse HEAD HEAD^{tree} > "$OUT/candidate-source.txt"
printf '%s  %s\n' "$EXPECTED_APP_SHA256" "$APP" "$EXPECTED_TEST_SHA256" "$TEST" | sha256sum -c - | tee "$OUT/retained-apk-sha256.txt"
test "$(stat -c %s "$APP")" = "$EXPECTED_APP_BYTES"; test "$(stat -c %s "$TEST")" = "$EXPECTED_TEST_BYTES"
phase sdk-tool-inventory
sdk_hold() { printf 'HOLD_SDK_PREFLIGHT: %s\n' "$1" | tee "$OUT/sdk-preflight-error.txt" "$OUT/device-status.txt" >&2; exit 1; }
test -d "$SDK_ROOT" || sdk_hold "SDK root does not exist: $SDK_ROOT"
SDK_ROOT=$(realpath -e "$SDK_ROOT") || sdk_hold 'Cannot resolve SDK root'
if [[ -n ${ANDROID_HOME:-} ]]; then
  home_sdk=$(realpath -e "$ANDROID_HOME") || sdk_hold 'ANDROID_HOME cannot resolve'
  [[ $home_sdk == "$SDK_ROOT" ]] || sdk_hold "ANDROID_HOME disagrees with SDK root: $home_sdk vs $SDK_ROOT"
fi
EMU="$SDK_ROOT/emulator/emulator"; ADB="$SDK_ROOT/platform-tools/adb"
AAPT="$SDK_ROOT/build-tools/37.0.0/aapt"; SIGNER="${AAPT%/*}/apksigner"
record_tool() {
  local p=$1
  if test -x "$p"; then printf 'PRESENT executable %s -> %s\n' "$p" "$(realpath -e "$p")"
  elif test -e "$p" || test -L "$p"; then printf 'PRESENT but not executable or broken symlink %s\n' "$p"
  else printf 'MISSING %s\n' "$p"; fi
}
sdk_inventory() {
  printf 'Resolved SDK_ROOT=%s\nANDROID_HOME=%s\nANDROID_SDK_ROOT=%s\n' "$SDK_ROOT" "${ANDROID_HOME:-unset}" "${ANDROID_SDK_ROOT:-unset}"
  # Glob through directory symlinks; do not require sdkmanager itself to be a regular file.
  for p in "$SDK_ROOT"/cmdline-tools/*/bin/sdkmanager "$SDK_ROOT"/cmdline-tools/*/bin/avdmanager "$EMU" "$ADB" "$AAPT" "$SIGNER"; do record_tool "$p"; done
}
sdk_inventory | tee "$OUT/sdk-tools-before.txt"
select_cmdline_tools() {
  SM=; AVDM=
  local d
  # Official hosted layout is cmdline-tools/latest; accept another installed pair if latest is absent.
  for d in "$SDK_ROOT/cmdline-tools/latest" "$SDK_ROOT"/cmdline-tools/*; do
    if test -x "$d/bin/sdkmanager" && test -x "$d/bin/avdmanager"; then SM="$d/bin/sdkmanager"; AVDM="$d/bin/avdmanager"; return 0; fi
  done
  return 1
}
if ! select_cmdline_tools; then
  phase sdk-cmdline-tools-bootstrap
  printf '%s\n' 'No executable sdkmanager/avdmanager pair in the SDK; bootstrap official Command Line Tools 12.0 only.'
  # Published Google repository2-3.xml Linux package cmdline-tools;12.0.
  B=$(mktemp -d "$RUNNER_TEMP/m3d-cmdline-tools-XXXXXX")
  ZIP="$B/commandlinetools-linux-11076708_latest.zip"
  curl --fail --location --proto '=https' --tlsv1.2 --connect-timeout 15 --max-time 180 --retry 0 \
    'https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip' -o "$ZIP" \
    || sdk_hold 'Official cmdline-tools 12.0 download failed'
  test "$(stat -c %s "$ZIP")" = 153607504 || sdk_hold 'Unexpected cmdline-tools archive size'
  printf '%s  %s\n' d313adb7aedccf6cf0cfca51ec180f0059f5f8f8 "$ZIP" | sha1sum -c - | tee "$OUT/sdk-cmdline-archive-sha1.txt" || sdk_hold 'Unexpected cmdline-tools archive checksum'
  timeout 90 unzip -tq "$ZIP" > "$OUT/sdk-cmdline-archive-test.txt" || sdk_hold 'Invalid cmdline-tools archive'
  mkdir "$B/extract"
  timeout 90 unzip -q "$ZIP" -d "$B/extract" || sdk_hold 'Official cmdline-tools extraction failed'
  test -x "$B/extract/cmdline-tools/bin/sdkmanager" || sdk_hold 'Official cmdline archive lacks sdkmanager'
  test -x "$B/extract/cmdline-tools/bin/avdmanager" || sdk_hold 'Official cmdline archive lacks avdmanager'
  mkdir -p "$SDK_ROOT/cmdline-tools"
  # Only a missing tools pair reaches here; preserve any incomplete installation on this ephemeral runner.
  if test -e "$SDK_ROOT/cmdline-tools/12.0" || test -L "$SDK_ROOT/cmdline-tools/12.0"; then mv "$SDK_ROOT/cmdline-tools/12.0" "$B/previous-12.0"; fi
  mv "$B/extract/cmdline-tools" "$SDK_ROOT/cmdline-tools/12.0" || sdk_hold 'Cannot install official cmdline-tools'
  select_cmdline_tools || sdk_hold 'Still no executable sdkmanager/avdmanager pair'
fi
printf 'Selected sdkmanager=%s\nSelected avdmanager=%s\n' "$SM" "$AVDM" | tee "$OUT/sdk-cmdline-selected.txt"
timeout 45 "$SM" --sdk_root="$SDK_ROOT" --version 2>&1 | tee "$OUT/sdkmanager-version.txt" || sdk_hold 'Selected sdkmanager cannot run'
missing=()
test -x "$EMU" || missing+=('emulator')
test -x "$ADB" || missing+=('platform-tools')
if ! test -x "$AAPT" || ! test -x "$SIGNER"; then missing+=('build-tools;37.0.0'); fi
# Exact one bounded official SDK installation, only for actual absent executable(s).
# No image package, platform upgrade, sdkmanager --update, or retry.
if (( ${#missing[@]} > 0 )); then
  phase sdk-missing-packages
  printf '%s\n' "${missing[@]}" | tee "$OUT/sdk-missing-packages.txt"
  timeout 420 "$SM" --sdk_root="$SDK_ROOT" --channel=0 --install "${missing[@]}" 2>&1 | tee "$OUT/sdk-install.log" || sdk_hold 'Missing official SDK package installation failed or timed out'
else
  printf '%s\n' 'none' | tee "$OUT/sdk-missing-packages.txt"
fi
phase sdk-tool-recheck
sdk_inventory | tee "$OUT/sdk-tools-after.txt"
for f in "$SM" "$AVDM" "$EMU" "$ADB" "$AAPT" "$SIGNER"; do test -x "$f" || sdk_hold "Required SDK tool not executable after preflight: $f"; done
phase apk-signature-identity
for kind in app test; do
  if [[ $kind == app ]]; then f=$APP; else f=$TEST; fi
  "$AAPT" dump badging "$f" > "$OUT/$kind-badging.txt"
  "$SIGNER" verify --print-certs "$f" > "$OUT/$kind-signer.txt"
  test "$(sed -n 's/^.*certificate SHA-256 digest: //p' "$OUT/$kind-signer.txt" | tr '[:upper:]' '[:lower:]' | sort -u)" = "$EXPECTED_CERT_SHA256"
done
grep -F "package: name='$PKG'" "$OUT/app-badging.txt"
grep -Fx "native-code: 'x86_64'" "$OUT/app-badging.txt"
grep -Fx 'application-debuggable' "$OUT/app-badging.txt"
grep -Fx "sdkVersion:'24'" "$OUT/app-badging.txt"
grep -Fx "targetSdkVersion:'36'" "$OUT/app-badging.txt"
grep -F "compileSdkVersion='37'" "$OUT/app-badging.txt"
grep -F "package: name='$PKG.test'" "$OUT/test-badging.txt"
NATIVE=$(grep '^native-code:' "$OUT/test-badging.txt" || true)
[[ -z $NATIVE || $NATIVE == "native-code: 'x86_64'" ]]
"$AAPT" dump xmltree "$TEST" AndroidManifest.xml > "$OUT/test-manifest.txt"
test "$(grep -cE '^[[:space:]]*E: instrumentation([[:space:]]|$)' "$OUT/test-manifest.txt")" = 1
I=$(awk '/^[[:space:]]*E: instrumentation([[:space:]]|$)/ {p=1;next} p && /^[[:space:]]*E: / {p=0} p {print}' "$OUT/test-manifest.txt")
grep -Eq 'android:name\([^)]*\)="androidx\.test\.runner\.AndroidJUnitRunner"' <<< "$I"
grep -Eq 'android:targetPackage\([^)]*\)="io\.legado\.app\.tts\.test"' <<< "$I"
phase emulator-loader
test -c /dev/kvm
if ! test -r /dev/kvm || ! test -w /dev/kvm; then sudo setfacl -m "u:$(id -un):rw" /dev/kvm; fi
test -r /dev/kvm; test -w /dev/kvm
QEMU="$SDK_ROOT/emulator/qemu/linux-x86_64/qemu-system-x86_64"; test -x "$QEMU"
SDK_LOADER="$SDK_ROOT/emulator/lib64/qt/lib:$SDK_ROOT/emulator/lib64/vulkan:$SDK_ROOT/emulator/lib64/gles_angle:$SDK_ROOT/emulator/lib64"
cat /etc/os-release > "$OUT/runner-os.txt"
env LD_LIBRARY_PATH="$SDK_LOADER" ldd "$QEMU" > "$OUT/qemu-ldd-before.txt" 2>&1
env LD_LIBRARY_PATH="$SDK_LOADER" ldd "$EMU" > "$OUT/emulator-ldd-before.txt" 2>&1
loader_hold() { printf 'HOLD_EMULATOR_LOADER: %s\n' "$1" | tee "$OUT/loader-preflight-error.txt" "$OUT/device-status.txt" >&2; exit 1; }
missing_loader=$(awk '/=>[[:space:]]+not found/{print $1}' "$OUT/"*-ldd-before.txt | sort -u)
printf '%s\n' "${missing_loader:-none}" | tee "$OUT/loader-missing-libraries.txt"
if [[ -n "$missing_loader" ]]; then
  test "$missing_loader" = libpulse.so.0 || loader_hold "Unknown missing native libraries: $missing_loader"
  # Actual previous job failed while refreshing every apt index. Resolve only the
  # known Ubuntu Noble amd64 package against official signed main metadata.
  phase loader-libpulse-metadata
  grep -Fxq 'ID=ubuntu' /etc/os-release || loader_hold 'Runner is not Ubuntu'
  grep -Fxq 'VERSION_CODENAME=noble' /etc/os-release || loader_hold 'Runner is not Noble'
  test "$(dpkg --print-architecture)" = amd64 || loader_hold 'Runner is not amd64'
  if dpkg-query -W -f='${Status}\n' libpulse0:amd64 2>/dev/null | grep -Fxq 'install ok installed'; then
    loader_hold 'libpulse0 is installed but loader cannot find it; do not overwrite an unexplained installation'
  fi
  apt-cache policy libpulse0:amd64 | tee "$OUT/libpulse-existing-apt-policy.txt"
  KEYRING=/usr/share/keyrings/ubuntu-archive-keyring.gpg
  command -v gpgv >/dev/null && test -r "$KEYRING" || loader_hold 'Ubuntu archive signature verifier/keyring unavailable'
  BASE=https://archive.ubuntu.com/ubuntu
  L=$(mktemp -d "$RUNNER_TEMP/m3d-libpulse-XXXXXX")
  curl --fail --location --proto '=https' --proto-redir '=https' --tlsv1.2 --connect-timeout 15 --max-time 45 --retry 0 \
    "$BASE/dists/noble-updates/InRelease" -o "$OUT/libpulse-noble-updates.InRelease" || loader_hold 'Cannot fetch official InRelease'
  gpgv --keyring "$KEYRING" "$OUT/libpulse-noble-updates.InRelease" 2>&1 | tee "$OUT/libpulse-release-signature.txt" || loader_hold 'Official InRelease signature verification failed'
  # Parse only clear-signed metadata after successful verification. No trust override.
  python3 - "$OUT/libpulse-noble-updates.InRelease" <<'PYMETA' > "$OUT/libpulse-index-identity.txt"
import datetime,email.utils,pathlib,re,sys
s=pathlib.Path(sys.argv[1]).read_text()
assert s.startswith('-----BEGIN PGP SIGNED MESSAGE-----\n')
s=s.split('\n\n',1)[1].split('\n-----BEGIN PGP SIGNATURE-----',1)[0]
s='\n'.join(x[2:] if x.startswith('- ') else x for x in s.split('\n'))
fields=dict(re.findall(r'^([A-Za-z-]+):[ \t]*(.*?)$',s,re.M))
assert fields['Origin']=='Ubuntu' and fields['Label']=='Ubuntu'
assert fields['Suite']=='noble-updates' and fields['Codename']=='noble' and fields['Version']=='24.04'
now=datetime.datetime.now(datetime.timezone.utc)
date=email.utils.parsedate_to_datetime(fields['Date'])
assert datetime.timedelta(days=-1) <= now-date <= datetime.timedelta(days=7)
if fields.get('Valid-Until'):
    assert now<=email.utils.parsedate_to_datetime(fields['Valid-Until'])
rows=re.findall(r'^ ([0-9a-f]{64})\s+(\d+)\s+main/binary-amd64/Packages\.xz$',s,re.M)
assert len(rows)==1
h,n=rows[0]
assert 0<int(n)<16_000_000
print(h,n)
PYMETA
  read -r ih isize < "$OUT/libpulse-index-identity.txt"
  curl --fail --location --proto '=https' --proto-redir '=https' --tlsv1.2 --connect-timeout 15 --max-time 75 --retry 0 \
    "$BASE/dists/noble-updates/main/binary-amd64/by-hash/SHA256/$ih" -o "$L/Packages.xz" || loader_hold 'Cannot fetch signed main/amd64 by-hash index'
  test "$(stat -c %s "$L/Packages.xz")" = "$isize" || loader_hold 'Signed package index size mismatch'
  printf '%s  %s\n' "$ih" "$L/Packages.xz" | sha256sum -c - | tee "$OUT/libpulse-index-sha256.txt" || loader_hold 'Signed package index SHA mismatch'
  python3 - "$L/Packages.xz" <<'PYPKG' | tee "$OUT/libpulse-package-index-record.txt"
import lzma,sys
rows=[r for r in lzma.open(sys.argv[1],'rt').read().split('\n\n') if r.startswith('Package: libpulse0\n')]
assert len(rows)==1
r=rows[0]
d=dict(line.split(': ',1) for line in r.splitlines() if ': ' in line and not line.startswith(' '))
assert d['Architecture']=='amd64'
assert d['Version']=='1:16.1+dfsg1-2ubuntu10.1'
assert d['Filename']=='pool/main/p/pulseaudio/libpulse0_16.1+dfsg1-2ubuntu10.1_amd64.deb'
assert d['Size']=='292098'
assert d['SHA256']=='b8d52aa6c2f74ae99e749c9f98d6ad2dbf924fd422371ac469725245cdd919fc'
print(r)
PYPKG
  DEB="$L/libpulse0_16.1+dfsg1-2ubuntu10.1_amd64.deb"
  curl --fail --location --proto '=https' --proto-redir '=https' --tlsv1.2 --connect-timeout 15 --max-time 45 --retry 0 \
    "$BASE/pool/main/p/pulseaudio/libpulse0_16.1+dfsg1-2ubuntu10.1_amd64.deb" -o "$DEB" || loader_hold 'Cannot fetch exact official libpulse0 package'
  test "$(stat -c %s "$DEB")" = 292098 || loader_hold 'libpulse0 package size mismatch'
  printf '%s  %s\n' b8d52aa6c2f74ae99e749c9f98d6ad2dbf924fd422371ac469725245cdd919fc "$DEB" | sha256sum -c - | tee "$OUT/libpulse-deb-sha256.txt" || loader_hold 'libpulse0 package SHA mismatch'
  test "$(dpkg-deb -f "$DEB" Package)" = libpulse0 || loader_hold 'Wrong package name'
  test "$(dpkg-deb -f "$DEB" Architecture)" = amd64 || loader_hold 'Wrong package architecture'
  test "$(dpkg-deb -f "$DEB" Version)" = '1:16.1+dfsg1-2ubuntu10.1' || loader_hold 'Wrong package version'
  dpkg-deb -f "$DEB" Package Version Architecture Depends > "$OUT/libpulse-deb-metadata.txt"
  phase loader-libpulse-install
  # Resolve any genuinely missing dependencies using the runner's existing signed apt
  # indexes. No global apt-get update, no untrusted repository/force/dependency bypass.
  OPTS=(--no-install-recommends --no-remove -o Acquire::Retries=0 -o Acquire::http::Timeout=20 -o Acquire::https::Timeout=20 -o APT::Get::AllowUnauthenticated=false -o Acquire::AllowInsecureRepositories=false -o Dpkg::Use-Pty=0)
  timeout 45 sudo apt-get -s "${OPTS[@]}" install "$DEB" 2>&1 | tee "$OUT/libpulse-install-plan.txt" || loader_hold 'Existing apt indexes cannot resolve verified package dependencies'
  if grep -Eq '^Remv |^Inst [^ ]+[[:space:]]+\[' "$OUT/libpulse-install-plan.txt"; then loader_hold 'Package plan unexpectedly removes or upgrades existing packages'; fi
  grep -Eq '^Inst libpulse0(:amd64)? ' "$OUT/libpulse-install-plan.txt" || loader_hold 'No libpulse0 installation in apt plan'
  timeout 120 sudo apt-get -y "${OPTS[@]}" install "$DEB" 2>&1 | tee "$OUT/libpulse-install.log" || loader_hold 'Single bounded verified libpulse0 installation failed'
  dpkg-query -W -f='${Status}|${Version}|${Architecture}\n' libpulse0:amd64 | tee "$OUT/libpulse-package.txt"
  grep -Fxq 'install ok installed|1:16.1+dfsg1-2ubuntu10.1|amd64' "$OUT/libpulse-package.txt" || loader_hold 'Installed libpulse0 identity mismatch'
fi
phase emulator-loader-recheck
env LD_LIBRARY_PATH="$SDK_LOADER" ldd "$QEMU" > "$OUT/qemu-ldd-after.txt"
env LD_LIBRARY_PATH="$SDK_LOADER" ldd "$EMU" > "$OUT/emulator-ldd-after.txt"
if grep -F 'not found' "$OUT/"*-ldd-after.txt; then loader_hold 'Native libraries remain missing after bounded preflight'; fi
"$EMU" -version | tee "$OUT/emulator-version.txt"; "$EMU" -accel-check | tee "$OUT/accel.txt"
"$ADB" version > "$OUT/adb-version.txt"
python3 - "$OUT/emulator-version.txt" <<'PY'
import pathlib,re,sys
s=pathlib.Path(sys.argv[1]).read_text()
m=re.search(r'Android emulator version (\d+)\.(\d+)\.(\d+)',s)
assert m and tuple(map(int,m.groups())) >= (35,4,9)
PY
phase image-preflight
W=$(mktemp -d "$RUNNER_TEMP/m3d-home-XXXXXX"); Z=$W/x86_64-36_r02.zip
IMG="$SDK_ROOT/system-images/android-36/default/x86_64"
# Check pinned official index before one download. If Google supersedes it, HOLD for review.
curl --fail --location --proto '=https' --tlsv1.2 --connect-timeout 15 --max-time 30 --retry 0 \
  'https://dl.google.com/android/repository/sys-img/android/sys-img2-3.xml' -o "$OUT/official-system-image-index.xml"
python3 - "$OUT/official-system-image-index.xml" <<'PY'
import sys,xml.etree.ElementTree as E
root=E.parse(sys.argv[1]).getroot()
p=[x for x in root if x.tag.endswith('remotePackage') and x.get('path')=='system-images;android-36;default;x86_64']
assert len(p)==1
p=p[0]
assert p.findtext('revision/major')=='2'
assert p.findtext('.//api-level')=='36'
assert p.findtext('.//abi')=='x86_64'
d=p.find('.//archive/complete')
assert d.findtext('size')=='844217077'
assert d.findtext('checksum')=='829c076e8ff448a336097ae25a355b495ba36e2c'
assert d.findtext('url')=='x86_64-36_r02.zip'
PY
test "$(df --output=avail -B1 "$SDK_ROOT" | tail -1 | tr -d ' ')" -gt 6000000000
curl --fail --location --proto '=https' --tlsv1.2 --connect-timeout 15 --max-time 360 --retry 0 \
  'https://dl.google.com/android/repository/sys-img/android/x86_64-36_r02.zip' -o "$Z"
test "$(stat -c %s "$Z")" = 844217077
printf '%s  %s\n' 829c076e8ff448a336097ae25a355b495ba36e2c "$Z" | sha1sum -c - | tee "$OUT/sdk-image-sha1.txt"
sha256sum "$Z" > "$OUT/sdk-image-sha256.txt"
timeout 120 unzip -tq "$Z" > "$OUT/sdk-image-zip-test.txt"
python3 - "$Z" <<'PY'
import pathlib,sys,zipfile,stat
with zipfile.ZipFile(sys.argv[1]) as z:
    for i in z.infolist():
        p=pathlib.PurePosixPath(i.filename)
        assert not p.is_absolute() and '..' not in p.parts
        assert p.parts[0]=='x86_64'
        assert not stat.S_ISLNK(i.external_attr >> 16)
PY
mkdir "$W/extract"; timeout 120 unzip -q "$Z" -d "$W/extract"
test -f "$W/extract/x86_64/source.properties"; test -s "$W/extract/x86_64/system.img"
cat "$W/extract/x86_64/source.properties" | tee "$OUT/sdk-image-source.properties"
printf '%s  %s\n' 1a6e7c0b326c24c28ba501aa5ada247dd9fb0f087b662865f7bc649991fe74d1 "$OUT/sdk-image-source.properties" | sha256sum -c -
grep -Eq '^AndroidVersion.ApiLevel[[:space:]]*=[[:space:]]*36$' "$OUT/sdk-image-source.properties"
grep -Eq '^Pkg.Revision[[:space:]]*=[[:space:]]*2(\.0(\.0)?)?$' "$OUT/sdk-image-source.properties"
grep -Eq '^SystemImage.Abi[[:space:]]*=[[:space:]]*x86_64$' "$OUT/sdk-image-source.properties"
# No package.xml creation or alteration. Existing image quarantined only on disposable runner.
mkdir -p "$(dirname "$IMG")"
if test -e "$IMG"; then mv "$IMG" "$W/preinstalled-image"; fi
mv "$W/extract/x86_64" "$IMG"; rm "$Z"
phase namespace-isolation
NS=m3d-home-${GITHUB_RUN_ID}-${GITHUB_RUN_ATTEMPT}-$$
sudo ip netns add "$NS"
cleanup() {
  local rc=$?
  set +e
  local pids
  pids=$(sudo ip netns pids "$NS") || rc=1
  if [[ -n "$pids" ]]; then
    xargs -r sudo kill -TERM <<< "$pids"
    sleep 2
  fi
  pids=$(sudo ip netns pids "$NS") || rc=1
  if [[ -n "$pids" ]]; then
    xargs -r sudo kill -KILL <<< "$pids"
    sleep 1
  fi
  pids=$(sudo ip netns pids "$NS") || rc=1
  if [[ -n "$pids" ]]; then rc=1; fi
  sudo ip netns del "$NS"
  local del=$?
  if ((del != 0)); then rc=1; fi
  if ((rc != 0)) && grep -Fxq PASS_API36_AOSP_HOME_SOURCE_INDEPENDENT_OFF_NOT_RELEASE "$OUT/device-status.txt"; then
    printf '%s\n' HOLD_NAMESPACE_CLEANUP_FAILED > "$OUT/device-status.txt"
  fi
  exit "$rc"
}
trap cleanup EXIT
sudo ip -n "$NS" link set lo up
host_isolated() {
  local links r4 r6
  links=$(sudo ip -n "$NS" -o link show)
  test "$(wc -l <<< "$links")" = 1
  grep -Eq '^[0-9]+: lo:' <<< "$links"
  r4=$(sudo ip -n "$NS" -4 route show); test -z "$r4"
  r6=$(sudo ip -n "$NS" -6 route show); test -z "$r6"
}
host_isolated
sudo ip -n "$NS" -o link show > "$OUT/netns-links-before.txt"
sudo ip -n "$NS" -4 route show table all > "$OUT/netns-ipv4-before.txt"
sudo ip -n "$NS" -6 route show table all > "$OUT/netns-ipv6-before.txt"
mkdir -p "$W/home/avd"
# Clean environment: no inherited proxies, credentials, or ADB server sockets.
sudo ip netns exec "$NS" sudo -u "$(id -un)" env -i \
  HOME="$W/home" PATH="$SDK_ROOT/platform-tools:$SDK_ROOT/emulator:/usr/bin:/bin:/usr/sbin:/sbin" JAVA_HOME="${JAVA_HOME:?}" \
  ANDROID_HOME="$SDK_ROOT" ANDROID_SDK_ROOT="$SDK_ROOT" ANDROID_USER_HOME="$W/home" ANDROID_EMULATOR_HOME="$W/home" ANDROID_AVD_HOME="$W/home/avd" \
  GITHUB_ACTIONS=true PKG="$PKG" APP="$APP" TEST="$TEST" OUT="$OUT" APP_SHA="$EXPECTED_APP_SHA256" TEST_SHA="$EXPECTED_TEST_SHA256" \
  AVDM="$AVDM" EMU="$EMU" OFFLINE_SCRIPT="$PWD/.github/scripts/prepare-offline-guest.sh" \
  bash "$GATE_DIR/run-m3d-home-inner.sh"
host_isolated
sudo ip -n "$NS" -o link show > "$OUT/netns-links-after.txt"
sudo ip -n "$NS" -4 route show table all > "$OUT/netns-ipv4-after.txt"
sudo ip -n "$NS" -6 route show table all > "$OUT/netns-ipv6-after.txt"
grep -Fx PASS_HOME_PIXELCOPY_INNER_ONLY "$OUT/inner-status.txt"
phase accepted
printf '%s\n' PASS_API36_AOSP_HOME_SOURCE_INDEPENDENT_OFF_NOT_RELEASE > "$OUT/device-status.txt"
