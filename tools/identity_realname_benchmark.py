#!/usr/bin/env python3
"""Synthetic SQLite marginal-cost benchmark for Identity Archive GECOS associations.

Both variants persist the same 100,000 identity rows. The enabled variant adds
the schema-v24 atom dictionary and identity_real_names table/index operations.
This isolates SQLite field cost; it does not model Android scheduling, WAL
checkpointing, device storage, or the rest of the production identity schema.
"""
import argparse
import json
import os
import platform
import sqlite3
import statistics
import tempfile
import time
from pathlib import Path


IDENTITIES = 100_000
DISTRIBUTIONS = (100, 2_000, 100_000)
BATCH = 128
SAMPLE_QUERIES = 2_000


def build(path: Path, persist_names: bool, distinct_names: int) -> dict:
    db_path = path / "archive.sqlite"
    connection = sqlite3.connect(db_path)
    connection.execute("PRAGMA page_size=4096")
    connection.execute("PRAGMA journal_mode=WAL")
    connection.execute("PRAGMA synchronous=NORMAL")
    connection.execute("PRAGMA wal_autocheckpoint=0")
    connection.execute("PRAGMA foreign_keys=ON")
    connection.executescript("""
        CREATE TABLE atoms(id INTEGER PRIMARY KEY, value TEXT NOT NULL UNIQUE);
        CREATE TABLE identities(id INTEGER PRIMARY KEY, first_seen INTEGER NOT NULL,
                                last_seen INTEGER NOT NULL);
        CREATE TABLE observed_nodes(identity_id INTEGER PRIMARY KEY REFERENCES identities(id)
                                    ON DELETE CASCADE, nick INTEGER NOT NULL REFERENCES atoms(id),
                                    last_seen INTEGER NOT NULL);
        CREATE TABLE identity_aliases(identity_id INTEGER NOT NULL REFERENCES identities(id)
                                      ON DELETE CASCADE, nick INTEGER NOT NULL REFERENCES atoms(id),
                                      first_seen INTEGER NOT NULL,last_seen INTEGER NOT NULL,
                                      PRIMARY KEY(identity_id,nick)) WITHOUT ROWID;
        CREATE TABLE recognition_keys(identity_id INTEGER NOT NULL REFERENCES identities(id)
                                      ON DELETE CASCADE, kind INTEGER NOT NULL,
                                      p1 INTEGER NOT NULL REFERENCES atoms(id),
                                      PRIMARY KEY(identity_id,kind,p1)) WITHOUT ROWID;
    """)
    if persist_names:
        connection.executescript("""
            CREATE TABLE identity_real_names(identity_id INTEGER NOT NULL REFERENCES identities(id)
                                             ON DELETE CASCADE,
                                             real_name INTEGER NOT NULL REFERENCES atoms(id),
                                             first_seen INTEGER NOT NULL,last_seen INTEGER NOT NULL,
                                             PRIMARY KEY(identity_id,real_name)) WITHOUT ROWID;
            CREATE INDEX identity_real_name_expiry ON identity_real_names(last_seen);
        """)

    atom_ids = {}
    started = time.perf_counter_ns()
    cpu_started = time.process_time_ns()
    transactions = 0
    writes_before = connection.total_changes
    for start in range(1, IDENTITIES + 1, BATCH):
        end = min(IDENTITIES + 1, start + BATCH)
        connection.execute("BEGIN IMMEDIATE")
        for identity in range(start, end):
            nick = f"synthetic-nick-{identity:06d}"
            nick_id = atom_ids.get(nick)
            if nick_id is None:
                cursor = connection.execute("INSERT INTO atoms(value) VALUES(?)", (nick,))
                nick_id = cursor.lastrowid
                atom_ids[nick] = nick_id
            connection.execute("INSERT INTO identities VALUES(?,?,?)", (identity, 1, 1))
            connection.execute("INSERT INTO observed_nodes VALUES(?,?,?)", (identity, nick_id, 1))
            connection.execute("INSERT INTO identity_aliases VALUES(?,?,?,?)",
                               (identity, nick_id, 1, 1))
            if persist_names:
                real_name = f"synthetic-name-{(identity - 1) % distinct_names:06d}"
                name_id = atom_ids.get(real_name)
                if name_id is None:
                    cursor = connection.execute("INSERT INTO atoms(value) VALUES(?)", (real_name,))
                    name_id = cursor.lastrowid
                    atom_ids[real_name] = name_id
                connection.execute("INSERT INTO identity_real_names VALUES(?,?,?,?)",
                                   (identity, name_id, 1, 1))
        connection.commit()
        transactions += 1
    write_changes = connection.total_changes - writes_before
    processing_ns = time.perf_counter_ns() - started
    cpu_ns = time.process_time_ns() - cpu_started

    base_queries = []
    name_queries = []
    for index in range(SAMPLE_QUERIES):
        identity = 1 + (index * 7919) % IDENTITIES
        query_start = time.perf_counter_ns()
        connection.execute("SELECT last_seen FROM identities WHERE id=?", (identity,)).fetchone()
        base_queries.append(time.perf_counter_ns() - query_start)
        if persist_names:
            query_start = time.perf_counter_ns()
            connection.execute("SELECT a.value,r.last_seen FROM identity_real_names r "
                               "JOIN atoms a ON a.id=r.real_name WHERE r.identity_id=?", (identity,)).fetchone()
            name_queries.append(time.perf_counter_ns() - query_start)

    connection.execute("PRAGMA wal_checkpoint(PASSIVE)").fetchone()
    db_bytes = db_path.stat().st_size
    wal_path = Path(str(db_path) + "-wal")
    wal_bytes = wal_path.stat().st_size if wal_path.exists() else 0
    counts = {
        "identities": connection.execute("SELECT count(*) FROM identities").fetchone()[0],
        "atoms": connection.execute("SELECT count(*) FROM atoms").fetchone()[0],
        "identity_real_names": (connection.execute("SELECT count(*) FROM identity_real_names").fetchone()[0]
                                if persist_names else 0),
    }
    result = {
        "persist_realname": persist_names,
        "distribution_distinct_names": distinct_names,
        "identities": IDENTITIES,
        "batch_size": BATCH,
        "transactions": transactions,
        "write_changes": write_changes,
        "db_bytes": db_bytes,
        "wal_bytes": wal_bytes,
        "rows": counts,
        "processing_ms": processing_ns / 1_000_000,
        "cpu_ms": cpu_ns / 1_000_000,
        "base_query_median_us": statistics.median(base_queries) / 1_000,
        "realname_query_median_us": (statistics.median(name_queries) / 1_000 if name_queries else None),
    }
    connection.close()
    return result


