#!/usr/bin/env bash
# CI-only Android framework jars for Robolectric 4.17. No APK dependencies.
# Versions: robolectric/robolectric tag robolectric-4.17, DefaultSdkProvider.java.
# SHA-256: https://github.com/robolectric/robolectric-bazel/blob/4.17/bazel/robolectric.bzl
set -euo pipefail

destination=${1:?usage: prepare_robolectric_jars.sh DIRECTORY JAVA_MAJOR}
java_major=${2:?missing Java major version}
mkdir -p "$destination"
tmp=""
trap 'if [[ -n "$tmp" ]]; then rm -f "$tmp"; fi' EXIT

# API 28, 33 and 34 are explicitly tested; API 35 is the newest supported
# framework on Java 17. Java 21 also supports API 36 and 37.
artifacts=(
  '9-robolectric-4913185-2-i7 dbb1c88987b54cef3132695a1b4d2f4851ba06286a6fa7d15772f98fd1f0cdf7'
  '13-robolectric-9030017-i7 1c3fd182c03d47626686ca3b39c4ec5bdb0898b1056f4eb8f96f32c6209a5c04'
  '14-robolectric-10818077-i7 3fdac2d463f431c6b8d83b9d0ca739e795de75fffedee648c6761bd4bd864701'
  '15-robolectric-13954326-i7 06c4c8602d6db7486266a982bc55834ed6dfebd62a0b88daca204139ecf142cb'
)
case "$java_major" in
  17) ;;
  21)
    artifacts+=(
      '16-robolectric-13921718-i7 16f1f751643d1d3d5592008846bbdfc1e57cff15e6ec303d26584de3b6ac25ec'
      '17-robolectric-15733970-i7 30a15243ba9a6a016361876facc75432f4ec5db0f9e27d4984a4a6b167b432bd'
    )
    ;;
  *) echo "Unsupported Java version: $java_major" >&2; exit 1 ;;
esac

repositories=(
  https://maven-central.storage-download.googleapis.com/maven2
  https://repo.maven.apache.org/maven2
  https://repo1.maven.org/maven2
)

verify() {
  printf '%s  %s\n' "$1" "$2" | sha256sum --check --status
}

for artifact in "${artifacts[@]}"; do
  read -r version checksum <<< "$artifact"
  jar="android-all-instrumented-$version.jar"
  target="$destination/$jar"
  if [[ -f "$target" ]] && verify "$checksum" "$target"; then
    echo "Verified cached Robolectric jar: $jar"
    continue
  fi

  rm -f "$target"
  tmp=$(mktemp "$destination/.download.XXXXXX")
  downloaded=false
  for repository in "${repositories[@]}"; do
    echo "Fetching $jar from $repository"
    url="$repository/org/robolectric/android-all-instrumented/$version/$jar"
    if curl --fail --location --silent --show-error --retry 2 --retry-delay 2 \
        --retry-all-errors --connect-timeout 15 --max-time 180 --output "$tmp" "$url" &&
        verify "$checksum" "$tmp"; then
      mv "$tmp" "$target"
      tmp=""
      downloaded=true
      echo "Verified $jar"
      break
    fi
    echo "Download or checksum verification failed for $jar at $repository" >&2
    rm -f "$tmp"
  done
  if [[ "$downloaded" != true ]]; then
    echo "No verified copy of $jar could be obtained" >&2
    exit 1
  fi
done
