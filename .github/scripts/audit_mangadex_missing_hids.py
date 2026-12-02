#!/usr/bin/env python3
"""Bounded source-independent discovery: public work metadata only, no chapters."""
import hashlib
import json
from pathlib import Path
import re
import sys
import time
import unicodedata
import unittest
import urllib.error
import urllib.parse
import urllib.request

from audit_mangaall_pending_matrix import one, producer_digest
from audit_mangadex_release_delivery import NoRedirect, UUID

TARGETS = {
    "fv30c-01": ("No Game No Life", "ノーゲーム・ノーライフ"),
    "fv30c-02": ("Log Horizon", "ログ・ホライズン"),
    "fv30c-29": ("Feng Shen Ji", "封神記", "The Legend and the Hero"),
}
HISTORICAL_DEX = {
    "fv30c-02": {"5ab98e549f9aebb9fa9943ab92305a3d0915063ff6bd901b86a580e4e25d8e44"},
}
EXPECTED_LANG = {"fv30c-01": "ja", "fv30c-02": "ja", "fv30c-29": "zh"}
PAGE_SIZE = 100
PAGE_BUDGET = 2
REQUEST_BUDGET = 14
MAX_BODY = 2_000_000


def norm(value):
    if not isinstance(value, str):
        return ""
    return "".join(c for c in unicodedata.normalize("NFKC", value).casefold() if c.isalnum())


def verify_prior(matrix, feng, ngnl, log):
    assert matrix["baseline"] == 99 and matrix["eligible"] == 112
    assert matrix["exactTechnicalPasses"] == 2 and matrix["canonicalPromotions"] == 0
    pending = {r["caseId"]: r for r in matrix["cases"] if r["facetScope"] == "NOT_OBSERVED"}
    assert set(pending) == set(TARGETS)
    assert all(r["canonicalPromotion"] is False for r in pending.values())
    for capture, case in ((ngnl, "fv30c-01"), (log, "fv30c-02")):
        assert capture["caseId"] == case
        assert capture["discovery"]["stop"] in ("PAGE_LIMIT", "SOURCE_FAILURE")
        assert all(not r["hid"].startswith("mangadex:") for r in capture["discovery"]["candidates"])
    assert set(log["missingDigests"]) >= HISTORICAL_DEX["fv30c-02"]
    assert feng["title"] == "Feng Shen Ji" and feng["format"] == "MANHUA"
    works = {(w["ref"]["provider"], w["ref"]["id"]): w for w in feng["v2"]["replay"]["works"]}
    assert works["kitsu", "23922"]["publishedLinks"] == [dict(provider="mal", entity="WORK", id="43913")]
    # Normalized replay retains the verified target; the raw tape retains the rival series.
    mal_search = [c for c in feng["v1"]["calls"] if c["provider"] == "mal" and c.get("query")]
    assert len(mal_search) == 1 and mal_search[0]["state"] == "SUCCESS"
    assert {"43913", "43915", "44711"} <= {r["id"] for r in mal_search[0]["rows"]}
    assert { (c["role"], c["name"]) for c in works["mal", "43913"]["credits"] } == {
        ("AUTHOR", "Jian He Zheng"), ("ARTIST", "Zhi Hui Deng"), ("ARTIST", "Kin Wo Cheng") }


def fetch(query, offset):
    assert query in {q for names in TARGETS.values() for q in names}
    assert offset in (0, 100)
    params = urllib.parse.urlencode([
        ("title", query), ("limit", PAGE_SIZE), ("offset", offset),
        ("contentRating[]", "safe"), ("contentRating[]", "suggestive"),
        ("includes[]", "author"), ("includes[]", "artist"),
        ("order[title]", "asc"),
    ])
    req = urllib.request.Request("https://api.mangadex.org/manga?" + params, headers={
        "Accept": "application/json",
        "User-Agent": "Tsuzuki-Research/1.0 (bounded public work metadata; github.com/jssantogit/tsuzuki)",
    })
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


