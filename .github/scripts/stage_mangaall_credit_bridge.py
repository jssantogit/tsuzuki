#!/usr/bin/env python3
"""Restrict public-credit discovery to 15 unresolved acquisition cases."""
import json
from pathlib import Path
from stage_mangaall_fv30_canonical_live import ASSETS, encode, sha

FOCUS = {"fv30a": {8,10,28}, "fv30b": {7,20,23}, "fv30c": {14,15,26,29}, "mk30": {25,26,27,28,30}}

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
            for lang in ("ja","ko","zh"):
                if any(r["index"] in focus and (r["index"]-1)//10==shard and r["originalLanguage"]==lang for r in lock["works"]):
                    matrix.append(dict(cohort=cohort,shard=shard,profile=lang))
    assert sum(map(len,FOCUS.values()))==15
    Path("fv30-canonical-matrix.json").write_text(json.dumps({"include":matrix}))
    print("CREDIT_BRIDGE_STAGE|works=15|reading=NOT_RUN|historical_passed=92")

if __name__=="__main__":
    main()