def summarize(values):
    if not values:
        return None
    center = statistics.median(values)
    return {"median": center, "mad": statistics.median(abs(value - center) for value in values),
            "min": min(values), "max": max(values)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repeats", type=int, default=5)
    parser.add_argument("--identities", type=int, default=IDENTITIES)
    args = parser.parse_args()
    if args.repeats < 1 or args.identities != IDENTITIES:
        parser.error("this acceptance workload requires exactly 100,000 identities and at least one repeat")

    raw = []
    with tempfile.TemporaryDirectory(prefix="identity-realname-bench-") as temporary:
        root = Path(temporary)
        for distinct_names in DISTRIBUTIONS:
            for repeat in range(args.repeats):
                for persist_names in ((repeat % 2 == 1), (repeat % 2 == 0)):
                    run_dir = root / f"{distinct_names}-{repeat}-{int(persist_names)}"
                    run_dir.mkdir()
                    raw.append({"repeat": repeat + 1, **build(run_dir, persist_names, distinct_names)})

    measures = ("db_bytes", "wal_bytes", "write_changes", "transactions", "processing_ms",
                "cpu_ms", "base_query_median_us", "realname_query_median_us")
    summaries = []
    for distinct_names in DISTRIBUTIONS:
        baseline = [row for row in raw if row["distribution_distinct_names"] == distinct_names
                    and not row["persist_realname"]]
        enabled = [row for row in raw if row["distribution_distinct_names"] == distinct_names
                   and row["persist_realname"]]
        summaries.append({
            "distinct_names": distinct_names,
            "baseline": {metric: summarize([row[metric] for row in baseline if row[metric] is not None])
                         for metric in measures},
            "with_realname": {metric: summarize([row[metric] for row in enabled if row[metric] is not None])
                              for metric in measures},
            "marginal": {metric: summarize([new[metric] - old[metric]
                                             for old, new in zip(baseline, enabled)
                                             if old[metric] is not None and new[metric] is not None])
                         for metric in measures},
        })
    print(json.dumps({
        "schema_version": 1,
        "synthetic": True,
        "sqlite_version": sqlite3.sqlite_version,
        "python": platform.python_version(),
        "cpu_count": os.cpu_count(),
        "identities": IDENTITIES,
        "repeats": args.repeats,
        "batch_size": BATCH,
        "samples_per_query_metric": SAMPLE_QUERIES,
        "summary": summaries,
        "raw": raw,
        "limits": "SQLite schema-level marginal cost only; no Android/device/archive pipeline claim.",
    }, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
