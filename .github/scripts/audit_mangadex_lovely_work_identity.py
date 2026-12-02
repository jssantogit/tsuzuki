#!/usr/bin/env python3
"""Exact two-work metadata review, not a reading request or an edition grant."""
import json
from pathlib import Path
import re
import sys
import time
import unittest
import urllib.error
import urllib.request

from audit_mangadex_release_delivery import NoRedirect, UUID

CASE = "fv30b-17"
ORIGINAL = "7a1c6e41-6c2d-401e-90fe-baccb637a63e"
COLOR = "7b273ab1-42cb-4004-8ffd-1c6f580cc107"
TARGETS = (ORIGINAL, COLOR)
RELEASE = "6196655607613b84cd1d93a1f12b41ea95aad0341f0c135063894c43544c06d0"


def verify_prior(matrix, numbering):
    assert matrix["baseline"] == 99 and matrix["eligible"] == 112
    assert len(matrix["cases"]) == 13
    row, = [r for r in matrix["cases"] if r["caseId"] == CASE]
    assert row["canonicalPromotion"] is False and row["oracleStatus"] == "UNREVIEWED"
    inv, = row["inventories"]
    assert inv["hid"] == "mangadex:" + ORIGINAL and inv["stop"] == "TERMINAL"
    assert inv["releases"] == 71
    direct, = [r for r in row["exactDeliveryEvidence"]["rows"]
               if r["state"] == "NO_EXTERNAL_URL_OBSERVED"]
    assert direct["releaseIdDigest"] == RELEASE
    assert sum(r["state"] == "EXTERNAL_DELIVERY_ONLY" for r in row["exactDeliveryEvidence"]["rows"]) == 1
    # The matrix is the source of the original HID; numbering retains the distinct color rival.
    cases = numbering["snapshots"]
    n, = [r for r in cases if r["caseId"] == CASE]
    by_id = {r["hid"]: r for r in n["candidates"]}
    assert by_id["mangadex:" + ORIGINAL]["creditEvidence"] == "NO_PROVIDER_CREDIT"
    assert by_id["mangadex:" + COLOR]["editionEvidence"] == "COLORED_VARIANT_NAMED"
    assert by_id["mangadex:" + COLOR]["corroboratedCreatorCount"] == 1


def fetch_work(hid):
    assert hid in TARGETS and UUID.fullmatch(hid)
    url = "https://api.mangadex.org/manga/" + hid + "?includes[]=author&includes[]=artist"
    request = urllib.request.Request(url, headers={
        "Accept": "application/json",
        "User-Agent": "Tsuzuki-Research/1.0 (work metadata audit; github.com/jssantogit/tsuzuki)",
    })
    try:
        with urllib.request.build_opener(NoRedirect()).open(request, timeout=15) as response:
            raw = response.read(524_289)
            if len(raw) > 524_288:
                return response.status, None
            try:
                return response.status, json.loads(raw)
            except (ValueError, UnicodeError):
                return response.status, None
    except urllib.error.HTTPError as exc:
        status = exc.code
        exc.close()
        return status, None
    except (urllib.error.URLError, TimeoutError, OSError):
        return None, None


def titles(attrs):
    names = []
    for row in [attrs.get("title")] + (attrs.get("altTitles") or []):
        if isinstance(row, dict):
            names.extend(v.strip() for v in row.values() if isinstance(v, str) and 0 < len(v.strip()) <= 1024)
    return sorted(set(names))[:128]


def assess(hid, status, body):
    result = dict(hid="mangadex:" + hid, httpStatus=status, state="REQUEST_NOT_SUCCESSFUL",
                  workIdentity="UNREVIEWED", editionBinding="NOT_ESTABLISHED")
    if status != 200:
        return result
    entity = body.get("data") if isinstance(body, dict) and body.get("result") == "ok" else None
    if not isinstance(entity, dict) or entity.get("type") != "manga" or entity.get("id") != hid:
        return dict(result, state="IDENTITY_MISMATCH")
    attrs, rel = entity.get("attributes"), entity.get("relationships")
    if not isinstance(attrs, dict) or not isinstance(rel, list) or attrs.get("contentRating") not in ("safe", "suggestive"):
        return dict(result, state="SCOPE_OR_RESPONSE_INVALID")
    names = titles(attrs)
    if not names:
        return dict(result, state="SCOPE_OR_RESPONSE_INVALID")
    credits = []
    for x in rel:
        if not isinstance(x, dict) or x.get("type") not in ("author", "artist"):
            continue
        person = x.get("id")
        detail = x.get("attributes")
        name = detail.get("name") if isinstance(detail, dict) else None
        if not isinstance(person, str) or not UUID.fullmatch(person):
            return dict(result, state="INVALID_CREATOR_RELATIONSHIP")
        credits.append(dict(role=x["type"].upper(), personId=person,
                            name=name if isinstance(name, str) and 0 < len(name) <= 256 else None))
    if len(credits) > 32 or len({(c["role"], c["personId"]) for c in credits}) != len(credits):
        return dict(result, state="INVALID_CREATOR_RELATIONSHIP")
    links = attrs.get("links") or {}
    if not isinstance(links, dict):
        return dict(result, state="SCOPE_OR_RESPONSE_INVALID")
    # Export explicit numeric catalog links only. Never fetch user-supplied links
    # or treat a shared work-level catalog reference as an edition binding.
    numeric_links = {k: v for k, v in links.items()
                     if k in ("mal", "al", "kt") and isinstance(v, str) and re.fullmatch(r"[1-9][0-9]{0,9}", v)}
    return dict(result, state="WORK_METADATA_OBSERVED", titles=names,
                originalLanguage=attrs.get("originalLanguage") if attrs.get("originalLanguage") in ("ja", "en") else None,
                catalogLinks=numeric_links, creatorRelationships=credits,
                creatorNamesComplete=bool(credits) and all(c["name"] for c in credits) == True)


