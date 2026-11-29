#!/usr/bin/env python3
"""Consolidate distinct, previously verified canonical reading receipts only."""
import json
from pathlib import Path

BASE = {"fv30a": (25,29), "fv30b": (26,30), "fv30c": (22,29), "mk30": (19,24)}
PENDING = {"fv30a": {8,10,28,30}, "fv30b": {7,17,20,23},
           "fv30c": {1,2,7,14,15,26,29}, "mk30": {25,26,27,28,30}}
SCOPE = "FV30_HISTORICAL_CANONICAL_SQLITE_RESTART_FIRST_PAGE"

def read(path):
    return json.loads(Path(path).read_text())

def main():
    fv, mk = read("receipts/fv/summary.json"), read("receipts/mk/summary.json")
    assert fv["scope"] == mk["scope"] == SCOPE
    assert (fv["verified"], fv["eligible"], mk["verified"], mk["eligible"]) == (73,88,19,24)
    original = dict(fv["cohorts"], **mk["cohorts"])
    assert set(original) == set(BASE)
    recovered = {cohort: set() for cohort in BASE}
    for path, owner in (("han", "mk30"), ("mapping", "fv30a")):
        result = read(f"receipts/{path}/summary.json")
        assert result["scope"] == SCOPE and result["verified"] == result["eligible"] == 1
        assert result["inventory"] == "NOT_PROVEN" and result["readerUI"] == "NOT_TESTED"
        assert set(result["cohorts"]) == set(BASE)
        for cohort, row in result["cohorts"].items():
            expected = [30] if cohort == owner else []
            assert row["passedIndices"] == expected and not row["pending"]
            assert row["passed"] == row["observed"] == row["eligible"] == len(expected)
            assert row["stageCounts"] == dict.fromkeys(("COLLECTED","RESTORED","FIRST_PAGE_DECODED"),len(expected))
            assert set(expected) <= PENDING[cohort]
            assert not recovered[cohort].intersection(expected)
            recovered[cohort].update(expected)
    credit = read("receipts/credit/summary.json")
    assert credit["scope"] == SCOPE
    assert (credit["verified"], credit["eligible"]) == (2,3)
    assert credit["inventory"] == "NOT_PROVEN" and credit["readerUI"] == "NOT_TESTED"
    assert set(credit["cohorts"]) == set(BASE)
    credit_focus = {"fv30a": set(), "fv30b": {20,23}, "fv30c": {15}, "mk30": set()}
    credit_pass = {"fv30a": set(), "fv30b": {20}, "fv30c": {15}, "mk30": set()}
    for cohort, row in credit["cohorts"].items():
        selected, approved = credit_focus[cohort], credit_pass[cohort]
        assert row["passedIndices"] == sorted(approved)
        assert row["pending"] == sorted(selected-approved)
        assert (row["eligible"], row["observed"], row["passed"]) == (len(selected),len(selected),len(approved))
        assert row["stageCounts"] == dict.fromkeys(("COLLECTED","RESTORED","FIRST_PAGE_DECODED"),len(approved))
        assert selected <= PENDING[cohort] and not selected.intersection(recovered[cohort])
        recovered[cohort].update(approved)
    bokurano = read("receipts/bokurano/summary.json")
    assert bokurano["scope"] == SCOPE
    assert bokurano["verified"] == bokurano["eligible"] == 1
    assert bokurano["inventory"] == "NOT_PROVEN" and bokurano["readerUI"] == "NOT_TESTED"
    assert set(bokurano["cohorts"]) == set(BASE)
    for cohort, row in bokurano["cohorts"].items():
        expected = [23] if cohort == "fv30b" else []
        assert row["passedIndices"] == expected and not row["pending"]
        assert row["passed"] == row["observed"] == row["eligible"] == len(expected)
        assert row["stageCounts"] == dict.fromkeys(("COLLECTED","RESTORED","FIRST_PAGE_DECODED"),len(expected))
        assert set(expected) <= PENDING[cohort]
        assert not recovered[cohort].intersection(expected)
        recovered[cohort].update(expected)
    amagami = read("receipts/amagami/summary.json")
    assert amagami["scope"] == SCOPE
    assert amagami["verified"] == amagami["eligible"] == 1
    assert amagami["inventory"] == "NOT_PROVEN" and amagami["readerUI"] == "NOT_TESTED"
    assert set(amagami["cohorts"]) == set(BASE)
    for cohort, row in amagami["cohorts"].items():
        expected = [8] if cohort == "fv30a" else []
        assert row["passedIndices"] == expected and not row["pending"]
        assert row["passed"] == row["observed"] == row["eligible"] == len(expected)
        assert row["stageCounts"] == dict.fromkeys(("COLLECTED","RESTORED","FIRST_PAGE_DECODED"),len(expected))
        assert set(expected) <= PENDING[cohort]
        assert not recovered[cohort].intersection(expected)
        recovered[cohort].update(expected)
    japanese = read("receipts/japanese/summary.json")
    assert japanese["scope"] == SCOPE
    assert (japanese["verified"], japanese["eligible"]) == (1,2)
    assert japanese["inventory"] == "NOT_PROVEN" and japanese["readerUI"] == "NOT_TESTED"
    assert set(japanese["cohorts"]) == set(BASE)
    for cohort, row in japanese["cohorts"].items():
        selected = {7} if cohort == "fv30b" else {14} if cohort == "fv30c" else set()
        approved = {7} if cohort == "fv30b" else set()
        assert row["passedIndices"] == sorted(approved)
        assert row["pending"] == sorted(selected-approved)
        assert (row["eligible"], row["observed"], row["passed"]) == (len(selected),len(selected),len(approved))
        assert row["stageCounts"] == dict.fromkeys(("COLLECTED","RESTORED","FIRST_PAGE_DECODED"),len(approved))
        assert selected <= PENDING[cohort] and not selected.intersection(recovered[cohort])
        recovered[cohort].update(approved)
    result = {}
    for cohort, (passed, eligible) in BASE.items():
        prior = original[cohort]
        assert (prior["passed"], prior["eligible"], prior["observed"]) == (passed, eligible, eligible)
        assert set(prior["pending"]) == PENDING[cohort]
        previous_passes = set(prior["passedIndices"])
        assert len(previous_passes) == passed and not previous_passes.intersection(PENDING[cohort])
        new_passes = previous_passes | recovered[cohort]
        remaining = PENDING[cohort] - recovered[cohort]
        assert not new_passes.intersection(remaining) and len(new_passes | remaining) == eligible
        result[cohort] = dict(eligible=eligible, passed=len(new_passes),
                              passedIndices=sorted(new_passes), pending=sorted(remaining))
    total = sum(row["passed"] for row in result.values())
    pending = sum(len(row["pending"]) for row in result.values())
    assert (total,pending) == (99,13)
    summary = dict(scope=SCOPE, verified=total, eligible=112, cohorts=result,
                   inventory="NOT_PROVEN", readerUI="NOT_TESTED",
                   sourceRuns=[46145136795,46145185625,46197976676,46198106684,46205012118,46215018225,46271064424,46280720480])
    Path("consolidated-summary.json").write_text(json.dumps(summary, indent=2)+"\n")
    print(f"CANONICAL_CONSOLIDATED|verified={total}/112|pending={pending}|live=NOT_RUN")

if __name__ == "__main__":
    main()
