#!/usr/bin/env python3
"""Retry only the eight still unresolved editorial cases after the adapter fix."""
import argparse
from pathlib import Path

import run_mangaall_fv30_editorial_diagnostic as core

REMAINING = {"fv30a": {14, 22, 29}, "fv30b": {4, 12, 16, 21}, "fv30c": {10}}
JOBS = {k: v for k, v in core.JOBS.items() if k != "b-mu-manhua"}


def main():
    p = argparse.ArgumentParser()
    m = p.add_mutually_exclusive_group(required=True)
    m.add_argument("--check", action="store_true")
    m.add_argument("--job", choices=tuple(JOBS))
    m.add_argument("--aggregate", action="store_true")
    a = p.parse_args()
    rows, digest = core.load()
    core.selftest(rows)
    selected = {key: row for key, row in rows.items() if key[1] in REMAINING[key[0]]}
    assert len(selected) == 8
    core.JOBS = JOBS
    core.OUT = Path("fv30-editorial-retry-results")
    assert sum(len(core.selected(selected, j)) for j in JOBS) == 9
    if a.check:
        print("FV30_EDITORIAL_RETRY|preflight=PASS|works=8|observations=9")
        return True
    return core.aggregate(selected, digest) if a.aggregate else core.run(selected, digest, a.job)


if __name__ == "__main__":
    raise SystemExit(0 if main() else 1)
