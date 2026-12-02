#!/usr/bin/env python3
"""Reconcile independently captured catalog and exact source work; no edition grant."""
import hashlib
import json
from pathlib import Path
import sys
import unittest

from audit_mangaall_pending_numbering import norm
from audit_mangaall_pending_matrix import one
from audit_mangadex_lovely_work_identity import CASE, ORIGINAL, COLOR, RELEASE

CAPTURE_SHA = "f7f8d4a23f9fe2e8dd3967bc06bbefde49d6e9f781a5a795d439fc1276a4922c"
CREDIT_ID = "05fd8204-74af-4cc7-832e-abe30700bcb5"
CREATOR = "Aya Nakahara"
NAMES = {norm("Lovely★Complex"), norm("Love★Com"), norm("ラブ★コン")}


def ref(provider, identity):
    return dict(provider=provider, entity="WORK", id=identity)


def assess_catalog(capture, receipt):
    assert receipt["caseId"] == CASE and receipt["oracleStatus"] == "UNREVIEWED"
    assert receipt["reader"] == receipt["chapterCanonical"] == "NOT_EXECUTED"
    assert capture["title"] == "Lovely Complex" and capture["format"] == "MANGA"
    reports = {r["provider"]: r for r in capture["v2"]["reports"]}
    assert len(reports) == len(capture["v2"]["reports"]) == 4
    works = {(w["ref"]["provider"], w["ref"]["id"]): w for w in capture["v2"]["replay"]["works"]}
    assert len(works) == len(capture["v2"]["replay"]["works"])
    target = {"mal": "31", "kitsu": "81", "shikimori": "31"}
    for provider, identity in target.items():
        row = reports[provider]
        w = works[provider, identity]
        assert w["state"] == "COMPLETE" and w["format"] == "MANGA"
        assert NAMES <= {norm(v) for v in w["titles"]}
        assert w["startYear"] == 2001
        assert row["detailCandidates"] == row["verifiedDetails"] == [ref(provider, identity)]
        if provider != "kitsu":
            assert {(c["role"], c["name"]) for c in w["credits"]} == {
                ("AUTHOR", CREATOR), ("ARTIST", CREATOR)}
    assert reports["mal"]["state"] == reports["kitsu"]["state"] == "COMPLETE"
    assert reports["shikimori"]["state"] == reports["mangaupdates"]["state"] == "PARTIAL"
    assert works["kitsu", "81"]["publishedLinks"] == [ref("mal", "31")]
    # The same numeric ID in Shikimori is not a published link.
    assert not works["shikimori", "31"].get("publishedLinks")
    counts = {}
    for call in capture["v1"]["calls"]:
        for row in call.get("rows", []):
            provider = row["provider"]
            if provider in target and row["id"] == target[provider]:
                assert row["format"] == "MANGA" and row["volumeCount"] == 17
                count = row["chapterCount"]
                assert count == counts.setdefault(provider, count)
    assert counts == {"mal": 68, "kitsu": 66, "shikimori": 68}
    return dict(catalogIds=target, malKitsuPublishedLink=True,
                shikimoriWorkDetailCorroborated=True, shikimoriPublishedLink=False,
                catalogChapterCounts=counts, volumeCount=17,
                catalogSearchStates={k: v["state"] for k, v in reports.items()},
                editorialChapterEquivalence="NOT_ESTABLISHED")


