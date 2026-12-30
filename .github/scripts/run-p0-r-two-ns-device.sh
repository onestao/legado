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
TEST_PATH=app/src/androidTest/java/io/legado/app/help/storage/RoleCacheIndependentRestoreDeviceTest.kt
test "$(git hash-object "$TEST_PATH")" = "$EXPECTED_TEST_SOURCE_BLOB"
test "$(git hash-object .github/scripts/prepare-offline-guest.sh)" = 957337bbfe4dd952c1746b413d202f7556197755
git diff --quiet HEAD -- "$TEST_PATH" .github/scripts/prepare-offline-guest.sh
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
  # Prior actual resolver plan contained exactly these eight new packages.
  # The previous apt acquisition failed on stale libsndfile1 .1 (HTTP404).
  # Resolve and verify the whole known closure from fresh signed official pockets,
  # then use local-only offline apt with NO previously cached source/index.
  phase loader-closure-metadata
  grep -Fxq 'ID=ubuntu' /etc/os-release || loader_hold 'Runner is not Ubuntu'
  grep -Fxq 'VERSION_CODENAME=noble' /etc/os-release || loader_hold 'Runner is not Noble'
  test "$(dpkg --print-architecture)" = amd64 || loader_hold 'Runner is not amd64'
  KEYRING=/usr/share/keyrings/ubuntu-archive-keyring.gpg
  command -v gpgv >/dev/null && test -r "$KEYRING" || loader_hold 'Ubuntu archive signature verifier/keyring unavailable'
  command -v unshare >/dev/null || loader_hold 'Network-isolated package installation unavailable'
  C=$(mktemp -d "$RUNNER_TEMP/m3d-loader-closure-XXXXXX")
  mkdir "$C/debs" "$C/lists" "$C/lists/partial"
  # Apt simulation can inspect local files as _apt; do not use stale repository
  # copies or weaken trust because a private temp directory is unreadable.
  chmod 0755 "$C" "$C/debs"
  ARCHIVE=https://archive.ubuntu.com/ubuntu
  SECURITY=https://security.ubuntu.com/ubuntu
  # Pin each exact package identity reviewed against all current official pockets.
  # Runtime re-verification is mandatory; no version fallback on changed metadata.
  cat > "$OUT/loader-closure-pinned.tsv" <<'PKGS'
libasyncns0	0.8-6build4	noble	11276	f8483917fd216e248143eba1c80dfc9384b94fb4dac402194a98c11505674269	pool/main/liba/libasyncns/libasyncns0_0.8-6build4_amd64.deb
libflac12t64	1.4.3+ds-2.1ubuntu2	noble	197320	f2396692573407b2fbc92cd83148342d4aec717d42d5e24ac64c471204a0b7a9	pool/main/f/flac/libflac12t64_1.4.3+ds-2.1ubuntu2_amd64.deb
libmp3lame0	3.100-6build1	noble	142342	d739e9a3565f98b8b72a9e203a9a537bd1090af6cafb94c98adf8e27f9d3fb94	pool/main/l/lame/libmp3lame0_3.100-6build1_amd64.deb
libmpg123-0t64	1.32.5-1ubuntu1.1	noble-updates	169494	bbe32128e3358f141f9f58ef6e76a7bef3e07d09165203665d30fdc27372b418	pool/main/m/mpg123/libmpg123-0t64_1.32.5-1ubuntu1.1_amd64.deb
libopus0	1.4-1build1	noble	208122	6d8da32a832e655c9603543b47a0bc90c6f60bdee0c00fe7499bd50acad566cf	pool/main/o/opus/libopus0_1.4-1build1_amd64.deb
libvorbisenc2	1.3.7-1build3	noble	80818	866c561fe81d4430a48c820f4e62f3cd138f4c8c7664f9203f02c1ced2eb55d4	pool/main/libv/libvorbis/libvorbisenc2_1.3.7-1build3_amd64.deb
libsndfile1	1.2.2-1ubuntu5.24.04.3	noble-updates	209566	ee0d03d217e5478154c559938160363dbc27218d69570c2b1954bc4c283d4f63	pool/main/libs/libsndfile/libsndfile1_1.2.2-1ubuntu5.24.04.3_amd64.deb
libpulse0	1:16.1+dfsg1-2ubuntu10.1	noble-updates	292098	b8d52aa6c2f74ae99e749c9f98d6ad2dbf924fd422371ac469725245cdd919fc	pool/main/p/pulseaudio/libpulse0_16.1+dfsg1-2ubuntu10.1_amd64.deb
PKGS
  test "$(wc -l < "$OUT/loader-closure-pinned.tsv")" = 8 || loader_hold 'Wrong closure package count'
  while IFS=$'\t' read -r name version pocket bytes sha filename; do
    if dpkg-query -W -f='${Status}\n' "$name:amd64" 2>/dev/null | grep -Fxq 'install ok installed'; then
      loader_hold "Runner differs from reviewed 8-new dependency closure: $name already installed"
    fi
  done < "$OUT/loader-closure-pinned.tsv"
  # Read only main/amd64 from three official Ubuntu pockets; do not refresh
  # unrelated packages or any host apt source/cache.
  for suite in noble noble-updates noble-security; do
    BASE=$ARCHIVE; if [[ $suite == noble-security ]]; then BASE=$SECURITY; fi
    curl --fail --location --proto '=https' --proto-redir '=https' --tlsv1.2 --connect-timeout 15 --max-time 45 --retry 0 \
      "$BASE/dists/$suite/InRelease" -o "$OUT/loader-$suite.InRelease" || loader_hold "Cannot fetch official $suite InRelease"
    gpgv --keyring "$KEYRING" "$OUT/loader-$suite.InRelease" 2>&1 | tee "$OUT/loader-$suite-signature.txt" || loader_hold "$suite signature failed"
    python3 - "$OUT/loader-$suite.InRelease" "$suite" <<'PYMETA' > "$OUT/loader-$suite-index-identity.txt"
