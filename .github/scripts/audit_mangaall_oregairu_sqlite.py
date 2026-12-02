#!/usr/bin/env python3
"""Join the real Android SQLite/Reader receipt; retain independent editorial gate."""
import copy
import hashlib
import json
from pathlib import Path
import sys
import unittest

from audit_mangaall_pending_matrix import one
from audit_mangaall_oregairu_editorial import CASE, HID, RELEASE

FACET = "pt-br"
HID_DIGEST = hashlib.sha256(("provider-binding:" + hashlib.sha256(
    ("app.tsuzuki.mangaall\0" + FACET + "\0" + HID).encode()
).hexdigest()).encode()).hexdigest()
OWNER_DIGEST = hashlib.sha256(b"shikimori:80091").hexdigest()
PROOF = "HISTORICAL_OWNER_CORROBORATED_FOR_DIAGNOSTIC"


def assess(matrix, editorial, prior_reader, preflight, verdict):
    assert matrix["baseline"] == 99 and matrix["eligible"] == 112
    assert len(matrix["cases"]) == 13
    cases = [r for r in matrix["cases"] if r["caseId"] == CASE]
    assert len(cases) == 1 and cases[0]["canonicalPromotion"] is False
    for doc in (editorial, prior_reader, preflight, verdict):
        assert doc["caseId"] == CASE and doc["canonicalPromotion"] is False
        assert doc["editionBinding"] == "NOT_ESTABLISHED"
    assert editorial["workIdentity"] == "CORROBORATED_FOR_REVIEW"
    assert editorial["source"]["hid"] == prior_reader["hid"] == HID
    assert prior_reader["canonicalSQLite"] == "NOT_EXECUTED"
    assert prior_reader["releaseDigest"] == preflight["releaseDigest"] == verdict["releaseDigest"] == RELEASE
    assert prior_reader["facet"] == preflight["facet"] == verdict["facet"] == FACET
    assert prior_reader["reader"] == "FIRST_PAGE_DECODED" and prior_reader["restartObserved"] is True
    assert preflight["catalog"] == "shikimori" and preflight["ownerEvidence"] == PROOF
    assert preflight["ownerCrosswalk"] == "NOT_ESTABLISHED"
    assert preflight["ownerDigest"] == OWNER_DIGEST and preflight["hidDigest"] == HID_DIGEST
    assert preflight["eligible"] == 1 and preflight["baseline"] == 99
    assert verdict["outcome"] == verdict["canonicalSQLite"] == "PASS"
    assert verdict["restartObserved"] is True and verdict["readerUI"] == "NOT_TESTED"
    assert verdict["signed"] == "NO" and verdict["oracleStatus"] == "UNREVIEWED"
    collect, restore = verdict["collect"], verdict["restore"]
    for doc, phase, status in ((collect, "COLLECT", "COLLECTED"), (restore, "RESTORE", "RESTORED")):
        assert doc["phase"] == phase and doc["readingFacet"] == FACET
        assert doc["complete"] is True and doc["processOk"] is True and doc["invalid"] == 0
        assert doc["works"] == [dict(catalog="shikimori", index=10, status=status)]
    assert collect["readerInventory"] == dict(status="VALID", rows=[dict(
        chapterOneReleaseDigests=[RELEASE], hidDigest=HID_DIGEST, index=10,
        mapped=1, observations=1, outcome="TERMINAL_MAPPED", pages=1, source="mangadex")])
    assert collect["diagnostics"] == [dict(associations=1, chapterOne=1, chapters=1,
        dexOptions=1, dotOptions=0, evidence=1, index=10, rivalReleaseRefs=0, verified=1)]
    for key in ("lookupFailures", "chapterFailures", "optionRejections", "catalogSearchFailures"):
        assert collect[key] == []
    assert collect["acquisition"] and all(r["source"] == "MANGADEX" for r in collect["acquisition"])
    reader = restore["reader"]
    assert reader["complete"] is True and reader["processOk"] is True and reader["invalid"] == 0
    assert reader["works"] == [dict(catalog="shikimori", index=10, status="FIRST_PAGE_DECODED")]
    assert reader["releaseEvidence"] == dict(status="CORRELATED", rows=[dict(
        hidDigest=HID_DIGEST, index=10, inventoryMatch="EXACT",
        outcome="FIRST_PAGE_DECODED", releaseIdDigest=RELEASE, source="mangadex")])
    assert restore["readerFailures"] == []
    return dict(caseId=CASE, hid=HID, facet=FACET, releaseDigest=RELEASE,
                historicalOwner="shikimori", ownerEvidence=PROOF,
                chapterOne="EXACT_RELEASE_CORRELATED", canonicalSQLite="PASS",
                restartObserved=True, reader="FIRST_PAGE_DECODED", readerUI="NOT_TESTED",
                inventory="TERMINAL_MAPPED", mappedChapters=1, readerOptions=1,
                editionBinding="NOT_ESTABLISHED", oracleStatus="UNREVIEWED",
                fullSeriesCoverage="NOT_ESTABLISHED", canonicalPromotion=False,
                baseline=99, eligible=112, providerRequests=0)


