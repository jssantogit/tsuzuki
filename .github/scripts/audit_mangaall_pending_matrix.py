#!/usr/bin/env python3
"""Reconcile the frozen 13 pending cases; no source traffic or approval."""
import hashlib
import json
import re
from pathlib import Path

CASES = {
    "fv30b-17": "31de70b311f6c97c44f2642ca08591462a81de3722defd432e4b92a00743d5c2",
    "fv30c-01": "3e0e7bc23158a61b17af064626d9d694e9068c7b8f46541d44bb0927e4af0102",
    "fv30c-02": "38d0be98575b4d650ee74f8deb4df39abf27a488b74d27af0efc4de9686b672e",
    "fv30c-07": "9f6beae241a30d6971b271500d9915e440453373e46256d0e0500f6a36cda7fd",
}
QUEUE_SHA = "58663ee27472e4127c5bfbeb615d284a68baa7e2f71692f97f2f1c2d7b2c990b"
MATRIX_SHA = "7948ba33eadb3f7ba16f0d323b46e7b894091ffd0516e58b4cf8f6c4ad38ac96"


def one(root, name):
    found = list(Path(root).rglob(name))
    assert len(found) == 1, (root, name)
    data = found[0].read_bytes()
    assert 0 < len(data) <= 4_000_000
    return data


def sha(data):
    return hashlib.sha256(data).hexdigest()


def producer_digest(hid):
    return sha(("provider-binding:" + sha(("app.tsuzuki.mangaall\0en\0" + hid).encode())).encode())


def main():
    raw_queue = one("inputs/queue", "queue.json")
    assert sha(raw_queue) == QUEUE_SHA
    queue = json.loads(raw_queue)
    assert (queue["historicalVerified"], queue["eligible"]) == (99, 112)
    pending = {r["caseId"]: r for r in queue["pending"]}
    assert len(pending) == len(queue["pending"]) == 13
    assert all(r["oracleStatus"] == "UNREVIEWED" and r["canonicalPromotion"] is False for r in pending.values())
    # The reconciliation artifact also includes the original input reports.
    # Only the top-level generated report is the audited output.
    audit_raw = Path("inputs/eight/report.json").read_bytes()
    assert 0 < len(audit_raw) <= 4_000_000
    audit = json.loads(audit_raw)
    assert audit["baseline"] == dict(historicalVerified=99, eligible=112, pending=13)
    assert audit["auditNetworkRequests"] == audit["newCanonicalPromotions"] == 0
    eight = {r["caseId"]: r for r in audit["auditedCases"]}
    assert len(eight) == len(audit["auditedCases"]) == 8
    assert set(eight) == {k for k, r in pending.items() if r["nextAction"] == "REVIEW_PRIOR_FAILURE_RECEIPTS"}
    assert not set(CASES) & set(eight)
    assert set(pending) - set(CASES) - set(eight) == {"mk30-27"}
    rows = []
    for case, row in sorted(pending.items()):
        record = dict(caseId=case, title=row["title"], historicalNextAction=row["nextAction"],
                      oracleStatus="UNREVIEWED", canonicalPromotion=False)
        if case in eight:
            prior = eight[case]
            assert prior["title"] == row["title"] and prior["promotion"] is False
            record.update(evidenceClass="EIGHT_CASE_RECONCILIATION",
                          interpretation=prior["interpretation"], sourceWire=prior["sourceWire"],
                          historicalReaderGateVerified=prior["historicalReceipt"]["readerGateVerified"])
        elif case in CASES:
            root = Path("inputs/editorial") / case
            raw = one(root, "capture.json")
            capture = json.loads(raw)
            reqraw = one(root, "request.json")
            request = json.loads(reqraw)
            receipt = json.loads(one(root, "receipt.json"))
            assert sha(raw) == CASES[case] == receipt["captureSha256"]
            assert capture["caseId"] == receipt["caseId"] == request["caseId"] == case
            assert sha(reqraw) == capture["requestSha256"]
            assert receipt["queueSha256"] == QUEUE_SHA and receipt["matrixSha256"] == MATRIX_SHA
            assert capture["packageSha256"] == receipt["packageSha256"]
            assert receipt["oracleStatus"] == "UNREVIEWED"
            assert receipt["chapterCanonical"] == receipt["reader"] == "NOT_EXECUTED"
            discovery = capture["discovery"]
            assert discovery["provider"] == "app.tsuzuki.mangaall" and discovery["language"] == "en"
            assert discovery["queries"] == request["queries"]
            expected = {x["hidDigest"] for x in row["inventories"] + row["explicitOptions"]}
            assert expected == set(request["expectedDigests"])
            recovered = set(capture["recoveredDigests"])
            missing = set(capture["missingDigests"])
            assert recovered <= expected and missing == expected - recovered
            assert receipt["expected"] == len(expected) and receipt["recovered"] == len(recovered)
            candidates = {x["hid"] for x in discovery["candidates"]}
            inventories = capture["inventories"]
            assert len(inventories) == len(recovered)
            assert {producer_digest(x["hid"]) for x in inventories} == recovered
            assert all(x["hid"] in candidates and x["facet"] == "en" for x in inventories)
            assert [dict(hidDigest=producer_digest(x["hid"]),stop=x["stop"],releases=len(x["releases"]))
                    for x in inventories] == receipt["inventories"]
            summaries = []
            for inv in inventories:
                releases = inv["releases"]
                assert len({x["id"] for x in releases}) == len(releases)
                # Only literal label candidates, not normalized/canonical chapter assignment.
                labels = [x["label"] for x in releases if re.match(r"^Ch\. 1(?:\s|$)", x["label"])]
                summaries.append(dict(hid=inv["hid"], stop=inv["stop"], releases=len(releases),
                                      chapterOneLabelCandidates=labels, failure=inv.get("failure")))
            record.update(evidenceClass="EDITORIAL_CAPTURE", expectedHistoricalHids=len(expected),
                          recoveredHistoricalHids=len(recovered), missingHistoricalHids=len(missing),
                          discoveryStop=discovery["stop"], inventories=summaries)
        else:
            record.update(evidenceClass="QUEUE_ONLY",
                          interpretation="Alternate-source case; detailed capture not included in this audit.")
        rows.append(record)
        print("PENDING_MATRIX|" + json.dumps(record, ensure_ascii=False, separators=(",", ":")))
    assert len(rows) == 13 and all(not r["canonicalPromotion"] for r in rows)
    assert sum(r.get("expectedHistoricalHids", 0) for r in rows) == 10
    assert sum(r.get("recoveredHistoricalHids", 0) for r in rows) == 4
    assert sum(x["releases"] for r in rows for x in r.get("inventories", [])) == 74
    Path("report.json").write_text(json.dumps(dict(baseline=99, eligible=112, cases=rows,
        auditNetworkRequests=0, newCanonicalPromotions=0), indent=2, ensure_ascii=False)+"\n")
    print("PENDING_MATRIX_SUMMARY|cases=13|eight=8|editorial=4|queue_only=1|promotions=0")


if __name__ == "__main__":
    main()
