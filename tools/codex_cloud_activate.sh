#!/usr/bin/env bash
if [[ ${BASH_SOURCE[0]} == "$0" ]]; then exit 2; fi
_tbase=${TIARCA_BASE:-/workspace/scratch/tiarca}
_tjava=${1:-21}
case $_tjava in 21) ;; *) echo 'TIARCA Cloud requires JDK 21' >&2; return 2;; esac
_troot=$(git -C "${TIARCA_PROJECT_ROOT:-$PWD}" rev-parse --show-toplevel 2>/dev/null) || _troot=/workspace/TIARCA
[[ -r $_troot/gradle/wrapper/gradle-wrapper.properties ]] || return 1

# Snapshot Lab owns its installed paths. Keep this repository helper as the
# single activation entry point and delegate environment variables to that
# existing activation file when its snapshot is present.
_tlab=/workspace/tiarca-lab
if [[ -e $_tlab/.snapshot-6MUXHNAW || -e $_tlab/activate || -d $_tlab/jdk21 || -d $_tlab/sdk ]]; then
  if [[ ! -r $_tlab/activate ]]; then
    echo "Snapshot Lab toolchain is present but $_tlab/activate is unavailable" >&2
    return 1
  fi
  if ! source "$_tlab/activate" "$_tjava"; then
    echo "Snapshot Lab activation failed for JDK $_tjava" >&2
    return 1
  fi
  export TIARCA_PROJECT_ROOT=$_troot TIARCA_JAVA_VERSION=$_tjava
  _tproxy=$(python3 "$_troot/tools/codex_cloud_proxy_options.py" GRADLE_OPTS) || return 1
  if [[ -n $_tproxy ]]; then export GRADLE_OPTS="${GRADLE_OPTS:-} $_tproxy"; fi
  unset _tlab _tjava _troot _tproxy _tbase
  return 0
fi

_tver=$(sed -nE 's@^distributionUrl=.*gradle-([0-9.]+)-bin\.zip$@\1@p' "$_troot/gradle/wrapper/gradle-wrapper.properties")
[[ $_tver =~ ^[0-9.]+$ && -x $_tbase/jdk-$_tjava/bin/javac && -x $_tbase/gradle-dist/gradle-$_tver/bin/gradle ]] || { echo 'TIARCA Cloud JDK 21 or Gradle is not provisioned' >&2; return 1; }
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
_tproxy=$(python3 "$_troot/tools/codex_cloud_proxy_options.py" GRADLE_OPTS) || return 1
if [[ -n $_tproxy ]]; then export GRADLE_OPTS="${GRADLE_OPTS:-} $_tproxy"; fi
unset ROBOLECTRIC_DEPENDENCY_DIR
if [[ -f $_troot/tools/prepare_robolectric_jars.sh ]]; then
  _trobo=$_tbase/robolectric/$(sha256sum "$_troot/tools/prepare_robolectric_jars.sh" | cut -d' ' -f1)
  export ROBOLECTRIC_DEPENDENCY_DIR=$_trobo
fi
unset _trobo _tbase _tjava _troot _tver _tclean _tparts _tp _tjoined _tproxy _tcm
