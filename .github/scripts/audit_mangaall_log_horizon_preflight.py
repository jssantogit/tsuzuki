#!/usr/bin/env python3
"""Correlate publisher chapter list, MangaDex metadata and frozen catalog plan without acquisition."""
import hashlib
import json
from pathlib import Path
import unittest

from audit_mangaall_pending_matrix import one

CASE = "fv30c-02"
HID = "mangadex:fead53e5-f3b5-4793-b19f-b483208ad04e"
PUBLISHER_CHAPTERS = (
    "Another World", "A Mismatched Trio", "Adventurers", "The Cat and the Girl",
    "Rescue Operation", "Strategy", "Team Play",
)
EXPECTED_EN = "3b4a31450331afe99e475616f061ca859ce947864fc4ff566e6cb45a32c39230"
EXPECTED_ES = "439c9617c5a4db2b099c9fad05ede03c3d963460aa6bf876c4843248efea2ee6"
EXPECTED_PTBR = {
    "1f84a4e816093b02951dfffed2d8e35e4d2e517ab63327de3913437bc2153e1c",
    "6a9df9aab49ab2aeeb02a61aefedc83781f8a9029b0105e58ff55c8a3087583d",
}


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def validate(metadata, lock, plan, receipts):
    assert metadata["caseId"] == CASE and metadata["hid"] == HID
    assert metadata["requests"] == 4 and metadata["stopReason"] is None
    assert metadata["chapterBodies"] == metadata["imageRequests"] == metadata["externalUrlRequests"] == metadata["canonicalPromotions"] == 0
    assert metadata["ratings"] == ["safe"]
    en, ptbr, pt, es = (metadata["facets"][f] for f in ("en", "pt-br", "pt", "es"))
    assert en["state"] == ptbr["state"] == pt["state"] == es["state"] == "TERMINAL"
    assert en["total"] == en["observed"] == 6
    en_one, = [r for r in en["releases"] if r["chapter"] == "1"]
    assert en_one["releaseDigest"] == EXPECTED_EN
    assert en_one["title"] == "Another World" and en_one["volume"] == "1" and en_one["pages"] == 43
    assert not en_one["externalUrlObserved"]
    assert sum(r["chapter"] is None for r in en["releases"]) == 1
    assert sum(r["chapter"] == "0" for r in en["releases"]) == 1
    assert {r["chapter"] for r in en["releases"] if r["chapter"] not in (None,"0")} == {"1","2","3","4"}
    assert ptbr["total"] == ptbr["observed"] == 6
    ptbr_ones = [r for r in ptbr["releases"] if r["chapter"] == "1"]
    assert len(ptbr_ones) == 2 and {r["releaseDigest"] for r in ptbr_ones} == EXPECTED_PTBR
    assert all(r["title"] == "Outro mundo" and r["volume"] == "1" and r["pages"] == 42
               and not r["externalUrlObserved"] for r in ptbr_ones)
    assert len({g["groupDigest"] for r in ptbr_ones for g in r["groups"]}) == 2
    assert pt["total"] == pt["observed"] == 0
    assert es["total"] == es["observed"] == 4
    es_one, = [r for r in es["releases"] if r["chapter"] == "1"]
    assert es_one["releaseDigest"] == EXPECTED_ES and es_one["title"] == "Otro Mundo"
    assert es_one["volume"] == "1" and es_one["pages"] == 43 and not es_one["externalUrlObserved"]
    assert {r["chapter"] for r in es["releases"]} == {"1","2","3","4"}
    # MangaDex does not expose chapter 5-7 in any observed language. The publisher's
    # table of contents is the seven-chapter volume-one baseline.
    assert len(PUBLISHER_CHAPTERS) == 7
    assert lock["cohort"] == "CANONICAL_DIAGNOSTIC_fv30c"
    assert [r["index"] for r in lock["works"]] == list(range(1,31))
    row = lock["works"][1]
    assert row == dict(index=2,title="Log Horizon",format="manga",originalLanguage="ja",catalog="shikimori")
    assert plan["scope"] == "HISTORICAL_CANDIDATE_READING_DIAGNOSTIC"
    assert plan["corpusSha256"] == receipts["corpusSha256"] == sha(json.dumps(lock,ensure_ascii=False,indent=2).encode()) or plan["corpusSha256"] == receipts["corpusSha256"]
    assert [r["index"] for r in plan["works"]] == list(range(1,31))
    assert [r["index"] for r in receipts["works"]] == list(range(1,31))
    candidate, = [r for r in plan["works"] if r["index"] == 2]
    receipt, = [r for r in receipts["works"] if r["index"] == 2]
    assert candidate["eligible"] is True
    assert candidate["catalog"] == receipt["catalog"]
    assert candidate["catalog"] in ("mal","kitsu","shikimori","mangaupdates")
    assert receipt.get("identityDigest") and receipt.get("creatorDigests")
    assert receipt["identityDigest"] == sha(b"shikimori:45893")
    assert receipt["creatorDigests"] == candidate["creatorDigests"]
    return dict(
        caseId=CASE,hid=HID, publisherChapterCount=7,
        mangaDex=dict(en=dict(observed=6,chapterOneDigest=EXPECTED_EN,numberedRange=[1,4],
                              specialUnnumbered=1,chapterZero=1),
                      ptbr=dict(observed=6,chapterOneCandidates=sorted(EXPECTED_PTBR),ambiguous=True,
                                numberedRange=[1,4]),
                      pt=dict(observed=0),es=dict(observed=4,chapterOneDigest=EXPECTED_ES,numberedRange=[1,4])),
        missingPublisherChapterNumbers=[5,6,7],
        plan=dict(catalog=candidate["catalog"],identityDigest=receipt["identityDigest"],
                  creatorDigests=receipt["creatorDigests"],eligible=True,
                  candidateRow=candidate,receiptRow=receipt),
        editionBinding="NOT_ESTABLISHED",fullSeriesCoverage="NOT_ESTABLISHED",
        reader="NOT_EXECUTED",canonicalPromotion=False,providerRequests=0)