def audit(fetch, delay=lambda: None):
    rows = []
    stopped = False
    requests = 0
    for hid in TARGETS:
        if stopped:
            rows.append(dict(hid="mangadex:" + hid, state="SKIPPED_AFTER_FAILURE", httpStatus=None,
                             workIdentity="UNREVIEWED", editionBinding="NOT_ESTABLISHED"))
            continue
        status, body = fetch(hid)
        requests += 1
        row = assess(hid, status, body)
        rows.append(row)
        stopped = row["state"] != "WORK_METADATA_OBSERVED"
        if not stopped and hid != TARGETS[-1]:
            delay()
    first, second = rows
    left, right = first.get("catalogLinks", {}), second.get("catalogLinks", {})
    shared = {k: v for k, v in left.items() if right.get(k) == v}
    differing = {k: [v, right[k]] for k, v in left.items() if k in right and right[k] != v}
    return dict(caseId=CASE, rows=rows, requests=requests, sharedCatalogLinks=shared,
                differingCatalogLinks=differing, identityEvidence="METADATA_ONLY",
                releaseDigest=RELEASE, pageRequests=0, externalUrlRequests=0,
                mangaDotRequests=0, canonicalPromotion=False, editionBinding="NOT_ESTABLISHED",
                oracleStatus="UNREVIEWED")


class Tests(unittest.TestCase):
    def body(self, hid, mal="123"):
        return dict(result="ok", data=dict(type="manga", id=hid,
            attributes=dict(title={"en": "Fixture"}, altTitles=[], contentRating="safe",
                            originalLanguage="ja", links={"mal": mal, "raw": "https://example.invalid"}),
            relationships=[dict(type="artist", id="aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                                attributes={"name": "Fixture Creator"})]))

    def test_same_link_not_binding(self):
        r = audit(lambda hid: (200, self.body(hid)))
        self.assertEqual(r["sharedCatalogLinks"], {"mal": "123"})
        self.assertFalse(r["canonicalPromotion"])
        self.assertEqual(r["editionBinding"], "NOT_ESTABLISHED")
        self.assertNotIn("example.invalid", json.dumps(r))

    def test_missing_credits_retained(self):
        body = self.body(ORIGINAL)
        body["data"]["relationships"] = []
        r = assess(ORIGINAL, 200, body)
        self.assertEqual(r["creatorRelationships"], [])
        self.assertFalse(r["creatorNamesComplete"])

    def test_wrong_work(self):
        self.assertEqual(assess(ORIGINAL, 200, self.body(COLOR))["state"], "IDENTITY_MISMATCH")

    def test_refusal_blocks_next_request(self):
        for status in (None, 302, 403, 429, 503):
            r = audit(lambda hid: (status, None))
            self.assertEqual(r["requests"], 1)
            self.assertEqual(r["rows"][1]["state"], "SKIPPED_AFTER_FAILURE")

    def test_color_not_original(self):
        r = audit(lambda hid: (200, self.body(hid, "123" if hid == ORIGINAL else "456")))
        self.assertEqual(r["differingCatalogLinks"], {"mal": ["123", "456"]})
        self.assertEqual(r["editionBinding"], "NOT_ESTABLISHED")


if __name__ == "__main__":
    if sys.argv[1:] == ["--selftest"]:
        unittest.main(argv=[sys.argv[0]])
    elif sys.argv[1:] == ["--metadata-only"]:
        matrix = json.loads(Path("prior/report.json").read_bytes())
        numbering = json.loads(Path("prior/numbering-report.json").read_bytes())
        verify_prior(matrix, numbering)
        result = audit(fetch_work, lambda: time.sleep(1))
        Path("lovely-work-identity.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n")
        print("LOVELY_WORK_IDENTITY|" + json.dumps(result, ensure_ascii=False, separators=(",", ":")))
        assert all(row["state"] == "WORK_METADATA_OBSERVED" for row in result["rows"])
    else:
        raise SystemExit("unexpected arguments")
