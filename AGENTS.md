# TIARCA — Instructions for coding agents

This file provides repository-wide instructions to Codex and other coding agents.
Follow the live repository as the source of truth; these instructions are not a substitute for inspecting the code.

## Project
- Repository: `TIARCA/TIARCA`.
- Android IRC client evolved from Revolution IRC.
- Application ID: `io.tiarca.irc`; license: `GPL-3.0-only`.
- The application uses Java/Android and Gradle. Inspect the current build files for versions and toolchain requirements.

## Before any change
1. Check the default branch and its current HEAD, `app/build.gradle` (`versionName` and `versionCode`), latest tag/release, and relevant open issues, PRs and branches.
2. Read the current implementation, related resources/tests, and the actual workflows in `.github/workflows/`. Do not infer existing classes, methods, APIs or behavior from prior conversations.
3. Identify the likely root cause and the smallest coherent change. Avoid unrelated refactoring and preserve backward compatibility.
4. If the user requests analysis only, or says not to implement yet, **do not change files**.

## Development and pull requests
- Work in a dedicated task branch and use a pull request targeting `main`; do not push development work directly to `main`.
- Do not bypass review policies, required checks, or branch protections. Never force-push `main` or move published tags.
- Keep changes localized, readable, reversible and consistent with existing architecture.
- Do not add dependencies, permissions, network access or build tools without a concrete justification.
- Before merging a requested change, inspect the PR diff and ensure the required CI is green. If checks are pending or failing, report that rather than claiming success.

## Active lightweight review (PR #346)

- The active plan is [TIARCA leggera](docs/lua/NATIVE_CLEANUP_ROADMAP.md). The previous R1–R6 sequence, 4.5/4.6 audit and Q1–Q8 queue are suspended; historical findings remain evidence, not automatically closed. Read the live roadmap and [coordination](docs/audit/COORDINATION.md) before work.
- Production source size has no fixed acceptance ceiling. Measure size and resource use when relevant, while preserving functionality, security, Android/F-Droid compatibility, reproducibility and maintainability.
- Lightweight APK, installed/data/cache footprint, RAM, CPU, battery, I/O and responsiveness are core requirements. Measure comparable workloads. No architecture is sacrosanct; coherent redesign is allowed, but do not sacrifice security, agreed behavior, data or necessary compatibility. Ask for an explicit decision before functional trade-offs or accepting a regression.
- Work by substantial coherent selective reconstruction blocks S1–S5, not routine micro-commits. The 12 December commit 42a377a7 is an architectural reference, not a blanket rollback; current behavior and tests are the specification. Prefer deletion and simplification; report whole-source byte deltas and evidence per block. Do not require per-file 100% semantic attestations or pursue every theoretical warning. Preserve useful tests and existing gates.
- Use the branch selected under the Codex task protocol and existing PR #346 when applicable; do not create additional task branches. Single authorized writer; reviewers read-only. Verify expected parent SHA before fast-forward; never overwrite another writer. No merge, Candidate, version/tag/release or main changes without explicit approval. Do not cancel jobs. No unattended execution claimed without verification.

## Codex task protocol

- At task start, read `docs/tasks/README.md` and `docs/tasks/registry.json`; the registry is authoritative for task contracts, lifecycle status, authorization, checkpoint and evidence. Validate it with `python tools/task_lifecycle.py validate`. Do not start a queued task unless a user explicitly authorizes it and it is moved to `READY_FOR_CODEX` then acquired through the lifecycle. If its branch is unspecified, list relevant branches and ask the user; never infer or persist a future execution branch. Mutations require the expected registry revision and must be recorded through the lifecycle tool.

- Use `.codex/config.toml` only for configuration keys verified by the installed Codex CLI. The requested profile is `gpt-6-luna` with `medium` reasoning; a model catalog/config check does not prove which model served a conversation.
- Select the task branch before making any change. Use an explicit branch from the user's instruction; otherwise use the authorized branch recorded in the task. If both are present and disagree, ask the user to resolve the conflict. If neither exists, fetch the current remote branch list, identify the default branch and branches attached to open PRs, and ask which branch to use. Never infer `main`, the current branch, or a previous task's branch. Keep the selected branch as the authorized destination for the whole task.
- Branch selection is an interactive Codex responsibility. Setup scripts must not prompt for, infer, or persist a future task's branch. For a first checkout that does not contain repository scripts, Codex first selects the branch, then uses Git to fetch and check out that exact remote branch without overwriting local work; only then can repository bootstrap scripts be run.
- After selection, run `python tools/codex_cloud_bootstrap.py checkout --branch <selected-branch>`; stop without changing files if the worktree is dirty, `origin` is not `TIARCA/TIARCA`, the remote branch does not exist, or local HEAD/branch cannot be aligned to the remote with a fast-forward. Verify HEAD equals the fetched remote SHA even when already on the requested branch. Never reset, force-update or delete a branch.
- Environment setup is branch-independent: `python tools/codex_cloud_bootstrap.py setup` installs/validates persistent environment components and never checks out a task branch. Per-task startup performs selection, checkout, a light preflight and task acquisition separately.
- Read this file, `docs/audit/COORDINATION.md`, the live roadmap and only the applicable task section. Use `rg` and bounded `sed` excerpts. Reuse an existing test, build or audit result only when its SHA and relevant input fingerprint match.
- Before selecting tests, consult `docs/tasks/test_inventory.json` with `python3 tools/preflight.py --base <base-ref> --head HEAD`. Unknown paths or an unresolved base require the full CI gate. Treat an exact-SHA/fingerprint PASS as a candidate for reuse only after verifying its referenced result; the preflight tool never runs or skips checks.
- `python tools/codex_cloud_bootstrap.py check` is read-only and never installs dependencies. `setup` is for the persistent Cloud install step; it prepares pinned Android Command-line Tools, SDK platform, NDK and CMake when missing, lets the checksum-pinned Gradle wrapper prepare Gradle, and uses the existing Robolectric helper only when requested. It never accepts Android licenses or replaces Python/Java; license acceptance requires the user's interactive action.
- Before edits, record the expected parent SHA. Before publishing, verify that the authorized remote branch still has that exact parent; stop and reconcile any change. Never force-push, merge, or publish to another branch.
- Separate environment failures from code failures. At an interruption, save a checkpoint with branch, SHA, changed paths, completed checks, blocker and next command. Report only checks and CI runs observed on the relevant SHA.

