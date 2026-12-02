#!/usr/bin/env python3
"""Bounded, metadata-only Log Horizon release audit against publisher chapter headings."""
import hashlib
import json
from pathlib import Path
import re
import sys
import time
import unittest
import urllib.error
import urllib.parse
import urllib.request

HID = "fead53e5-f3b5-4793-b19f-b483208ad04e"
CASE = "fv30c-02"
FACETS = ("en", "pt-br", "pt", "es")
RATINGS = ("safe",)
PAGE_SIZE = 100
MAX_BODY = 2_000_000
OFFICIAL_CHAPTERS = (
    "Another World",
    "A Mismatched Trio",
    "Adventurers",
    "The Cat and the Girl",
    "Rescue Operation",
    "Strategy",
    "Team Play",
)
UUID = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
NUMBER = re.compile(r"[0-9]{1,7}(?:\.[0-9]{1,9})?")


def digest(value):
    return hashlib.sha256(value.encode("utf-8")).hexdigest()


def number(value):
    return value if isinstance(value, str) and NUMBER.fullmatch(value) else None


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def fetch(facet):
    assert facet in FACETS
    params = [
        ("manga", HID), ("translatedLanguage[]", facet),
        *[("contentRating[]", rating) for rating in RATINGS],
        ("limit", PAGE_SIZE), ("offset", 0), ("order[createdAt]", "asc"),
        ("includes[]", "scanlation_group"),
    ]
    req = urllib.request.Request("https://api.mangadex.org/chapter?" + urllib.parse.urlencode(params),
        headers={"Accept":"application/json",
                 "User-Agent":"Tsuzuki-Research/1.0 (public release metadata only; github.com/jssantogit/tsuzuki)"})
    try:
        with urllib.request.build_opener(NoRedirect()).open(req, timeout=15) as response:
            raw = response.read(MAX_BODY + 1)
            if len(raw) > MAX_BODY:
                return "BODY_LIMIT", None
            return "HTTP200", json.loads(raw)
    except urllib.error.HTTPError as exc:
        code = exc.code
        exc.close()
        return "HTTP" + str(code), None
    except (OSError, ValueError, UnicodeError):
        return "TRANSPORT_OR_JSON_ERROR", None


def parse(facet, body):
    if not isinstance(body, dict) or body.get("result") != "ok":
        raise ValueError("INVALID_ENVELOPE")
    total, offset, rows = body.get("total"), body.get("offset"), body.get("data")
    if type(total) is not int or total < 0 or offset != 0 or not isinstance(rows, list) or len(rows) > PAGE_SIZE:
        raise ValueError("INVALID_PAGINATION")
    if len(rows) != total:
        raise ValueError("INCOMPLETE_INVENTORY")
    seen = set()
    output = []
    for row in rows:
        if not isinstance(row, dict) or row.get("type") != "chapter":
            raise ValueError("INVALID_CHAPTER")
        rid, attrs, rels = row.get("id"), row.get("attributes"), row.get("relationships")
        if not isinstance(rid, str) or not UUID.fullmatch(rid) or rid in seen:
            raise ValueError("INVALID_OR_DUPLICATE_ID")
        if not isinstance(attrs, dict) or not isinstance(rels, list):
            raise ValueError("INVALID_CHAPTER_FIELDS")
        parents = [r.get("id") for r in rels if isinstance(r, dict) and r.get("type") == "manga"]
        if parents != [HID] or attrs.get("translatedLanguage") != facet:
            raise ValueError("WORK_OR_LANGUAGE_MISMATCH")
        raw_chapter = attrs.get("chapter")
        if raw_chapter is not None and number(raw_chapter) is None:
            raise ValueError("UNSUPPORTED_CHAPTER_NUMBER")
        if "chapter" not in attrs:
            raise ValueError("MISSING_CHAPTER_NUMBER_FIELD")
        raw_title = attrs.get("title")
        if raw_title is not None and (not isinstance(raw_title, str) or len(raw_title) > 512):
            raise ValueError("INVALID_CHAPTER_TITLE")
        volume = attrs.get("volume")
        if volume is not None and (not isinstance(volume, str) or len(volume) > 64):
            raise ValueError("INVALID_VOLUME")
        pages = attrs.get("pages")
        if type(pages) is not int or not 0 <= pages <= 1000:
            raise ValueError("INVALID_PAGE_COUNT")
        groups = []
        for rel in rels:
            if not isinstance(rel, dict) or rel.get("type") != "scanlation_group":
                continue
            gid = rel.get("id")
            ga = rel.get("attributes")
            if not isinstance(gid, str) or not UUID.fullmatch(gid):
                raise ValueError("INVALID_GROUP_ID")
            name = ga.get("name") if isinstance(ga, dict) else None
            if name is not None and (not isinstance(name, str) or len(name) > 256):
                raise ValueError("INVALID_GROUP_NAME")
            groups.append(dict(groupDigest=digest("mangadex-group:" + gid), name=name))
        external = attrs.get("externalUrl")
        output.append(dict(
            releaseDigest=digest("mangadex:" + rid),
            chapter=number(raw_chapter), rawChapter=raw_chapter,
            title=raw_title, volume=volume, language=facet, pages=pages,
            createdAt=attrs.get("createdAt"), publishAt=attrs.get("publishAt"),
            externalUrlObserved=bool(isinstance(external, str) and external.strip()),
            groups=sorted(groups, key=lambda x:(x["name"] or "", x["groupDigest"])),
        ))
        seen.add(rid)
    return dict(total=total, observed=len(output), state="TERMINAL", releases=output)


