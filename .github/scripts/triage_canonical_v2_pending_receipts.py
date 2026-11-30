#!/usr/bin/env python3
"""Read original historical failure receipts, never run sources or promote cases."""
import hashlib
import json
from pathlib import Path

TARGETS = {
    "fv30a-10", "fv30a-28", "fv30c-14", "fv30c-26", "fv30c-29",
    "mk30-25", "mk30-26", "mk30-28",
}
FIELDS = ("catalogVerdicts", "reconciliation", "diagnostics", "ranges",
          "lookupFailures", "chapterFailures", "catalogSearchFailures",
          "evidenceRanges", "evidenceShapes", "acquisition", "optionRejections", "hidInventory")

def read(path):
    raw = path.read_bytes()
    assert 0 < len(raw) < 8_000_000
    return json.loads(raw), hashlib.sha256(raw).hexdigest()

def main():
    queue, _ = read(Path("queue/queue.json"))
    pending = {row["caseId"]: row for row in queue["pending"]}
    assert queue["historicalVerified"] == 99 and queue["eligible"] == 112
    assert {key for key,row in pending.items() if row["nextAction"] == "REVIEW_PRIOR_FAILURE_RECEIPTS"} == TARGETS
    found = {}
    for folder in sorted(Path("receipts").iterdir()):
        files = list(folder.rglob("verdict.json"))
        assert len(files) == 1, folder
        doc, digest = read(files[0])
        assert doc["schemaVersion"] == 1
        assert doc["scope"] == "FV30_HISTORICAL_CANONICAL_SQLITE_RESTART_FIRST_PAGE"
        for key in sorted(TARGETS):
            cohort, index = key.split("-")
            index = int(index)
            if doc["cohort"] != cohort or doc["shard"] != (index-1)//10:
                continue
            collect, restore = doc["collect"], doc["restore"]
            def rows(stage, field):
                return [r for r in stage.get(field, []) if r.get("index") == index]
            observations = dict(collect=rows(collect,"works"), restore=rows(restore,"works"),
                                reader=rows(restore.get("reader",{}),"works"))
            if not any(observations.values()):
                continue
            assert key not in found
            details = {field:rows(collect,field) for field in FIELDS}
            details["readerFailures"] = rows(restore,"readerFailures")
            found[key] = dict(caseId=key, title=pending[key]["title"],
                              artifact=int(folder.name), receiptSha256=digest,
                              originalLanguage=doc["originalLanguage"],
                              restartObserved=doc["restartObserved"],
                              phaseValidity={name:dict(processOk=stage.get("processOk"), invalid=stage.get("invalid"))
                                             for name,stage in (("collect",collect),("restore",restore),("reader",restore.get("reader",{})))},
                              stages=observations, details=details,
                              oracleStatus="UNREVIEWED", canonicalPromotion=False)
    assert set(found) == TARGETS, sorted(TARGETS-set(found))
    out = Path("pending-triage")
    out.mkdir(exist_ok=False)
    (out/"report.json").write_text(json.dumps(list(found.values()),ensure_ascii=False,indent=2)+"\n")
    for row in found.values():
        print("PENDING_RECEIPT|" + json.dumps(dict(caseId=row["caseId"], title=row["title"],
            restart=row["restartObserved"], stages={k:[r.get("status") for r in v] for k,v in row["stages"].items()},
            details={k:v[:12] for k,v in row["details"].items() if k in ("catalogVerdicts","reconciliation","lookupFailures","chapterFailures","readerFailures","optionRejections","hidInventory")}),
            ensure_ascii=False,separators=(",",":")))
    print("PENDING_TRIAGE|cases=8|live=NOT_RUN|promotions=0|baseline=99/112")

if __name__ == "__main__":
    main()