import datetime,email.utils,pathlib,re,sys
s=pathlib.Path(sys.argv[1]).read_text(); suite=sys.argv[2]
assert s.startswith('-----BEGIN PGP SIGNED MESSAGE-----\n')
s=s.split('\n\n',1)[1].split('\n-----BEGIN PGP SIGNATURE-----',1)[0]
s='\n'.join(x[2:] if x.startswith('- ') else x for x in s.split('\n'))
fields=dict(re.findall(r'^([A-Za-z-]+):[ \t]*(.*?)$',s,re.M))
assert fields['Origin']=='Ubuntu' and fields['Label']=='Ubuntu'
assert fields['Suite']==suite and fields['Codename']=='noble' and fields['Version']=='24.04'
now=datetime.datetime.now(datetime.timezone.utc)
date=email.utils.parsedate_to_datetime(fields['Date'])
if suite=='noble':
    # The initial 24.04 release is immutable; signed release date is historical.
    assert fields['Date']=='Thu, 25 Apr 2024 15:10:33 UTC'
else:
    assert datetime.timedelta(days=-1) <= now-date <= datetime.timedelta(days=7)
if fields.get('Valid-Until'):
    assert now<=email.utils.parsedate_to_datetime(fields['Valid-Until'])
rows=re.findall(r'^ ([0-9a-f]{64})\s+(\d+)\s+main/binary-amd64/Packages\.xz$',s,re.M)
assert len(rows)==1
h,n=rows[0]; assert 0<int(n)<16_000_000
print(h,n)
PYMETA
    read -r ih isize < "$OUT/loader-$suite-index-identity.txt"
    curl --fail --location --proto '=https' --proto-redir '=https' --tlsv1.2 --connect-timeout 15 --max-time 75 --retry 0 \
      "$BASE/dists/$suite/main/binary-amd64/by-hash/SHA256/$ih" -o "$C/$suite.Packages.xz" || loader_hold "Cannot fetch signed $suite main/amd64 index"
    test "$(stat -c %s "$C/$suite.Packages.xz")" = "$isize" || loader_hold "$suite signed index size mismatch"
    printf '%s  %s\n' "$ih" "$C/$suite.Packages.xz" | sha256sum -c - | tee "$OUT/loader-$suite-index-sha256.txt" || loader_hold "$suite signed index SHA mismatch"
  done
  python3 - "$C" "$OUT/loader-closure-pinned.tsv" "$OUT/loader-closure-signed-records.json" <<'PYPKGS'
import json,lzma,pathlib,subprocess,sys
base=pathlib.Path(sys.argv[1]); pins={}
for line in pathlib.Path(sys.argv[2]).read_text().splitlines():
    n,v,pocket,size,sha,file=line.split('\t')
    assert n not in pins
    pins[n]=dict(Version=v,pocket=pocket,Size=size,SHA256=sha,Filename=file)
