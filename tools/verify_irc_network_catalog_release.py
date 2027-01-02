#!/usr/bin/env python3
"""Check that R8 retained Gson's IRC network catalog models in a release build."""
from __future__ import annotations

import argparse
from pathlib import Path
import sys


ROOT = Path(__file__).resolve().parents[1]
MODELS = (
    "io.mrarm.irc.identity.IrcNetworkCatalog$Catalog",
    "io.mrarm.irc.identity.IrcNetworkCatalog$Entry",
)


def verify(flavor: str) -> list[str]:
    report = ROOT / "app/build/outputs/mapping" / f"{flavor.lower()}Release" / "usage.txt"
    if not report.is_file():
        return [f"missing R8 usage report: {report.relative_to(ROOT)}"]
    removed = set()
    for line in report.read_text(encoding="utf-8", errors="replace").splitlines():
        if line.startswith("io.mrarm.irc.identity.IrcNetworkCatalog$"):
            removed.add(line.split(":", 1)[0])
    return [f"R8 removed Gson model members for {name}" for name in MODELS if name in removed]


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("flavor", choices=("Standard", "Fdroid"))
    flavor = parser.parse_args().flavor
    errors = verify(flavor)
    if errors:
        for error in errors:
            print(f"FAIL {error}", file=sys.stderr)
        return 1
    print(f"PASS R8 retained IRC network catalog Gson models ({flavor} release)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