def metadata(row):
    if not isinstance(row, dict) or row.get("type") != "manga":
        raise ValueError("invalid work")
    hid = row.get("id")
    attrs, relationships = row.get("attributes"), row.get("relationships")
    if not isinstance(hid, str) or not UUID.fullmatch(hid) or not isinstance(attrs, dict) or not isinstance(relationships, list):
        raise ValueError("invalid work")
    if attrs.get("contentRating") not in ("safe", "suggestive"):
        raise ValueError("rating mismatch")
    titles = attrs.get("altTitles")
    if not isinstance(titles, list) or len(titles) > 256:
        raise ValueError("invalid aliases")
    names = sorted({v.strip() for entry in [attrs.get("title"), *titles]
                    if isinstance(entry, dict) for v in entry.values()
                    if isinstance(v, str) and 0 < len(v.strip()) <= 1024})
    if not names:
        raise ValueError("missing names")
    credits = []
    for rel in relationships:
        if not isinstance(rel, dict) or rel.get("type") not in ("author", "artist"):
            continue
        identity = rel.get("id")
        detail = rel.get("attributes")
        name = detail.get("name") if isinstance(detail, dict) else None
        if not isinstance(identity, str) or not UUID.fullmatch(identity):
            raise ValueError("invalid creator")
        credits.append(dict(role=rel["type"].upper(), personId=identity,
                            name=name if isinstance(name, str) and 0 < len(name) <= 256 else None))
    if len(credits) > 32 or len({(c["role"], c["personId"]) for c in credits}) != len(credits):
        raise ValueError("invalid creators")
    links = attrs.get("links") or {}
    if not isinstance(links, dict):
        raise ValueError("invalid links")
    return dict(hid="mangadex:" + hid, titles=names,
                originalLanguage=attrs.get("originalLanguage"),
                catalogLinks={k:v for k,v in links.items() if k in ("mal", "kt", "al")
                              and isinstance(v,str) and re.fullmatch(r"[1-9][0-9]{0,9}",v)},
                credits=sorted(credits,key=lambda c:(c["role"],c["personId"])),
                contentRating=attrs["contentRating"])


def read_page(body, offset, total, seen):
    if not isinstance(body, dict) or body.get("result") != "ok":
        raise ValueError("invalid envelope")
    count, data = body.get("total"), body.get("data")
    if (type(count) is not int or count < 0 or body.get("offset") != offset or
        not isinstance(data, list) or len(data) > PAGE_SIZE or offset + len(data) > count or
        (not data and offset < count) or (total is not None and total != count)):
        raise ValueError("invalid pagination")
    page = [metadata(row) for row in data]
    ids = [row["hid"] for row in page]
    if len(set(ids)) != len(ids) or set(ids) & seen:
        raise ValueError("duplicate work")
    seen.update(ids)
    return count, page


def audit(request, delay=lambda:None):
    cases = []
    blocked = None
    requests = 0
    for case, queries in TARGETS.items():
        candidates = {}
        query_receipts = []
        for query in queries:
            total = None
            seen = set()
            pages = 0
            state = "SKIPPED_AFTER_STOP" if blocked else "NOT_ATTEMPTED"
            if not blocked:
                for page in range(PAGE_BUDGET):
                    if requests >= REQUEST_BUDGET:
                        blocked = state = "REQUEST_BUDGET"
                        break
                    offset = page * PAGE_SIZE
                    status, body = request(query, offset)
                    requests += 1
                    if status != "HTTP200":
                        blocked = state = status
                        break
                    try:
                        total, entries = read_page(body, offset, total, seen)
                    except (ValueError, TypeError, KeyError):
                        blocked = state = "INVALID_OR_CHANGED_RESPONSE"
                        break
                    pages += 1
                    for row in entries:
                        exact = bool(set(map(norm, row["titles"])) & set(map(norm, queries)))
                        historical = producer_digest(row["hid"]) in HISTORICAL_DEX.get(case, set())
                        if not exact and not historical:
                            continue
                        existing = candidates.get(row["hid"])
                        if existing and existing["metadata"] != row:
                            blocked = state = "CHANGED_WORK_METADATA"
                            break
                        item = candidates.setdefault(row["hid"], dict(metadata=row, queries=[],
                            exactAlias=exact, historicalHidMatch=historical,
                            expectedOriginalLanguage=row["originalLanguage"] == EXPECTED_LANG[case],
                            identityAuthority="UNREVIEWED", editionBinding="NOT_ESTABLISHED"))
                        item["queries"].append(query)
                    if blocked:
                        break
                    if len(seen) == total:
                        state = "TERMINAL"
                        delay()
                        break
                    if len(entries) != PAGE_SIZE:
                        blocked = state = "INCOMPLETE_PAGE"
                        break
                    state = "PAGE_BUDGET"
                    delay()
            query_receipts.append(dict(query=query,state=state,pages=pages,observed=len(seen),total=total))
        cases.append(dict(caseId=case,queries=query_receipts,candidates=list(candidates.values()),
                          discoveryComplete=all(q["state"] == "TERMINAL" for q in query_receipts),
                          oracleStatus="UNREVIEWED", canonicalPromotion=False))
    return dict(cases=cases,requests=requests,stopReason=blocked,chapterRequests=0,
                mangaDotRequests=0,imageRequests=0,externalUrlRequests=0,canonicalPromotions=0)


