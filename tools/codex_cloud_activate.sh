#!/usr/bin/env bash
if [[ ${BASH_SOURCE[0]} == "$0" ]]; then exit 2; fi
_tbase=/workspace/scratch/tiarca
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
  if [[ -f $_trobo/.ready-$_tjava ]]; then export ROBOLECTRIC_DEPENDENCY_DIR=$_trobo; fi
fi
unset _trobo _tbase _tjava _troot _tver _tclean _tparts _tp _tjoined _tproxy _tcm
