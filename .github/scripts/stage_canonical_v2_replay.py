#!/usr/bin/env python3
"""Stage frozen historical cases without inventing replay observations or oracles."""
import argparse
import hashlib
import json
from pathlib import Path

PENDING = {"fv30a": {10, 28}, "fv30b": {17},
           "fv30c": {1, 2, 7, 14, 26, 29}, "mk30": {25, 26, 27, 28}}
ELIGIBLE = {"fv30a": 29, "fv30b": 30, "fv30c": 29, "mk30": 24}
SOURCE_RUNS = [46145136795, 46145185625, 46197976676, 46198106684,
               46205012118, 46215018225, 46271064424, 46280720480]
CATALOGS = ["mal", "kitsu", "shikimori", "mangaupdates"]
SCOPE = "FV30_HISTORICAL_CANONICAL_SQLITE_RESTART_FIRST_PAGE"

def read(path):
    return json.loads(path.read_text(encoding="utf-8"))

def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()

def stage(receipt, repo):
    baseline = read(receipt)
    assert baseline["scope"] == SCOPE
    assert (baseline["verified"], baseline["eligible"]) == (99, 112)
    assert baseline["inventory"] == "NOT_PROVEN" and baseline["readerUI"] == "NOT_TESTED"
    assert baseline["sourceRuns"] == SOURCE_RUNS
    assert set(baseline["cohorts"]) == set(PENDING)
    original = repo / ".github"
    a = original / "mangaall-fv30-cohort-lock.json"
    bc = original / "mangaall-fv30-parallel-cohort-lock.json"
    mk = original / "mangaall-malkitsu30-cohort-lock.json"
    locks = {"fv30a": read(a)["works"], "mk30": read(mk)["works"]}
    locks.update({c["key"]: c["works"] for c in read(bc)["cohorts"]})
    assert set(locks) == set(PENDING)
    cases = []
    for cohort in sorted(PENDING):
        rows = locks[cohort]
        assert sorted(row["index"] for row in rows) == list(range(1, 31))
        state = baseline["cohorts"][cohort]
        passed, pending = set(state["passedIndices"]), set(state["pending"])
        assert pending == PENDING[cohort]
        assert len(passed) == state["passed"] == ELIGIBLE[cohort] - len(pending)
        assert len(state["passedIndices"]) == len(passed) and len(state["pending"]) == len(pending)
        assert not passed & pending and len(passed | pending) == state["eligible"] == ELIGIBLE[cohort]
        for row in rows:
            i = row["index"]
            if i not in passed | pending:
                continue
            cases.append(dict(caseId=f"{cohort}-{i:02d}", cohort=cohort, index=i,
                              title=row["title"], format=row["format"],
                              originalLanguage=row["originalLanguage"],
                              historical="READING_VERIFIED" if i in passed else "PENDING",
                              captureStatus="NOT_CAPTURED", oracleStatus="UNREVIEWED",
                              replayStatus="NOT_REPLAYABLE",
                              captureEligible=i in pending))
    assert len(cases) == 112 and len({c["caseId"] for c in cases}) == 112
    assert sum(c["captureEligible"] for c in cases) == 13
    assert sum(c["historical"] == "READING_VERIFIED" for c in cases) == 99
    return dict(schemaVersion=1, scope="CANONICAL_V2_REPLAY_STAGING",
                historicalReceiptSha256=sha(receipt), historicalRun=46312303593,
                historicalArtifact=15329693786, locks={p.name: sha(p) for p in (a, bc, mk)},
                catalogs=CATALOGS, readingLanguage="en", cases=cases,
                captureCount=0, reviewedOracleCount=0, replayableCount=0,
                productionPromotions=0)

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--receipt", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    manifest = stage(args.receipt, Path(__file__).resolve().parents[2])
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print("CANONICAL_V2_CORPUS|historical=99|pending=13|capture=0|oracle=0|replayable=0|live=NOT_RUN")

if __name__ == "__main__":
    main()
