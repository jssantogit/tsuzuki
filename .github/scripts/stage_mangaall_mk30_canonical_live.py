#!/usr/bin/env python3
"""Stage independently attested MAL candidates without rerunning catalog first pass."""
import hashlib
import json
from pathlib import Path
from run_mangaall_malkitsu30 import locked, CATALOGS, SCOPE
from stage_mangaall_fv30_canonical_live import ASSETS, encode, sha

def stage():
    rows, digest = locked()
    raw = Path("mk30-first-pass/summary.json").read_bytes()
    doc = json.loads(raw)
    assert doc["schemaVersion"] == 1 and doc["scope"] == SCOPE
    assert doc["corpusSha256"] == digest and set(doc["catalogs"]) == set(CATALOGS)
    mal = doc["catalogs"]["mal"]
    assert mal["complete"] and mal["unique"] == mal["attested"] == 24
    assert [(r["index"], r["catalog"]) for r in mal["works"]] == [(i,"mal") for i in range(1,31)]
    assert doc["catalogs"]["kitsu"]["attested"] == 0
    plan, receipts, ids = [], [], set()
    for row, receipt in zip(rows, mal["works"]):
        i = row["index"]
        if receipt["status"] != "CATALOG_IDENTITY_ATTESTED":
            plan.append(dict(index=i, eligible=False))
            receipts.append(dict(index=i))
            continue
        identity, credits = receipt["identityDigest"], receipt["creatorDigests"]
        assert len(identity) == 64 and identity not in ids
        assert credits and all(len(v) == 64 for v in credits)
        ids.add(identity)
        plan.append(dict(index=i, eligible=True, catalog="mal", query=row["title"],
                         creatorNames=[], minimumVolumes=None, creatorDigests=credits,
                         provenance="UNASSISTED"))
        receipts.append(dict(index=i, catalog="mal", identityDigest=identity,
                             creatorDigests=credits, runId=46142103149))
    assert len(ids) == 24
    lock = encode(dict(cohort="CANONICAL_DIAGNOSTIC_mk30", works=rows))
    plan_raw = encode(dict(schemaVersion=1, scope="HISTORICAL_CANDIDATE_READING_DIAGNOSTIC",
                           corpusSha256=sha(lock), historySha256=sha(raw), works=plan))
    receipt_raw = encode(dict(schemaVersion=1, corpusSha256=sha(lock),
                              planSha256=sha(plan_raw), works=receipts))
    ASSETS.mkdir(parents=True, exist_ok=True)
    for name, data in (("lock",lock),("plan",plan_raw),("receipts",receipt_raw)):
        (ASSETS / f"mangaall-mk30-reading-{name}.json").write_bytes(data)
    matrix = []
    for shard in range(3):
        for lang in ("ja", "ko", "zh"):
            if any((r["index"]-1)//10 == shard and r["originalLanguage"] == lang
                   and plan[r["index"]-1]["eligible"] for r in rows):
                matrix.append(dict(cohort="mk30", shard=shard, profile=lang))
    Path("fv30-canonical-matrix.json").write_text(json.dumps({"include": matrix}))
    print("MK30_CANONICAL_STAGE|eligible=24/30|owner=MAL|oracle=PENDING|reading=NOT_RUN")

if __name__ == "__main__":
    stage()
