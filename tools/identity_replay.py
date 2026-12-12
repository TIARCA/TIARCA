#!/usr/bin/env python3
"""Offline Harvester snapshot graph audit. Emits aggregate JSON only; no upload."""
import argparse
import collections
import hashlib
import json
import re
from datetime import datetime, timezone

GENERIC_IDENT = set("guest webirc android user ident unknown anonymous irccloud mibbit".split())
GENERIC_HOST = set("localhost services.simosnap.com bot.simosnap.com * 0 unknown 0.0.0.0 127.0.0.1 ::1".split())
FOLD = str.maketrans("ABCDEFGHIJKLMNOPQRSTUVWXYZ[]\\^", "abcdefghijklmnopqrstuvwxyz{}|~")
EVENTS = {"join", "message", "nick", "account", "chghost", "part", "quit", "kick", "mode", "topic", "away"}


def clean(value, cap):
    return value if len(value.encode("utf-16-le")) // 2 <= cap and not any(
        c.isspace() or ord(c) < 32 or 127 <= ord(c) <= 159 or c in ",;" for c in value) else ""


def authenticated(value):
    return value not in ("", "*", "0")


def keys(raw):
    n, i, h, a = [clean(s, cap) for s, cap in zip(raw, (64, 64, 192, 64))]
    if not n or not (i and h or authenticated(a)):
        return None
    n, a, i, h = n.translate(FOLD), a.translate(FOLD), i.lower(), h.lower()
    nick = not re.fullmatch(r"(guest|utente|user|ospite)[0-9_-]*", n)
    ident = len(i.encode("utf-16-le")) // 2 >= 5 and i not in GENERIC_IDENT
    host = bool(h) and h not in GENERIC_HOST
    out = []
    if authenticated(a):
        out.append(("ACCOUNT", a))
    if nick and ident:
        out.append(("NICK_IDENT", n, i))
    if host and ident:
        out.append(("HOST_IDENT", h, i))
    if host and h.startswith("simosnap-"):
        labels = h.split(".")
        if re.fullmatch(r"simosnap-[a-z0-9]+", labels[0]) and all(
                re.fullmatch(r"[a-z0-9-]+", label) for label in labels[1:]):
            if len(labels) >= 4 and labels[-1] == "ip":
                one = (len(labels), labels[-2])
                two = (len(labels), labels[-3], labels[-2])
                if nick:
                    out.extend([("NICK_IP1", n, one), ("NICK_IP2", n, two)])
                if ident:
                    out.extend([("IDENT_IP1", i, one), ("IDENT_IP2", i, two)])
            elif len(labels) >= 3 and not h.endswith(".ip"):
                count = 3 if h.endswith((".co.uk", ".com.au")) else 2
                if len(labels) > count:
                    provider = ".".join(labels[-count:])
                    if nick:
                        out.append(("NICK_PROVIDER", n, provider))
                    if ident:
                        out.append(("IDENT_PROVIDER", i, provider))
    return out


class UnionFind:
    def __init__(self, count):
        self.parents = list(range(count))
        self.sizes = [1] * count

    def root(self, index):
        while self.parents[index] != index:
            self.parents[index] = self.parents[self.parents[index]]
            index = self.parents[index]
        return index

    def union(self, left, right):
        left, right = self.root(left), self.root(right)
        if left == right:
            return
        if self.sizes[left] < self.sizes[right]:
            left, right = right, left
        self.parents[right] = left
        self.sizes[left] += self.sizes[right]


