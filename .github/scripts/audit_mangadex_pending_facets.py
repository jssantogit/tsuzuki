#!/usr/bin/env python3
"""Bounded official MangaDex metadata audit of previously observed work IDs.

No title search, MangaDot calls, redirects, external links, images, or Reader
requests. A complete per-language inventory is not a canonical approval.
"""
from collections import Counter
from decimal import Decimal, InvalidOperation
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

TARGETS = {
    "fv30b-17": "7a1c6e41-6c2d-401e-90fe-baccb637a63e",
    "fv30c-07": "3fba42cf-2ad6-4c30-a7ab-46cb8149208a",
    "fv30c-14": "15b458ec-71fc-40b0-af60-656d0904490e",
}
FACETS = ("pt-br", "pt", "es")
RATINGS = ("safe",)
PAGE_SIZE = 100
PAGE_BUDGET = 6
REQUEST_BUDGET = 27
MAX_BODY = 2_000_000
UUID = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
NUMBER = re.compile(r"[0-9]{1,7}(?:\.[0-9]{1,9})?")


def chapter_number(value):
    if not isinstance(value, str) or not NUMBER.fullmatch(value):
        return None
    try:
        return Decimal(value)
    except InvalidOperation:
        return None


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def request(work, facet, offset):
    assert UUID.fullmatch(work) and work in TARGETS.values()
    assert facet in FACETS and 0 <= offset < PAGE_SIZE * PAGE_BUDGET
    query = urllib.parse.urlencode([
        ("manga", work), ("translatedLanguage[]", facet),
        *[("contentRating[]", rating) for rating in RATINGS],
        ("limit", PAGE_SIZE), ("offset", offset), ("order[createdAt]", "asc"),
    ])
    req = urllib.request.Request("https://api.mangadex.org/chapter?" + query, headers={
        "Accept": "application/json",
        "User-Agent": "Tsuzuki-Research/1.0 (public chapter metadata; github.com/jssantogit/tsuzuki)",
    })
    try:
        with urllib.request.build_opener(NoRedirect()).open(req, timeout=15) as response:
            raw = response.read(MAX_BODY + 1)
            if len(raw) > MAX_BODY:
                return "BODY_LIMIT", None
            return "HTTP200", json.loads(raw)
    except urllib.error.HTTPError as error:
        code = error.code
        error.close()
        return f"HTTP{code}", None
    except (OSError, ValueError, UnicodeError):
        return "TRANSPORT_OR_JSON_ERROR", None


def page_rows(body, work, facet, offset, total, seen):
    if not isinstance(body, dict) or body.get("result") != "ok":
        raise ValueError("invalid response")
    data = body.get("data")
    count = body.get("total")
    if (type(count) is not int or count < 0 or
        type(body.get("offset")) is not int or body["offset"] != offset or
        not isinstance(data, list) or len(data) > PAGE_SIZE):
        raise ValueError("invalid pagination")
    if total is not None and count != total:
        raise ValueError("changing total")
    if offset + len(data) > count or (not data and offset < count):
        raise ValueError("inconsistent page")
    result = []
    page_ids = set()
    for row in data:
        if not isinstance(row, dict) or row.get("type") != "chapter":
            raise ValueError("invalid chapter")
        rid = row.get("id")
        attrs = row.get("attributes")
        rel = row.get("relationships")
        if (not isinstance(rid, str) or not UUID.fullmatch(rid) or rid in seen or
            rid in page_ids or not isinstance(attrs, dict) or not isinstance(rel, list)):
            raise ValueError("duplicate or invalid chapter")
        parents = [v.get("id") for v in rel if isinstance(v, dict) and v.get("type") == "manga"]
        if parents != [work] or attrs.get("translatedLanguage") != facet:
            raise ValueError("work or language mismatch")
        if "chapter" not in attrs:
            raise ValueError("missing chapter attribute")
        number = chapter_number(attrs["chapter"])
        external = attrs.get("externalUrl")
        delivery = ("UNKNOWN" if "externalUrl" not in attrs else
                    "NO_EXTERNAL_URL_OBSERVED" if external is None else
                    "EXTERNAL_DELIVERY_ONLY" if isinstance(external, str) and external.strip() else "UNKNOWN")
        page_ids.add(rid)
        result.append(dict(
            releaseIdDigest=hashlib.sha256(("mangadex:" + rid).encode()).hexdigest(),
            number=number, delivery=delivery,
        ))
    seen.update(page_ids)
    return count, result


