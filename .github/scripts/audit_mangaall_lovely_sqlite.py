#!/usr/bin/env python3
"""Join exact Lovely PT-BR SQLite receipt with pinned independent evidence."""
import hashlib
import json
from pathlib import Path
import sys
import unittest

from audit_mangaall_pending_matrix import one
from audit_mangaall_lovely_editorial import CASE, ORIGINAL

FACET = "pt-br"
INDEX = 17
COUNT = 62
HID = "mangadex:" + ORIGINAL
RELEASE = "06b282ca796f707497a62ff47047dadaecb667e2f0c30019ab75901850a98c75"


def sha(value):
    return hashlib.sha256(value).hexdigest()


HID_DIGEST = sha(("provider-binding:" + sha(("app.tsuzuki.mangaall\0" + FACET + "\0" + HID).encode())).encode())
OWNER_DIGEST = sha(b"shikimori:31")


def validate(matrix, editorial, preflight, verdict):
    assert matrix["baseline"] == 99 and matrix["eligible"] == 112 and matrix["pending"] == 13
    assert matrix["observedPairs"] == 30 and matrix["canonicalPromotions"] == matrix["auditNetworkRequests"] == 0
    assert len(matrix["cases"]) == len({r["caseId"] for r in matrix["cases"]}) == 13
    case, = [r for r in matrix["cases"] if r["caseId"] == CASE]
    assert case["technicalStatus"] == "PT_BR_EXACT_CANDIDATE"
    assert case["nextAction"] == "EXACT_PT_BR_SQLITE_RESTART_READER_GATE"
    observed, = [r for r in case["facets"] if r["facet"] == FACET]
    assert observed["hid"] == HID and observed["state"] == "TERMINAL"
    assert observed["reportedTotal"] == observed["observed"] == observed["numbered"] == COUNT
    assert observed["chapterOne"] == 1 and observed["chapterOneReleaseDigests"] == [RELEASE]
    assert observed["chapterOneDelivery"] == {"NO_EXTERNAL_URL_OBSERVED": 1}
    assert observed["provenanceRun"] == 46870718725
    assert editorial["catalog"]["catalogIds"] == {"mal": "31", "kitsu": "81", "shikimori": "31"}
    assert editorial["catalog"]["malKitsuPublishedLink"] is True
    assert editorial["catalog"]["shikimoriPublishedLink"] is False
    assert editorial["source"]["originalHid"] == HID
    assert editorial["source"]["originalWorkReference"] == "CORROBORATED_FOR_REVIEW"
    assert editorial["source"]["coloredRivalHid"] != HID
    assert editorial["canonicalSQLite"] == "NOT_EXECUTED"
    for row in (case, editorial, preflight, verdict):
        assert row["caseId"] == CASE
        assert row["canonicalPromotion"] is False and row["editionBinding"] == "NOT_ESTABLISHED"
    for row in (case, editorial, verdict):
        assert row["oracleStatus"] == "UNREVIEWED"
    assert preflight["catalog"] == "shikimori" and preflight["ownerDigest"] == OWNER_DIGEST
    assert preflight["ownerEvidence"] == "HISTORICAL_OWNER_CORROBORATED_FOR_DIAGNOSTIC"
    assert preflight["ownerCrosswalk"] == "NOT_ESTABLISHED"
    assert preflight["baseline"] == 99 and preflight["eligible"] == 1
    assert preflight["facet"] == verdict["facet"] == FACET
    assert preflight["expectedObservations"] == verdict["expectedObservations"] == COUNT
    assert preflight["releaseDigest"] == verdict["releaseDigest"] == RELEASE
    assert preflight["hidDigest"] == HID_DIGEST
    assert verdict["outcome"] == verdict["canonicalSQLite"] == "PASS"
    assert verdict["restartObserved"] is True and verdict["signed"] == "NO"
    assert verdict["readerUI"] == "NOT_TESTED"
    c, r = verdict["collect"], verdict["restore"]
    for phase, record, status in (("COLLECT", c, "COLLECTED"), ("RESTORE", r, "RESTORED")):
        assert record["phase"] == phase and record["readingFacet"] == FACET
        assert record["complete"] is True and record["processOk"] is True and record["invalid"] == 0
        assert record["works"] == [dict(index=INDEX, catalog="shikimori", status=status)]
    for key in ("lookupFailures", "chapterFailures", "catalogSearchFailures", "optionRejections", "requiredCredits"):
        assert c[key] == []
    assert c["acquisition"] and all(x["index"] == INDEX and x["source"] == "MANGADEX" for x in c["acquisition"])
    assert c["diagnostics"] == [dict(index=INDEX, associations=1, chapterOne=1, chapters=COUNT,
                                    dexOptions=1, dotOptions=0, evidence=COUNT, rivalReleaseRefs=0, verified=1)]
    assert c["ranges"] == [
        dict(index=INDEX, source="mangadex", chapterOne=1, mapped=COUNT, min=1, max=62, regular=COUNT),
        dict(index=INDEX, source="mangadot", chapterOne=0, mapped=0, min=-1, max=-1, regular=0)]
    assert c["evidenceRanges"] == [
        dict(index=INDEX, source="mangadex", mappedOne=1, mappedRows=COUNT, observed=COUNT, parsedOne=1, rawOne=1),
        dict(index=INDEX, source="mangadot", mappedOne=0, mappedRows=0, observed=0, parsedOne=0, rawOne=0)]
    assert c["readerInventory"] == dict(status="VALID", rows=[
        dict(index=INDEX, source="mangadex", hidDigest=HID_DIGEST, outcome="TERMINAL_MAPPED",
             pages=2, observations=COUNT, mapped=COUNT, chapterOneReleaseDigests=[RELEASE])])
    reader = r["reader"]
    assert reader["complete"] is True and reader["processOk"] is True and reader["invalid"] == 0
    assert reader["works"] == [dict(index=INDEX, catalog="shikimori", status="FIRST_PAGE_DECODED")]
    assert reader["releaseEvidence"] == dict(status="CORRELATED", rows=[
        dict(index=INDEX, source="mangadex", hidDigest=HID_DIGEST, releaseIdDigest=RELEASE,
             outcome="FIRST_PAGE_DECODED", inventoryMatch="EXACT")])
    assert r["readerFailures"] == []
    return dict(caseId=CASE, facet=FACET, hid=HID, hidDigest=HID_DIGEST, releaseDigest=RELEASE,
                observed=COUNT, mapped=COUNT, canonicalRange=[1,62], terminalPages=2,
                chapterOne="EXACT_RELEASE_CORRELATED", canonicalSQLite="PASS",
                restartObserved=True, reader="FIRST_PAGE_DECODED", readerUI="NOT_TESTED",
                editionBinding="NOT_ESTABLISHED", oracleStatus="UNREVIEWED",
                canonicalPromotion=False, fullSeriesCoverage="NOT_ESTABLISHED", providerRequests=0)