def audit(path):
    counts, raw, transitions = collections.Counter(), {}, set()
    digest = hashlib.sha256()
    previous = None
    definitions = {}
    first_ts, last_ts = None, None
    malformed = unresolved = byte_count = 0
    with open(path, "rb") as source:
        for line in source:
            digest.update(line)
            byte_count += len(line)
            try:
                row = json.loads(line)
            except (ValueError, UnicodeError):
                malformed += 1
                continue
            segment = (row["epoch"], row["segment"])
            if segment != previous:
                previous, definitions = segment, {}
            for number, _, value in row.get("defs", []):
                definitions[number] = value
            kind, ts = row["type"], row["ts"]
            counts[kind] += 1
            first_ts = ts if first_ts is None else min(first_ts, ts)
            last_ts = ts if last_ts is None else max(last_ts, ts)
            if kind not in EVENTS:
                continue
            user = definitions.get(row.get("user"))
            if not isinstance(user, list) or len(user) < 4:
                unresolved += bool(row.get("user"))
                continue
            fields = tuple(definitions.get(number, "") for number in user[:4])
            if not all(isinstance(value, str) for value in fields):
                continue
            n, i, h, a = fields
            if not n or not (i and h or authenticated(a)):
                continue
            if a == "0":
                a = "*"
            sample = (n, i, h, a)
            raw[sample] = None
            if kind == "nick":
                new = definitions.get(row.get("new_nick"))
                if isinstance(new, str) and new and i and h:
                    after = (new, i, h, a)
                    raw[after] = None
                    transitions.add((sample, after))
    nodes = list(raw)
    del raw
    graph = UnionFind(len(nodes))
    index, first, degrees = {}, {}, collections.Counter()
    keyless = invalid = 0
    for j, sample in enumerate(nodes):
        sample_keys = keys(sample)
        if sample_keys is None:
            invalid += 1
            continue
        if not sample_keys:
            keyless += 1
            continue
        index[sample] = j
        for key in sample_keys:
            if key in first:
                graph.union(j, first[key])
            else:
                first[key] = j
            degrees[key] += 1
    key_only_groups = len({graph.root(j) for j in index.values()})
    explicit = set()
    for before, after in transitions:
        if before in index and after in index:
            left, right = index[before], index[after]
            graph.union(left, right)
            if left != right:
                explicit.add(tuple(sorted((left, right))))
    sizes = collections.Counter(graph.root(j) for j in index.values())
    accounts = collections.defaultdict(set)
    for sample, j in index.items():
        a = clean(sample[3], 64)
        if authenticated(a):
            accounts[graph.root(j)].add(a.translate(FOLD))
    pairwise, stars = collections.Counter(), collections.Counter()
    for key, degree in degrees.items():
        root = graph.root(first[key])
        pairwise[root] += degree * (degree - 1)
        stars[root] += degree - 1
    for left, _ in explicit:
        root = graph.root(left)
        pairwise[root] += 2
        stars[root] += 1
    oversized = [root for root, size in sizes.items() if size > 512]
    pairwise_over = [root for root, count in pairwise.items() if count > 4096]
    return {
        "source_bytes": byte_count, "sha256": digest.hexdigest(),
        "start_utc": datetime.fromtimestamp(first_ts, timezone.utc).isoformat() if first_ts is not None else None,
        "end_utc": datetime.fromtimestamp(last_ts, timezone.utc).isoformat() if last_ts is not None else None,
        "rows": sum(counts.values()), "events": dict(counts), "malformed": malformed,
        "unresolved": unresolved, "raw_tuples": len(nodes), "invalid": invalid,
        "keyless_tuples_excluded": keyless, "keyed_nodes": len(index),
        "distinct_keys": len(degrees), "key_memberships": sum(degrees.values()),
        "keys_by_kind": dict(collections.Counter(key[0] for key in degrees)),
        "key_only_groups": key_only_groups, "distinct_nick_links": len(explicit),
        "groups": len(sizes), "multi_account_groups": sum(len(a) > 1 for a in accounts.values()),
        "largest_groups": sorted(sizes.values(), reverse=True)[:10],
        "groups_over_512_nodes": len(oversized),
        "groups_over_4096_pairwise_evidence": len(pairwise_over),
        "nodes_in_pairwise_overflow_groups": sum(sizes[root] for root in pairwise_over),
        "groups_over_4096_star_evidence": sum(count > 4096 for count in stars.values()),
        "max_star_evidence": max(stars.values(), default=0),
        "scope": "SimosNap / RFC1459 snapshot, all observations retained",
        "limitations": [
            "Not the Android writer or chronological replay; use a single network export of at most 30 days.",
            "Journal account/mask snapshots can include cached fields; WHO/WHOX coverage may differ from live parser.",
            "Account and CHGHOST old/new transitions are not reconstructed; keyless lifetimes are omitted.",
            "Case folding/validation approximates Java for Unicode. No ground truth for natural persons."
        ],
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("journal", help="Local SimosNap Harvester compact JSONL export (not uploaded)")
    args = parser.parse_args()
    print(json.dumps(audit(args.journal), indent=2, sort_keys=True))