def audit(fetch, delay=lambda: None, targets=TARGETS, facets=FACETS, budget=REQUEST_BUDGET):
    rows = []
    requests = 0
    blocked = None
    for facet in facets:
        for case, work in sorted(targets.items()):
            seen = set()
            total = None
            entries = []
            state = "NOT_ATTEMPTED"
            if blocked:
                state = "SKIPPED_AFTER_STOP"
            else:
                for page in range(PAGE_BUDGET):
                    if requests >= budget:
                        state = "REQUEST_BUDGET_EXHAUSTED"
                        blocked = state
                        break
                    status, body = fetch(work, facet, len(entries))
                    requests += 1
                    if status != "HTTP200":
                        state = status
                        blocked = status
                        break
                    try:
                        total, items = page_rows(body, work, facet, len(entries), total, seen)
                    except (ValueError, TypeError, KeyError):
                        state = "INVALID_OR_CHANGED_INVENTORY"
                        blocked = state
                        break
                    entries.extend(items)
                    delay()
                    if len(entries) == total:
                        state = "TERMINAL"
                        break
                    if page == PAGE_BUDGET - 1:
                        state = "PAGE_BUDGET_EXHAUSTED"
            ones = [x for x in entries if x["number"] == 1]
            numbered = sum(x["number"] is not None for x in entries)
            if state != "TERMINAL":
                finding = "INCOMPLETE_NOT_ABSENCE"
            elif total == 0:
                finding = "NO_ROWS_FOR_EXACT_FACET"
            elif not numbered:
                finding = "UNNUMBERED_ONLY"
            elif not ones:
                finding = "NUMBERED_WITHOUT_CHAPTER_ONE"
            else:
                finding = "CHAPTER_ONE_METADATA_OBSERVED"
            row = dict(caseId=case, hid="mangadex:" + work, facet=facet, state=state,
                       finding=finding, reportedTotal=total, observed=len(entries),
                       numbered=numbered, chapterOne=len(ones),
                       chapterOneDelivery=dict(Counter(x["delivery"] for x in ones)),
                       chapterOneReleaseDigests=sorted(x["releaseIdDigest"] for x in ones),
                       oracleStatus="UNREVIEWED", reader="NOT_EXECUTED", canonicalPromotion=False)
            rows.append(row)
    return dict(source="MANGADEX_OFFICIAL_API", ratings=list(RATINGS), facets=list(facets),
                requests=requests, stopReason=blocked, rows=rows, mangaDotRequests=0,
                imageRequests=0, externalUrlRequests=0, canonicalPromotions=0)