def main():
    matrix, editorial, prior_reader = (
        json.loads(Path(name).read_bytes()) for name in
        ("report.json", "oregairu-editorial-report.json", "oregairu-reader-report.json"))
    preflight, verdict = (json.loads(one("inputs/oregairu-sqlite", name))
                          for name in ("preflight.json", "verdict.json"))
    result = assess(matrix, editorial, prior_reader, preflight, verdict)
    Path("oregairu-sqlite-report.json").write_text(json.dumps(result, indent=2) + "\n")
    print("OREGAIRU_SQLITE|inventory=TERMINAL|release=EXACT|restart=YES|sqlite=PASS|firstPage=DECODED|edition=UNREVIEWED|promotions=0")


class Tests(unittest.TestCase):
    def setUp(self):
        self.matrix = dict(baseline=99, eligible=112, cases=[
            dict(caseId=CASE, canonicalPromotion=False)] + [dict(caseId=str(i)) for i in range(12)])
        common = dict(caseId=CASE, canonicalPromotion=False, editionBinding="NOT_ESTABLISHED")
        self.editorial = dict(common, workIdentity="CORROBORATED_FOR_REVIEW", source=dict(hid=HID))
        self.prior = dict(common, hid=HID, canonicalSQLite="NOT_EXECUTED", releaseDigest=RELEASE,
                          facet=FACET, reader="FIRST_PAGE_DECODED", restartObserved=True)
        self.preflight = dict(common, catalog="shikimori", ownerEvidence=PROOF,
                              ownerCrosswalk="NOT_ESTABLISHED", ownerDigest=OWNER_DIGEST,
                              hidDigest=HID_DIGEST, eligible=1, baseline=99, facet=FACET, releaseDigest=RELEASE)
        def phase(name, status):
            return dict(phase=name, readingFacet=FACET, complete=True, processOk=True, invalid=0,
                        works=[dict(catalog="shikimori", index=10, status=status)])
        collect = phase("COLLECT", "COLLECTED")
        collect.update(readerInventory=dict(status="VALID", rows=[dict(
            chapterOneReleaseDigests=[RELEASE], hidDigest=HID_DIGEST, index=10,
            mapped=1, observations=1, outcome="TERMINAL_MAPPED", pages=1, source="mangadex")]),
            diagnostics=[dict(associations=1, chapterOne=1, chapters=1, dexOptions=1,
                dotOptions=0, evidence=1, index=10, rivalReleaseRefs=0, verified=1)],
            lookupFailures=[], chapterFailures=[], optionRejections=[], catalogSearchFailures=[],
            acquisition=[dict(source="MANGADEX")])
        restore = phase("RESTORE", "RESTORED")
        restore.update(readerFailures=[], reader=dict(complete=True, processOk=True, invalid=0,
            works=[dict(catalog="shikimori", index=10, status="FIRST_PAGE_DECODED")],
            releaseEvidence=dict(status="CORRELATED", rows=[dict(hidDigest=HID_DIGEST, index=10,
                inventoryMatch="EXACT", outcome="FIRST_PAGE_DECODED", releaseIdDigest=RELEASE, source="mangadex")])))
        self.verdict = dict(common, facet=FACET, releaseDigest=RELEASE, outcome="PASS", canonicalSQLite="PASS",
                            restartObserved=True, readerUI="NOT_TESTED", signed="NO", oracleStatus="UNREVIEWED",
                            collect=collect, restore=restore)

    def check(self):
        return assess(self.matrix, self.editorial, self.prior, self.preflight, self.verdict)

    def test_exact_receipt_not_edition_promotion(self):
        result = self.check()
        self.assertEqual(result["canonicalSQLite"], "PASS")
        self.assertFalse(result["canonicalPromotion"])

    def test_missing_release_correlation(self):
        self.verdict["restore"]["reader"]["releaseEvidence"]["status"] = "INCOMPLETE"
        with self.assertRaises(AssertionError):
            self.check()

    def test_wrong_facet(self):
        self.verdict["restore"]["readingFacet"] = "pt"
        with self.assertRaises(AssertionError):
            self.check()

    def test_foreign_source(self):
        self.verdict["collect"]["acquisition"].append(dict(source="MANGADOT"))
        with self.assertRaises(AssertionError):
            self.check()

    def test_unearned_promotion(self):
        self.verdict["canonicalPromotion"] = True
        with self.assertRaises(AssertionError):
            self.check()

    def test_duplicate_release(self):
        self.verdict["collect"]["readerInventory"]["rows"][0]["chapterOneReleaseDigests"].append(RELEASE)
        with self.assertRaises(AssertionError):
            self.check()

    def test_restart_missing(self):
        self.verdict["restartObserved"] = False
        with self.assertRaises(AssertionError):
            self.check()


if __name__ == "__main__":
    if sys.argv[1:] == ["--selftest"]:
        unittest.main(argv=[sys.argv[0]])
    elif not sys.argv[1:]:
        main()
    else:
        raise SystemExit("unexpected arguments")
