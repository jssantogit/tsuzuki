#!/usr/bin/env python3
"""Join independently observed catalog, source and exact Android metadata.
Work-level evidence is never an edition binding or a Reader/SQLite approval.
"""
import json
from pathlib import Path
import unittest
import sys
from audit_mangaall_pending_matrix import one, sha
from audit_mangaall_pending_numbering import norm

CASE = "fv30a-10"
HID = "mangadex:23b51846-bec4-41e4-a9a2-a034064d01eb"
RELEASE = "bb9f149b05def04d672cb08e7b4aeec661a754079d78b688b90cb5513f58fe83"
CATALOG_SHA = "2c0f649d22fd7198cc63abfbf02cccdd396a8057fd08d24dac8876ab13e118f9"
NATIVE = "やはり俺の青春ラブコメはまちがっている。@comic"
ENGLISH = "My Youth Romantic Comedy Is Wrong, As I Expected @comic"
REFERENCES = {
    "target": [
        {"publisher": "Shogakukan", "nativeTitle": NATIVE, "writer": "渡航",
         "mangaArtist": "伊緒直道", "characterDesign": "ぽんかん８", "volumes": 22,
         "url": "https://e-comi.shogakukan.co.jp/books/091573490000d0000000",
         "seriesUrl": "https://e-comi.shogakukan.co.jp/authors?ids=642%2C951%2C955"},
        {"publisher": "Yen Press", "title": ENGLISH, "writer": "Wataru Watari",
         "mangaArtist": "Naomichi Io", "volumes": 22,
         "url": "https://yenpress.com/series/my-youth-romantic-comedy-is-wrong-as-i-expected-comic-manga"},
    ],
    "rivals": [
        {"publisher": "Square Enix", "nativeTitle": "やはり俺の青春ラブコメはまちがっている。－妄言録－",
         "writer": "渡航", "mangaArtist": "佳月玲茅", "volumes": 22,
         "format": "MANGA", "reason": "DIFFERENT_ADAPTATION_ARTIST",
         "url": "https://magazine.jp.square-enix.com/biggangan/introduction/oregairu/"},
        {"publisher": "Yen Press", "title": "My Youth Romantic Comedy Is Wrong, As I Expected",
         "writer": "Wataru Watari", "format": "LIGHT_NOVEL", "reason": "DIFFERENT_FORMAT",
         "url": "https://yenpress.com/series/my-youth-romantic-comedy-is-wrong-as-i-expected"},
    ],
}


def assess_catalog(capture):
    assert capture["format"] == "MANGA"
    replay = capture["v2"]["replay"]
    works = {(r["ref"]["provider"], r["ref"]["id"]): r for r in replay["works"]}
    assert len(works) == len(replay["works"])
    mal = works["mal", "80091"]
    kitsu = works["kitsu", "27003"]
    for r in (mal, kitsu):
        assert r["state"] == "COMPLETE" and r["format"] == "MANGA"
        assert {norm(NATIVE), norm(ENGLISH)} <= {norm(n) for n in r["titles"]}
    assert kitsu["publishedLinks"] == [dict(provider="mal", entity="WORK", id="80091")]
    credits = {(c["role"], c["name"]) for c in mal["credits"]}
    assert credits == {("AUTHOR", "Wataru Watari"), ("ARTIST", "Naomichi Io")}
    reports = {r["provider"]: r for r in capture["v2"]["reports"]}
    for provider, identity in (("mal", "80091"), ("kitsu", "27003")):
        r = reports[provider]
        target = dict(provider=provider, entity="WORK", id=identity)
        assert r["state"] == "COMPLETE"
        assert r["observed"] == r["detailCandidates"] == r["verifiedDetails"] == [target]
    tape = [r for r in capture["v1"]["calls"] if r["provider"] == "mal"]
    assert len(tape) == 1 and tape[0]["state"] == "SUCCESS" and not tape[0]["hasNext"]
    assert len(tape[0]["rows"]) == 1
    item = tape[0]["rows"][0]
    assert item["id"] == "80091" and item["format"] == "MANGA"
    assert item["volumeCount"] == 22 and item["chapterCount"] == 127
    assert item["authors"] == ["Wataru Watari"] and item["artists"] == ["Naomichi Io"]
    return dict(mal="80091", kitsu="27003", publishedCrosswalk=True, credits=sorted(credits),
                catalogVolumeCount=22, catalogChapterCount=127,
                reports={p: r["state"] for p, r in sorted(reports.items())})