class Tests(unittest.TestCase):
    work = "11111111-1111-1111-1111-111111111111"
    rid = "22222222-2222-2222-2222-222222222222"

    def chapter(self, number="1", facet="pt-br", external=None):
        return dict(id=self.rid, type="chapter",
                    attributes=dict(chapter=number, translatedLanguage=facet, externalUrl=external),
                    relationships=[dict(type="manga", id=self.work)])

    def response(self, data, total=None, offset=0):
        return dict(result="ok", data=data, total=len(data) if total is None else total, offset=offset)

    def run_audit(self, fetch, facets=("pt-br",), budget=60):
        return audit(fetch, targets={"test": self.work}, facets=facets, budget=budget)

    def test_empty_is_scoped(self):
        r = self.run_audit(lambda *x: ("HTTP200", self.response([])))
        self.assertEqual(r["rows"][0]["finding"], "NO_ROWS_FOR_EXACT_FACET")
        self.assertEqual(r["canonicalPromotions"], 0)

    def test_numbered_one_is_not_reader_approval(self):
        r = self.run_audit(lambda *x: ("HTTP200", self.response([self.chapter("1.0")])))
        self.assertEqual(r["rows"][0]["chapterOne"], 1)
        self.assertEqual(r["rows"][0]["reader"], "NOT_EXECUTED")

    def test_unnumbered_is_not_one(self):
        r = self.run_audit(lambda *x: ("HTTP200", self.response([self.chapter(None)])))
        self.assertEqual(r["rows"][0]["finding"], "UNNUMBERED_ONLY")

    def test_fractional_not_one(self):
        r = self.run_audit(lambda *x: ("HTTP200", self.response([self.chapter("1.5")])))
        self.assertEqual(r["rows"][0]["finding"], "NUMBERED_WITHOUT_CHAPTER_ONE")

    def test_external_not_exported(self):
        r = self.run_audit(lambda *x: ("HTTP200", self.response([self.chapter(external="https://example.invalid/")])))
        self.assertEqual(r["rows"][0]["chapterOneDelivery"], {"EXTERNAL_DELIVERY_ONLY": 1})
        self.assertNotIn("example.invalid", json.dumps(r))

    def test_wrong_language_rejected(self):
        r = self.run_audit(lambda *x: ("HTTP200", self.response([self.chapter(facet="en")])))
        self.assertEqual(r["rows"][0]["state"], "INVALID_OR_CHANGED_INVENTORY")

    def test_wrong_work_rejected(self):
        chapter = self.chapter()
        chapter["relationships"][0]["id"] = self.rid
        r = self.run_audit(lambda *x: ("HTTP200", self.response([chapter])))
        self.assertEqual(r["rows"][0]["state"], "INVALID_OR_CHANGED_INVENTORY")

    def test_duplicate_rejected(self):
        r = self.run_audit(lambda *x: ("HTTP200", self.response([self.chapter(), self.chapter()])))
        self.assertEqual(r["rows"][0]["state"], "INVALID_OR_CHANGED_INVENTORY")

    def test_refusal_stops_all(self):
        for status in ("HTTP403", "HTTP429", "HTTP302", "HTTP503", "TRANSPORT_OR_JSON_ERROR"):
            calls = []
            r = self.run_audit(lambda *x: (calls.append(x) or status, None), facets=("pt-br", "pt"))
            self.assertEqual(len(calls), 1)
            self.assertEqual(r["rows"][1]["state"], "SKIPPED_AFTER_STOP")

    def test_budget_is_not_absence(self):
        r = self.run_audit(lambda *x: ("HTTP200", self.response([self.chapter()], total=2)), budget=1)
        self.assertEqual(r["rows"][0]["finding"], "INCOMPLETE_NOT_ABSENCE")

    def test_duplicate_across_pages_rejected(self):
        def fetch(work, facet, offset):
            return "HTTP200", self.response([self.chapter()], total=2, offset=offset)
        r = self.run_audit(fetch)
        self.assertEqual(r["rows"][0]["state"], "INVALID_OR_CHANGED_INVENTORY")
        self.assertEqual(r["rows"][0]["observed"], 1)
        self.assertEqual(r["rows"][0]["finding"], "INCOMPLETE_NOT_ABSENCE")

    def test_distinct_pages_complete(self):
        def fetch(work, facet, offset):
            row = self.chapter(number=str(offset + 1))
            if offset:
                row["id"] = "33333333-3333-3333-3333-333333333333"
            return "HTTP200", self.response([row], total=2, offset=offset)
        r = self.run_audit(fetch)
        self.assertEqual(r["rows"][0]["state"], "TERMINAL")
        self.assertEqual(r["rows"][0]["observed"], 2)
        self.assertEqual(r["rows"][0]["chapterOne"], 1)

    def test_changed_total(self):
        def fetch(work, facet, offset):
            return "HTTP200", self.response([self.chapter()], total=2 if offset == 0 else 3, offset=offset)
        r = self.run_audit(fetch)
        self.assertEqual(r["rows"][0]["state"], "INVALID_OR_CHANGED_INVENTORY")

    def test_all_pairs_present_when_stopped(self):
        r = audit(lambda *x: ("HTTP403", None))
        self.assertEqual(len(r["rows"]), 9)
        self.assertEqual(r["requests"], 1)


if __name__ == "__main__":
    if sys.argv[1:] == ["--selftest"]:
        unittest.main(argv=[sys.argv[0]])
    elif sys.argv[1:] == ["--metadata-only"]:
        report = audit(request, lambda: time.sleep(1.25))
        assert len(report["rows"]) == len(TARGETS) * len(FACETS)
        assert report["requests"] <= REQUEST_BUDGET
        assert report["mangaDotRequests"] == report["imageRequests"] == report["canonicalPromotions"] == 0
        for row in report["rows"]:
            print("DEX_FACET|" + json.dumps(row, separators=(",", ":")), flush=True)
        Path("facet-report.json").write_text(json.dumps(report, indent=2) + "\n")
        print("DEX_FACET_SUMMARY|" + json.dumps({k: v for k, v in report.items() if k != "rows"}))
    else:
        raise SystemExit("Use --selftest or --metadata-only")
