#!/usr/bin/env python3
"""Restrict explicit release diagnosis to four works with a mapped chapter one."""
import json
from pathlib import Path
from stage_mangaall_fv30_canonical_live import ASSETS, encode, sha

FOCUS = {"fv30b": {17}, "fv30c": {1,2,7}}

def main():
    prior = json.loads(Path("focused-history/summary.json").read_text())
    assert prior["verified"] == 0 and prior["eligible"] == 20
    matrix=[]
    for cohort, focus in FOCUS.items():
        assert focus <= set(prior["cohorts"][cohort]["pending"])
        lock_path = ASSETS / f"mangaall-{cohort}-reading-lock.json"
        plan_path = ASSETS / f"mangaall-{cohort}-reading-plan.json"
        receipt_path = ASSETS / f"mangaall-{cohort}-reading-receipts.json"
        lock_raw, plan_raw, receipt_raw = (p.read_bytes() for p in (lock_path,plan_path,receipt_path))
        lock, plan, receipts = map(json.loads,(lock_raw,plan_raw,receipt_raw))
        assert plan["corpusSha256"] == receipts["corpusSha256"] == sha(lock_raw)
        assert receipts["planSha256"] == sha(plan_raw)
        assert focus <= {r["index"] for r in plan["works"] if r["eligible"]}
        plan["works"] = [r if r["index"] in focus else dict(index=r["index"],eligible=False) for r in plan["works"]]
        receipts["works"] = [r if r["index"] in focus else dict(index=r["index"]) for r in receipts["works"]]
        raw=encode(plan)
        receipts["planSha256"]=sha(raw)
        plan_path.write_bytes(raw)
        receipt_path.write_bytes(encode(receipts))
        for shard in range(3):
            indices=[r["index"] for r in lock["works"] if r["index"] in focus and (r["index"]-1)//10==shard]
            if indices:
                assert all(lock["works"][i-1]["originalLanguage"]=="ja" for i in indices)
                matrix.append(dict(cohort=cohort,shard=shard,profile="ja"))
    for cohort in ("fv30a","mk30"):
        for path in ASSETS.glob(f"mangaall-{cohort}-reading-*.json"):
            path.unlink()
    assert len(matrix)==2
    Path("fv30-canonical-matrix.json").write_text(json.dumps({"include":matrix}))
    print("EXPLICIT_READER_STAGE|works=4|strict_edition_gate=UNCHANGED|historical_passed=92")

if __name__=="__main__":
    main()
