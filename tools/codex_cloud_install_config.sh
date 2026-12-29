#!/usr/bin/env bash
# Paste this complete file into the Cloud Install script. It carries the
# branch-independent provisioner and its two helpers outside the Git checkout.
set -euo pipefail
B=${TIARCA_BASE:-/workspace/scratch/tiarca}
mkdir -p "$B"
write_helper() {
  local target=$1 content=$2
  if [[ -e $target ]]; then
    cmp -s "$content" "$target" || { echo "Existing helper differs; preserving it: $target" >&2; exit 1; }
  else
    install -m 0644 "$content" "$target"
  fi
}
helper_stage=$(mktemp -d "$B/.cloud-install.XXXXXX")
trap 'rm -rf "$helper_stage"' EXIT
cat > "$helper_stage/activate.sh" <<'TIARCA_ACTIVATE'
#!/usr/bin/env bash
if [[ ${BASH_SOURCE[0]} == "$0" ]]; then exit 2; fi
_tbase=${TIARCA_BASE:-/workspace/scratch/tiarca}
_tjava=${1:-17}
case $_tjava in 17|21) ;; *) return 2;; esac
_troot=$(git -C "${TIARCA_PROJECT_ROOT:-$PWD}" rev-parse --show-toplevel 2>/dev/null) || _troot=/workspace/TIARCA
[[ -r $_troot/gradle/wrapper/gradle-wrapper.properties ]] || return 1
_tver=$(sed -nE 's@^distributionUrl=.*gradle-([0-9.]+)-bin\.zip$@\1@p' "$_troot/gradle/wrapper/gradle-wrapper.properties")
[[ $_tver =~ ^[0-9.]+$ && -x $_tbase/jdk-$_tjava/bin/javac && -x $_tbase/gradle-dist/gradle-$_tver/bin/gradle ]] || return 1
export TIARCA_PROJECT_ROOT=$_troot TIARCA_JAVA_VERSION=$_tjava TIARCA_BASE=$_tbase
export JAVA_HOME=$_tbase/jdk-$_tjava ANDROID_HOME=$_tbase/android-sdk
export ANDROID_SDK_ROOT=$ANDROID_HOME ANDROID_USER_HOME=$_tbase/android-user GRADLE_USER_HOME=$_tbase/gradle GRADLE_HOME=$_tbase/gradle-dist/gradle-$_tver
_tcm=$(sed -nE "s/^[[:space:]]*version[[:space:]]+['\"]([0-9]+\.[0-9]+\.[0-9]+)['\"].*/\1/p" "$_troot/app/build.gradle" | head -n 1)
_tclean=()
IFS=: read -r -a _tparts <<< "$PATH"
for _tp in "${_tparts[@]}"; do case $_tp in "$_tbase"/jdk-*/bin|"$_tbase"/gradle-*/bin|"$_tbase"/gradle-dist/gradle-*/bin|"$_tbase"/android-sdk/platform-tools|"$_tbase"/android-sdk/cmdline-tools/latest/bin|"$_tbase"/android-sdk/cmake/*/bin) ;; *) _tclean+=("$_tp");; esac; done
_tjoined=$(IFS=:; echo "${_tclean[*]}")
export PATH="$JAVA_HOME/bin:$GRADLE_HOME/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$_tjoined"
if [[ -n $_tcm && -x $ANDROID_HOME/cmake/$_tcm/bin/cmake ]]; then export PATH="$ANDROID_HOME/cmake/$_tcm/bin:$PATH"; fi
_tproxy=$(python3 "$_tbase/proxy-options.py" GRADLE_OPTS) || return 1
if [[ -n $_tproxy ]]; then export GRADLE_OPTS="${GRADLE_OPTS:-} $_tproxy"; fi
unset ROBOLECTRIC_DEPENDENCY_DIR
if [[ -f $_troot/tools/prepare_robolectric_jars.sh ]]; then
  _trobo=$_tbase/robolectric/$(sha256sum "$_troot/tools/prepare_robolectric_jars.sh" | cut -d' ' -f1)
  export ROBOLECTRIC_DEPENDENCY_DIR=$_trobo
fi
unset _trobo _tbase _tjava _troot _tver _tclean _tparts _tp _tjoined _tproxy _tcm
TIARCA_ACTIVATE
cat > "$helper_stage/proxy-options.py" <<'TIARCA_PROXY'
import os, sys, shlex
from urllib.parse import urlsplit
existing = os.getenv(sys.argv[1], '') if len(sys.argv)>1 else ''
out=[]
for scheme in ('http','https'):
    raw=os.getenv(scheme+'_proxy') or os.getenv(scheme.upper()+'_PROXY')
    if raw:
        p=urlsplit(raw if '://' in raw else 'http://'+raw)
        if p.hostname:
            out.extend(['-D'+scheme+'.proxyHost='+p.hostname,'-D'+scheme+'.proxyPort='+str(p.port or (443 if p.scheme=='https' else 80))])
patterns=[]
for item in (os.getenv('no_proxy') or os.getenv('NO_PROXY') or '').split(','):
    item=item.strip()
    if not item or '/' in item or ':' in item: continue
    if item.startswith('.'): patterns.extend([item[1:], '*'+item])
    else: patterns.append(item)
if patterns: out.append('-Dhttp.nonProxyHosts='+'|'.join(dict.fromkeys(patterns)))
# Cloud proxy CA is present in the OS-managed Java truststore; preserve TLS verification.
if os.path.isfile('/etc/ssl/certs/java/cacerts') and any(os.getenv(k) for k in ('http_proxy','https_proxy','HTTP_PROXY','HTTPS_PROXY')):
    out.append('-Djavax.net.ssl.trustStore=/etc/ssl/certs/java/cacerts')
print(' '.join(shlex.quote(x) for x in out if x.split('=')[0]+'=' not in existing))
TIARCA_PROXY
cat > "$helper_stage/provision.sh" <<'TIARCA_PROVISION'
#!/usr/bin/env bash
set -euo pipefail
B=${TIARCA_BASE:-/workspace/scratch/tiarca}
S=$B/android-sdk
check=false
case ${1:-} in '') ;; --check-only) check=true;; *) exit 2;; esac
[[ $# -le 1 ]] || exit 2
fail(){ echo "TIARCA SETUP FAIL: $*" >&2; exit 1; }
fetch(){ curl -fLsS --retry 2 --connect-timeout 20 "$@"; }
sha(){ [[ -s $2 ]] && printf '%s  %s\n' "$1" "$2" | sha256sum -c --status; }
root=$(git -C "${TIARCA_PROJECT_ROOT:-$PWD}" rev-parse --show-toplevel 2>/dev/null) || root=/workspace/TIARCA
[[ -r $root/app/build.gradle && -r $root/gradle/wrapper/gradle-wrapper.properties ]] || root=/workspace/TIARCA
cd "$root" || fail 'Checkout unavailable'
[[ -r app/build.gradle && -r build.gradle && -r gradle/wrapper/gradle-wrapper.properties ]] || fail 'TIARCA checkout unavailable'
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
if ! $check; then mkdir -p "$B"/{jdks,download-cache,gradle-dist,gradle,android-user} "$S/cmdline-tools"; fi
validjdk(){ [[ -x $1/bin/java && -x $1/bin/javac ]] && [[ $("$1/bin/javac" -version 2>&1 | sed -nE 's/^javac ([0-9]+).*/\1/p') == "$2" ]]; }
for j in 17 21; do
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
  fetch "https://api.adoptium.net/v3/assets/latest/$j/hotspot?architecture=x64&image_type=jdk&os=linux&vendor=eclipse" -o "$B/download-cache/jdk-$j.json"
  mapfile -t a < <(python3 - "$B/download-cache/jdk-$j.json" <<'PY'
import json,sys,re
p=json.load(open(sys.argv[1]))[0]['binary']['package']
assert p['link'].startswith('https://github.com/adoptium/')
assert re.fullmatch(r'[a-fA-F0-9]{64}',p['checksum'])
print(p['link']); print(p['checksum'])
PY
)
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
# Gradle first, preserving the existing archive and dependency cache.
z=$B/gradle-dist/gradle-$v-bin.zip; d=$B/gradle-dist/gradle-$v
if ! sha "$h" "$z"; then
  $check && fail 'Gradle archive missing or invalid'
  echo "INSTALL Gradle $v"
  downloaded=false
  if sha "$h" "$B/gradle-archives/gradle-$v-bin.zip"; then mv "$B/gradle-archives/gradle-$v-bin.zip" "$z"; downloaded=true; fi
  if ! $downloaded; then
    for url in "https://downloads.gradle.org/distributions/gradle-$v-bin.zip" "https://services.gradle.org/distributions/gradle-$v-bin.zip" "https://github.com/gradle/gradle-distributions/releases/download/v$v/gradle-$v-bin.zip"; do
      if fetch "$url" -o "$z.part" && sha "$h" "$z.part"; then mv "$z.part" "$z"; downloaded=true; break; fi
    done
  fi
  $downloaded || fail 'Gradle download or checksum'
