#!/usr/bin/env python3
"""Exact observed HIDs, metadata counts only; not an identity or Reader verdict."""
import argparse
import collections
import hashlib
import json
import re
import urllib.parse
import urllib.request
import urllib.error
from pathlib import Path

from observe_mangaall_chapter_shape import chapter_response
from observe_mangaall_remaining_metadata import OPENER

SOURCE_SHA = "57f37d1d6750d6001f2a784e06315d0845e6e93d95321e49e09c29282d39bcde"
MAX_BODY = 4_000_000
UUID = re.compile(r"[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")
NUMBER = re.compile(r"[0-9]{1,6}(?:\.[0-9]{1,3})?")

def request(path, params):
    url = "https://api.mangadex.org" + path + "?" + urllib.parse.urlencode(params)
    req = urllib.request.Request(url, headers={"Accept": "application/json",
        "User-Agent": "Tsuzuki-CI-public-metadata-observation"})
    try:
        with OPENER.open(req, timeout=15) as response:
            raw = response.read(MAX_BODY + 1)
            if len(raw) > MAX_BODY:
                return {"status": "BODY_LIMIT"}, None
            return {"status": "HTTP" + str(response.status), "bytes": len(raw)}, json.loads(raw)
    except urllib.error.HTTPError as exc:
        return {"status": "HTTP" + str(exc.code)}, None
    except (ValueError, OSError, RecursionError):
        return {"status": "TRANSPORT_OR_SCHEMA_ERROR"}, None

def summarize(root, hid, language):
    if not isinstance(root, dict) or root.get("result") != "ok" or not isinstance(root.get("data"), list):
        return {"shape": "INVALID_RESPONSE"}
    rows = root["data"]
    total = root.get("total")
    if type(total) is not int or total < len(rows) or len(rows) > 50:
        return {"shape": "INVALID_PAGINATION"}
    languages = collections.Counter()
    numbered = unnumbered = external = foreign = duplicate = invalid = ones = 0
    ids = set()
    for row in rows:
        if not isinstance(row, dict) or row.get("type") != "chapter":
            invalid += 1
            continue
        ref = row.get("id")
        attrs = row.get("attributes")
        links = row.get("relationships")
        if not isinstance(ref, str) or not UUID.fullmatch(ref.lower()) or not isinstance(attrs, dict) or not isinstance(links, list):
            invalid += 1
            continue
        if not any(isinstance(link, dict) and link.get("type") == "manga" and link.get("id") == hid for link in links):
            foreign += 1
            continue
        if ref.lower() in ids:
            duplicate += 1
            continue
        ids.add(ref.lower())
        lang = attrs.get("translatedLanguage")
        if isinstance(lang, str) and re.fullmatch(r"[a-z]{2,3}(?:-[a-z0-9]{2,8})*", lang):
            languages[lang] += 1
        else:
            languages["unknown"] += 1
        if language is not None and lang != language:
            foreign += 1
            continue
        chapter = attrs.get("chapter")
        if isinstance(chapter, str) and NUMBER.fullmatch(chapter):
            numbered += 1
            ones += float(chapter) == 1
        else:
            unnumbered += 1
        external += bool(attrs.get("externalUrl"))
    return dict(shape="PAGE", total=total, rows=len(rows), numbered=numbered,
                unnumbered=unnumbered, external=external, foreign=foreign,
                duplicates=duplicate, invalid=invalid, chapterOne=ones,
                sampleLanguages=dict(languages))

def observe(source):
    raw = source.read_bytes()
    assert hashlib.sha256(raw).hexdigest() == SOURCE_SHA
    doc = json.loads(raw)
    candidates = {row["hid"] for row in doc["discovery"]["candidates"]}
    selected = [row["hid"] for row in doc["inventories"] if not row["releases"]]
    assert len(selected) == 2 and set(selected) <= candidates
    report = {"sourceSha256": SOURCE_SHA, "scope": "METADATA_ONLY", "observations": []}
    for binding in sorted(selected):
        source_id, hid = binding.split(":", 1)
        if source_id == "mangadot":
            assert re.fullmatch(r"[1-9][0-9]{0,15}", hid)
            report["observations"].append(dict(hid=binding, endpoint="CHAPTER_LIST_EN", **chapter_response(hid)))
            continue
        assert source_id == "mangadex" and UUID.fullmatch(hid)
        status, root = request("/manga/" + hid, [])
        attrs = root.get("data", {}).get("attributes", {}) if isinstance(root, dict) else {}
        rating = attrs.get("contentRating")
        if rating not in ("safe", "suggestive", "erotica", "pornographic"):
            rating = "UNKNOWN"
        report["observations"].append(dict(hid=binding, endpoint="WORK_DETAIL", contentRating=rating, **status))
        params = [("manga", hid), ("includes[]", "scanlation_group"),
                  ("contentRating[]", "safe"), ("contentRating[]", "suggestive"),
                  ("order[chapter]", "asc"), ("limit", 50), ("offset", 0)]
        status, root = request("/chapter", params + [("translatedLanguage[]", "en")])
        summary = summarize(root, hid, "en") if root is not None else {}
        report["observations"].append(dict(hid=binding, endpoint="EXACT_EN_FILTER", **status, **summary))
        # Only widen the language filter for diagnosis; keep the same content
        # rating policy. First page is a sample, not a complete inventory.
        if summary.get("total") == 0 and rating in ("safe", "suggestive"):
            status, root = request("/chapter", params)
            summary = summarize(root, hid, None) if root is not None else {}
            report["observations"].append(dict(hid=binding, endpoint="LANGUAGE_SAMPLE", **status, **summary))
    return report

def selftest():
    hid = "00000000-0000-0000-0000-000000000001"
    row = dict(id="00000000-0000-0000-0000-000000000002", type="chapter",
               relationships=[dict(type="manga", id=hid)],
               attributes=dict(chapter="1", translatedLanguage="en", externalUrl="not-logged"))
    data = dict(result="ok", total=2, data=[row, row])
    result = summarize(data, hid, "en")
    assert result["numbered"] == result["external"] == result["chapterOne"] == result["duplicates"] == 1
    assert summarize(dict(result="ok", total=0, data=[]), hid, "en")["total"] == 0
    assert summarize(dict(result="ok", total=0, data=[row]), hid, "en")["shape"] == "INVALID_PAGINATION"

if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--source", type=Path)
    parser.add_argument("--selftest", action="store_true")
    args = parser.parse_args()
    selftest()
    if args.source:
        report = observe(args.source)
        output = Path("canonical-v2-wire")
        output.mkdir(exist_ok=False)
        (output / "report.json").write_text(json.dumps(report, indent=2) + "\n")
        print("CANONICAL_V2_WIRE|" + json.dumps(report, separators=(",", ":")))
    else:
        assert args.selftest
        print("CANONICAL_V2_WIRE|selftest=PASS")
