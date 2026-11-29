#!/usr/bin/env python3
"""Use actual previous canonical verdicts to stage only the unresolved works."""
import json
from pathlib import Path
from stage_mangaall_fv30_canonical_live import ASSETS, encode, sha

EXPECTED = {"fv30a": {8,10,28,30}, "fv30b": {7,17,20,23},
            "fv30c": {1,2,7,14,15,26,29}, "mk30": {25,26,27,28,30}}
BASE = {"fv30a": (25,29), "fv30b": (26,30), "fv30c": (22,29), "mk30": (19,24)}
# Independently reviewed exact source credit variants, without changing the frozen corpus.
SELECTED = {"fv30a": {28}, "fv30b": set(), "fv30c": {26}, "mk30": {25,26,28}}
REFERENCES = {
    ("fv30c", 26): dict(role="AUTHOR", creditedName="HAN Kyoung-chal",
        nativeTitle="스피릿 핑거스",
        creditUrl="https://www.webtoons.com/en/drama/spirit-fingers/list?title_no=1577",
        aliases={"한경찰": "https://www.kmas.or.kr/archive/comics/2017003345",
                 "한 경찰": "https://www.kmas.or.kr/archive/comics/2017003345",
                 "Gyeong-Chal Han": "https://anilist.org/manhwa/3955-spirit-fingers"}),
    ("mk30", 26): dict(role="AUTHOR", creditedName="Lina Im",
        nativeTitle="화이트 블러드",
        creditUrl="https://k-book.or.kr/home/eng/M015788298/library/authors/view.do?idx=cb00d1a0008a85e71a41b8741facbffee84c7de37f3e392810322d883ed0cec6",
        aliases={"Lina Lim": "https://yenpress.com/series/unholy-blood",
                 "Li-Na Lim": "https://anilist.org/manhwa/5654-white-blood"}),
    ("fv30a", 28): dict(role="AUTHOR", creditedName="Sangyoung Seong",
        nativeTitle="더 게이머",
        creditUrl="https://www.webtoons.com/en/action/the-gamer/list?title_no=88",
        aliases={"San-Young Sang": "https://anilist.co/manga/85155"}),
    ("mk30", 25): dict(role="AUTHOR", creditedName="Seok Woo Jung",
        nativeTitle="오렌지 마말레이드",
        creditUrl="https://www.culture.go.kr/portal/cltKnw/cltEdu/view.do?menuNo=200144&rcrtSn=257123",
        aliases={"Seok-U Jeong": "https://anilist.co/manga/84897/orange-marmalade"}),
    ("mk30", 28): dict(role="AUTHOR", creditedName="Yunji Lee",
        nativeTitle="우리사이느은",
        creditUrl="https://www.lezhinus.com/en/comic/something_about_us",
        aliases={"Yeon-Ji Lee": "https://anilist.org/manhwa/2558-urisaineuneun",
                 "Lee Yeon-ji": "https://fr.shopping.rakuten.com/offer/buy/9950558149/something-about-us-t02-format-broche.html"}),
}

def stage():
    fv = json.loads(Path("canonical-history/fv/summary.json").read_text())
    mk = json.loads(Path("canonical-history/mk/summary.json").read_text())
    assert fv["scope"] == mk["scope"] == "FV30_HISTORICAL_CANONICAL_SQLITE_RESTART_FIRST_PAGE"
    assert fv["verified"] == 73 and fv["eligible"] == 88
    assert mk["verified"] == 19 and mk["eligible"] == 24
    previous = dict(fv["cohorts"], **mk["cohorts"])
    consolidated = json.loads(Path("consolidated-history/consolidated-summary.json").read_text())
    assert consolidated["verified"] == 99 and consolidated["eligible"] == 112
    assert consolidated["sourceRuns"] == [46145136795,46145185625,46197976676,46198106684,46205012118,46215018225,46271064424,46280720480]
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
                row["reviewedNativeWorkCreditReferences"] = [REFERENCES[cohort,row["index"]]]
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
    assert sum(map(len,SELECTED.values())) == 5
    assert matrix == [dict(cohort="fv30a", shard=2, profile="ko"),
                      dict(cohort="fv30c", shard=2, profile="ko"),
                      dict(cohort="mk30", shard=2, profile="ko")]
    Path("fv30-canonical-matrix.json").write_text(json.dumps({"include":matrix}))
    print("CANONICAL_FOCUSED|eligible=5|prior_passed=99|approved_reexecuted=0|inventory=DIAGNOSTIC")

if __name__ == "__main__":
    stage()