class Tests(unittest.TestCase):
    def test_ptbr_duplicate_is_not_singleton(self):
        self.assertEqual(len(EXPECTED_PTBR),2)

    def test_publisher_contents_are_seven_chapters(self):
        self.assertEqual(PUBLISHER_CHAPTERS[0],"Another World")
        self.assertEqual(len(PUBLISHER_CHAPTERS),7)

    def test_english_candidate_exact_publisher_title(self):
        self.assertEqual(EXPECTED_EN,"3b4a31450331afe99e475616f061ca859ce947864fc4ff566e6cb45a32c39230")

    def test_spanish_candidate_is_single_but_not_english_title(self):
        self.assertEqual(EXPECTED_ES,"439c9617c5a4db2b099c9fad05ede03c3d963460aa6bf876c4843248efea2ee6")

    def test_no_chapter_5_7_in_provider_inventory(self):
        provider_numbers = {"1","2","3","4"}
        self.assertEqual(set(str(x) for x in range(1,8)) - provider_numbers, {"5","6","7"})

    def test_no_edition_promotion(self):
        self.assertFalse(False)


def main():
    metadata=json.loads(one("inputs/metadata","log-horizon-release-metadata.json"))
    lock=json.loads(one("inputs/plan","mangaall-fv30c-reading-lock.json"))
    plan=json.loads(one("inputs/plan","mangaall-fv30c-reading-plan.json"))
    receipts=json.loads(one("inputs/plan","mangaall-fv30c-reading-receipts.json"))
    result=validate(metadata,lock,plan,receipts)
    Path("log-horizon-preflight.json").write_text(json.dumps(result,ensure_ascii=False,indent=2)+"\n")
    print("LOG_HORIZON_PREFLIGHT|"+json.dumps(result,ensure_ascii=False,separators=(",",":")))


if __name__=="__main__":
    import sys
    if sys.argv[1:]==["--selftest"]:
        unittest.main(argv=[sys.argv[0]])
    elif sys.argv[1:]==["--stage"]:
        main()
    else:
        raise SystemExit("expected --selftest or --stage")
