#!/usr/bin/env bash
# Offline-first, incremental Gradle dependency warm-up for Cloud provisioning.
set -euo pipefail

root=$(git -C "${TIARCA_PROJECT_ROOT:-$PWD}" rev-parse --show-toplevel 2>/dev/null) || root=/workspace/TIARCA
[[ -r $root/gradle/wrapper/gradle-wrapper.properties ]] || {
  echo 'Cannot locate the TIARCA checkout' >&2
  exit 2
}
source "$root/tools/codex_cloud_activate.sh" 21
[[ -n ${GRADLE_USER_HOME:-} ]] || { echo 'GRADLE_USER_HOME is not set after activation' >&2; exit 2; }
export TIARCA_PROJECT_ROOT=$root
cd "$root"
prefetch_init="$root/tools/gradle_dependency_prefetch.init.gradle"
[[ -r $prefetch_init ]] || { echo "Missing Gradle init script: $prefetch_init" >&2; exit 2; }

echo "Gradle dependency cache: $GRADLE_USER_HOME"
echo 'Checking dependency artifacts offline before any download.'

resolve_build() {
  local offline=$1 project_dir=$2
  local -a args=(--no-daemon --init-script "$prefetch_init")
  [[ $offline == true ]] && args+=(--offline)
  [[ -n $project_dir ]] && args+=(--project-dir "$project_dir")
  ./gradlew "${args[@]}" tiarcaPrefetchDependencies
}

check_all_builds() {
  local result=0
  resolve_build true '' || result=1
  resolve_build true app/ircSettingsPlugin || result=1
  return "$result"
}

if check_all_builds; then
  echo 'All dependency artifacts are already available offline; no download was needed.'
  exit 0
fi

echo 'At least one dependency artifact is missing; resolving only the missing graph online.'
resolve_build false ''
resolve_build false app/ircSettingsPlugin

echo 'Verifying the complete dependency graph offline after prefetch.'
check_all_builds || {
  echo 'Gradle dependency prefetch completed, but the offline verification still failed.' >&2
  exit 1
}
echo 'Gradle dependency prefetch and offline verification passed.'
