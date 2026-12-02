#!/usr/bin/env python3
"""Continue only previously unattempted native-title queries; no chapter or page access."""
import json
from pathlib import Path
import sys
import time
import unittest

from audit_mangaall_pending_matrix import one, producer_digest
from audit_mangadex_missing_hids import metadata, norm, fetch, UUID, HISTORICAL_DEX, EXPECTED_LANG, TARGETS

QUERIES = {
    "fv30c-02": ("ログ・ホライズン",),
    "fv30c-29": ("封神記", "The Legend and the Hero"),
}
NGNL_HID = "mangadex:eb57cab2-b5bf-4317-9928-7215921a74d2"


def verify_prior(doc):
    assert doc["requests"] == 4 and doc["stopReason"] == "INVALID_OR_CHANGED_RESPONSE"
    assert doc["canonicalPromotions"] == doc["chapterRequests"] == doc["mangaDotRequests"] == doc["imageRequests"] == doc["externalUrlRequests"] == 0
    cases = {r["caseId"]: r for r in doc["cases"]}
    assert set(cases) == set(TARGETS)
    ngnl = cases["fv30c-01"]
    assert [q["state"] for q in ngnl["queries"]] == ["PAGE_BUDGET", "TERMINAL"]
    candidate, = ngnl["candidates"]
    assert candidate["metadata"]["hid"] == NGNL_HID
    assert candidate["metadata"]["catalogLinks"] == {"al": "78397", "kt": "5923", "mal": "48397"}
    assert candidate["editionBinding"] == "NOT_ESTABLISHED"
    for case, queries in QUERIES.items():
        by_query = {q["query"]: q for q in cases[case]["queries"]}
        assert all(by_query[q]["state"] == "SKIPPED_AFTER_STOP" for q in queries)
    assert not cases["fv30c-02"]["candidates"] and not cases["fv30c-29"]["candidates"]


def read_page(body, offset, total, seen, case):
    if not isinstance(body, dict) or body.get("result") != "ok":
        raise ValueError("INVALID_ENVELOPE")
    count, data = body.get("total"), body.get("data")
    if (type(count) is not int or count < 0 or body.get("offset") != offset
        or not isinstance(data, list) or len(data) > 100 or offset + len(data) > count
        or (not data and offset < count) or (total is not None and total != count)):
        raise ValueError("INVALID_PAGINATION")
    results, rejected = [], 0
    for row in data:
        if not isinstance(row, dict) or row.get("type") != "manga":
            raise ValueError("INVALID_WORK_TYPE")
        identity, attrs = row.get("id"), row.get("attributes")
        if not isinstance(identity, str) or not UUID.fullmatch(identity) or identity in seen:
            raise ValueError("INVALID_OR_DUPLICATE_WORK_ID")
        seen.add(identity)
        if not isinstance(attrs, dict) or not isinstance(attrs.get("title"), dict):
            raise ValueError("INVALID_WORK_TITLE")
        aliases = attrs.get("altTitles")
        if not isinstance(aliases, list):
            raise ValueError("INVALID_WORK_ALIASES")
        titles = {norm(v) for item in [attrs["title"], *aliases] if isinstance(item,dict)
                  for v in item.values()} - {""}
        if not titles:
            raise ValueError("EMPTY_WORK_TITLE")
        hid = "mangadex:" + identity
        historical = producer_digest(hid) in HISTORICAL_DEX.get(case,set())
        exact = bool(titles & set(map(norm,TARGETS[case])))
        # Noncontenders do not need their creator graph normalized. This cannot
        # authorize a candidate or convert an invalid matching record to absence.
        if not historical and not exact:
            rejected += 1
            continue
        try:
            item = metadata(row)
        except ValueError as exc:
            reason = str(exc)
            codes = {"invalid work":"INVALID_TARGET_WORK", "rating mismatch":"TARGET_RATING_MISMATCH",
                     "invalid aliases":"INVALID_TARGET_ALIASES", "missing names":"EMPTY_TARGET_NAMES",
                     "invalid creator":"INVALID_TARGET_CREATOR", "invalid creators":"INVALID_TARGET_CREATORS",
                     "invalid links":"INVALID_TARGET_LINKS"}
            raise ValueError(codes.get(reason,"INVALID_TARGET_METADATA")) from None
        results.append(dict(metadata=item, exactAlias=exact, historicalHidMatch=historical,
            expectedOriginalLanguage=item["originalLanguage"] == EXPECTED_LANG[case],
            editionBinding="NOT_ESTABLISHED", identityAuthority="UNREVIEWED"))
    return count,results,rejected


