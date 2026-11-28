#!/usr/bin/env python3
"""Verify the 88 accumulated FV candidates and keep editorial receipts separate."""
import json
from pathlib import Path
import run_mangaall_fv30_editorial_diagnostic as editorial
from run_mangaall_fv30_editorial_retry import REMAINING, JOBS

ROOT = Path("fv30-four-catalog-history")
RECOVERED = {("fv30a", 14), ("fv30a", 22), ("fv30b", 4), ("fv30b", 12),
             ("fv30b", 16), ("fv30b", 21)}
PENDING = {("fv30a", 29), ("fv30c", 10)}


def main():
    prior = json.loads((ROOT / "prior/summary.json").read_text())
    retry = json.loads((ROOT / "retry/summary.json").read_text())
    assert prior["scope"] == "FV30_ABC_UNASSISTED_AND_ASSISTED_CANDIDATES"
    assert prior["uniqueCandidates"] == 82 and prior["duplicateGroups"] == []
    rows, digest = editorial.load()
    assert retry["scope"] == editorial.SCOPE and retry["planSha256"] == digest
    assert retry["complete"] is True and retry["observations"] == retry["expected"] == 9
    assert retry["unassistedFirstPass"] == "UNCHANGED"
    selected = {k: r for k, r in rows.items() if k[1] in REMAINING[k[0]]}
    expected = {}
    for job in JOBS:
        for row in editorial.selected(selected, job):
            key = (row["cohort"], row["index"], row["catalog"])
            assert key not in expected
            expected[key] = row
    observed, recovered = {}, {}
    for row in retry["works"]:
        key = (row["cohort"], row["index"], row["catalog"])
        assert key not in observed and editorial.validate_receipt(row, expected[key])
        observed[key] = row
        if row["status"] == "CATALOG_IDENTITY_ATTESTED":
            assert key[:2] not in recovered
            recovered[key[:2]] = row
    assert set(observed) == set(expected) and set(recovered) == RECOVERED
    all_ids, pending = {}, set()
    for cohort, entries in prior["cohorts"].items():
        assert [e["index"] for e in entries] == list(range(1, 31))
        for entry in entries:
            key = (cohort, entry["index"])
            candidate = entry["candidate"] or entry.get("assistedCandidate")
            if candidate is None and key in recovered:
                candidate = recovered[key]
                entry["assistedCandidate"] = dict(candidate, runId=46141238680,
                                                  provenance="ASSISTED_EDITORIAL_CONSTRAINT")
            if candidate is None:
                pending.add(key)
            else:
                all_ids.setdefault(candidate["identityDigest"], []).append(key)
    duplicates = [v for v in all_ids.values() if len(v) > 1]
    assert pending == PENDING and len(all_ids) == 88 and not duplicates
    result = dict(prior, scope="FV30_ABC_FOUR_CATALOG_BASELINE", assistedCandidates=9,
                  uniqueCandidates=88, duplicateGroups=duplicates,
                  remaining={c: sorted(i for k, i in pending if k == c) for c in prior["cohorts"]},
                  reading="NOT_RUN", independentEditionOracle="PENDING")
    (ROOT / "summary.json").write_text(json.dumps(result, indent=2) + "\n")
    print("FV30_HISTORY|unassisted=79|assisted=9|unique=88/90|duplicates=0|remaining=2")


if __name__ == "__main__":
    main()
