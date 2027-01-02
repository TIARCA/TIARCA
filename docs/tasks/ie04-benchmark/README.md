# IE-04 SQLite benchmark artifacts

Persistent benchmark package for legacy baseline commit `3abf2f8c96235c49923d16394e88cd1117c87a04` and the IEv2 cutover. The IEv2 harness lives in the repository at `app/src/test/java/io/mrarm/irc/identity/IE04FinalBenchmarkTest.java`; the legacy harness is preserved here as `IE04LegacyBaselineBenchmarkTest.java`. The included compressed 50k SQLite fixture is a snapshot; both harnesses also synthesize equivalent fixtures at 1k, 10k, and 50k.

## Reproduction

Run the final harness from the feature checkout using the Cloud Android/JDK 21 environment and `tools/codex_cloud_gradle.sh :app:testStandardDebugUnitTest --tests io.mrarm.irc.identity.IE04FinalBenchmarkTest`.

For the legacy side, use an isolated checkout of commit `3abf2f8c96235c49923d16394e88cd1117c87a04`, copy `IE04LegacyBaselineBenchmarkTest.java` to `app/src/test/java/io/mrarm/irc/identity/`, and run `:app:testStandardDebugUnitTest --tests io.mrarm.irc.identity.IE04LegacyBaselineBenchmarkTest`. Do not run that legacy test on the final IEv2 tree.

`legacy-results.xml` and `ie2-results.xml` contain the nine measurements per engine. `legacy-50000.db.gz.base64` decodes to the gzip stream for the 50k legacy SQLite fixture; restore it with `base64 -d legacy-50000.db.gz.base64 | gzip -dc > legacy-50000.db`. `SHA256SUMS` records artifact hashes.

## Results

Medians across three independent database resets per scale. Values in bytes and nanoseconds. Database size before VACUUM is after WAL checkpoint/truncate.

| Samples | Engine | Rows | DB before VACUUM | DB after VACUUM | Observe p50 / p95 | Resolve p50 / p95 |
|---:|---|---:|---:|---:|---:|---:|
| 1,000 | Legacy | 1,000 identities | 851,968 | 806,912 | 960,185 / 1,595,973 | 230,144 / 437,107 |
| 1,000 | IEv2 | 1,000 identities, 2,000 keys, 4,002 atoms | 425,984 | 405,504 | 859,730 / 1,643,738 | 352,200 / 780,022 |
| 10,000 | Legacy | 10,000 identities | 7,176,192 | 6,615,040 | 201,606 / 444,989 | 30,125 / 90,954 |
| 10,000 | IEv2 | 10,000 identities, 20,000 keys, 40,002 atoms | 3,616,768 | 3,313,664 | 201,011 / 487,943 | 109,781 / 296,881 |
| 50,000 | Legacy | 50,000 identities | 37,515,264 | 34,439,168 | 200,849 / 457,878 | 28,712 / 88,684 |
| 50,000 | IEv2 | 50,000 identities, 100,000 keys, 200,002 atoms | 18,898,944 | 17,338,368 | 195,690 / 428,193 | 106,944 / 259,401 |

After VACUUM, IEv2 reduced database size by 49.75%, 49.91%, and 49.66% at the three scales. For p50/p95, observation changed by -100,455/+47,765 ns (−10.5%/+3.0%) at 1k, −595/42,954 ns (−0.3%/+9.7%) at 10k, and −5,159/−29,685 ns (−2.6%/−6.5%) at 50k. Resolution changed by +122,056/+342,915 ns (+53.0%/+78.5%) at 1k, +79,656/+205,927 ns (+264.4%/+226.4%) at 10k, and +78,232/+170,717 ns (+272.5%/+192.5%) at 50k. This is a material latency tradeoff in the Robolectric host harness.

The size reductions are structural under equivalent clean synthetic loads. One-time savings from clearing historical installed-user data were not measured; no operational data was deleted. `dbstat` is unavailable in the bundled SQLite build, so per-table/index byte counts and SQLite statement counts could not be collected. Each repetition performed exactly N observation samples and N resolutions at the API boundary. Android PSS/native heap, APK size, and on-device timings were not measured.

## IE-05 two-endpoint comparison

`app/src/test/java/io/mrarm/irc/identity/IE04FinalBenchmarkTest.java` also
compares the old endpoint namespace against IEv2.1 `NETWORK` using the same
two-endpoint logical-network workload at 1k, 10k, and 50k identities. Each
replicate resets the database, makes 2N observation calls and 2N resolutions,
checkpoints/truncates WAL, and runs `VACUUM`. Raw replicate measurements are
preserved in `two-endpoint-results-2027-01-01.tsv`. Reproduce them with:

```sh
source tools/codex_cloud_activate.sh 21
./gradlew --offline :app:testStandardDebugUnitTest --tests io.mrarm.irc.identity.IE04FinalBenchmarkTest
```

Medians across the three replicates (bytes/ns; latency deltas are IEv2.1 minus
endpoint mode):

| Samples | Endpoint identities/keys | IEv2.1 identities/keys | Endpoint DB after VACUUM | IEv2.1 DB after VACUUM | DB delta | Observe p50 delta | Observe p95 delta | Resolve p50 delta | Resolve p95 delta |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 1,000 | 2,000 / 4,000 | 1,000 / 2,000 | 585,728 | 413,696 | −172,032 (−29.37%) | −27,574 (−12.29%) | +20,473 (+2.00%) | −6,031 (−5.19%) | −53,801 (−9.36%) |
| 10,000 | 20,000 / 40,000 | 10,000 / 20,000 | 5,091,328 | 3,399,680 | −1,691,648 (−33.23%) | −26,274 (−11.37%) | −129,032 (−7.77%) | −4,607 (−3.91%) | −84,649 (−8.88%) |
| 50,000 | 100,000 / 200,000 | 50,000 / 100,000 | 27,000,832 | 17,735,680 | −9,265,152 (−34.31%) | −23,384 (−10.06%) | +84,950 (+5.56%) | −4,606 (−3.86%) | +238,604 (+26.96%) |

The structural reduction comes from representing each logical identity once
when its observations arrive through two endpoints; atoms are the same in both
modes. The largest-scale resolve p95 rose by about 0.239 ms in this host test;
the other p95 deltas were within 0.13 ms. This is noisy Robolectric/JVM timing,
not an Android-device latency result. It is not treated as an established
significant regression, but the 50k resolve p95 should remain visible for
device/CI follow-up. No per-table/index sizes or exact SQLite statement counts
were available (`dbstat` is unsupported); the API call counts are exact.
Android memory/PSS, APK size, real-server `NETWORK` support, and on-device
performance were not measured. The one-time cutover reset savings are separate
and unmeasured.
