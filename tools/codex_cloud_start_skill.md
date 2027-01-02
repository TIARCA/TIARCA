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

6. `/workspace/.gradle` is the canonical TIARCA Gradle cache. Before a full build, `codex_cloud_gradle.sh` checks available disk/inodes; it warns below 2.5 GiB free and blocks below 1.5 GiB (inode guard: warn below 5%, block below 1%). It serializes managed Gradle work with explicit output cleanup.

## Gradle su richiesta

Use the Cloud Gradle wrapper for requested build and test tasks. It runs the exact invocation offline first, then retries it online once only when Gradle reports an uncached dependency. Other failures are returned immediately without automatic recompilation or retesting.

```sh
tools/codex_cloud_gradle.sh :app:assembleStandardDebug
tools/codex_cloud_gradle.sh :app:testStandardDebugUnitTest
```

Use `--offline-only` when the check must prove cached dependency resolution without any online fallback. Inspect space with `python3 tools/codex_cloud_bootstrap.py space --diagnose`. Output cleanup is opt-in: run `clean-space` for a preview or `clean-space --apply` to remove only generated build output directories inside the current checkout. Never delete caches or toolchains to recover space.

The initial Cloud preflight stays lightweight and does not populate the full dependency cache. Full dependency preload remains an explicit option and uses the existing dependency graph resolver:

```sh
tools/codex_cloud_gradle.sh --preload-all
```

Do not make development progress depend on the Gradle dependency cache persisting between independent Cloud activities. The on-demand wrapper handles missing dependencies for each requested task.
