#!/usr/bin/env python3
"""Validate the reviewed publisher reference matrix against the frozen queue."""
import argparse
import hashlib
import json
from pathlib import Path
from urllib.parse import urlsplit

KINDS = {"COLOR_VARIANT", "RELATED_WORK", "DIFFERENT_FORMAT"}
ROLES = {"AUTHOR_ARTIST", "AUTHOR", "ARTIST", "ORIGINAL_AUTHOR", "MANGA_CREATOR"}

def host(url):
    parsed = urlsplit(url)
    assert parsed.scheme == "https" and parsed.hostname and not parsed.username and not parsed.password
    assert not parsed.fragment and len(url) <= 2048
    return parsed.hostname.removeprefix("www.")

def validate(queue, matrix):
    assert queue["historicalVerified"] == 99 and queue["eligible"] == 112
    assert queue["productionPromotions"] == 0 and len(queue["pending"]) == 13
    assert all(not r["canonicalPromotion"] and r["oracleStatus"] == "UNREVIEWED" for r in queue["pending"])
    cases = {r["caseId"]: r for r in queue["pending"]
             if r["nextAction"] == "INDEPENDENT_EDITION_AND_CHAPTER_REVIEW"}
    assert len(cases) == 4
    assert matrix["scope"] == "RESEARCH_PUBLISHER_REFERENCE_ONLY" and matrix["schemaVersion"] == 1
    assert matrix["queueRun"] == 46418232436 and matrix["queueArtifact"] == 15377293298
    assert len(matrix["works"]) == len(cases)
    assert {r["caseId"] for r in matrix["works"]} == set(cases)
    for row in matrix["works"]:
        assert set(row) == {"caseId","nativeTitle","englishTitle","format","volume","credits","references","alternatives"}
        assert row["nativeTitle"] and row["englishTitle"] and row["format"] == "MANGA" and row["volume"] == 1
        assert row["credits"] and all(c["name"] and c["romanized"] and c["role"] in ROLES for c in row["credits"])
        assert len(row["references"]) == 2
        assert {r["role"] for r in row["references"]} == {"ORIGINAL_PUBLISHER","LICENSED_PUBLISHER"}
        assert len({host(r["url"]) for r in row["references"]}) == 2
        assert row["alternatives"]
        for alt in row["alternatives"]:
            assert alt["title"] and alt["kind"] in KINDS
            host(alt["url"])
    return {"references": len(cases), "alternatives": sum(len(r["alternatives"]) for r in matrix["works"]),
            "hidReviews": 0, "chapterReviews": 0, "productionPromotions": 0}

if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("--queue", required=True, type=Path)
    p.add_argument("--matrix", required=True, type=Path)
    args = p.parse_args()
    q, m = args.queue.read_bytes(), args.matrix.read_bytes()
    result = validate(json.loads(q), json.loads(m))
    result.update(queueSha256=hashlib.sha256(q).hexdigest(), matrixSha256=hashlib.sha256(m).hexdigest())
    out = Path("canonical-v2-editorial-reference")
    out.mkdir(exist_ok=False)
    (out / "receipt.json").write_text(json.dumps(result, indent=2)+"\n")
    print("CANONICAL_V2_PUBLISHER_REFERENCE|" + json.dumps(result, separators=(",", ":")))
