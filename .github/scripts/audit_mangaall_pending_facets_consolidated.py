#!/usr/bin/env python3
"""Consolidate observed language coverage, editorial and technical status without promotion."""
import hashlib
import json
from pathlib import Path
import re
import sys
import unittest

from audit_mangaall_pending_matrix import one

FACETS = ("pt-br", "pt", "es")
TARGETS = {
    "fv30a-10": "mangadex:23b51846-bec4-41e4-a9a2-a034064d01eb",
    "fv30a-28": "mangadex:e499ff53-68d3-4c1a-8dbf-3cea42fca501",
    "fv30c-26": "mangadex:52ed62f8-2baf-4d7d-8948-dad4041fbab6",
    "mk30-25": "mangadex:06393a20-e247-4e4d-9f12-2a160f464f87",
    "mk30-26": "mangadex:b2df3b97-06b4-4544-8ec3-79bc41dfa03b",
    "mk30-27": "mangadex:eb22200f-2167-4dbe-8e4e-3f2966437771",
    "mk30-28": "mangadex:922d3987-3cb9-4c42-a510-db10795cafc0",
    "fv30b-17": "mangadex:7a1c6e41-6c2d-401e-90fe-baccb637a63e",
    "fv30c-07": "mangadex:3fba42cf-2ad6-4c30-a7ab-46cb8149208a",
    "fv30c-14": "mangadex:15b458ec-71fc-40b0-af60-656d0904490e",
}
FIRST = set(list(TARGETS)[:7])
SECOND = set(TARGETS) - FIRST
POSITIVE = {
    ("fv30a-10", "pt-br"): (1, "bb9f149b05def04d672cb08e7b4aeec661a754079d78b688b90cb5513f58fe83"),
    ("fv30b-17", "pt-br"): (62, "06b282ca796f707497a62ff47047dadaecb667e2f0c30019ab75901850a98c75"),
}


def read_cohort(doc, expected, run):
    assert doc["source"] == "MANGADEX_OFFICIAL_API" and doc["ratings"] == ["safe"]
    assert doc["facets"] == list(FACETS)
    assert doc["stopReason"] is None
    assert all(doc[k] == 0 for k in ("mangaDotRequests", "imageRequests", "externalUrlRequests", "canonicalPromotions"))
    assert doc["requests"] == len(expected) * 3
    pairs = {(r["caseId"], r["facet"]): r for r in doc["rows"]}
    assert len(pairs) == len(doc["rows"]) == len(expected) * 3
    assert set(pairs) == {(case, facet) for case in expected for facet in FACETS}
    out = {}
    for pair, row in pairs.items():
        case, facet = pair
        assert row["hid"] == TARGETS[case] and row["state"] == "TERMINAL"
        assert row["reportedTotal"] == row["observed"] == row["numbered"]
        assert row["canonicalPromotion"] is False
        assert row["oracleStatus"] == "UNREVIEWED" and row["reader"] == "NOT_EXECUTED"
        if pair in POSITIVE:
            count, release = POSITIVE[pair]
            assert row["observed"] == count and row["chapterOne"] == 1
            assert row["finding"] == "CHAPTER_ONE_METADATA_OBSERVED"
            assert row["chapterOneReleaseDigests"] == [release]
            assert row["chapterOneDelivery"] == {"NO_EXTERNAL_URL_OBSERVED": 1}
        else:
            assert row["observed"] == row["chapterOne"] == 0
            assert row["finding"] == "NO_ROWS_FOR_EXACT_FACET"
            assert row["chapterOneReleaseDigests"] == [] and row["chapterOneDelivery"] == {}
        out[pair] = dict(row, provenanceRun=run, ratingFilter=["safe"])
    return out