def assess_source(numbering):
    alias = numbering["laterAliasEvidence"]
    assert alias["caseId"] == CASE and alias["provenanceRun"] == 46627218606
    assert alias["discoveryStop"] == "SOURCE_FAILURE" and not alias["canonicalPromotion"]
    assert len(alias["candidates"]) == len(alias["inventories"]) == 1
    candidate = alias["candidates"][0]
    assert candidate["hid"] == HID and candidate["observations"] == 2
    assert {norm(NATIVE), norm(ENGLISH)} <= {norm(n) for n in candidate["matchingNames"]}
    assert candidate["corroboratedCreatorCount"] == candidate["referenceCreatorCount"] == 2
    assert set(candidate["observedAuthors"]) == {"Io Naomichi", "Watari Wataru"}
    assert candidate["identityAuthority"] == "UNREVIEWED"
    assert candidate["editionEvidence"] == "NO_EXPLICIT_COLORED_MARKER"
    inv = alias["inventories"][0]
    assert inv["hid"] == HID and inv["stop"] == "TERMINAL" and inv["releases"] == 0
    return dict(hid=HID, observedNameAndCredits=True, sameHidObservations=2,
                englishInventory="TERMINAL_EMPTY", discovery="INCOMPLETE",
                competingSourceEditions="NOT_EXHAUSTIVELY_EXCLUDED",
                editionBinding="NOT_ESTABLISHED")


def assess_android(row, matrix):
    assert row["case"] == CASE and row["facet"] == "pt-br"
    assert row["outcome"] == "EXACT_RELEASE_OBSERVED"
    assert row["terminal"] == row["expectedMatch"] == "true"
    assert row["observed"] == row["chapterOne"] == row["requests"] == "1"
    assert row["lastStatus"] == "200" and row["rejected"] == "0"
    assert row["reader"] == row["canonical"] == "NOT_EXECUTED"
    cases = [r for r in matrix["cases"] if r["caseId"] == CASE]
    assert len(cases) == 1 and cases[0]["canonicalPromotion"] is False
    f = cases[0]["mangaDexAdditionalFacetEvidence"]["facets"]
    pt = [r for r in f if r["facet"] == "pt-br"]
    assert len(pt) == 1
    item = pt[0]
    assert item["hid"] == HID and item["state"] == "TERMINAL"
    assert item["chapterOne"] == item["observed"] == 1
    assert item["chapterOneReleaseDigests"] == [RELEASE]
    return dict(hid=HID, facet="pt-br", chapterOneReleaseDigest=RELEASE,
                androidMetadata="EXACT_RELEASE_OBSERVED", reader="NOT_EXECUTED",
                sqlite="NOT_EXECUTED", fullSeriesCoverage="NOT_ESTABLISHED")


def main():
    raw = one("inputs/oregairu-catalog", "capture.json")
    receipt = json.loads(one("inputs/oregairu-catalog", "receipt.json"))
    assert sha(raw) == CATALOG_SHA == receipt["captureSha256"]
    assert receipt["caseId"] == CASE and receipt["oracleStatus"] == "UNREVIEWED"
    assert receipt["reader"] == receipt["chapterCanonical"] == "NOT_EXECUTED"
    catalog = assess_catalog(json.loads(raw))
    source = assess_source(json.loads(Path("numbering-report.json").read_bytes()))
    android = assess_android(json.loads(one("inputs/oregairu-android", "receipt.json")),
                             json.loads(Path("report.json").read_bytes()))
    report = dict(caseId=CASE, catalogCaptureSha256=CATALOG_SHA,
                  catalog=catalog, source=source, android=android, publisherEvidence=REFERENCES,
                  workIdentity="CORROBORATED_FOR_REVIEW", oracleStatus="UNREVIEWED",
                  editionBinding="NOT_ESTABLISHED", canonicalPromotion=False, providerRequests=0)
    Path("oregairu-editorial-report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2)+"\n")
    print("OREGAIRU_EDITORIAL|catalog=MAL_KITSU_PUBLISHED_CROSSWALK|credits=2/2|android_release=EXACT|edition=UNREVIEWED|promotions=0")


class Tests(unittest.TestCase):
    def test_android_refusal_not_success(self):
        with self.assertRaises((AssertionError, KeyError)):
            assess_android(dict(case=CASE, facet="pt-br", outcome="SOURCE_FAILURE"), {})

    def test_scope_not_english(self):
        with self.assertRaises(AssertionError):
            assess_android(dict(case=CASE, facet="en"), {})

    def test_shared_writer_not_edition_identity(self):
        self.assertEqual(REFERENCES["rivals"][0]["writer"], REFERENCES["target"][0]["writer"])
        self.assertNotEqual(REFERENCES["rivals"][0]["mangaArtist"], REFERENCES["target"][0]["mangaArtist"])
        self.assertEqual(REFERENCES["rivals"][0]["volumes"], REFERENCES["target"][0]["volumes"])

    def test_different_format(self):
        self.assertEqual(REFERENCES["rivals"][1]["format"], "LIGHT_NOVEL")


if __name__ == "__main__":
    if sys.argv[1:] == ["--selftest"]:
        unittest.main(argv=[sys.argv[0]])
    elif not sys.argv[1:]:
        main()
    else:
        raise SystemExit("unexpected arguments")
