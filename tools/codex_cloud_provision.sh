#!/usr/bin/env bash
set -euo pipefail
B=${TIARCA_BASE:-/workspace/scratch/tiarca}
S=$B/android-sdk
GRADLE_HOME_CACHE=${TIARCA_GRADLE_USER_HOME:-${GRADLE_USER_HOME:-/workspace/.gradle}}
export TIARCA_GRADLE_USER_HOME=$GRADLE_HOME_CACHE GRADLE_USER_HOME=$GRADLE_HOME_CACHE
check=false
case ${1:-} in '') ;; --check-only) check=true;; *) exit 2;; esac
[[ $# -le 1 ]] || exit 2
fail(){ echo "TIARCA SETUP FAIL: $*" >&2; exit 1; }
fetch(){ curl -fLsS --retry 2 --connect-timeout 20 "$@"; }
sha(){ [[ -s $2 ]] && printf '%s  %s\n' "$1" "$2" | sha256sum -c --status; }
warm_dependencies(){
  local warm_fingerprint warm_marker
  warm_fingerprint=$({
    git ls-files -z -- '*.gradle' '*.gradle.kts' 'gradle/wrapper/gradle-wrapper.properties' \
      'tools/prepare_robolectric_jars.sh' | sort -z | xargs -0 sha256sum
    sha256sum tools/gradle_dependency_prefetch.init.gradle tools/prepare_gradle_dependencies.sh
  } | sha256sum | cut -d' ' -f1)
  warm_marker="$GRADLE_USER_HOME/tiarca/dependency-prefetch-fingerprint"
  if [[ -s $warm_marker && $(cat "$warm_marker") == "$warm_fingerprint" ]]; then
    echo "Dependency prefetch fingerprint matches; verifying the actual offline cache."
  else
    echo "Dependency prefetch fingerprint changed; verifying the actual offline cache."
  fi
  bash "$root/tools/prepare_gradle_dependencies.sh"
  mkdir -p "$(dirname "$warm_marker")"
  printf '%s\n' "$warm_fingerprint" > "$warm_marker.tmp"
  mv "$warm_marker.tmp" "$warm_marker"
}
root=$(git -C "${TIARCA_PROJECT_ROOT:-$PWD}" rev-parse --show-toplevel 2>/dev/null) || root=/workspace/TIARCA
[[ -r $root/app/build.gradle && -r $root/gradle/wrapper/gradle-wrapper.properties ]] || root=/workspace/TIARCA
cd "$root" || fail 'Checkout unavailable'
[[ -r app/build.gradle && -r build.gradle && -r gradle/wrapper/gradle-wrapper.properties ]] || fail 'TIARCA checkout unavailable'

# A Snapshot Lab marker means an existing toolchain owns this environment.
# Check it in place and surface incompatibilities; never fall through to setup.
LAB=/workspace/tiarca-lab
if [[ -e $LAB/.snapshot-6MUXHNAW || -e $LAB/activate || -d $LAB/jdk21 || -d $LAB/sdk ]]; then
  source "$root/tools/codex_cloud_activate.sh" 21 || fail 'Existing Snapshot Lab toolchain could not be activated'
  if $check; then
    exec python3 "$root/tools/codex_cloud_bootstrap.py" check --robolectric --root "$root"
  fi
  python3 "$root/tools/codex_cloud_bootstrap.py" check --robolectric --root "$root"
  warm_dependencies
  exit 0
fi
if $check; then
  exec python3 "$root/tools/codex_cloud_bootstrap.py" check --robolectric --root "$root"
fi
printf 'TIARCA_CHECKOUT=%s HEAD=%s BRANCH=%s\n' "$root" "$(git rev-parse HEAD)" "$(git branch --show-current)"
[[ $(uname -m) == x86_64 ]] || fail 'Unsupported architecture'
missing=0
for cmd in curl unzip python3 cc make tar sha256sum; do command -v "$cmd" >/dev/null || missing=1; done
if ((missing)); then
  $check && fail 'Missing host prerequisites'
  apt=(apt-get); if [[ $EUID != 0 ]]; then command -v sudo >/dev/null || fail "Host prerequisites missing and sudo unavailable"; apt=(sudo apt-get); fi
  "${apt[@]}" update
  "${apt[@]}" install -y --no-install-recommends ca-certificates curl unzip python3 build-essential tar coreutils
fi
export TIARCA_PROJECT_ROOT=$root
v=$(sed -nE 's@^distributionUrl=.*gradle-([0-9.]+)-bin\.zip$@\1@p' gradle/wrapper/gradle-wrapper.properties)
h=$(sed -nE 's/^distributionSha256Sum=([a-fA-F0-9]{64})$/\1/p' gradle/wrapper/gradle-wrapper.properties)
[[ $v =~ ^[0-9.]+$ && $h =~ ^[a-fA-F0-9]{64}$ ]] || fail 'Invalid wrapper requirements'
mapfile -t req < <(python3 - <<'PY'
import re
app=open('app/build.gradle').read(); root=open('build.gradle').read()
for pattern, text in [(r'^\s*compileSdk\s+(\d+)',app),(r'''^\s*buildToolsVersion\s+['"]([^'"]+)''',app),(r'''^\s*ndkVersion\s+['"]([^'"]+)''',app),(r'''cmake\s*\{[^}]*?\bversion\s+['"]([^'"]+)''',app),(r'''com\.android\.tools\.build:gradle:([^'"\s]+)''',root)]:
    m=re.search(pattern,text,re.M|re.S); print(m.group(1) if m else '')
PY
)
[[ ${#req[@]} == 5 && -n ${req[0]} ]] || fail 'Cannot parse SDK requirements'
sdk=${req[0]}; bt=${req[1]}; ndk=${req[2]}; cm=${req[3]}; agp=${req[4]}
if [[ -z $bt ]]; then case $agp in 9.5.0) bt=36.0.0;; *) fail "Unknown AGP default: $agp";; esac; fi
if ! $check; then mkdir -p "$B"/{jdks,download-cache,android-user} "$S/cmdline-tools" "$GRADLE_HOME_CACHE"; fi
validjdk(){ [[ -x $1/bin/java && -x $1/bin/javac ]] && [[ $("$1/bin/javac" -version 2>&1 | sed -nE 's/^javac ([0-9]+).*/\1/p') == "$2" ]]; }
for j in 21; do
  if validjdk "$B/jdk-$j" "$j"; then echo "REUSE JDK $j"; continue; fi
  $check && fail "JDK $j missing or invalid"
  found=false
  for d in "$B/jdks"/* /usr/lib/jvm/* /opt/java/* "${JAVA_HOME:-/nonexistent}"; do
    if validjdk "$d" "$j"; then
      [[ ! -e $B/jdk-$j || -L $B/jdk-$j ]] || fail "Inspect invalid JDK directory $j"
      ln -sfnT "$d" "$B/jdk-$j"; found=true; break
    fi
  done
  $found && continue
  [[ ! -e $B/jdk-$j || -L $B/jdk-$j ]] || fail "Inspect invalid JDK directory $j"
  echo "INSTALL JDK $j"
  if fetch "https://api.adoptium.net/v3/assets/latest/$j/hotspot?architecture=x64&image_type=jdk&os=linux&vendor=eclipse" -o "$B/download-cache/jdk-$j.json"; then
    mapfile -t a < <(python3 - "$B/download-cache/jdk-$j.json" <<'PY'
import json,sys,re
p=json.load(open(sys.argv[1]))[0]['binary']['package']
assert p['link'].startswith('https://github.com/adoptium/')
assert re.fullmatch(r'[a-fA-F0-9]{64}',p['checksum'])
print(p['link']); print(p['checksum'])
PY
    )
  else
    echo 'Adoptium metadata endpoint unavailable; resolving the signed GitHub release asset and its published SHA-256.' >&2
    effective=$(curl -fLsS --retry 2 --connect-timeout 20 -o /dev/null -w '%{url_effective}' \
      https://github.com/adoptium/temurin21-binaries/releases/latest) || fail 'Cannot resolve the allowed Temurin JDK 21 release'
    tag=${effective##*/}
    [[ $tag =~ ^jdk-21\.[0-9.]+\+[0-9]+$ ]] || fail 'Unexpected Temurin JDK 21 release tag'
    encoded_tag=${tag/+/%2B}; asset_version=${tag#jdk-}; asset_version=${asset_version/+/_}
    asset="OpenJDK21U-jdk_x64_linux_hotspot_${asset_version}.tar.gz"
    base="https://github.com/adoptium/temurin21-binaries/releases/download/$encoded_tag"
    checksum_text="$B/download-cache/jdk-$j.sha256.txt"
    fetch "$base/$asset.sha256.txt" -o "$checksum_text" || fail 'Published Temurin JDK checksum unavailable'
    digest=$(sed -nE 's/^([a-fA-F0-9]{64})[[:space:]].*/\1/p' "$checksum_text")
    [[ $digest =~ ^[a-fA-F0-9]{64}$ ]] || fail 'Invalid published Temurin JDK checksum'
    a=("$base/$asset" "$digest")
  fi
  [[ ${#a[@]} == 2 ]] || fail 'Invalid JDK metadata'
  z=$B/download-cache/jdk-$j.tar.gz
  if ! sha "${a[1]}" "$z"; then fetch "${a[0]}" -o "$z.part"; sha "${a[1]}" "$z.part" || fail 'JDK checksum'; mv "$z.part" "$z"; fi
  d=$B/jdks/temurin-$j-${a[1]:0:12}
  if ! validjdk "$d" "$j"; then
    stage=$(mktemp -d "$B/jdks/.stage.XXXXXX")
    tar -xzf "$z" -C "$stage" --strip-components=1 --no-same-owner
    validjdk "$stage" "$j" || fail 'Invalid JDK'
    [[ ! -e $d ]] || fail 'Invalid existing JDK payload'
    mv "$stage" "$d"
  fi
  ln -sfnT "$d" "$B/jdk-$j"
  rm -f "$z"
done
wrapper_url=$(sed -nE 's/^distributionUrl=(.*)$/\1/p' gradle/wrapper/gradle-wrapper.properties | sed 's@\\:@:@g')
wrapper_key=$(python3 - "$wrapper_url" <<'PY'
import hashlib, sys
number = int.from_bytes(hashlib.md5(sys.argv[1].encode("utf-8")).digest(), "big")
digits = "0123456789abcdefghijklmnopqrstuvwxyz"
result = ""
while number:
    number, remainder = divmod(number, 36)
    result = digits[remainder] + result
print(result or "0")
PY
)
wrapper_cache="$GRADLE_HOME_CACHE/wrapper/dists/gradle-$v-bin/$wrapper_key"
wrapper_dist="$wrapper_cache/gradle-$v"
wrapper_zip="$wrapper_cache/gradle-$v-bin.zip"
if [[ -x $wrapper_dist/bin/gradle && -e $wrapper_cache/gradle-$v.ok ]]; then
  echo "REUSE Gradle $v from GRADLE_USER_HOME=$GRADLE_HOME_CACHE"
else
  $check && fail 'Gradle wrapper distribution missing or invalid'
  mkdir -p "$wrapper_cache"
  if ! sha "$h" "$wrapper_zip"; then
    archive="$B/download-cache/gradle-$v-bin.zip"
    if ! sha "$h" "$archive"; then
      rm -f "$archive" "$archive.part"
      downloaded=false
      for url in "https://downloads.gradle.org/distributions/gradle-$v-bin.zip" "https://services.gradle.org/distributions/gradle-$v-bin.zip" "https://github.com/gradle/gradle-distributions/releases/download/v$v/gradle-$v-bin.zip"; do
        if fetch "$url" -o "$archive.part" && sha "$h" "$archive.part"; then mv "$archive.part" "$archive"; downloaded=true; break; fi
      done
      $downloaded || fail 'Gradle download or checksum'
    fi
    ln -s "$archive" "$wrapper_zip"
  fi
  sha "$h" "$wrapper_zip" || fail 'Gradle wrapper archive checksum mismatch'
  if [[ ! -x $wrapper_dist/bin/gradle ]]; then
    [[ ! -e $wrapper_dist && ! -L $wrapper_dist ]] || fail 'Inspect invalid existing Gradle wrapper distribution'
    stage=$(mktemp -d "$wrapper_cache/.stage.XXXXXX")
    unzip -q "$wrapper_zip" -d "$stage"
    [[ -x $stage/gradle-$v/bin/gradle ]] || fail 'Invalid Gradle distribution'
    mv "$stage/gradle-$v" "$wrapper_dist"; rmdir "$stage"
  fi
  touch "$wrapper_zip.ok" "$wrapper_cache/gradle-$v.ok"
  echo "INSTALLED/VERIFIED Gradle $v in the sole GRADLE_USER_HOME distribution cache"
fi
source "$root/tools/codex_cloud_activate.sh" 21
p=$(python3 "$root/tools/codex_cloud_proxy_options.py" JAVA_OPTS)
if [[ -n $p ]]; then export JAVA_OPTS="${JAVA_OPTS:-} $p"; fi
m=$S/cmdline-tools/latest/bin/sdkmanager
if [[ ! -x $m ]]; then
  $check && fail 'sdkmanager missing'
  fetch https://dl.google.com/android/repository/commandlinetools-linux-17093898_latest.zip -o "$B/download-cache/cmdline.zip.part"
  sha 004febf4fc1c08a429c3a8bb9811ce5b48c69652 "$B/download-cache/cmdline.zip.part" || fail 'Android command-line tools checksum'
  stage=$(mktemp -d "$S/cmdline-tools/.stage.XXXXXX")
  unzip -q "$B/download-cache/cmdline.zip.part" -d "$stage"
  [[ -x $stage/cmdline-tools/bin/sdkmanager && ! -e $S/cmdline-tools/latest ]] || fail 'Inspect command-line tools directory'
  mv "$stage/cmdline-tools" "$S/cmdline-tools/latest"; rmdir "$stage"; rm -f "$B/download-cache/cmdline.zip.part"
fi
prop(){ awk -F= -v key="$2" '$1 ~ "^[[:space:]]*" key "[[:space:]]*$" {v=$2; gsub(/^[[:space:]]+|[[:space:]]+$/, "", v); print v; exit}' "$1" 2>/dev/null; }
valid_platform(){ [[ -s $S/platforms/android-$sdk/android.jar ]] && [[ $(prop "$S/platforms/android-$sdk/source.properties" AndroidVersion.ApiLevel) == "$sdk" ]] && unzip -tq "$S/platforms/android-$sdk/android.jar" >/dev/null; }
valid_build(){ [[ -x $S/build-tools/$bt/aapt2 && -x $S/build-tools/$bt/aapt ]] && [[ $(prop "$S/build-tools/$bt/source.properties" Pkg.Revision) == "$bt" ]]; }
valid_ndk(){ [[ -x $S/ndk/$ndk/ndk-build && -x $S/ndk/$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/clang ]] && [[ $(prop "$S/ndk/$ndk/source.properties" Pkg.Revision) == "$ndk" ]]; }
valid_cmake(){ [[ -x $S/cmake/$cm/bin/cmake ]] && [[ $(prop "$S/cmake/$cm/source.properties" Pkg.Revision) == "$cm" ]]; }
packages=(); [[ -x $S/platform-tools/adb ]] || packages+=(platform-tools)
valid_platform || packages+=("platforms;android-$sdk")
valid_build || packages+=("build-tools;$bt")
if [[ -n $ndk ]] && ! valid_ndk; then packages+=("ndk;$ndk"); fi
if [[ -n $cm ]] && ! valid_cmake; then packages+=("cmake;$cm"); fi
if [[ ! -s $S/licenses/android-sdk-license || ${#packages[@]} -gt 0 ]]; then
  $check && fail "SDK packages or licenses missing: ${packages[*]}"
  echo "INSTALL Android packages: ${packages[*]}"
  # User authorized missing official Android SDK licenses on 2026-12-29.
  if [[ ! -s $S/licenses/android-sdk-license ]]; then
  set +e
  yes | "$m" --sdk_root="$S" --licenses
  statuses=("${PIPESTATUS[@]}")
  set -e
  [[ ${statuses[1]} == 0 ]] || fail 'License acceptance failed'
  [[ -s $S/licenses/android-sdk-license ]] || fail 'License not recorded'
  fi
  if ((${#packages[@]})); then "$m" --sdk_root="$S" --install "${packages[@]}" </dev/null; fi
fi
source "$root/tools/codex_cloud_activate.sh" 21 || fail 'JDK 21 activation'
validjdk "$JAVA_HOME" 21 || fail 'JDK 21 activation'
[[ $(command -v javac) == "$JAVA_HOME/bin/javac" ]] || fail 'PATH activation'
echo 'CHECK jitpack.io using the active Cloud proxy policy'
fetch --output /dev/null https://jitpack.io/ || fail 'jitpack.io is not reachable through the configured network/proxy'
[[ -x $S/platform-tools/adb ]] && valid_platform && valid_build || fail 'SDK incomplete'
{ [[ -z $ndk ]] || valid_ndk; } || fail 'NDK incomplete'
{ [[ -z $cm ]] || valid_cmake; } || fail 'CMake incomplete'
[[ -s $S/licenses/android-sdk-license ]] || fail 'Android licenses missing'
if ! $check; then [[ $(gradle --version | sed -nE 's/^Gradle ([0-9.]+)$/\1/p') == "$v" ]] || fail 'Gradle version mismatch'; fi
printf 'SDK=%s NDK=%s CMake=%s BuildTools=%s Gradle=%s\n' "$sdk" "$ndk" "$cm" "$bt" "$v"
echo ROBOLECTRIC_CACHE_NON_VERIFICATO
echo TOOLCHAIN_CORE_READY
if ! $check; then
  python3 tools/codex_cloud_bootstrap.py setup --robolectric
  warm_dependencies
fi