class Tests(unittest.TestCase):
    def row(self, title="Log Horizon"):
        return dict(type="manga",id="11111111-2222-4333-8444-555555555555",
                    attributes=dict(title={"en":title},altTitles=[],originalLanguage="ja",contentRating="safe"),
                    relationships=[])

    def body(self, rows):
        return dict(result="ok",total=len(rows),offset=0,data=rows)

    def test_exact_alias_is_not_edition(self):
        result=audit(lambda q,o: ("HTTP200",self.body([self.row(q)])))
        self.assertFalse(result["cases"][1]["canonicalPromotion"])
        self.assertEqual(result["canonicalPromotions"],0)

    def test_rival_not_exact(self):
        result=audit(lambda q,o: ("HTTP200",self.body([self.row(q+" II")])))
        self.assertTrue(all(not r["candidates"] for r in result["cases"]))

    def test_refusal_stops(self):
        result=audit(lambda q,o: ("HTTP403",None))
        self.assertEqual(result["requests"],1)
        self.assertEqual(result["cases"][2]["queries"][0]["state"],"SKIPPED_AFTER_STOP")

    def test_duplicate_page(self):
        with self.assertRaises(ValueError):
            read_page(self.body([self.row(),self.row()]),0,None,set())

    def test_external_link_not_exported(self):
        row=self.row()
        row["attributes"]["links"]={"mal":"31","raw":"https://example.invalid"}
        self.assertEqual(metadata(row)["catalogLinks"],{"mal":"31"})

    def test_empty_not_global_absence(self):
        r=audit(lambda q,o: ("HTTP200",self.body([])))
        self.assertEqual(r["requests"],7)
        self.assertTrue(all(x["discoveryComplete"] for x in r["cases"]))
        self.assertTrue(all(x["oracleStatus"]=="UNREVIEWED" for x in r["cases"]))


def main():
    matrix=json.loads(one("inputs/matrix","pending-facets-updated.json"))
    ngnl=json.loads(one("inputs/ngnl","capture.json"))
    log=json.loads(one("inputs/log","capture.json"))
    feng=json.loads(one("inputs/feng","capture.json"))
    verify_prior(matrix,feng,ngnl,log)
    result=audit(fetch,lambda:time.sleep(1.25))
    Path("missing-dex-hids.json").write_text(json.dumps(result,ensure_ascii=False,indent=2)+"\n")
    print("MISSING_DEX_HIDS|"+json.dumps(result,ensure_ascii=False,separators=(",",":")))


if __name__=="__main__":
    if sys.argv[1:]==["--selftest"]:
        unittest.main(argv=[sys.argv[0]])
    elif sys.argv[1:]==["--metadata-only"]:
        main()
    else:
        raise SystemExit("unexpected arguments")
