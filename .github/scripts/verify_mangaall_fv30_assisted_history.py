#!/usr/bin/env python3
"""Combine historical and assisted receipts without elevating assisted searches to first-pass."""
import json
from pathlib import Path

import run_mangaall_fv30_editorial_diagnostic as editorial

ROOT = Path("fv30-assisted-history")
ASSISTED = {("fv30a", 2), ("fv30b", 13), ("fv30b", 30)}
REFERENCES = {
    ("fv30a", 2): ["https://www.kadokawa.co.jp/pr/konosuba_comic/",
                   "https://dragonage-comic.com/product/konosuba/321412000220.html"],
    ("fv30b", 13): ["https://www.jbox.com.br/sobre-a-serie/reborn/",
                    "https://onisaga.com/title/katekyo-hitman-reborn?chapters=all&tab=details"],
    ("fv30b", 30): ["https://onisaga.com/title/the-outcast-dong-man-tang",
                    "https://www.donghuafan.com/en/donghua/the-outcast/adaptations/manhua"],
}


def main():
    history = json.loads((ROOT / "historical/summary.json").read_text())
    assisted = json.loads((ROOT / "editorial/summary.json").read_text())
    rows, digest = editorial.load()
    assert history["scope"] == "FV30_ABC_HISTORICAL_CANDIDATES_ONLY"
    assert history["uniqueCandidates"] == 79 and history["duplicateGroups"] == []
    assert assisted["scope"] == editorial.SCOPE and assisted["planSha256"] == digest
    assert assisted["complete"] is True and assisted["observations"] == assisted["expected"] == 13
    assert assisted["unassistedFirstPass"] == "UNCHANGED"
    expected = {}
    for job in editorial.JOBS:
        for row in editorial.selected(rows, job):
            key = (row["cohort"], row["index"], row["catalog"])
            assert key not in expected
            expected[key] = row
    observed = {}
    for receipt in assisted["works"]:
        key = (receipt["cohort"], receipt["index"], receipt["catalog"])
        assert key not in observed and editorial.validate_receipt(receipt, expected[key])
        observed[key] = receipt
    assert set(observed) == set(expected)
    candidates = {}
    for key, receipt in observed.items():
        if receipt["status"] == "CATALOG_IDENTITY_ATTESTED":
            assert key[:2] not in candidates
            candidates[key[:2]] = receipt
    assert set(candidates) == ASSISTED
    all_ids = {}
    for cohort, entries in history["cohorts"].items():
        for entry in entries:
            original = entry["candidate"]
            key = (cohort, entry["index"])
            if original is not None:
                assert key not in candidates
                all_ids.setdefault(original["identityDigest"], []).append(key)
            elif key in candidates:
                receipt = candidates[key]
                assert receipt["alternativeQueryUsed"] and receipt["creatorConstraintUsed"]
                all_ids.setdefault(receipt["identityDigest"], []).append(key)
                entry["assistedCandidate"] = dict(receipt, runId=46139477988,
                    aliasEvidence=REFERENCES[key], provenance="ASSISTED_ALIAS_AND_CREATOR")
    duplicates = [items for items in all_ids.values() if len(items) > 1]
    remaining = {cohort: [e["index"] for e in entries if e["candidate"] is None and
                         "assistedCandidate" not in e] for cohort, entries in history["cohorts"].items()}
    result = dict(schemaVersion=1, scope="FV30_ABC_UNASSISTED_AND_ASSISTED_CANDIDATES",
                  unassistedHistorical=79, assistedCandidates=3, uniqueCandidates=len(all_ids),
                  duplicateGroups=duplicates, remaining=remaining,
                  independentEditionOracle="PENDING", reading="NOT_RUN", cohorts=history["cohorts"])
    (ROOT / "summary.json").write_text(json.dumps(result, indent=2) + "\n")
    print(f"FV30_ASSISTED_HISTORY|unassisted=79|assisted=3|unique={len(all_ids)}/90|duplicates={len(duplicates)}")
    return len(all_ids) == 82 and not duplicates and sum(map(len, remaining.values())) == 8


if __name__ == "__main__":
    raise SystemExit(0 if main() else 1)
