# BACKUP-02 benchmark artifacts

## Reproduction

Run from the repository root with the canonical JDK 21 activation. The scale is
an input to the test process, so use `--rerun-tasks` for each run:

```sh
BACKUP02_SCALE_MB=50 \
BACKUP02_RESULTS_FILE="$PWD/docs/tasks/backup02-benchmark/run.tsv" \
./gradlew --offline --rerun-tasks :app:testStandardDebugUnitTest \
  --tests io.mrarm.irc.config.BackupRestorePerformanceHarnessTest
```

Valid scales are 5, 50, 250 and 500 MiB. The harness writes synthetic
uncompressed SQLite public-history databases for ten server profiles, exports
plain and AES-256 ZIP archives, and restores them through `BackupManager`.
Each ordinary scale uses three reps for clean install, 50% overlap and repeat
restore in both archive modes. It checks row count and SHA-256 of ordered
history fields after clean and overlap restores. The 500 MiB scale uses three
clean restores per mode; overlap/repeat are described below.

The named `baseline-*before.tsv` files were captured before the production
change. `host-after-*` files were captured after it. `host-after-50-run2.tsv`
is a second independent three-rep run to check run-to-run variance. The
`calibration-nominal-5MiB-actual-21MiB.tsv` and older `host-baseline.tsv` are
retained for provenance but are not used in the before/after comparison.
`final-optin-smoke-5.tsv` is a final run of the opt-in harness after adding its
default skip guard; it confirms the documented invocation still executes the
5 MiB matrix and records phase output.

## Conditions and limits

These are Robolectric/JVM host measurements, not Android device timings or
Android process PSS. The harness models the dominant public history payload
and ten profiles; it does not synthesize the small IEv2/PVT/Lua/AutoMod
payloads, nor active IRC reconnection. Those semantics remain covered by the
existing BACKUP-01 tests. Public history is 97.8% of the supplied real backup's
uncompressed content, so this fixture isolates the dominant byte volume.

The nominal dimensions produced these actual expanded archive sizes:

| nominal | expanded ZIP bytes | history DB bytes | messages | profiles / DBs |
|---:|---:|---:|---:|---:|
| 5 MiB | 5,701,319 | 5,488,640 | 1,110 | 10 / 10 |
| 50 MiB | 52,395,729 | 52,183,040 | 11,080 | 10 / 10 |
| 250 MiB | 260,062,939 | 259,850,240 | 55,380 | 10 / 10 |
| 500 MiB | 519,585,499 | 519,372,800 | 110,750 | 10 / 10 |

At 500 MiB, the original all-scenario harness reached the existing
`ensureRestoreSpace` guard on the partial-overlap case (`Insufficient free
space for a recoverable restore`) after retaining a live 500 MiB history and
the required pre-restore snapshot. No live restore was applied. The harness
therefore records three clean installs per mode at 500 MiB and retains the
failed guarded attempt as `host-scale-500.tsv`. Smaller scales cover overlap
and repeat. The guard was not weakened.

`p50` below is the median of the listed reps. “p95 sample” is the maximum of
only three (or six for the second 50 MiB run); it is a useful observed tail,
not a statistically stable population percentile. Throughput divides expanded
ZIP bytes by p50 restore time. Free-space sampling occurs at phase boundaries,
not continuously. Heap numbers are JVM host heap, not Android RAM.

## Restore results

