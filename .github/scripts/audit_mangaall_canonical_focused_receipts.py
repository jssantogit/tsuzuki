#!/usr/bin/env python3
"""Offline review of actual focused receipts, not another provider live."""
import json
import re
from collections import Counter
from pathlib import Path
from stage_mangaall_canonical_focused import EXPECTED, BASE
from run_mangaall_fv30_reading import SCOPE, read_plan, slices

ROOT = Path("canonical-receipt-review")
TOKEN = re.compile(r"^[A-Z_0-9]{1,64}$")
FIELDS = ("acquisition","evidenceRanges","evidenceShapes","optionRejections","hidInventory")

def main():
    seen = set()
    totals = Counter()
    reports = []
    for cohort, pending in EXPECTED.items():
        rows, digest, plan_digest, owners = read_plan(cohort)
        assert set(owners) == pending
        for (shard, lang), indices in slices(rows, owners).items():
            path = ROOT / f"fv30-canonical-live-{cohort}-{shard}-{lang}" / "verdict.json"
            doc = json.loads(path.read_text())
            assert doc["schemaVersion"] == 1 and doc["scope"] == SCOPE
            assert (doc["cohort"],doc["shard"],doc["originalLanguage"]) == (cohort,shard,lang)
            assert doc["corpusSha256"] == digest and doc["planSha256"] == plan_digest
            c, r = doc["collect"], doc["restore"]
            for stage in (c,r,r["reader"]):
                assert stage["processOk"] is True and stage["invalid"] == 0
                assert [(a["index"],a["catalog"]) for a in stage["works"]] == [(i,owners[i]) for i in sorted(indices)]
            for i in indices:
                key = cohort,i
                assert key not in seen
                seen.add(key)
                collect, restore, reader = (next(a["status"] for a in stage["works"] if a["index"]==i) for stage in (c,r,r["reader"]))
                assert all(TOKEN.fullmatch(v) for v in (collect,restore,reader))
                report = dict(cohort=cohort,index=i,collect=collect,restore=restore,reader=reader)
                totals[collect if collect!="COLLECTED" else reader]+=1
                print(f"CANONICAL_REVIEW|cohort={cohort}|index={i}|collect={collect}|restore={restore}|reader={reader}")
                for source in ("mangadex","mangadot"):
                    events=Counter()
                    for event in c.get("acquisition",[]):
                        if event["index"]==i and event["source"].lower()==source:
                            if TOKEN.fullmatch(event["reason"]):
                                events[event["reason"]]+=event["count"]
                    ranges=[e for e in c.get("evidenceRanges",[]) if e["index"]==i and e["source"]==source]
                    shapes=[e for e in c.get("evidenceShapes",[]) if e["index"]==i and e["source"]==source]
                    rejections=[e for e in c.get("optionRejections",[]) if e["index"]==i and e["source"]==source]
                    hids=[e for e in c.get("hidInventory",[]) if e["index"]==i and e["source"]==source]
                    if events:
                        print(f"CANONICAL_REVIEW_CAUSES|cohort={cohort}|index={i}|source={source}|"+",".join(f"{k}:{v}" for k,v in sorted(events.items())))
                    for label, records in (("RANGE",ranges),("SHAPE",shapes),("REJECTION",rejections),("HID",hids)):
                        for row in records:
                            print(f"CANONICAL_REVIEW_{label}|cohort={cohort}|"+ "|".join(f"{k}={v}" for k,v in row.items() if k!="hid"))
                    report[source]=dict(events=dict(events),ranges=ranges,shapes=shapes,rejections=rejections,hids=hids)
                report["readerFailures"]=[e for e in r.get("readerFailures",[]) if e["index"]==i]
                for row in report["readerFailures"]:
                    print(f"CANONICAL_REVIEW_READER|cohort={cohort}|"+ "|".join(f"{k}={v}" for k,v in row.items()))
                reports.append(report)
    assert seen=={(c,i) for c,indices in EXPECTED.items() for i in indices}
    print("CANONICAL_REVIEW_TOTAL|"+ "|".join(f"{k}={v}" for k,v in sorted(totals.items())))
    (ROOT/"review.json").write_text(json.dumps(dict(scope="OFFLINE_FOCUSED_RECEIPT_REVIEW",works=reports,totals=totals),indent=2)+"\n")

if __name__=="__main__":
    main()