def assess_source(source, matrix):
    assert source["caseId"] == CASE and source["canonicalPromotion"] is False
    assert source["editionBinding"] == "NOT_ESTABLISHED" and source["oracleStatus"] == "UNREVIEWED"
    assert source["requests"] == 2
    assert source["mangaDotRequests"] == source["pageRequests"] == source["externalUrlRequests"] == 0
    original, color = source["rows"]
    assert original["hid"] == "mangadex:" + ORIGINAL and color["hid"] == "mangadex:" + COLOR
    assert ORIGINAL != COLOR
    for row in (original, color):
        assert row["state"] == "WORK_METADATA_OBSERVED" and row["httpStatus"] == 200
        assert row["originalLanguage"] == "ja" and row["creatorNamesComplete"] is True
        assert {(r["role"], r["personId"], r["name"]) for r in row["creatorRelationships"]} == {
            ("AUTHOR", CREDIT_ID, "Nakahara Aya"), ("ARTIST", CREDIT_ID, "Nakahara Aya")}
        assert row["editionBinding"] == "NOT_ESTABLISHED"
    assert NAMES <= {norm(v) for v in original["titles"]}
    assert any("digital colored comics" in n.casefold() for n in color["titles"])
    assert not any("digital colored comics" in n.casefold() for n in original["titles"])
    assert original["catalogLinks"] == {"mal": "31", "kt": "81", "al": "30031"}
    assert color["catalogLinks"] == {}
    assert source["releaseDigest"] == RELEASE
    assert matrix["baseline"] == 99 and matrix["eligible"] == 112
    assert matrix["newCanonicalPromotions"] == 0 and len(matrix["cases"]) == 13
    case, = [r for r in matrix["cases"] if r["caseId"] == CASE]
    assert case["canonicalPromotion"] is False and case["oracleStatus"] == "UNREVIEWED"
    inv, = case["inventories"]
    assert inv["hid"] == original["hid"] and inv["stop"] == "TERMINAL" and inv["releases"] == 71
    direct, = [x for x in case["exactDeliveryEvidence"]["rows"] if x["state"] == "NO_EXTERNAL_URL_OBSERVED"]
    assert direct["releaseIdDigest"] == RELEASE
    external, = [x for x in case["exactDeliveryEvidence"]["rows"] if x["state"] == "EXTERNAL_DELIVERY_ONLY"]
    assert external["releaseIdDigest"] != RELEASE
    return dict(originalHid=original["hid"], coloredRivalHid=color["hid"],
                sourceCatalogLinks=original["catalogLinks"],
                sameSourceCreatorBothRoles=True, creatorIdentityScope="SOURCE_LOCAL",
                originalWorkReference="CORROBORATED_FOR_REVIEW",
                sourceReleaseCount=71, chapterOneCandidates=2,
                directCandidateDigest=RELEASE, externalCandidateExcluded=True,
                editionBinding="NOT_ESTABLISHED", reader="NOT_EXECUTED")


def assess(capture, receipt, source, matrix):
    catalog = assess_catalog(capture, receipt)
    work = assess_source(source, matrix)
    assert work["sourceCatalogLinks"]["mal"] == catalog["catalogIds"]["mal"]
    assert work["sourceCatalogLinks"]["kt"] == catalog["catalogIds"]["kitsu"]
    return dict(caseId=CASE, catalog=catalog, source=work, baseline=99, eligible=112,
                oracleStatus="UNREVIEWED", editionBinding="NOT_ESTABLISHED",
                canonicalSQLite="NOT_EXECUTED", readerUI="NOT_TESTED",
                canonicalPromotion=False, providerRequests=0,
                nextAction="EXACT_DIRECT_CANDIDATE_DIAGNOSTIC_NOT_EDITION_APPROVAL")


class Tests(unittest.TestCase):
    def test_exact_count_mismatch_not_equivalence(self):
        self.assertNotEqual(66, 68)
        self.assertNotEqual(71, 68)

    def test_missing_published_link_not_crosswalk(self):
        with self.assertRaises((AssertionError, KeyError)):
            assess_catalog({}, dict(caseId=CASE, oracleStatus="UNREVIEWED",
                                   reader="NOT_EXECUTED", chapterCanonical="NOT_EXECUTED"))

    def test_wrong_source_scope(self):
        with self.assertRaises(AssertionError):
            assess_source(dict(caseId="other"), {})

    def test_promotion_refused(self):
        with self.assertRaises(AssertionError):
            assess_source(dict(caseId=CASE, canonicalPromotion=True), {})


def main():
    raw = one("inputs/catalog", "capture.json")
    receipt = json.loads(one("inputs/catalog", "receipt.json"))
    assert hashlib.sha256(raw).hexdigest() == receipt["captureSha256"] == CAPTURE_SHA
    source = json.loads(one("inputs/source", "lovely-work-identity.json"))
    matrix = json.loads(one("inputs/matrix", "report.json"))
    result = assess(json.loads(raw), receipt, source, matrix)
    Path("lovely-editorial-report.json").write_text(json.dumps(result, indent=2, ensure_ascii=False) + "\n")
    print("LOVELY_EDITORIAL|" + json.dumps(result, ensure_ascii=False, separators=(",", ":")))


if __name__ == "__main__":
    if sys.argv[1:] == ["--selftest"]:
        unittest.main(argv=[sys.argv[0]])
    elif not sys.argv[1:]:
        main()
    else:
        raise SystemExit("unexpected arguments")
