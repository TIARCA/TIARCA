#!/usr/bin/env bash
# Run a requested Gradle invocation offline first. Retry once online only when
# Gradle explicitly reports that required dependencies are unavailable offline.
set -uo pipefail
root=$(git -C "${TIARCA_PROJECT_ROOT:-$PWD}" rev-parse --show-toplevel 2>/dev/null) || {
  echo 'TIARCA checkout unavailable' >&2; exit 2;
}
cd "$root" || exit 2
[[ -x ./gradlew ]] || { echo 'TIARCA Gradle wrapper unavailable' >&2; exit 2; }
if [[ ${1:-} == --preload-all ]]; then
  shift
  [[ $# == 0 ]] || { echo 'Usage: codex_cloud_gradle.sh [--preload-all]' >&2; exit 2; }
  exec bash tools/prepare_gradle_dependencies.sh
fi
[[ $# -gt 0 ]] || { echo 'Usage: codex_cloud_gradle.sh [--preload-all] <Gradle task and options...>' >&2; exit 2; }
log=$(mktemp "${TMPDIR:-/tmp}/tiarca-gradle.XXXXXX") || exit 2
trap 'rm -f "$log"' EXIT
echo 'Gradle attempt 1/2: offline'
./gradlew --offline "$@" 2>&1 | tee "$log"
status=${PIPESTATUS[0]}
(( status == 0 )) && exit 0
if ! grep -Eiq \
  '(No cached version of .* available for offline mode|not available for offline mode|offline mode.*(not cached|no cached)|Could not (resolve|find) .*because.*offline|dependency.*not cached)' "$log"; then
  echo 'Gradle failed for a reason other than a confirmed missing offline dependency; no retry.' >&2
  exit "$status"
fi
echo 'Gradle reported a missing offline dependency; retrying the requested invocation online once.' >&2
./gradlew "$@"
