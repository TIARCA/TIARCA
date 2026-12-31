#!/usr/bin/env bash
# Run a requested Gradle invocation offline first. Retry once online only when
# Gradle explicitly reports that required dependencies are unavailable offline.
set -uo pipefail
root=$(git -C "${TIARCA_PROJECT_ROOT:-$PWD}" rev-parse --show-toplevel 2>/dev/null) || {
  echo 'TIARCA checkout unavailable' >&2; exit 2;
}
cd "$root" || exit 2
[[ -x ./gradlew ]] || { echo 'TIARCA Gradle wrapper unavailable' >&2; exit 2; }
source "$root/tools/codex_cloud_activate.sh" 21 || exit 2
mkdir -p "$GRADLE_USER_HOME/tiarca"
exec {lock_fd}>"$GRADLE_USER_HOME/tiarca/space-maintenance.lock"
if ! flock -n "$lock_fd"; then
  echo 'A TIARCA Gradle operation or space cleanup is already active; refusing concurrent work.' >&2
  exit 2
fi
if [[ ${1:-} == --preload-all ]]; then
  shift
  [[ $# == 0 ]] || { echo 'Usage: codex_cloud_gradle.sh [--preload-all]' >&2; exit 2; }
  python3 tools/codex_cloud_bootstrap.py space || exit $?
  bash tools/prepare_gradle_dependencies.sh
  exit $?
fi
offline_only=false
if [[ ${1:-} == --offline-only ]]; then
  offline_only=true
  shift
fi
[[ $# -gt 0 ]] || { echo 'Usage: codex_cloud_gradle.sh [--offline-only] <Gradle task and options...>' >&2; exit 2; }
full_build=false
for arg in "$@"; do
  lower=${arg,,}
  case $lower in
    :*assemble*|:*bundle*|:*build*|:*test*|:*check*|:*lint*|:*connected*|:*install*) full_build=true ;;
  esac
done
if $full_build; then
  python3 tools/codex_cloud_bootstrap.py space --guard-build || exit $?
else
  python3 tools/codex_cloud_bootstrap.py space || exit $?
fi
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
if $offline_only; then
  echo 'Gradle reported a missing offline dependency; --offline-only forbids a network retry.' >&2
  exit "$status"
fi
echo 'Gradle reported a missing offline dependency; retrying the requested invocation online once.' >&2
./gradlew "$@"
