#!/usr/bin/env bash
# Print a GitHub Actions output. When the comparison is uncertain, run the test.
set -euo pipefail
base=${1:-}
changed=$(mktemp)
trap 'rm -f "$changed"' EXIT
if [[ ! "$base" =~ ^[0-9a-fA-F]{40}$ ]] ||
    ! git cat-file -e "$base^{commit}" 2>/dev/null ||
    ! git diff --no-renames --name-only -z "$base" HEAD -- > "$changed"; then
  echo 'Unable to compare changes; running Lua stress tests.' >&2
  echo 'required=true'
  exit 0
fi
while IFS= read -r -d '' path; do
  case "$path" in
    *[Ll][Uu][Aa]*|*.lua|app/src/main/cpp/*|third_party/*|chatlib/*|\
    app/ircSettingsPlugin/*|app/src/*/AndroidManifest.xml|\
    app/src/main/java/io/mrarm/irc/IRCService.java|\
    app/src/main/java/io/mrarm/irc/config/BackupManager.java|\
    .github/*|tools/*|gradle/*|gradlew|gradlew.bat|*.gradle|*.gradle.kts|\
    gradle.properties|*/CMakeLists.txt|*.cmake)
      printf 'Lua stress test required by %s\n' "$path" >&2
      echo 'required=true'
      exit 0
      ;;
  esac
done < "$changed"
echo 'No Lua, native, IRC core or build infrastructure changes.' >&2
echo 'required=false'
