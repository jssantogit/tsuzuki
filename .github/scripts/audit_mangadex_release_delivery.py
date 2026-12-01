#!/usr/bin/env python3
"""Read-only official MangaDex chapter metadata. No page downloads or external URL requests."""
import hashlib
import json
import re
import sys
import time
import unittest
import urllib.error
import urllib.request
from pathlib import Path

UUID = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
PINNED = (
    ("lovely", "fv30b-17", "31de70b311f6c97c44f2642ca08591462a81de3722defd432e4b92a00743d5c2", 2),
    ("air", "fv30c-14", "1cbdd8218cb3b38110cf35dc39da2cc3637a9e2fbe9ebbd419aeaa2ccc1929ec", 1),
)


def sha(value):
    return hashlib.sha256(value).hexdigest()


def dex_id(value):
    assert isinstance(value, str) and value.startswith("mangadex:")
    result = value.split(":", 1)[1]
    assert UUID.fullmatch(result)
    return result


def load_targets():
    targets = []
    for folder, case, digest, expected in PINNED:
        files = list(Path(folder).rglob("capture.json"))
        assert len(files) == 1
        raw = files[0].read_bytes()
        assert 0 < len(raw) <= 4_000_000 and sha(raw) == digest
        capture = json.loads(raw)
        assert capture["caseId"] == case
        inventories = [x for x in capture["inventories"] if x["hid"].startswith("mangadex:")]
        assert len(inventories) == 1
        inv = inventories[0]
        assert inv["stop"] == "TERMINAL" and inv["facet"] == "en"
        candidates = [x for x in inv["releases"] if x["label"] == "Ch. 1"]
        assert len(candidates) == expected
        for release in candidates:
            assert release["reportedLanguage"] == "en"
            targets.append(dict(case=case, hid=dex_id(inv["hid"]), release=dex_id(release["id"]),
                                captureSha256=digest, releaseIdDigest=sha(release["id"].encode())))
    assert len(targets) == 3 and len({x["release"] for x in targets}) == 3
    return targets


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def request_metadata(release):
    assert UUID.fullmatch(release)
    url = "https://api.mangadex.org/chapter/" + release
    request = urllib.request.Request(url, headers={
        "Accept": "application/json",
        "User-Agent": "Tsuzuki-Research/1.0 (chapter metadata audit; github.com/jssantogit/tsuzuki)",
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


def assess(target, status, body):
    if status != 200:
        return "REQUEST_NOT_SUCCESSFUL"
    if not isinstance(body, dict) or body.get("result") != "ok":
        return "INVALID_RESPONSE"
    entity = body.get("data")
    if not isinstance(entity, dict) or entity.get("type") != "chapter" or entity.get("id") != target["release"]:
        return "IDENTITY_MISMATCH"
    attrs, relationships = entity.get("attributes"), entity.get("relationships")
    if not isinstance(attrs, dict) or not isinstance(relationships, list):
        return "INVALID_RESPONSE"
    work = [x.get("id") for x in relationships if isinstance(x, dict) and x.get("type") == "manga"]
    if work != [target["hid"]] or attrs.get("translatedLanguage") != "en":
        return "IDENTITY_MISMATCH"
    if attrs.get("chapter") not in ("1", "1.0"):
        return "NUMBER_MISMATCH"
    if "externalUrl" not in attrs:
        return "DELIVERY_UNKNOWN"
    value = attrs["externalUrl"]
    if value is None:
        return "NO_EXTERNAL_URL_OBSERVED"
    if isinstance(value, str) and value.strip():
        return "EXTERNAL_DELIVERY_ONLY"
    return "DELIVERY_UNKNOWN"


def audit(targets, fetch, delay=lambda: None):
    rows = []
    blocked = False
    for target in targets:
        base = {k: target[k] for k in ("case", "captureSha256", "releaseIdDigest")}
        if blocked:
            rows.append(dict(base, state="SKIPPED_AFTER_REFUSAL_OR_TRANSPORT_FAILURE", httpStatus=None))
            continue
        status, body = fetch(target["release"])
        state = assess(target, status, body)
        rows.append(dict(base, state=state, httpStatus=status))
        # No retry or alternate host. Stop on refusal, service unavailability,
        # transport failure, or redirection instead of changing access methods.
        blocked = status is None or status in (401, 403, 429) or 300 <= status < 400 or status >= 500
        if not blocked:
            delay()
    return dict(rows=rows, pageRequests=0, externalUrlRequests=0,
                canonicalPromotions=0, reader="NOT_EXECUTED")


class ContractTest(unittest.TestCase):
    def setUp(self):
        self.target = dict(case="test", hid="h", release="r", captureSha256="c", releaseIdDigest="d")
        self.body = dict(result="ok", data=dict(type="chapter", id="r",
            attributes=dict(chapter="1", translatedLanguage="en", externalUrl=None),
            relationships=[dict(type="manga", id="h")]))

    def test_null_external_is_not_reader_success(self):
        self.assertEqual(assess(self.target, 200, self.body), "NO_EXTERNAL_URL_OBSERVED")

    def test_external(self):
        self.body["data"]["attributes"]["externalUrl"] = "https://example.invalid/"
        self.assertEqual(assess(self.target, 200, self.body), "EXTERNAL_DELIVERY_ONLY")

    def test_missing(self):
        del self.body["data"]["attributes"]["externalUrl"]
        self.assertEqual(assess(self.target, 200, self.body), "DELIVERY_UNKNOWN")

    def test_wrong_work(self):
        self.body["data"]["relationships"][0]["id"] = "other"
        self.assertEqual(assess(self.target, 200, self.body), "IDENTITY_MISMATCH")

    def test_wrong_language(self):
        self.body["data"]["attributes"]["translatedLanguage"] = "ja"
        self.assertEqual(assess(self.target, 200, self.body), "IDENTITY_MISMATCH")

    def test_wrong_chapter(self):
        self.body["data"]["attributes"]["chapter"] = "1.5"
        self.assertEqual(assess(self.target, 200, self.body), "NUMBER_MISMATCH")

    def test_refusal_stops(self):
        for status in (None, 302, 401, 403, 429, 503):
            calls = []
            result = audit([self.target, self.target], lambda key: (calls.append(key) or status, None))
            self.assertEqual(len(calls), 1)
            self.assertEqual(result["rows"][1]["state"], "SKIPPED_AFTER_REFUSAL_OR_TRANSPORT_FAILURE")
            self.assertEqual(result["pageRequests"], 0)
            self.assertEqual(result["canonicalPromotions"], 0)

    def test_external_url_not_exported(self):
        self.body["data"]["attributes"]["externalUrl"] = "https://example.invalid/secret"
        result = audit([self.target], lambda key: (200, self.body))
        self.assertNotIn("example.invalid", json.dumps(result))


if __name__ == "__main__":
    if sys.argv[1:] == ["--selftest"]:
        unittest.main(argv=[sys.argv[0]])
    elif sys.argv[1:] == ["--metadata-only"]:
        report = audit(load_targets(), request_metadata, lambda: time.sleep(1))
        Path("delivery-report.json").write_text(json.dumps(report, indent=2) + "\n")
        print("DEX_DELIVERY|" + json.dumps(report, separators=(",", ":")))
    else:
        raise SystemExit("Specify --selftest or --metadata-only")
