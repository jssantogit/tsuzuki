#!/usr/bin/env python3
"""One pending work: compare source-declared chapter metadata counts only."""
import hashlib
import json
import re
import time
from pathlib import Path
from urllib.parse import urlencode
from urllib.request import Request, build_opener, HTTPRedirectHandler
from urllib.error import HTTPError, URLError

from probe_mangaall_acquisition_metadata import exact, UA, ASSETS, MAX_BODY

INDEX = 10
# Exact public spelling observed in #46270807704. This identifies a source
# candidate for diagnosis, not an independently verified editorial edition.
SOURCE_ALIAS = "やはり俺の青春ラブコメはまちがっている。@comic"
ID = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

class Blocked(Exception):
    pass

class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None

def get(path, params):
    assert path in ("/manga", "/chapter") or (
        path.startswith("/manga/") and ID.fullmatch(path.removeprefix("/manga/")))
    url = "https://api.mangadex.org" + path + "?" + urlencode(params)
    try:
        with build_opener(NoRedirect()).open(
            Request(url, headers={"User-Agent": UA, "Accept": "application/json"}), timeout=12
        ) as response:
            raw = response.read(MAX_BODY + 1)
        if len(raw) > MAX_BODY:
            return {"status": "RESPONSE_LIMIT"}, None
        payload = json.loads(raw)
        if not isinstance(payload, dict) or payload.get("result") != "ok":
            return {"status": "INVALID_RESPONSE"}, None
        return {"status": "OBSERVED"}, payload
    except HTTPError as error:
        if error.code in (403, 429):
            raise Blocked(str(error.code)) from None
        return {"status": "HTTP_ERROR", "http": error.code}, None
    except (URLError, TimeoutError, ValueError, TypeError):
        return {"status": "UNAVAILABLE_OR_INVALID"}, None
    finally:
        time.sleep(1)

def exact_alias(record):
    if not isinstance(record, dict) or record.get("type") != "manga":
        return False
    attrs = record.get("attributes")
    if not isinstance(attrs, dict) or attrs.get("originalLanguage") != "ja":
        return False
    aliases = attrs.get("altTitles")
    fields = [attrs.get("title")] + (aliases if isinstance(aliases, list) else [])
    return any(exact(v) == exact(SOURCE_ALIAS) for d in fields if isinstance(d, dict)
               for v in d.values() if isinstance(v, str))

def count(id_, language):
    params = [("manga", id_), ("limit", 1), ("offset", 0),
              ("contentRating[]", "safe"), ("contentRating[]", "suggestive")]
    if language is not None:
        params.append(("translatedLanguage[]", language))
    status, data = get("/chapter", params)
    if data is None:
        return status
    total, rows = data.get("total"), data.get("data")
    if (type(total) is not int or not 0 <= total <= 1000000 or
            not isinstance(rows, list) or len(rows) != min(total, 1) or
            data.get("offset", 0) != 0):
        return {"status": "INVALID_RESPONSE"}
    # Validate membership/facet of the sampled metadata row. No delivery,
    # URLs, chapter IDs, images or chapter text are retained.
    for row in rows:
        if not isinstance(row, dict):
            return {"status": "INVALID_RESPONSE"}
        attrs, refs = row.get("attributes"), row.get("relationships")
        if (row.get("type") != "chapter" or not isinstance(attrs, dict) or
                not isinstance(refs, list) or not any(
                    isinstance(ref, dict) and ref.get("type") == "manga" and
                    ref.get("id") == id_ for ref in refs) or
                (language is not None and attrs.get("translatedLanguage") != language)):
            return {"status": "INVALID_RESPONSE"}
    raw_number = rows[0]["attributes"].get("chapter") if rows else None
    numeric_label = raw_number if isinstance(raw_number, str) and re.fullmatch(
        r"[0-9]{1,6}(?:\.[0-9]{1,3})?", raw_number) else None
    return {"status": "OBSERVED", "reportedReleases": total,
            "sampleExternal": bool(rows and rows[0]["attributes"].get("externalUrl") is not None),
            "sampleNumericLabel": numeric_label,
            "sampleNumericOne": numeric_label is not None and float(numeric_label) == 1}

def main():
    lock_raw = (ASSETS / "mangaall-fv30a-reading-lock.json").read_bytes()
    plan_raw = (ASSETS / "mangaall-fv30a-reading-plan.json").read_bytes()
    lock, plan = json.loads(lock_raw), json.loads(plan_raw)
    receipts = json.loads((ASSETS / "mangaall-fv30a-reading-receipts.json").read_bytes())
    summary = json.loads(Path("consolidated-summary.json").read_text())
    assert summary["verified"] == 98 and summary["eligible"] == 112
    assert INDEX in summary["cohorts"]["fv30a"]["pending"]
    assert INDEX not in summary["cohorts"]["fv30a"]["passedIndices"]
    assert lock["cohort"] == "CANONICAL_DIAGNOSTIC_fv30a"
    assert plan["corpusSha256"] == receipts["corpusSha256"] == hashlib.sha256(lock_raw).hexdigest()
    assert receipts["planSha256"] == hashlib.sha256(plan_raw).hexdigest()
    row, entry = lock["works"][INDEX-1], plan["works"][INDEX-1]
    assert row["index"] == entry["index"] == INDEX and entry["eligible"]
    assert row["originalLanguage"] == "ja" and "@comic" in row["title"]
    report = dict(scope="PUBLIC_RELEASE_METADATA_ONLY", index=INDEX, reading="NOT_RUN",
                  identity="NOT_PROVEN", inventory="NOT_PROVEN", counts={})
    try:
        ids = set()
        searches = []
        for query in dict.fromkeys((row["title"], SOURCE_ALIAS)):
            status, data = get("/manga", [("title", query), ("limit", 25), ("offset", 0),
                                        ("originalLanguage[]", "ja")])
            matches = []
            if data is not None:
                rows = data.get("data")
                if isinstance(rows, list) and len(rows) <= 25:
                    matches = [r["id"] for r in rows if exact_alias(r) and
                               isinstance(r.get("id"), str) and ID.fullmatch(r["id"])]
                    ids.update(matches)
                else:
                    status = {"status": "INVALID_RESPONSE"}
            searches.append(dict(status, exactSourceAliasMatches=len(set(matches))))
        report["searches"] = searches
        report["distinctMatchingSourceRecords"] = len(ids)
        if len(ids) == 1:
            id_ = next(iter(ids))
            status, detail = get("/manga/" + id_, [])
            record = detail.get("data") if detail else None
            if exact_alias(record) and record.get("id") == id_:
                report["detail"] = "SAME_SOURCE_RECORD"
                for lang in ("pt", "es"):
                    report["counts"][lang or "allLanguages"] = count(id_, lang)
            else:
                report["detail"] = status["status"] if detail is None else "SOURCE_RECORD_MISMATCH"
    except Blocked as error:
        report["stopped"] = "HTTP_" + str(error)
    Path("yahari-coverage-report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2)+"\n")
    print("YAHARI_COVERAGE_METADATA|" + json.dumps(report, ensure_ascii=False))
    print("YAHARI_COVERAGE|identity=NOT_PROVEN|reading=NOT_RUN|inventory=NOT_PROVEN")

if __name__ == "__main__":
    main()
