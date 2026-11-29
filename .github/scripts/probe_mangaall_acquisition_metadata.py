#!/usr/bin/env python3
"""Independent bounded public metadata probe. No chapter/image requests or acceptance."""
import hashlib
import json
import re
import time
import unicodedata
from pathlib import Path
from urllib.parse import urlencode
from urllib.request import Request, urlopen
from urllib.error import HTTPError, URLError

UA = "Tsuzuki-MangaAll/0.1 (+https://github.com/jssantogit/providers-tsuzuki)"
ASSETS = Path("probe-input")
PENDING = {8, 10}
MAX_BODY = 2 * 1024 * 1024

def exact(value):
    return " ".join(unicodedata.normalize("NFC", value).translate(
        str.maketrans({"’": "'", "‘": "'", "ʼ": "'"})).lower().split())

def separator_key(value):
    # Retrieval/diagnostic only. Never an identity comparison.
    return " ".join(re.sub(r"[:：]", " ", exact(value)).split())

def variants(names):
    ordered = list(dict.fromkeys(n.strip() for n in names if isinstance(n, str) and 0 < len(n.strip()) <= 256))
    for name in list(ordered):
        alternate = " ".join(re.sub(r"[:：]", " ", name).split())
        if alternate and alternate not in ordered:
            ordered.append(alternate)
    return ordered[:6]

def clean(value):
    if not isinstance(value, str):
        return ""
    return "".join(c for c in value if not unicodedata.category(c).startswith("C")).strip()[:256]

def get(source, query):
    # Fixed public metadata endpoints only. No redirects to unreviewed origins,
    # authentication, retry of 403/429, or access to chapter content.
    if source == "mangadex":
        origin = "https://api.mangadex.org"
        url = origin + "/manga?" + urlencode({"title": query, "limit": 25, "originalLanguage[]": "ja"})
    else:
        origin = "https://mangadot.net"
        url = origin + "/api/search?" + urlencode({"search": query, "page": 1, "limit": 56})
    try:
        request = Request(url, headers={"User-Agent": UA, "Accept": "application/json"})
        # Refuse redirects; do not follow a challenge or change origins.
        from urllib.request import build_opener, HTTPRedirectHandler
        class NoRedirect(HTTPRedirectHandler):
            def redirect_request(self, *args, **kwargs):
                return None
        with build_opener(NoRedirect()).open(request, timeout=12) as response:
            raw = response.read(MAX_BODY + 1)
        if len(raw) > MAX_BODY:
            return {"status": "RESPONSE_LIMIT"}
        data = json.loads(raw)
        if not isinstance(data, dict):
            return {"status": "INVALID_RESPONSE"}
        if source == "mangadex":
            rows = data.get("data")
        else:
            rows = data.get("manga_list", data.get("results"))
        limit = 25 if source == "mangadex" else 56
        if not isinstance(rows, list) or len(rows) > limit:
            return {"status": "INVALID_RESPONSE"}
        candidates = []
        for row in rows:
            if not isinstance(row, dict):
                continue
            if source == "mangadex":
                attrs = row.get("attributes") or {}
                if row.get("type") != "manga" or not isinstance(attrs, dict):
                    continue
                dictionaries = [attrs.get("title")] + (attrs.get("altTitles") or [])[:32]
                names = [clean(n) for d in dictionaries if isinstance(d, dict) for n in d.values()]
            else:
                names = [clean(row.get("title"))]
            names = list(dict.fromkeys(n for n in names if n))[:12]
            if names:
                candidates.append(names)
        # Names belong only to fixed public bibliographic corpus queries.
        # No IDs, URLs, user data, raw responses or page payloads are retained.
        ranked = sorted(candidates, key=lambda row: (
            not any(exact(n) == exact(query) for n in row),
            not any(separator_key(n) == separator_key(query) for n in row)))
        return {"status": "OBSERVED", "returned": len(rows), "candidates": ranked[:12]}
    except HTTPError as error:
        return {"status": "HTTP_ERROR", "http": error.code}
    except (URLError, TimeoutError, ValueError, TypeError):
        return {"status": "UNAVAILABLE_OR_INVALID"}

def main():
    lock_raw = (ASSETS / "mangaall-fv30a-reading-lock.json").read_bytes()
    plan_raw = (ASSETS / "mangaall-fv30a-reading-plan.json").read_bytes()
    lock, plan = json.loads(lock_raw), json.loads(plan_raw)
    receipts = json.loads((ASSETS / "mangaall-fv30a-reading-receipts.json").read_bytes())
    summary = json.loads(Path("consolidated-summary.json").read_text())
    assert summary["verified"] == 97 and summary["eligible"] == 112
    assert PENDING <= set(summary["cohorts"]["fv30a"]["pending"])
    assert not PENDING & set(summary["cohorts"]["fv30a"]["passedIndices"])
    assert lock["cohort"] == "CANONICAL_DIAGNOSTIC_fv30a"
    assert plan["corpusSha256"] == receipts["corpusSha256"] == hashlib.sha256(lock_raw).hexdigest()
    assert receipts["planSha256"] == hashlib.sha256(plan_raw).hexdigest()
    assert exact("Example: Part II") != exact("Example Part II")
    assert separator_key("Example: Part II") == separator_key("Example Part II")
    assert separator_key("Example: Part II") != separator_key("Example Part III")
    report = []
    for source in ("mangadex", "mangadot"):
        blocked = False
        for index in sorted(PENDING):
            row, entry = lock["works"][index-1], plan["works"][index-1]
            assert row["index"] == entry["index"] == index and entry["eligible"]
            assert row["originalLanguage"] == "ja"
            queries = variants([row["title"], entry.get("query"), entry.get("searchTitle")])
            for query in queries:
                if blocked:
                    break
                result = get(source, query)
                report.append(dict(index=index, source=source, query=query, **result))
                if result.get("http") in (403, 429):
                    blocked = True
                time.sleep(1)
    result = dict(scope="PUBLIC_METADATA_ONLY_NOT_ANDROID", reading="NOT_RUN",
                  identity="NOT_PROVEN", inventory="NOT_PROVEN", observations=report)
    Path("acquisition-metadata-report.json").write_text(json.dumps(result, ensure_ascii=False, indent=2)+"\n")
    for row in report:
        print(json.dumps(row, ensure_ascii=False))
    print("ACQUISITION_METADATA|scope=PUBLIC_ONLY|reading=NOT_RUN|identity=NOT_PROVEN")

if __name__ == "__main__":
    main()