assert len(pins)==8 and sum(int(x['Size']) for x in pins.values())==1311036
records={n:[] for n in pins}
for suite in ('noble','noble-updates','noble-security'):
    for r in lzma.open(base/(suite+'.Packages.xz'),'rt').read().split('\n\n'):
        if not r.startswith('Package: '): continue
        n=r.splitlines()[0][9:]
        if n not in pins: continue
        d=dict(line.split(': ',1) for line in r.splitlines() if ': ' in line and not line.startswith(' '))
        if d['Architecture']!='amd64': continue
        d['pocket']=suite; records[n].append(d)
for n,p in pins.items():
    matches=records[n]; assert matches,n
    pinned=[d for d in matches if d['pocket']==p['pocket'] and all(d[k]==p[k] for k in ('Version','Size','SHA256','Filename'))]
    assert len(pinned)==1,(n,'pinned record absent or changed')
    # No newer available current version in any signed pocket, and duplicate
    # records at the selected version must be byte-identical.
    for d in matches:
        assert subprocess.run(['dpkg','--compare-versions',d['Version'],'gt',p['Version']]).returncode==1,(n,'selection superseded',d['Version'])
        if d['Version']==p['Version']:
            assert all(d[k]==p[k] for k in ('Size','SHA256','Filename')),(n,'ambiguous selected record')
    print(n,p['Version'],p['pocket'],p['Size'],pinned[0].get('Depends',''),pinned[0].get('Pre-Depends',''))
pathlib.Path(sys.argv[3]).write_text(json.dumps(records,indent=2)+'\n')
PYPKGS
  phase loader-closure-download
  DEBS=()
  while IFS=$'\t' read -r name version pocket bytes sha filename; do
    BASE=$ARCHIVE; if [[ $pocket == noble-security ]]; then BASE=$SECURITY; fi
    DEB="$C/debs/${filename##*/}"
    curl --fail --location --proto '=https' --proto-redir '=https' --tlsv1.2 --connect-timeout 15 --max-time 45 --retry 0 \
      "$BASE/$filename" -o "$DEB" || loader_hold "Cannot fetch verified official package $name"
    test "$(stat -c %s "$DEB")" = "$bytes" || loader_hold "$name package size mismatch"
    printf '%s  %s\n' "$sha" "$DEB" | sha256sum -c - | tee -a "$OUT/loader-closure-deb-sha256.txt" || loader_hold "$name package SHA mismatch"
    test "$(dpkg-deb -f "$DEB" Package)" = "$name" || loader_hold "$name package-name mismatch"
    test "$(dpkg-deb -f "$DEB" Version)" = "$version" || loader_hold "$name version mismatch"
    test "$(dpkg-deb -f "$DEB" Architecture)" = amd64 || loader_hold "$name architecture mismatch"
    dpkg-deb -f "$DEB" Package Version Architecture Depends >> "$OUT/loader-closure-deb-metadata.txt"
    chmod 0644 "$DEB"
    DEBS+=("$DEB")
  done < "$OUT/loader-closure-pinned.tsv"
  test "${#DEBS[@]}" = 8 || loader_hold 'Closure download incomplete'
  # No old or refreshed apt sources. Apt must solve only against the installed
  # dpkg state plus these eight explicit local DEBs. --no-download plus a private
  # network namespace prohibits network fetch even if a dependency is missing.
  phase loader-closure-offline-plan
  OPTS=(--no-download --no-install-recommends --no-remove -o Dir::Etc::sourcelist=/dev/null -o Dir::Etc::sourceparts=- -o "Dir::State::lists=$C/lists" -o Dir::Cache::pkgcache= -o Dir::Cache::srcpkgcache= -o Acquire::Retries=0 -o APT::Get::AllowUnauthenticated=false -o Acquire::AllowInsecureRepositories=false -o Dpkg::Use-Pty=0)
  sudo unshare --net -- true || loader_hold 'Cannot create isolated namespace for local package install'
  dpkg --audit > "$OUT/loader-dpkg-audit-before.txt"
  test ! -s "$OUT/loader-dpkg-audit-before.txt" || loader_hold 'Runner already has an incomplete dpkg state'
  timeout 45 sudo unshare --net -- env LC_ALL=C apt-get -s "${OPTS[@]}" install "${DEBS[@]}" 2>&1 | tee "$OUT/loader-closure-offline-plan.txt" || loader_hold 'Local closure cannot resolve against installed runner state'
  python3 - "$OUT/loader-closure-pinned.tsv" "$OUT/loader-closure-offline-plan.txt" <<'PYPLAN'