def consolidate(matrix, first, second, oregairu, lovely):
    assert matrix["baseline"] == 99 and matrix["eligible"] == 112
    assert matrix["auditNetworkRequests"] == matrix["newCanonicalPromotions"] == 0
    cases = {r["caseId"]: r for r in matrix["cases"]}
    assert len(cases) == len(matrix["cases"]) == 13 and set(TARGETS) <= set(cases)
    assert all(r["canonicalPromotion"] is False and r["oracleStatus"] == "UNREVIEWED" for r in cases.values())
    observed = read_cohort(first, FIRST, 46774002920)
    new = read_cohort(second, SECOND, 46870718725)
    assert not set(observed) & set(new)
    observed.update(new)
    assert len(observed) == 30
    assert oregairu["caseId"] == "fv30a-10" and oregairu["canonicalPromotion"] is False
    assert lovely["caseId"] == "fv30b-17" and lovely["canonicalPromotion"] is False
    for r in (oregairu, lovely):
        assert r["editionBinding"] == "NOT_ESTABLISHED"
    # Preserve the independently correlated technical receipts, not implied editorial authority.
    assert oregairu["canonicalSQLite"] == "PASS"
    assert lovely["canonicalSQLite"] == "NOT_EXECUTED"
    rows = []
    for case, prior in sorted(cases.items()):
        coverage = [observed[case, facet] for facet in FACETS if (case, facet) in observed]
        entry = dict(caseId=case, title=prior["title"], facets=coverage,
                     facetScope="EXACT_HID_SAFE_FILTER" if coverage else "NOT_OBSERVED",
                     oracleStatus="UNREVIEWED", editionBinding="NOT_ESTABLISHED",
                     canonicalPromotion=False)
        if case == "fv30a-10":
            entry.update(technicalStatus="SQLITE_RESTART_READER_PASS",
                         nextAction="INDEPENDENT_EDITION_BINDING_REVIEW")
        elif case == "fv30b-17":
            entry.update(technicalStatus="PT_BR_EXACT_CANDIDATE",
                         nextAction="EXACT_PT_BR_SQLITE_RESTART_READER_GATE")
        elif coverage:
            entry.update(technicalStatus="NO_ADDITIONAL_FACET_ROWS",
                         nextAction="ALTERNATE_AUTHORIZED_SOURCE_OR_NEW_EVIDENCE")
        else:
            entry.update(technicalStatus="NO_EXACT_HID_FACET_CAPTURE",
                         nextAction="REVIEW_UNRESOLVED_HISTORICAL_SOURCE_IDENTITY")
        rows.append(entry)
    return dict(baseline=99, eligible=112, pending=13, observedPairs=30,
                positivePairs=2, emptyPairs=28, unobservedCases=3,
                auditNetworkRequests=0, canonicalPromotions=0, cases=rows)


class Tests(unittest.TestCase):
    def fixture(self, expected):
        rows = []
        for case in sorted(expected):
            for facet in FACETS:
                value = POSITIVE.get((case, facet))
                count, release = value if value else (0, None)
                rows.append(dict(caseId=case, facet=facet, hid=TARGETS[case],
                    state="TERMINAL", reportedTotal=count, observed=count, numbered=count,
                    chapterOne=int(bool(value)), chapterOneReleaseDigests=[release] if value else [],
                    chapterOneDelivery={"NO_EXTERNAL_URL_OBSERVED":1} if value else {},
                    finding="CHAPTER_ONE_METADATA_OBSERVED" if value else "NO_ROWS_FOR_EXACT_FACET",
                    oracleStatus="UNREVIEWED", reader="NOT_EXECUTED", canonicalPromotion=False))
        return dict(source="MANGADEX_OFFICIAL_API", ratings=["safe"], facets=list(FACETS),
            requests=len(rows), stopReason=None, rows=rows, mangaDotRequests=0,
            imageRequests=0, externalUrlRequests=0, canonicalPromotions=0)

    def test_both_cohorts(self):
        self.assertEqual(len(read_cohort(self.fixture(FIRST), FIRST, 1)), 21)
        self.assertEqual(len(read_cohort(self.fixture(SECOND), SECOND, 2)), 9)

    def test_duplicate_pair_rejected(self):
        doc = self.fixture(SECOND)
        doc["rows"][1] = doc["rows"][0]
        with self.assertRaises(AssertionError):
            read_cohort(doc, SECOND, 2)

    def test_wrong_hid_rejected(self):
        doc = self.fixture(SECOND)
        doc["rows"][0]["hid"] = "mangadex:foreign"
        with self.assertRaises(AssertionError):
            read_cohort(doc, SECOND, 2)

    def test_unfinished_not_empty(self):
        doc = self.fixture(SECOND)
        doc["rows"][0]["state"] = "HTTP403"
        with self.assertRaises(AssertionError):
            read_cohort(doc, SECOND, 2)

    def test_no_promotion(self):
        doc = self.fixture(SECOND)
        doc["rows"][0]["canonicalPromotion"] = True
        with self.assertRaises(AssertionError):
            read_cohort(doc, SECOND, 2)

    def test_wrong_release_rejected(self):
        doc = self.fixture(SECOND)
        row = next(r for r in doc["rows"] if r["chapterOne"])
        row["chapterOneReleaseDigests"] = ["f" * 64]
        with self.assertRaises(AssertionError):
            read_cohort(doc, SECOND, 2)


def main():
    matrix = json.loads(one("inputs/matrix", "report.json"))
    first = json.loads(one("inputs/first", "facet-report.json"))
    second = json.loads(one("inputs/second", "facet-report.json"))
    oregairu = json.loads(one("inputs/matrix", "oregairu-sqlite-report.json"))
    lovely = json.loads(one("inputs/lovely", "lovely-editorial-report.json"))
    result = consolidate(matrix, first, second, oregairu, lovely)
    Path("pending-facets-consolidated.json").write_text(json.dumps(result, indent=2, ensure_ascii=False) + "\n")
    print("PENDING_FACETS_CONSOLIDATED|" + json.dumps({k:v for k,v in result.items() if k != "cases"}))


if __name__ == "__main__":
    if sys.argv[1:] == ["--selftest"]:
        unittest.main(argv=[sys.argv[0]])
    elif not sys.argv[1:]:
        main()
    else:
        raise SystemExit("unexpected arguments")
