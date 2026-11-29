#!/usr/bin/env bash
# Print a GitHub Actions output for expensive checks. Uncertain comparisons run the check.
set -euo pipefail
base=${1:-}
mode=${2:-lua}
if [[ "$mode" != lua && "$mode" != reproducibility ]]; then
  echo "Unknown check mode: $mode; running the check." >&2
  echo "required=true"
  exit 0
fi
changed=$(mktemp)
trap 'rm -f "$changed"' EXIT
if [[ ! "$base" =~ ^[0-9a-fA-F]{40}$ ]] ||
    ! git cat-file -e "$base^{commit}" 2>/dev/null ||
    ! git diff --no-renames --name-only -z "$base" HEAD -- > "$changed"; then
  echo 'Unable to compare changes; running the check.' >&2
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
      printf '%s check required by %s\n' "$mode" "$path" >&2
      echo 'required=true'
      exit 0
      ;;
  esac
  if [[ "$mode" == reproducibility ]]; then
    case "$path" in
      *.jar|*.aar|*.so|*.apk|*.aab|*.jks|*.keystore|*proguard*|*consumer-rules*|\
      *.toml|*.lockfile|*.properties|.gitattributes|.gitmodules|\
      app/src/*/assets/*|app/src/*/jniLibs/*|app/src/*/res/raw/*)
        printf 'Reproducibility check required by %s\n' "$path" >&2
        echo 'required=true'
        exit 0
        ;;
    esac
  fi
done < "$changed"
echo "No relevant changes for $mode check." >&2
echo 'required=false'
