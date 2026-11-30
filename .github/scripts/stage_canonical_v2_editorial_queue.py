#!/usr/bin/env python3
"""Stage prior explicit-reader observations; never promote them to approvals."""
import argparse
import hashlib
import json
import re
from pathlib import Path
from stage_canonical_v2_replay import stage

def read(path):
    raw = path.read_bytes()
    assert 0 < len(raw) <= 4_000_000
    return json.loads(raw), hashlib.sha256(raw).hexdigest()

def observe(path, cohort, indices, artifact):
    doc, digest = read(path)
    assert doc["cohort"] == cohort and doc["schemaVersion"] == 1
    assert doc["originalLanguage"] == "ja" and doc["restartObserved"] is True
    collect, restore = doc["collect"], doc["restore"]
    choices, inventories, reads = collect["explicitChoices"], collect["hidInventory"], restore["explicitReads"]
    assert {row["index"] for row in choices} == indices
    assert all(row["index"] in indices for row in inventories + reads)
    assert len({(r["index"],r["hid"]) for r in inventories}) == len(inventories)
    assert len({(r["index"],r["ordinal"]) for r in reads}) == len(reads)
    for row in inventories + reads:
        assert re.fullmatch(r"[0-9a-f]{64}", row["hid"])
        assert row["source"] in ("mangadex","mangadot")
    result = {}
    for i in sorted(indices):
        choice = next(row for row in choices if row["index"] == i)
        rows = [row for row in inventories if row["index"] == i]
        options = [row for row in reads if row["index"] == i]
        assert len(options) == choice["options"]
        result[f"{cohort}-{i:02d}"] = dict(
            provenance=dict(run=46164646793, artifact=artifact, receiptSha256=digest),
            declaredHids=choice["hids"], rivals=choice["rivals"],
            inventories=[dict(source=r["source"], hidDigest=r["hid"], outcome=r["outcome"],
                              pages=r["pages"], observations=r["observations"], mapped=r["mapped"]) for r in rows],
            explicitOptions=[dict(source=r["source"], hidDigest=r["hid"], ordinal=r["ordinal"],
                                  outcome=r["outcome"]) for r in options],
            decoded=sum(r["outcome"] == "FIRST_PAGE_DECODED" for r in options),
            nextAction="INDEPENDENT_EDITION_AND_CHAPTER_REVIEW",
        )
    return result

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--baseline", type=Path, required=True)
    parser.add_argument("--b", type=Path, required=True)
    parser.add_argument("--c", type=Path, required=True)
    args = parser.parse_args()
    manifest = stage(args.baseline, Path(__file__).resolve().parents[2])
    reviews = observe(args.b,"fv30b",{17},15271935229)
    reviews.update(observe(args.c,"fv30c",{1,2,7},15270899455))
    pending = [c for c in manifest["cases"] if c["captureEligible"]]
    assert len(pending) == 13 and set(reviews) <= {c["caseId"] for c in pending}
    assert sum(row["decoded"] for row in reviews.values()) == 15
    queue = []
    for case in pending:
        key = case["caseId"]
        item = dict(caseId=key,title=case["title"],format=case["format"],historical="PENDING",
                    oracleStatus="UNREVIEWED",canonicalPromotion=False)
        if key in reviews:
            item.update(reviews[key])
        elif key == "mk30-27":
            item["nextAction"] = "ALTERNATE_SOURCE_OR_NEW_EVIDENCE"
        else:
            item["nextAction"] = "REVIEW_PRIOR_FAILURE_RECEIPTS"
        queue.append(item)
    queue.sort(key=lambda row: (row["caseId"] not in reviews, row["caseId"]))
    output = Path("canonical-v2-editorial-queue")
    output.mkdir(exist_ok=False)
    (output / "queue.json").write_text(json.dumps(dict(historicalVerified=99,eligible=112,
        pending=queue,productionPromotions=0),ensure_ascii=False,indent=2)+"\n")
    print("CANONICAL_V2_EDITORIAL_QUEUE|" + json.dumps([dict(caseId=r["caseId"],title=r["title"],
        nextAction=r["nextAction"],decoded=r.get("decoded")) for r in queue],ensure_ascii=False,separators=(",",":")))

if __name__ == "__main__":
    main()