## Versions, Candidate builds, tags and releases
- **Never change `versionName` or `versionCode` automatically** for fixes, features, tests or Candidate builds.
- Do not create/push release tags, publish releases, or modify existing tags/releases without explicit user authorization.
- A Candidate is not a stable release. The manual `.github/workflows/candidate.yml` creates signed test artifacts without publishing.
- The official `.github/workflows/release.yml` handles publishing from a valid `v<versionName>` tag. Do not replace it with a manual GitHub Release.
- For an explicitly authorized release, update versions and `CHANGELOG.md`, run `python tools/sync_release_home.py` and commit the resulting README changes before tagging. Confirm CI passes on the definitive commit.
- Preserve byte-for-byte reproducibility checks and the relationship between source, tag, APK and checksum.

## CI and local validation
- Treat `.github/workflows/ci.yml` as authoritative: inspect it each time rather than assuming its steps are unchanged.
- At the time this file was added, CI checked translations, release-home synchronization, unit tests, debug/release compilation and APK distribution checks for both `Standard` and `Fdroid` flavors.
- Relevant commands (confirm task names against current Gradle files before running):
  - `python tools/translation_structure_audit.py`
  - `python tools/sync_release_home.py --check`
  - `./gradlew :app:testStandardDebugUnitTest :app:testFdroidDebugUnitTest`
  - `./gradlew :app:assembleStandardDebug :app:assembleFdroidDebug`
  - `./gradlew :app:assembleStandardRelease :app:assembleFdroidRelease`
  - `python tools/verify_distribution_apk.py Standard` and `python tools/verify_distribution_apk.py Fdroid`
- Run relevant focused tests first, then broader checks as appropriate. Report environment limitations separately from actual code failures.
- A successful build does **not** prove that a bug is fixed. Distinguish implementation, compilation, automated tests and manual device verification.

## F-Droid and Android compatibility
- Keep `standard` and `fdroid` product flavors in the same source tree unless a design change is explicitly requested.
- Respect the distribution-specific updater behavior; the F-Droid variant must not silently regain the GitHub updater or its APK installation permission.
- Review changes affecting manifests, signing, Gradle/Maven sources, prebuilt binaries, Android permissions, cleartext network traffic, WebView, external intents, file access, and APK installation.
- Never store signing material, credentials, API secrets or private certificates in source control or logs. Signing secrets belong in the approved GitHub Actions secret infrastructure.
- Preserve reproducible builds and avoid unnecessary or unreviewable binary dependencies.

## IRC behavior, UI and preferences
- Preserve correct IRC protocol semantics and network/server compatibility. For reported bugs, find the underlying cause rather than introducing cosmetic workarounds.
- For UI changes, consider light/dark themes, graphic presets, touch gestures, accessibility, and actual rendered behavior.
- In TIARCA, a **theme** (light/dark colors/resources) differs from a **graphic preset** (the full chat appearance configuration).
- When a user manually changes an appearance setting managed by the selected preset, the preset should become `Personalizzato` unless the requested design specifies otherwise.
- For persistent settings, verify defaults, storage/load, migration, reset, manual backup/restore and Android backup/device transfer as applicable.
- When changing visible user-facing functionality, update the relevant documentation or changelog as appropriate, but do not describe unreleased features as already available.

## Security and privacy
- Keep diagnostic data and examples free from credentials, personal chat content and other unnecessary sensitive information.
- Do not weaken TLS, WebView, URI or Android security boundaries as a shortcut.
- Before removing an APK-related permission or code path, inspect how it affects the built-in updater.

## Completion report
For each implementation task, report:
1. Root cause or findings (if known).
2. What changed and the principal files.
3. Branch, commit and PR (and merge status if applicable).
4. Tests actually run and their results.
5. Manual verification still needed.
6. Any uncertainty explicitly marked **non verificato**.

Do not claim work, tests, approval or deployment that did not actually happen.

## Shared development infrastructure
- GitHub Actions and Codex Cloud use JDK 21. Keep application Java source/target compatibility at the values declared by `app/build.gradle`.
- Read `docs/DEV_INFRASTRUCTURE.md` before changing Cloud bootstrap, preflight, lifecycle, CI audit, or reproducibility helpers.
- Select work branches explicitly. The Cloud bootstrap must fail closed when no branch is supplied; never bind shared infrastructure to a functional branch name.
- Keep task registry state scoped to the task being executed. Do not copy functional-task status or checkpoints between branches as part of infrastructure changes.
