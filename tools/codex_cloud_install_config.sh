#!/usr/bin/env bash
# Cloud Install script entry point. Keep policy here minimal: the checked-out
# repository is the sole source of provisioning and activation behavior.
set -euo pipefail
root=${TIARCA_PROJECT_ROOT:-$PWD}
if ! git -C "$root" rev-parse --show-toplevel >/dev/null 2>&1; then
  for candidate in "$PWD/TIARCA" /workspace/TIARCA; do
    if git -C "$candidate" rev-parse --show-toplevel >/dev/null 2>&1; then root=$candidate; break; fi
  done
fi
root=$(git -C "$root" rev-parse --show-toplevel 2>/dev/null) || {
  echo 'TIARCA checkout is unavailable; select/attach the repository before setup.' >&2
  exit 2
}
[[ -r $root/tools/codex_cloud_provision.sh && -r $root/tools/codex_cloud_activate.sh ]] || {
  echo 'Canonical TIARCA Cloud helpers are missing from the selected checkout.' >&2
  exit 2
}
export TIARCA_PROJECT_ROOT=$root
case ${1:-} in
  '') bash "$root/tools/codex_cloud_provision.sh" ;;
  --check-only)
    source "$root/tools/codex_cloud_activate.sh" 21
    bash "$root/tools/codex_cloud_provision.sh" --check-only
    ;;
  *) echo 'Usage: codex_cloud_install_config.sh [--check-only]' >&2; exit 2 ;;
esac
source "$root/tools/codex_cloud_activate.sh" 21
python3 "$root/tools/codex_cloud_bootstrap.py" check --robolectric --root "$root"
