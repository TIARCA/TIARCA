# TIARCA Cloud Start Skill (JDK 21)

1. Before editing, choose the branch explicitly named by the user or task. If none is named, list remote branches with `python3 tools/codex_cloud_bootstrap.py checkout`, show the list, and ask which branch to use. Never infer or persist a future task's branch.
2. After selection, run `python3 tools/codex_cloud_bootstrap.py checkout --branch <selected-branch>` and stop if checkout alignment fails.
3. Activate the one repository helper and run its read-only preflight:

   ```sh
   set -euo pipefail
   source tools/codex_cloud_activate.sh 21
   python3 tools/codex_cloud_bootstrap.py check --robolectric
   ```

4. The preflight never installs or downloads. If it fails, report the exact missing component and stop. Environment provisioning belongs to the Cloud Install script, which delegates to `tools/codex_cloud_provision.sh`; do not recreate or duplicate its logic in Start Skill.
5. Continue only on JDK 21. Keep application Java source/target compatibility as declared by the selected checkout.