| size | mode / scenario | before p50 → after p50 | Δ | before max → after max |
|---:|---|---:|---:|---:|
| 5 MiB | plain clean | 503 → 403 ms | −20% | 768 → 735 ms |
| 5 MiB | plain overlap | 777 → 783 ms | +1% | 1,078 → 1,041 ms |
| 5 MiB | plain repeat | 1,004 → 816 ms | −19% | 1,301 → 880 ms |
| 5 MiB | AES clean | 777 → 585 ms | −25% | 829 → 652 ms |
| 5 MiB | AES overlap | 915 → 824 ms | −10% | 1,050 → 917 ms |
| 5 MiB | AES repeat | 967 → 867 ms | −10% | 1,036 → 878 ms |
| 50 MiB | plain clean | 1,540 → 1,258 ms | −18% | 1,771 → 1,862 ms |
| 50 MiB | plain overlap | 2,619 → 2,448 ms | −7% | 2,746 → 2,747 ms |
| 50 MiB | plain repeat | 2,887 → 2,962 ms | +3% | 3,203 → 3,494 ms |
| 50 MiB | AES clean | 3,109 → 2,203 ms | −29% | 3,138 → 2,473 ms |
| 50 MiB | AES overlap | 3,870 → 2,793 ms | −28% | 3,894 → 3,205 ms |
| 50 MiB | AES repeat | 4,472 → 3,354 ms | −25% | 4,973 → 3,871 ms |
| 250 MiB | plain clean | 7,893 → 3,773 ms | −52% | 8,061 → 5,327 ms |
| 250 MiB | plain overlap | 10,552 → 7,846 ms | −26% | 10,882 → 8,436 ms |
| 250 MiB | plain repeat | 12,641 → 8,520 ms | −33% | 13,410 → 10,239 ms |
| 250 MiB | AES clean | 12,899 → 8,445 ms | −35% | 13,104 → 12,829 ms |
| 250 MiB | AES overlap | 15,511 → 12,743 ms | −18% | 16,248 → 17,282 ms |
| 250 MiB | AES repeat | 18,296 → 15,056 ms | −18% | 18,406 → 15,661 ms |
| 500 MiB | plain clean | 10,884 → 9,448 ms | −13% | 14,609 → 10,025 ms |
| 500 MiB | AES clean | 23,686 → 20,620 ms | −13% | 25,483 → 20,664 ms |

The duplicate full validation removed from the direct restore measured about
0.2/0.7 seconds per pass at 50 MiB (plain/AES) and about 1.1/3.4 seconds at
250 MiB. In the 50 MiB UI path, an unencrypted archive previously incurred an
extra full pass in the initial `verifyBackupFile` call; the UI now selects the
password flow using ZIP headers and performs full integrity validation in
`availableCategories` before showing choices. Full validation remains in
`verifyBackupFile` for its public callers, and restore validates before staging
and applying. The shared recovery snapshot remains required for rollback; in
the 250 MiB repeat case it cost 5.4–6.4 seconds after the change, so it remains
a visible cost rather than being bypassed.

Per public-history import, the existing storage code runs one transaction per
profile and seven known SQL statements: ATTACH, BEGIN, conflict SELECT,
`history_imports` INSERT, public-history INSERT, COMMIT and DETACH. Thus each
full 10-profile benchmark restore performs 10 such transactions and 70 known
merge statements, independent of message count. This is a source-derived
statement count, not SQLite engine tracing; SQLite open/schema/checkpoint
internals and the recovery snapshot are excluded. Rows are counted from the
actual databases: clean inserts all messages, 50% overlap adds 50% and leaves
50% duplicate, repeat adds zero and leaves all messages duplicate. Ordered
row-content hashes match after clean and overlap restore.

The UI reports the active validate, staging, recovery, identity, PVT and public
history phase on the existing worker-thread flow. No percentage is shown
because no reliable byte-progress callback exists during the SQLite merge.
Cancellation remains disabled during the atomic/recovery-protected apply.

## Android-specific work still needed

No device was used. The user's real 14.33 MB encrypted backup was not attached
to this session, and no private data was copied into the repository. The
remaining validation is the Android procedure in `docs/tasks/BACKUP-02.md`:
restore that real backup on a device with its password, capture phase logs,
measure total duration and each phase, verify messages/categories/PVT owners,
repeat the restore, and observe UI responsiveness. BACKUP-02 stays IN_PROGRESS
until that device collaudo.
