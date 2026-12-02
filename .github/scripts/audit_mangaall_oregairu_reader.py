#!/usr/bin/env python3
"""Correlate pinned exact-release diagnostic with independent editorial evidence.

Never treat a private source receipt as canonical SQLite or Reader UI evidence.
No network or source access.
"""
import json
from pathlib import Path
import sys
import unittest

from audit_mangaall_pending_matrix import one
from audit_mangaall_oregairu_editorial import CASE, HID, RELEASE


def assess(editorial, collect, restore, report):
    assert editorial["caseId"] == CASE
    assert editorial["workIdentity"] == "CORROBORATED_FOR_REVIEW"
    assert editorial["oracleStatus"] == "UNREVIEWED"
    assert editorial["editionBinding"] == "NOT_ESTABLISHED"
    assert editorial["canonicalPromotion"] is False
    android = editorial["android"]
    assert android["hid"] == HID and android["facet"] == "pt-br"
    assert android["chapterOneReleaseDigest"] == RELEASE
    assert android["androidMetadata"] == "EXACT_RELEASE_OBSERVED"
    assert android["sqlite"] == android["reader"] == "NOT_EXECUTED"
    for row, phase in ((collect, "COLLECT"), (restore, "RESTORE")):
        assert row["phase"] == phase and row["case"] == CASE
        assert row["facet"] == "pt-br" and row["canonical"] == "NOT_EXECUTED"
        assert row["rejected"] == "0" and row["lastStatus"] == "200"
        assert int(row["pid"]) > 0
    assert int(collect["pid"]) != int(restore["pid"])
    assert collect["outcome"] == "EXACT_RELEASE_OBSERVED"
    assert collect["terminal"] == collect["expectedMatch"] == "true"
    assert collect["observed"] == collect["chapterOne"] == "1"
    assert collect["reader"] == "NOT_EXECUTED"
    assert 1 <= int(collect["requests"]) <= 4
    assert restore["release"] == RELEASE and restore["outcome"] == "FIRST_PAGE_DECODED"
    assert restore["sqlite"] == "NOT_EXECUTED" and restore["imageRequests"] == "1"
    assert 1 <= int(restore["requests"]) <= 2 and 1 <= int(restore["pages"]) <= 5000
    assert report["caseId"] == CASE and report["facet"] == "pt-br"
    assert report["releaseDigest"] == RELEASE
    for key in ("restartObserved", "sourceReceiptRestored", "firstPageDecoded"):
        assert report[key] is True
    assert report["canonicalSQLite"] == "NOT_EXECUTED"
    assert report["canonicalPromotion"] is False and report["readerUI"] == "NOT_TESTED"
    return dict(caseId=CASE, hid=HID, facet="pt-br", releaseDigest=RELEASE,
                chapterOne="EXACT_RELEASE_CORRELATED", restartObserved=True,
                sourceReceiptRestored=True, reader="FIRST_PAGE_DECODED",
                preparedPages=int(restore["pages"]), decodedPages=1,
                editionBinding="NOT_ESTABLISHED", oracleStatus="UNREVIEWED",
                canonicalSQLite="NOT_EXECUTED", readerUI="NOT_TESTED",
                fullSeriesCoverage="NOT_ESTABLISHED", canonicalPromotion=False,
                providerRequests=0)


def main():
    editorial = json.loads(Path("oregairu-editorial-report.json").read_bytes())
    records = [json.loads(one("inputs/oregairu-reader", f"{name}.json"))
               for name in ("collect", "restore", "report")]
    result = assess(editorial, *records)
    Path("oregairu-reader-report.json").write_text(
        json.dumps(result, indent=2) + "\n")
    print("OREGAIRU_READER|release=EXACT|restart=YES|firstPage=DECODED|sqlite=NOT_EXECUTED|promotions=0")


class Tests(unittest.TestCase):
    def setUp(self):
        self.editorial = dict(caseId=CASE, workIdentity="CORROBORATED_FOR_REVIEW",
                              oracleStatus="UNREVIEWED", editionBinding="NOT_ESTABLISHED",
                              canonicalPromotion=False, android=dict(hid=HID, facet="pt-br",
                              chapterOneReleaseDigest=RELEASE, androidMetadata="EXACT_RELEASE_OBSERVED",
                              sqlite="NOT_EXECUTED", reader="NOT_EXECUTED"))
        common = dict(case=CASE, facet="pt-br", canonical="NOT_EXECUTED",
                      rejected="0", lastStatus="200")
        self.collect = dict(common, phase="COLLECT", pid="10", outcome="EXACT_RELEASE_OBSERVED",
                            terminal="true", expectedMatch="true", observed="1", chapterOne="1",
                            reader="NOT_EXECUTED", requests="1")
        self.restore = dict(common, phase="RESTORE", pid="11", release=RELEASE,
                            outcome="FIRST_PAGE_DECODED", sqlite="NOT_EXECUTED",
                            imageRequests="1", requests="2", pages="39")
        self.report = dict(caseId=CASE, facet="pt-br", releaseDigest=RELEASE,
                           restartObserved=True, sourceReceiptRestored=True, firstPageDecoded=True,
                           canonicalSQLite="NOT_EXECUTED", canonicalPromotion=False,
                           readerUI="NOT_TESTED")

    def execute(self):
        return assess(self.editorial, self.collect, self.restore, self.report)

    def test_correlated_diagnostic_is_not_promotion(self):
        r = self.execute()
        self.assertEqual(r["decodedPages"], 1)
        self.assertEqual(r["preparedPages"], 39)
        self.assertFalse(r["canonicalPromotion"])

    def test_same_process_rejected(self):
        self.restore["pid"] = "10"
        with self.assertRaises(AssertionError):
            self.execute()

    def test_wrong_release_rejected(self):
        self.restore["release"] = "0" * 64
        with self.assertRaises(AssertionError):
            self.execute()

    def test_wrong_facet_rejected(self):
        self.restore["facet"] = "en"
        with self.assertRaises(AssertionError):
            self.execute()

    def test_nonterminal_inventory_rejected(self):
        self.collect["terminal"] = "false"
        with self.assertRaises(AssertionError):
            self.execute()

    def test_failed_page_rejected(self):
        self.restore["outcome"] = "BITMAP_FAILED"
        with self.assertRaises(AssertionError):
            self.execute()

    def test_unearned_sqlite_rejected(self):
        self.report["canonicalSQLite"] = "PASS"
        with self.assertRaises(AssertionError):
            self.execute()

    def test_unearned_promotion_rejected(self):
        self.report["canonicalPromotion"] = True
        with self.assertRaises(AssertionError):
            self.execute()


if __name__ == "__main__":
    if sys.argv[1:] == ["--selftest"]:
        unittest.main(argv=[sys.argv[0]])
    elif not sys.argv[1:]:
        main()
    else:
        raise SystemExit("unexpected arguments")
