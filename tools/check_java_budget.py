#!/usr/bin/env python3
"""Measure tracked production Java blobs, without tests, compression or rounding."""
import argparse
import subprocess

FINAL_LIMIT = 3_700_000
# Guard against uncontrolled growth of the complete production source inventory.
# Temporary review allowance for the approved 2026-12-16 structural performance
# block (PR #346, +15,611 bytes versus the previous measured baseline).
# Keep FINAL_LIMIT unchanged; do not add unallocated growth headroom.
# Typed Lua IPC compatibility correction: +1073 bytes, no spare headroom.
# CPU-first FIFO workload reduction, exact source inventory.
# Ordered history write batching, exact source inventory.
# CPU-first UI, network and workload diagnostics, exact source inventory.
# Batched receipts and transaction-local history IDs, exact source inventory.
# CPU-first committed FIFO and prepared statements, exact source inventory.
# Bounded FIFO read-ahead and diagnostic cache counts.
# CPU-first incremental IPC and bounded background history batching (exact inventory).
# User-approved private history continuity draft; exact new inventory.
REVIEW_LIMIT = 3_971_939


def count_java(ref):
    raw = subprocess.check_output(["git", "ls-tree", "-r", "-l", "-z", ref])
    total = files = 0
    for entry in raw.split(b"\0"):
        if not entry:
            continue
        meta, path = entry.split(b"\t", 1)
        mode, kind, oid, size = meta.split()
        parts = path.split(b"/")
        # All current app/chatlib production source sets, including flavors.
        # New modules or nonstandard source roots must be included explicitly.
        if (kind == b"blob" and len(parts) >= 4
                and parts[0] in (b"app", b"chatlib") and parts[1] == b"src"
                and not parts[2].startswith((b"test", b"androidTest"))
                and path.endswith(b".java")):
            total += int(size)
            files += 1
    return files, total


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ref", default="HEAD")
    parser.add_argument("--final", action="store_true", help="Require the comparison reference when explicitly requested")
    args = parser.parse_args()
    files, total = count_java(args.ref)
    limit = FINAL_LIMIT if args.final else REVIEW_LIMIT
    print(f"Production Java: {total:,} bytes in {files} files")
    print(f"Comparison reference: {FINAL_LIMIT:,}; above reference: {max(0, total-FINAL_LIMIT):,}")
    print(f"Active ceiling: {limit:,}")
    if not files or total > limit:
        raise SystemExit("Production Java budget exceeded or source inventory empty")


if __name__ == "__main__":
    main()
