# TIARCA development infrastructure

## Checkout and branch selection

Start in the repository's existing branch. If the task names a branch, select that branch explicitly. If no branch is specified, list remote branches and ask the user to choose before checkout:

```sh
python3 tools/codex_cloud_bootstrap.py checkout
python3 tools/codex_cloud_bootstrap.py checkout --branch <selected-branch>
```

Checkout is fail-closed: it verifies the TIARCA remote, worktree cleanliness, remote ref, ancestry and exact resulting SHA. It never resets, stashes, force-pushes or chooses a branch automatically.

## Cloud setup and preflight

The Cloud Install entry point delegates to the canonical provisioner in the selected checkout. The Start Skill activates the same checked-in helper. Provisioning prepares JDK 21, derives Android/Gradle requirements from the checkout, verifies checksums, and incrementally reuses valid Gradle, Android and Robolectric components. Android SDK Command-line Tools are pinned to package revision 24.0 and archive 17093898; setup verifies the Google-published SHA-1 before extraction, and preflight requires the exact package revision from `source.properties`. JVM proxy/truststore settings use the environment's existing configuration without embedding credentials. The read-only bootstrap check does not install or download components.

Snapshot Lab remains the owner of the installed JDK and Android SDK. Activation, the wrapper distribution, and Gradle dependencies use the same `GRADLE_USER_HOME` (default `/workspace/.gradle`). Provisioning checks the toolchain and Robolectric support without prefetching every Gradle dependency. `tools/prepare_gradle_dependencies.sh` remains available for an explicit full dependency preload; it resolves the build classpaths without running application tests.

```sh
source tools/codex_cloud_activate.sh 21
python3 tools/codex_cloud_bootstrap.py check --robolectric
```

Java source and target compatibility remains declared by `app/build.gradle`; the runtime JDK used by CI and Cloud is JDK 21.

The initial Cloud preflight is intentionally lightweight: it provisions the required toolchain and does not run broad builds or tests to fill the Gradle dependency cache. For a requested Gradle invocation, use `tools/codex_cloud_gradle.sh <task and options...>`. It tries the exact invocation with `--offline`, then retries online once only when Gradle's output identifies a missing uncached dependency. Compilation, test, configuration, and other failures are returned without an automatic retry. Full dependency preload is available explicitly with `tools/codex_cloud_gradle.sh --preload-all`, which delegates to `tools/prepare_gradle_dependencies.sh`. Development must not depend on cache persistence between independent Cloud activities.

## CI and audit

The CI workflow runs Standard and F-Droid with JDK 21, tests native Lua/JNI, validates bootstrap and lifecycle helpers, and runs the task-specific static and dependency checks. Repository audit covers the exact tracked tree against its pinned baseline and retains complete artifacts. The reproducibility workflow builds the exact source SHA in two isolated Gradle homes and compares the resulting APKs.

Selective preflight reports the controls applicable to a diff; it does not execute or waive them. A cached proof is reusable only when its input fingerprint matches exactly.

## Lifecycle

`tools/task_lifecycle.py` validates versioned task contracts and records transitions, authorization, checkpoint, evidence and impediments. Mutations require the expected revision and use an atomic locked registry update. The helper does not change Git refs or publish commits. Functional-task state and checkpoints remain in the functional branch's registry; general lifecycle tooling belongs in the shared repository infrastructure.

For Gradle, the operational compromise is task-scoped provisioning: each requested task first uses dependencies available offline and may fetch missing dependencies with one online retry. In the Snapshot Lab check, the first `:app:testStandardDebugUnitTest` completed in 131.9 s and added 704.8 MB to `GRADLE_USER_HOME`; the second invocation completed offline in 2.6 s and added 13 KB. This demonstrates reuse within that activity. Persistence of the complete Gradle cache across independent Cloud activities remains **non verificata** and is not a prerequisite for resuming development.