fi
if [[ ! -x $d/bin/gradle || $(cat "$d/.tiarca-sha256" 2>/dev/null || true) != "$h" ]]; then
  $check && fail 'Gradle distribution missing or invalid'
  stage=$(mktemp -d "$B/gradle-dist/.stage.XXXXXX")
  unzip -q "$z" -d "$stage"
  [[ -x $stage/gradle-$v/bin/gradle ]] || fail 'Invalid Gradle distribution'
  printf '%s\n' "$h" > "$stage/gradle-$v/.tiarca-sha256"
  rm -rf "$d"; mv "$stage/gradle-$v" "$d"; rmdir "$stage"
fi
echo "REUSE/VERIFIED Gradle $v SHA256=$h"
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
wrapper_cache="$B/gradle/wrapper/dists/gradle-$v-bin/$wrapper_key"
wrapper_dist="$wrapper_cache/gradle-$v"
wrapper_zip="$wrapper_cache/gradle-$v-bin.zip"
if ! $check; then
  mkdir -p "$wrapper_cache"
  if [[ ! -e $wrapper_dist && ! -L $wrapper_dist ]]; then ln -s "$d" "$wrapper_dist"; fi
  if [[ ! -e $wrapper_zip && ! -L $wrapper_zip ]]; then ln -s "$z" "$wrapper_zip"; fi
  [[ -x $wrapper_dist/bin/gradle ]] || fail 'Gradle wrapper cache conflicts with the verified distribution'
  sha "$h" "$wrapper_zip" || fail 'Gradle wrapper archive checksum mismatch'
  touch "$wrapper_zip.ok"
  touch "$wrapper_cache/gradle-$v.ok"
  ln -sfnT "$d" "$B/gradle-$v"
  echo "REUSE/VERIFIED Gradle wrapper cache via GRADLE_HOME (no duplicate distribution)"