def reconcile(matrix, result):
    assert result["caseId"] == CASE and result["canonicalPromotion"] is False
    rows = []
    for row in matrix["cases"]:
        if row["caseId"] == CASE:
            row = dict(row, technicalStatus="SQLITE_RESTART_READER_PASS",
                       nextAction="INDEPENDENT_EDITION_BINDING_REVIEW",
                       exactTechnicalReceipt=result)
        rows.append(row)
    assert sum(r["technicalStatus"] == "SQLITE_RESTART_READER_PASS" for r in rows) == 2
    assert all(r["canonicalPromotion"] is False for r in rows)
    return dict(matrix, cases=rows, exactTechnicalPasses=2)


class Tests(unittest.TestCase):
    def setUp(self):
        common = dict(caseId=CASE, canonicalPromotion=False, editionBinding="NOT_ESTABLISHED")
        self.p = dict(common, catalog="shikimori", ownerDigest=OWNER_DIGEST,
                      ownerEvidence="HISTORICAL_OWNER_CORROBORATED_FOR_DIAGNOSTIC", ownerCrosswalk="NOT_ESTABLISHED",
                      baseline=99, eligible=1, facet=FACET, expectedObservations=COUNT,
                      releaseDigest=RELEASE, hidDigest=HID_DIGEST)
        self.e = dict(common, oracleStatus="UNREVIEWED", canonicalSQLite="NOT_EXECUTED",
                      catalog=dict(catalogIds={"mal":"31","kitsu":"81","shikimori":"31"},
                                   malKitsuPublishedLink=True, shikimoriPublishedLink=False),
                      source=dict(originalHid=HID, coloredRivalHid="rival", originalWorkReference="CORROBORATED_FOR_REVIEW"))
        row = dict(common, oracleStatus="UNREVIEWED", technicalStatus="PT_BR_EXACT_CANDIDATE",
                   nextAction="EXACT_PT_BR_SQLITE_RESTART_READER_GATE",
                   facets=[dict(facet=FACET, hid=HID, state="TERMINAL", reportedTotal=COUNT, observed=COUNT,
                       numbered=COUNT, chapterOne=1, chapterOneReleaseDigests=[RELEASE],
                       chapterOneDelivery={"NO_EXTERNAL_URL_OBSERVED":1}, provenanceRun=46870718725)])
        self.m = dict(baseline=99,eligible=112,pending=13,observedPairs=30,canonicalPromotions=0,
                      auditNetworkRequests=0,cases=[row]+[dict(caseId=str(i),canonicalPromotion=False,
                      technicalStatus="SQLITE_RESTART_READER_PASS" if i==0 else "UNOBSERVED") for i in range(12)])
        def phase(name,status):
            return dict(phase=name,readingFacet=FACET,complete=True,processOk=True,invalid=0,
                        works=[dict(index=INDEX,catalog="shikimori",status=status)])
        c=phase("COLLECT","COLLECTED")
        c.update({k:[] for k in ("lookupFailures","chapterFailures","catalogSearchFailures","optionRejections","requiredCredits")})
        c.update(acquisition=[dict(index=INDEX,source="MANGADEX")],
                 diagnostics=[dict(index=INDEX,associations=1,chapterOne=1,chapters=COUNT,dexOptions=1,dotOptions=0,evidence=COUNT,rivalReleaseRefs=0,verified=1)],
                 ranges=[dict(index=INDEX,source="mangadex",chapterOne=1,mapped=COUNT,min=1,max=62,regular=COUNT),
                         dict(index=INDEX,source="mangadot",chapterOne=0,mapped=0,min=-1,max=-1,regular=0)],
                 evidenceRanges=[dict(index=INDEX,source="mangadex",mappedOne=1,mappedRows=COUNT,observed=COUNT,parsedOne=1,rawOne=1),
                                 dict(index=INDEX,source="mangadot",mappedOne=0,mappedRows=0,observed=0,parsedOne=0,rawOne=0)],
                 readerInventory=dict(status="VALID",rows=[dict(index=INDEX,source="mangadex",hidDigest=HID_DIGEST,outcome="TERMINAL_MAPPED",pages=2,observations=COUNT,mapped=COUNT,chapterOneReleaseDigests=[RELEASE])]))
        r=phase("RESTORE","RESTORED")
        r.update(readerFailures=[],reader=dict(complete=True,processOk=True,invalid=0,
            works=[dict(index=INDEX,catalog="shikimori",status="FIRST_PAGE_DECODED")],
            releaseEvidence=dict(status="CORRELATED",rows=[dict(index=INDEX,source="mangadex",hidDigest=HID_DIGEST,releaseIdDigest=RELEASE,outcome="FIRST_PAGE_DECODED",inventoryMatch="EXACT")])))
        self.v=dict(common,oracleStatus="UNREVIEWED",facet=FACET,expectedObservations=COUNT,releaseDigest=RELEASE,
                    outcome="PASS",canonicalSQLite="PASS",restartObserved=True,signed="NO",readerUI="NOT_TESTED",collect=c,restore=r)

    def check(self):
        return validate(self.m,self.e,self.p,self.v)

    def test_exact(self):
        r=self.check()
        self.assertFalse(r["canonicalPromotion"])
        self.assertEqual(reconcile(self.m,r)["exactTechnicalPasses"],2)

    def test_no_restart(self):
        self.v["restartObserved"]=False
        with self.assertRaises(AssertionError): self.check()

    def test_wrong_release(self):
        self.v["restore"]["reader"]["releaseEvidence"]["rows"][0]["releaseIdDigest"]="f"*64
        with self.assertRaises(AssertionError): self.check()

    def test_wrong_hid(self):
        self.v["collect"]["readerInventory"]["rows"][0]["hidDigest"]="f"*64
        with self.assertRaises(AssertionError): self.check()

    def test_incomplete_mapping(self):
        self.v["collect"]["readerInventory"]["rows"][0]["mapped"]=61
        with self.assertRaises(AssertionError): self.check()

    def test_foreign_source(self):
        self.v["collect"]["acquisition"].append(dict(index=INDEX,source="MANGADOT"))
        with self.assertRaises(AssertionError): self.check()

    def test_promotion_not_authorized(self):
        self.v["canonicalPromotion"]=True
        with self.assertRaises(AssertionError): self.check()


def main():
    m=json.loads(one("inputs/matrix","pending-facets-consolidated.json"))
    e=json.loads(one("inputs/editorial","lovely-editorial-report.json"))
    p=json.loads(one("inputs/live","preflight.json"))
    v=json.loads(one("inputs/live","verdict.json"))
    result=validate(m,e,p,v)
    Path("lovely-sqlite-report.json").write_text(json.dumps(result,indent=2)+"\n")
    Path("pending-facets-updated.json").write_text(json.dumps(reconcile(m,result),indent=2,ensure_ascii=False)+"\n")
    print("LOVELY_SQLITE|inventory=62/62|release=EXACT|restart=YES|sqlite=PASS|firstPage=DECODED|promotions=0")


if __name__=="__main__":
    if sys.argv[1:]==["--selftest"]:
        unittest.main(argv=[sys.argv[0]])
    elif not sys.argv[1:]:
        main()
    else:
        raise SystemExit("unexpected arguments")