import pathlib,re,sys
expected={x.split('\t')[0]:x.split('\t')[1] for x in pathlib.Path(sys.argv[1]).read_text().splitlines()}
s=pathlib.Path(sys.argv[2]).read_text()
assert re.search(r'^0 upgraded, 8 newly installed, 0 to remove\b',s,re.M)
assert not re.search(r'^(Remv |Inst [^ ]+[ \t]+\[)',s,re.M)
rows=re.findall(r'^Inst ([^ ]+)[ \t]+\(([^ ]+)',s,re.M)
actual={n.removesuffix(':amd64'):v for n,v in rows}
assert len(rows)==len(actual)==8 and actual==expected,(actual,expected)
print('Exact local package/version plan PASS',actual)
PYPLAN
  phase loader-closure-offline-install
  # Recheck local bytes immediately before the one actual isolated installation.
  while IFS=$'\t' read -r name version pocket bytes sha filename; do
    printf '%s  %s\n' "$sha" "$C/debs/${filename##*/}" | sha256sum -c - || loader_hold "$name changed after simulation"
    if dpkg-query -W -f='${Status}\n' "$name:amd64" 2>/dev/null | grep -Fxq 'install ok installed'; then
      loader_hold "$name installed between plan and install"
    fi
  done < "$OUT/loader-closure-pinned.tsv"
  # Dpkg installs the eight exact local files, dependency checks intact, no
  # --force options. Apt simulation already proved the complete no-upgrade/
  # no-remove local plan; dpkg cannot fall back to any network repository.
  timeout 120 sudo unshare --net -- env LC_ALL=C dpkg --install "${DEBS[@]}" 2>&1 | tee "$OUT/loader-closure-offline-install.txt" || loader_hold 'Single local-only closure installation failed'
  dpkg --audit > "$OUT/loader-dpkg-audit-after.txt"
  test ! -s "$OUT/loader-dpkg-audit-after.txt" || loader_hold 'Package manager reports incomplete installation'
  while IFS=$'\t' read -r name version pocket bytes sha filename; do
    status=$(dpkg-query -W -f='${Status}|${Version}|${Architecture}\n' "$name:amd64")
    printf '%s|%s\n' "$name" "$status" | tee -a "$OUT/loader-closure-installed.txt"
    test "$status" = "install ok installed|$version|amd64" || loader_hold "$name installed identity mismatch"
  done < "$OUT/loader-closure-pinned.tsv"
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
W=$(mktemp -d "$RUNNER_TEMP/p0-r-XXXXXX"); Z=$W/x86_64-36_r02.zip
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
phase namespace-allocation
umask 077
PRIVATE="$W/p0-r-private"
mkdir -m 700 "$PRIVATE"
declare -A NAMES=() IDS=() HOMES=() CLOSED=()
# Allocate both distinct namespaces before any installation. B remains empty
# until A is fully terminated, its home removed and its namespace deleted.
host_isolated(){
  local n=$1 links r4 r6
  links=$(sudo ip -n "$n" -o link show); test "$(wc -l <<< "$links")" = 1
  grep -Eq '^[0-9]+: lo:' <<< "$links"
  r4=$(sudo ip -n "$n" -4 route show); test -z "$r4"
  r6=$(sudo ip -n "$n" -6 route show); test -z "$r6"
}
close_guest(){
  # Called as a standalone command with strict errexit, or in emergency
  # cleanup where each required check explicitly returns a nonzero status.
  local owner=$1 n=${NAMES[$1]:-} home=${HOMES[$1]:-} out="$OUT/$1" identity pids listeners
  test -n "$n" || return 1
  identity=$(sudo stat -Lc '%d:%i' "/run/netns/$n") || return 1
  test -n "${IDS[$owner]:-}" && test "$identity" = "${IDS[$owner]}" || return 1
  # All remaining processes can only be in this exact, newly allocated
  # namespace. Signal via pidfd after inode verification, never arbitrary PID.
  sudo timeout 35 python3 "$GATE_DIR/verify-p0-r-two-ns-cleanup.py" "$n" "$identity" >"$out/namespace-process-cleanup.json" || return 1
  pids=$(sudo ip netns pids "$n") || return 1
  test -z "$pids" || return 1
  # Capture stdout and command status, not a failed command as empty output.
  listeners=$(sudo ip netns exec "$n" ss -H -lntup) || return 1
  test -z "$listeners" || return 1
  printf '%s\n' NO_TCP_UDP_LISTENERS > "$out/namespace-listeners.txt"
  pids=$(sudo ip netns pids "$n") || return 1
  test -z "$pids" || return 1
  printf '%s\n' NO_NAMESPACE_PIDS > "$out/namespace-pids.txt"
  # Only remove the exact created private emulator/home; transfer is separate.
  [[ "$home" == "$W/guest-$owner" && ! -L "$home" && "$home" != "$PRIVATE" ]] || return 1
  rm -rf -- "$home" || return 1
  [[ ! -e "$home" && ! -L "$home" ]] || return 1
  printf '%s\n' OWNED_AVD_HOME_REMOVED > "$out/namespace-home.txt"
  sudo ip netns del "$n" || return 1
  test ! -e "/run/netns/$n" || return 1
  CLOSED[$owner]=1
  printf '%s\n' VERIFIED_NAMESPACE_DELETED > "$out/namespace-deletion.txt"
}
emergency_cleanup(){
  local rc=$? owner cleanup_rc=0
  trap - EXIT
  set +e
  for owner in A B; do
    if [[ -n ${NAMES[$owner]:-} && ${CLOSED[$owner]:-0} != 1 ]]; then
      close_guest "$owner" || cleanup_rc=1
    fi
  done
  rm -rf -- "$PRIVATE" || cleanup_rc=1
  if [[ -e "$PRIVATE" || -L "$PRIVATE" ]]; then cleanup_rc=1; fi
  if ((cleanup_rc));then
    printf '%s\n' HOLD_NAMESPACE_CLEANUP_FAILED > "$OUT/device-status.txt"
    rc=1
  fi
  exit "$rc"
}
trap emergency_cleanup EXIT
for OWNER in A B; do
  mkdir "$OUT/$OWNER"
  n=p0-r-two-ns-${GITHUB_RUN_ID}-${GITHUB_RUN_ATTEMPT}-$$-$OWNER
  test ! -e "/run/netns/$n"
  HOMES[$OWNER]="$W/guest-$OWNER"
  sudo ip netns add "$n"
  NAMES[$OWNER]=$n
  IDS[$OWNER]=$(sudo stat -Lc '%d:%i' "/run/netns/$n")
  [[ ! -e "$W/guest-$OWNER" && ! -L "$W/guest-$OWNER" ]]
  mkdir -m 700 "$W/guest-$OWNER"
  mkdir -m 700 "$W/guest-$OWNER/avd"
  sudo ip -n "$n" link set lo up
  host_isolated "$n"
  pids=$(sudo ip netns pids "$n");test -z "$pids"
  printf '%s\n' "${IDS[$OWNER]}" > "$OUT/$OWNER/namespace-id.txt"
