#!/usr/bin/env python3
"""Use actual previous canonical verdicts to stage only the unresolved works."""
import json
from pathlib import Path
from stage_mangaall_fv30_canonical_live import ASSETS, encode, sha

EXPECTED = {"fv30a": {8,10,28,30}, "fv30b": {7,17,20,23},
            "fv30c": {1,2,7,14,15,26,29}, "mk30": {25,26,27,28,30}}
BASE = {"fv30a": (25,29), "fv30b": (26,30), "fv30c": (22,29), "mk30": (19,24)}
# Two Japanese credit discrepancies; only fresh role/person evidence may attach.
SELECTED = {"fv30a": set(), "fv30b": {7}, "fv30c": {14}, "mk30": set()}
REFERENCES = {
    ("fv30b", 7): dict(role="AUTHOR", creditedName="Yuji Iwahara",
        nativeCreator="岩原裕二",
        creditUrl="https://magazine.jp.square-enix.com/top/comics/detail/9784757527065/",
        aliases={"Iwahara Yuuji": "https://www.cdjapan.co.jp/product/NEOBK-923248"}),
    ("fv30c", 14): dict(role="AUTHOR", creditedName="Oh! Great",
        nativeCreator="大暮維人",
        creditUrl="https://www.kodansha.co.jp/comic/products/0000011641",
        aliases={"Ito Oogure": "https://pt.wikipedia.org/wiki/Oh%21_Great",
                 "Ito Ogure": "https://www.cdjapan.co.jp/product/NEOBK-36587"}),
}

def stage():
    fv = json.loads(Path("canonical-history/fv/summary.json").read_text())
    mk = json.loads(Path("canonical-history/mk/summary.json").read_text())
    assert fv["scope"] == mk["scope"] == "FV30_HISTORICAL_CANONICAL_SQLITE_RESTART_FIRST_PAGE"
    assert fv["verified"] == 73 and fv["eligible"] == 88
    assert mk["verified"] == 19 and mk["eligible"] == 24
    previous = dict(fv["cohorts"], **mk["cohorts"])
    consolidated = json.loads(Path("consolidated-history/consolidated-summary.json").read_text())
    assert consolidated["verified"] == 98 and consolidated["eligible"] == 112
    assert consolidated["sourceRuns"] == [46145136795,46145185625,46197976676,46198106684,46205012118,46215018225,46271064424]
    assert set(previous) == set(EXPECTED)
    matrix = []
    for cohort, pending in EXPECTED.items():
        result = previous[cohort]
        assert (result["passed"],result["eligible"]) == BASE[cohort]
        assert result["observed"] == result["eligible"] and set(result["pending"]) == pending
        lock_path = ASSETS / f"mangaall-{cohort}-reading-lock.json"
        plan_path = ASSETS / f"mangaall-{cohort}-reading-plan.json"
        receipt_path = ASSETS / f"mangaall-{cohort}-reading-receipts.json"
        lock_raw, plan_raw, receipt_raw = (p.read_bytes() for p in (lock_path,plan_path,receipt_path))
        lock, plan, receipts = map(json.loads,(lock_raw,plan_raw,receipt_raw))
        assert plan["corpusSha256"] == receipts["corpusSha256"] == sha(lock_raw)
        assert receipts["planSha256"] == sha(plan_raw)
        eligible = {r["index"] for r in plan["works"] if r["eligible"]}
        assert eligible == pending | set(result["passedIndices"])
        assert not pending.intersection(result["passedIndices"])
        selected = SELECTED[cohort]
        assert selected <= pending and selected <= set(consolidated["cohorts"][cohort]["pending"])
        assert not selected.intersection(consolidated["cohorts"][cohort]["passedIndices"])
        for row, receipt in zip(plan["works"],receipts["works"]):
            assert row["index"] == receipt["index"]
            if row["index"] not in selected:
                row.update(eligible=False)
            else:
                row["nativeCreditReferences"] = [REFERENCES[cohort,row["index"]]]
        plan["works"] = [r if r["eligible"] else dict(index=r["index"],eligible=False) for r in plan["works"]]
        receipts["works"] = [r if r["index"] in selected else dict(index=r["index"]) for r in receipts["works"]]
        plan["priorCanonicalSummarySha256"] = sha(Path("canonical-history/mk/summary.json" if cohort=="mk30" else "canonical-history/fv/summary.json").read_bytes())
        raw = encode(plan)
        receipts["planSha256"] = sha(raw)
        plan_path.write_bytes(raw)
        receipt_path.write_bytes(encode(receipts))
        for shard in range(3):
            for lang in ("ja","ko","zh"):
                if any(r["index"] in selected and (r["index"]-1)//10==shard and r["originalLanguage"]==lang for r in lock["works"]):
                    matrix.append(dict(cohort=cohort,shard=shard,profile=lang))
    assert sum(map(len,EXPECTED.values())) == 20
    assert sum(map(len,SELECTED.values())) == 2
    assert matrix == [dict(cohort="fv30b", shard=0, profile="ja"),
                      dict(cohort="fv30c", shard=1, profile="ja")]
    Path("fv30-canonical-matrix.json").write_text(json.dumps({"include":matrix}))
    print("CANONICAL_FOCUSED|eligible=2|prior_passed=98|approved_reexecuted=0|inventory=DIAGNOSTIC")

if __name__ == "__main__":
    stage()