def compare_publisher(report):
    result = []
    for facet in FACETS:
        row = report["facets"][facet]
        ones = [r for r in row["releases"] if r["chapter"] == "1"]
        matches = []
        for release in ones:
            title = (release["title"] or "").strip().casefold()
            matches.append(dict(
                releaseDigest=release["releaseDigest"],
                publisherChapterOneTitleMatch=(title == "another world"),
                volumeOne=(release["volume"] == "1"),
                pageCount=release["pages"],
                groupCount=len(release["groups"]),
                title=release["title"],
                volume=release["volume"],
            ))
        result.append(dict(facet=facet, total=row["total"], chapterOneCount=len(ones),
                           candidates=matches))
    return result


def audit(request):
    facets = {}
    for facet in FACETS:
        status, body = request(facet)
        if status != "HTTP200":
            return dict(caseId=CASE, hid="mangadex:" + HID, facets=facets,
                        stopReason=status, requests=len(facets), chapterBodies=0,
                        imageRequests=0, externalUrlRequests=0, canonicalPromotions=0)
        try:
            facets[facet] = parse(facet, body)
        except ValueError as exc:
            return dict(caseId=CASE, hid="mangadex:" + HID, facets=facets,
                        stopReason=str(exc), requests=len(facets)+1, chapterBodies=0,
                        imageRequests=0, externalUrlRequests=0, canonicalPromotions=0)
        time.sleep(1.25)
    report = dict(caseId=CASE, hid="mangadex:" + HID, ratings=list(RATINGS),
                  facets=facets, requests=len(facets), stopReason=None, chapterBodies=0,
                  imageRequests=0, externalUrlRequests=0, canonicalPromotions=0)
    report["publisherComparison"] = compare_publisher(report)
    return report


class Tests(unittest.TestCase):
    def row(self, rid="11111111-2222-4333-8444-555555555555", chapter="1", title="Another World", facet="en"):
        return dict(type="chapter", id=rid,
            attributes=dict(chapter=chapter,title=title,volume="1",translatedLanguage=facet,
                            pages=65,createdAt="2026-01-01T00:00:00+00:00",
                            publishAt="2026-01-01T00:00:00+00:00",externalUrl=None),
            relationships=[dict(id=HID,type="manga")])

    def body(self,*rows):
        return dict(result="ok",total=len(rows),offset=0,data=list(rows))

    def test_exact_publisher_chapter_one(self):
        result=parse("en",self.body(self.row()))
        report={"facets":{"en":result}}
        comparison=compare_publisher(dict(facets={**{f:dict(total=0,releases=[]) for f in FACETS},"en":result}))
        self.assertTrue(comparison[0]["candidates"][0]["publisherChapterOneTitleMatch"])

    def test_ptbr_two_candidates_remain_ambiguous(self):
        a=self.row(facet="pt-br")
        b=self.row(rid="22222222-2222-4333-8444-555555555555",title="Another World (v2)",facet="pt-br")
        result=parse("pt-br",self.body(a,b))
        self.assertEqual(sum(x["chapter"]=="1" for x in result["releases"]),2)

    def test_chapter_two_not_promoted(self):
        result=parse("en",self.body(self.row(chapter="2",title="A Mismatched Trio")))
        self.assertEqual(sum(x["chapter"]=="1" for x in result["releases"]),0)

    def test_wrong_work_rejected(self):
        row=self.row()
        row["relationships"]=[dict(id="33333333-2222-4333-8444-555555555555",type="manga")]
        with self.assertRaisesRegex(ValueError,"WORK_OR_LANGUAGE_MISMATCH"):
            parse("en",self.body(row))

    def test_wrong_language_rejected(self):
        with self.assertRaisesRegex(ValueError,"WORK_OR_LANGUAGE_MISMATCH"):
            parse("pt-br",self.body(self.row(facet="en")))

    def test_incomplete_inventory_rejected(self):
        body=self.body(self.row())
        body["total"]=2
        with self.assertRaisesRegex(ValueError,"INCOMPLETE_INVENTORY"):
            parse("en",body)

    def test_duplicate_id_rejected(self):
        with self.assertRaisesRegex(ValueError,"INVALID_OR_DUPLICATE_ID"):
            parse("en",self.body(self.row(),self.row()))

    def test_external_url_is_not_exported(self):
        row=self.row()
        row["attributes"]["externalUrl"]="https://example.invalid"
        result=parse("en",self.body(row))
        self.assertTrue(result["releases"][0]["externalUrlObserved"])
        self.assertNotIn("externalUrl",result["releases"][0])

    def test_no_promotion(self):
        report=audit(lambda f:("HTTP200",self.body(self.row(facet=f))))
        self.assertEqual(report["canonicalPromotions"],0)
        self.assertEqual(report["chapterBodies"],0)


def main():
    report=audit(fetch)
    Path("log-horizon-release-metadata.json").write_text(json.dumps(report,ensure_ascii=False,indent=2)+"\n")
    print("LOG_HORIZON_RELEASE_METADATA|"+json.dumps(report,ensure_ascii=False,separators=(",",":")))


if __name__=="__main__":
    if sys.argv[1:]==["--selftest"]:
        unittest.main(argv=[sys.argv[0]])
    elif sys.argv[1:]==["--live"]:
        main()
    else:
        raise SystemExit("expected --selftest or --live")