done
test "${IDS[A]}" != "${IDS[B]}"
for OWNER in A B; do
  n=${NAMES[$OWNER]}
  GHOME=${HOMES[$OWNER]}
  GOUT="$OUT/$OWNER"
  if [[ $OWNER == B ]];then
    # A's method result and independently proven closure are both mandatory.
    test "${CLOSED[A]:-0}" = 1
    test "$(cat "$OUT/A/status.txt")" = SOURCE_COMPLETE
    test "$(cat "$OUT/A/namespace-deletion.txt")" = VERIFIED_NAMESPACE_DELETED
    test ! -e "/run/netns/${NAMES[A]}"
    test ! -e "${HOMES[A]}"
    # Revalidate private archive against the exact A synthetic receipt.
    python3 - "$PRIVATE" "$OUT/A/typed-receipts.json" <<'PY'
import hashlib,json,pathlib,re,sys,zipfile,stat
p=pathlib.Path(sys.argv[1]); r=json.loads(pathlib.Path(sys.argv[2]).read_text())
assert len(r)==1
receipt=r[0]
assert receipt["phase"]=="SOURCE_COMPLETE" and receipt["proofs"]==receipt["recognitionFixtureCalls"]=="100"
sha,n,semantic=(p/"source.identity").read_text().split()
assert [sha,n,semantic]==[receipt["archiveSha"],receipt["archiveBytes"],receipt["semanticSha"]]
assert re.fullmatch("[0-9a-f]{64}",sha) and re.fullmatch("[0-9a-f]{64}",semantic)
f=p/"source.zip"
assert not f.is_symlink() and f.is_file() and stat.S_IMODE(p.stat().st_mode)==0o700
assert 0<int(n)<=67108864 and f.stat().st_size==int(n)
assert hashlib.file_digest(f.open("rb"),"sha256").hexdigest()==sha
with zipfile.ZipFile(f) as z:
    a=z.infolist(); assert 0<len(a)<=10000 and sum(i.file_size for i in a)<=536870912
    assert z.testzip() is None
