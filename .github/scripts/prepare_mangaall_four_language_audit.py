#!/usr/bin/env python3
"""Prepare a deterministic, offline multilingual audit matrix, never a live verdict."""
import argparse
import json
import unicodedata
from collections import Counter
from pathlib import Path
from zipfile import ZipFile

FACETS = ("en", "pt-br", "pt", "es")
SOURCES = {
    "mangadex": set(FACETS),
    "mangadot": {"en", "pt-br"},
    "mangafire": {"en"},
}
COHORT_COUNTS = {"fv30a": 29, "fv30b": 30, "fv30c": 29, "mk30": 24}


def require(condition, code):
    if not condition:
        raise ValueError(code)


def key(title):
    return " ".join(unicodedata.normalize("NFKC", title).casefold().split())


def plan(manifest, receipt):
    require(manifest["schemaVersion"] == 1, "MANIFEST_SCHEMA")
    require(manifest["scope"] == "MANGAALL_FOUR_LANGUAGE_AUDIT_PLAN_ONLY", "SCOPE")
    require(manifest["promotion"] is False, "PROMOTION_FORBIDDEN")
    require(manifest["liveAuthorization"] == "REQUIRED_NOT_GRANTED", "LIVE_NOT_AUTHORIZED")
    require({k: set(v) for k, v in manifest["sourceFacets"].items()} == SOURCES, "FACETS")
    require(manifest["deferredSources"] == ["mangafire"], "DEFERRED_SOURCE")
    baseline = manifest["baseline"]
    require(receipt["scope"] == baseline["scope"], "BASELINE_SCOPE")
    require(receipt["inventory"] == "NOT_PROVEN" and receipt["readerUI"] == "NOT_TESTED",
            "BASELINE_SCOPE_OVERSTATED")
    require((receipt["verified"], receipt["eligible"]) == (99, 112), "BASELINE_COUNTS")
    require(set(receipt["cohorts"]) == set(COHORT_COUNTS), "RECEIPT_COHORTS")
    require(set(manifest["historicalCohorts"]) == set(COHORT_COUNTS), "LOCK_COHORTS")
    works = []
    previous = set()
    for cohort, count in COHORT_COUNTS.items():
        locked = manifest["historicalCohorts"][cohort]
        by_index = {r["index"]: r for r in locked}
        require(len(locked) == 30 and set(by_index) == set(range(1, 31)), "LOCK_INDICES")
        for item in locked:
            previous.add(key(item["title"]))
        row = receipt["cohorts"][cohort]
        passed, pending = row["passedIndices"], row["pending"]
        require(len(set(passed)) == len(passed) and len(set(pending)) == len(pending),
                "DUPLICATE_RECEIPT_INDEX")
        require(not set(passed) & set(pending), "OVERLAPPING_RECEIPT_INDEX")
        eligible = set(passed) | set(pending)
        require(eligible <= set(by_index) and len(eligible) == count, "ELIGIBLE_INDICES")
        require(row["eligible"] == count and row["passed"] == len(passed), "COHORT_COUNTS")
        for index in sorted(eligible):
            works.append({
                "workKey": f"{cohort}:{index}", "cohort": cohort,
                **by_index[index],
                "historicalReceipt": "VERIFIED" if index in passed else "PENDING",
            })
    require(Counter(w["historicalReceipt"] for w in works) ==
            {"VERIFIED": 99, "PENDING": 13}, "HISTORICAL_BASELINE")
    previous.update(map(key, manifest["otherPriorTitles"]))
    fresh = manifest["freshCandidates"]
    require(len(fresh) == 30 and {w["index"] for w in fresh} == set(range(1, 31)),
            "FRESH_COHORT_SIZE")
    require(len({key(w["title"]) for w in fresh}) == 30, "DUPLICATE_FRESH_TITLE")
    require(not previous & {key(w["title"]) for w in fresh}, "PREVIOUS_TITLE_IN_FRESH")
    require(Counter(w["format"] for w in fresh) == {"manga": 15, "manhwa": 10, "manhua": 5},
            "FRESH_STRATA")
    for item in fresh:
        require(item["catalogs"] == ["mal", "kitsu"] and
                item["identity"] == "UNVERIFIED_CANDIDATE", "FRESH_IDENTITY")
        works.append({
            "workKey": f"fresh30:{item['index']}", "cohort": "fresh30",
            **item, "historicalReceipt": None,
        })
    rows = []
    for work in works:
        for source, supported in SOURCES.items():
            for facet in FACETS:
                status = ("UNSUPPORTED" if facet not in supported else
                          "DEFERRED_SOURCE_ACCESS" if source == "mangafire" else
                          "NOT_RUN")
                rows.append({
                    "workKey": work["workKey"], "source": source, "facet": facet,
                    "status": status, "identity": None, "edition": None,
                    "inventory": None, "chapterOne": None, "requestCount": None,
                    "elapsedMillis": None, "persisted": None, "restored": None,
                    "firstPageDecoded": None, "readerUI": None,
                })
    counts = Counter(r["status"] for r in rows)
    require(counts == {"NOT_RUN": 852, "DEFERRED_SOURCE_ACCESS": 142, "UNSUPPORTED": 710},
            "MATRIX_COUNTS")
    return {
        "schemaVersion": 1, "scope": manifest["scope"], "live": "NOT_RUN",
        "promotion": False, "baseline": baseline, "hostSha": manifest["approvedOfflineHostSha"],
        "providerSha": manifest["providerCandidateSha"], "works": works,
        "counts": dict(counts), "rows": rows,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--manifest", type=Path, required=True)
    parser.add_argument("--receipt-zip", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    with ZipFile(args.receipt_zip) as archive:
        require(archive.namelist() == ["consolidated-summary.json"], "RECEIPT_ARCHIVE_SHAPE")
        receipt = json.loads(archive.read("consolidated-summary.json"))
    result = plan(json.loads(args.manifest.read_text()), receipt)
    args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n")
    print("MANGAALL_AUDIT_PLAN|historical=112|freshCandidates=30|planned=852|"
          "deferred=142|unsupported=710|live=NOT_RUN|promotion=FALSE")


if __name__ == "__main__":
    main()