def audit(request, delay=lambda:None):
    rows=[]
    requests=0
    blocked=None
    for case,queries in QUERIES.items():
        candidates={}
        receipts=[]
        for query in queries:
            seen=set()
            total=None
            state="SKIPPED_AFTER_STOP" if blocked else "NOT_ATTEMPTED"
            pages=0
            unrelated=0
            if not blocked:
                for offset in (0,100):
                    status,body=request(query,offset)
                    requests+=1
                    if status!="HTTP200":
                        blocked=state=status
                        break
                    try:
                        total,items,rejected=read_page(body,offset,total,seen,case)
                    except ValueError as exc:
                        blocked=state=str(exc)
                        break
                    pages+=1
                    unrelated+=rejected
                    for item in items:
                        hid=item["metadata"]["hid"]
                        old=candidates.get(hid)
                        if old and old["metadata"]!=item["metadata"]:
                            blocked=state="CHANGED_WORK_METADATA"
                            break
                        candidates[hid]=item
                    if blocked:
                        break
                    if len(seen)==total:
                        state="TERMINAL"
                        delay()
                        break
                    if len(seen)!=offset+100:
                        blocked=state="INCOMPLETE_PAGE"
                        break
                    state="PAGE_BUDGET"
                    delay()
            receipts.append(dict(query=query,state=state,pages=pages,observed=len(seen),total=total,unrelated=unrelated))
        rows.append(dict(caseId=case,queries=receipts,candidates=list(candidates.values()),
                         discoveryComplete=all(r["state"]=="TERMINAL" for r in receipts),
                         oracleStatus="UNREVIEWED",canonicalPromotion=False))
    assert requests<=6
    return dict(cases=rows,requests=requests,stopReason=blocked,chapterRequests=0,mangaDotRequests=0,
                imageRequests=0,externalUrlRequests=0,canonicalPromotions=0)


class Tests(unittest.TestCase):
    def row(self,title,identity="11111111-2222-4333-8444-555555555555"):
        return dict(type="manga",id=identity,attributes=dict(title={"en":title},altTitles=[],
            contentRating="safe",originalLanguage="ja"),relationships=[])

    def body(self,*rows):
        return dict(result="ok",total=len(rows),offset=0,data=list(rows))

    def test_unrelated_invalid_creator_not_contender(self):
        unrelated=self.row("Other")
        unrelated["relationships"]=[dict(type="author",id="bad")]
        total,items,skipped=read_page(self.body(unrelated),0,None,set(),"fv30c-02")
        self.assertEqual((total,items,skipped),(1,[],1))

    def test_target_invalid_creator_blocks(self):
        target=self.row("Log Horizon")
        target["relationships"]=[dict(type="author",id="bad")]
        with self.assertRaisesRegex(ValueError,"INVALID_TARGET_CREATOR"):
            read_page(self.body(target),0,None,set(),"fv30c-02")

    def test_invalid_id_blocks(self):
        with self.assertRaisesRegex(ValueError,"INVALID_OR_DUPLICATE_WORK_ID"):
            read_page(self.body(self.row("Other","bad")),0,None,set(),"fv30c-02")

    def test_rival_not_admitted(self):
        _,items,_=read_page(self.body(self.row("Log Horizon II")),0,None,set(),"fv30c-02")
        self.assertEqual(items,[])

    def test_refusal_stops(self):
        r=audit(lambda q,o:("HTTP403",None))
        self.assertEqual(r["requests"],1)
        self.assertEqual(r["cases"][1]["queries"][0]["state"],"SKIPPED_AFTER_STOP")

    def test_exact_is_not_promotion(self):
        r=audit(lambda q,o:("HTTP200",self.body(self.row("Log Horizon" if q==QUERIES["fv30c-02"][0] else "Other"))))
        self.assertEqual(len(r["cases"][0]["candidates"]),1)
        self.assertEqual(r["canonicalPromotions"],0)

    def test_duplicate_page_rejected(self):
        with self.assertRaisesRegex(ValueError,"INVALID_OR_DUPLICATE_WORK_ID"):
            read_page(self.body(self.row("Other"),self.row("Other")),0,None,set(),"fv30c-02")


def main():
    prior=json.loads(one("inputs/prior","missing-dex-hids.json"))
    verify_prior(prior)
    result=audit(fetch,lambda:time.sleep(1.25))
    Path("missing-dex-hids-followup.json").write_text(json.dumps(result,ensure_ascii=False,indent=2)+"\n")
    print("MISSING_DEX_HIDS_FOLLOWUP|"+json.dumps(result,ensure_ascii=False,separators=(",",":")))


if __name__=="__main__":
    if sys.argv[1:]==["--selftest"]:
        unittest.main(argv=[sys.argv[0]])
    elif sys.argv[1:]==["--metadata-only"]:
        main()
    else:
        raise SystemExit("unexpected arguments")
