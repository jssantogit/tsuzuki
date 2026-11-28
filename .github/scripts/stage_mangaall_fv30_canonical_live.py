#!/usr/bin/env python3
"""Stage actual historical candidates; no claim of independently reviewed editions."""
import hashlib
import json
from pathlib import Path
from run_mangaall_fv30_first_pass import locked as lock_a
from run_mangaall_fv30_parallel import locked as lock_bc
from run_mangaall_fv30_editorial_diagnostic import load as editorial_load
from mangaall_research_cohort import creator_key

ASSETS = Path("app/src/androidTest/assets")
HISTORY = Path("fv30-four-catalog-history/summary.json")
COHORTS = ("fv30a", "fv30b", "fv30c")
SCOPE = "HISTORICAL_CANDIDATE_READING_DIAGNOSTIC"


def encode(obj):
    return (json.dumps(obj, ensure_ascii=False, indent=2) + "\n").encode()


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def stage():
    raw = HISTORY.read_bytes()
    history = json.loads(raw)
    assert history["scope"] == "FV30_ABC_FOUR_CATALOG_BASELINE"
    assert history["uniqueCandidates"] == 88 and not history["duplicateGroups"]
    assert history["unassistedHistorical"] == 79 and history["assistedCandidates"] == 9
    locked = dict(fv30a=lock_a(), **lock_bc())
    editorial, _ = editorial_load()
    ASSETS.mkdir(parents=True, exist_ok=True)
    matrix = []
    counts = {}
    for cohort in COHORTS:
        rows, _ = locked[cohort]
        entries = history["cohorts"][cohort]
        assert [e["index"] for e in entries] == list(range(1, 31))
        lock = encode(dict(cohort=f"CANONICAL_DIAGNOSTIC_{cohort}", works=rows))
        plan, receipts, ids = [], [], set()
        for row, entry in zip(rows, entries):
            i = row["index"]
            candidate = entry["candidate"] or entry.get("assistedCandidate")
            if candidate is None:
                plan.append(dict(index=i, eligible=False))
                receipts.append(dict(index=i))
                continue
            assert candidate["index"] == i and candidate["status"] == "CATALOG_IDENTITY_ATTESTED"
            assert candidate["catalog"] in ("shikimori", "mangaupdates", "mal", "kitsu")
            identity = candidate["identityDigest"]
            creators = candidate["creatorDigests"]
            assert len(identity) == 64 and identity not in ids
            assert creators and all(len(c) == 64 for c in creators)
            ids.add(identity)
            context = editorial[cohort, i] if entry["candidate"] is None else None
            if context is not None:
                assert all(hashlib.sha256(" ".join(creator_key(n)).encode()).hexdigest() in creators
                           for n in context["creators"])
            plan.append(dict(index=i, eligible=True, catalog=candidate["catalog"],
                             query=context["query"] if context else row["title"],
                             creatorNames=context["creators"] if context else [],
                             minimumVolumes=context["minimumVolumes"] if context else None,
                             creatorDigests=creators, provenance="ASSISTED" if context else "UNASSISTED"))
            receipts.append(dict(index=i, catalog=candidate["catalog"], identityDigest=identity,
                                 creatorDigests=creators, runId=candidate["runId"]))
        plan_raw = encode(dict(schemaVersion=1, scope=SCOPE, corpusSha256=sha(lock),
                               historySha256=sha(raw), works=plan))
        receipt_raw = encode(dict(schemaVersion=1, corpusSha256=sha(lock),
                                  planSha256=sha(plan_raw), works=receipts))
        (ASSETS / f"mangaall-{cohort}-reading-lock.json").write_bytes(lock)
        (ASSETS / f"mangaall-{cohort}-reading-plan.json").write_bytes(plan_raw)
        (ASSETS / f"mangaall-{cohort}-reading-receipts.json").write_bytes(receipt_raw)
        counts[cohort] = len(ids)
        for shard in range(3):
            for lang in ("ja", "ko", "zh"):
                indices = [r["index"] for r in rows if (r["index"]-1)//10 == shard
                           and r["originalLanguage"] == lang and plan[r["index"]-1]["eligible"]]
                if indices:
                    matrix.append(dict(cohort=cohort, shard=shard, profile=lang))
    assert counts == {"fv30a": 29, "fv30b": 30, "fv30c": 29}
    print(json.dumps({"include": matrix}, separators=(",", ":")))
    Path("fv30-canonical-matrix.json").write_text(json.dumps({"include":matrix}))
    print("FV30_CANONICAL_STAGE|eligible=88/90|oracle=PENDING|reading=NOT_RUN")


if __name__ == "__main__":
    stage()