PY
  fi
  host_isolated "$n"
  pids=$(sudo ip netns pids "$n");test -z "$pids"
  sudo ip -n "$n" -o link show > "$GOUT/netns-links-before.txt"
  sudo ip -n "$n" -4 route show table all > "$GOUT/netns-ipv4-before.txt"
  sudo ip -n "$n" -6 route show table all > "$GOUT/netns-ipv6-before.txt"
  set +e
  timeout --signal=TERM --kill-after=10 1800 sudo ip netns exec "$n" sudo -u "$(id -un)" env -i \
    HOME="$GHOME" PATH="$SDK_ROOT/platform-tools:$SDK_ROOT/emulator:/usr/bin:/bin:/usr/sbin:/sbin" JAVA_HOME="${JAVA_HOME:?}" \
    ANDROID_HOME="$SDK_ROOT" ANDROID_SDK_ROOT="$SDK_ROOT" ANDROID_USER_HOME="$GHOME" ANDROID_EMULATOR_HOME="$GHOME" ANDROID_AVD_HOME="$GHOME/avd" \
    GITHUB_ACTIONS=true PKG="$PKG" APP="$APP" TEST="$TEST" ROOT_OUT="$OUT" GUEST_OUT="$GOUT" OWNER="$OWNER" PRIVATE="$PRIVATE" \
    APP_SHA="$EXPECTED_APP_SHA256" TEST_SHA="$EXPECTED_TEST_SHA256" AVDM="$AVDM" EMU="$EMU" OFFLINE_SCRIPT="$PWD/.github/scripts/prepare-offline-guest.sh" \
    bash "$GATE_DIR/run-p0-r-two-ns-one-guest.sh"
  inner_rc=$?
  set -e
  printf '%s\n' "$inner_rc" > "$GOUT/outer-guest-exit.txt"
  host_isolated "$n"
  sudo ip -n "$n" -o link show > "$GOUT/netns-links-after.txt"
  sudo ip -n "$n" -4 route show table all > "$GOUT/netns-ipv4-after.txt"
  sudo ip -n "$n" -6 route show table all > "$GOUT/netns-ipv6-after.txt"
  close_guest "$OWNER" || { printf '%s\n' HOLD_NAMESPACE_CLEANUP_FAILED > "$OUT/device-status.txt"; exit 1; }
  # Even if cleanup is fully proven, a failed test or missing actual child
  # reap receipt never advances to another guest.
  test "$inner_rc" = 0
  python3 - "$GOUT/guest-reap.txt" <<'PYREAP'
import pathlib,sys,re
p=pathlib.Path(sys.argv[1]); lines=p.read_text().splitlines()
assert len(lines)==5
d=dict(l.split("=",1) for l in lines)
assert set(d)=={"pid","start_ticks","method","wait_rc","reaped"}
assert d["pid"].isdecimal() and int(d["pid"])>1 and d["start_ticks"].isdecimal()
assert d["method"] in {"already-exited","console-then-term","forced-owned-sigkill"}
assert d["wait_rc"].isdecimal() and int(d["wait_rc"])!=127 and d["reaped"]=="yes"
# If PID recycled, the old original child must not still exist.
path=pathlib.Path("/proc")/d["pid"]/"stat"
try: start=path.read_text().rsplit(")",1)[1].split()[19]
except FileNotFoundError: pass
else: assert start!=d["start_ticks"], "Original emulator process still present"
PYREAP
  grep -Fx 'POST_INSTRUMENTATION_OFFLINE_VERIFIED' "$GOUT/offline-after.txt"
done
test "$(cat "$OUT/A/boot-id.txt")" != "$(cat "$OUT/B/boot-id.txt")"
test "$(cat "$OUT/B/status.txt")" = TARGET_100_CURRENT_COMPLETE
test "${CLOSED[A]}" = 1; test "${CLOSED[B]}" = 1
# Delete the private archive, nonce hash, and unredacted instrumentation before
# publishing PASS; no source archive is inside the uploaded evidence tree.
rm -rf -- "$PRIVATE"
test ! -e "$PRIVATE"; test ! -L "$PRIVATE"
phase accepted
printf '%s\n' PASS_P0_R_100_CURRENT_AND_PENDING_NEXT_NOT_RELEASE > "$OUT/device-status.txt"