fi
source "$B/activate.sh" 21
p=$(python3 "$B/proxy-options.py" JAVA_OPTS)
if [[ -n $p ]]; then export JAVA_OPTS="${JAVA_OPTS:-} $p"; fi
m=$S/cmdline-tools/latest/bin/sdkmanager
if [[ ! -x $m ]]; then
  $check && fail 'sdkmanager missing'
  fetch https://dl.google.com/android/repository/commandlinetools-linux-15859902_latest.zip -o "$B/download-cache/cmdline.zip.part"
  sha 4e4c464f145a7512b57d088ac6c278c03c9eea610886b35a5e0804e74eedf583 "$B/download-cache/cmdline.zip.part" || fail 'Android command-line tools checksum'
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
for j in 17 21 17; do source "$B/activate.sh" "$j"; validjdk "$JAVA_HOME" "$j" || fail 'Activation'; [[ $(command -v javac) == "$JAVA_HOME/bin/javac" ]] || fail 'PATH activation'; done
[[ -x $S/platform-tools/adb ]] && valid_platform && valid_build || fail 'SDK incomplete'
{ [[ -z $ndk ]] || valid_ndk; } || fail 'NDK incomplete'
{ [[ -z $cm ]] || valid_cmake; } || fail 'CMake incomplete'
[[ -s $S/licenses/android-sdk-license ]] || fail 'Android licenses missing'
if ! $check; then [[ $(gradle --version | sed -nE 's/^Gradle ([0-9.]+)$/\1/p') == "$v" ]] || fail 'Gradle version mismatch'; fi
printf 'SDK=%s NDK=%s CMake=%s BuildTools=%s Gradle=%s\n' "$sdk" "$ndk" "$cm" "$bt" "$v"
echo ROBOLECTRIC_CACHE_NON_VERIFICATO
echo TOOLCHAIN_CORE_READY
TIARCA_PROVISION
chmod 0755 "$helper_stage/activate.sh" "$helper_stage/provision.sh"
write_helper "$B/activate.sh" "$helper_stage/activate.sh"
write_helper "$B/proxy-options.py" "$helper_stage/proxy-options.py"
write_helper "$B/provision.sh" "$helper_stage/provision.sh"
trap - EXIT
rm -rf "$helper_stage"
exec bash "$B/provision.sh" "$@"
