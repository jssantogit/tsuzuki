#!/usr/bin/env python3
"""Strict historical Lovely Complex PT-BR preflight, separate from editorial authority."""
import hashlib
import json
from pathlib import Path
import sys
import unittest

from run_canonical_v2_oregairu_ptbr_persistence import encode, single
from mangaall_research_cohort import creator_key

CASE = "fv30b-17"
COHORT = "fv30b"
INDEX = 17
FACET = "pt-br"
OWNER = "shikimori"
OWNER_ID = "31"
OWNER_RUN = 46136665066
HID = "mangadex:7a1c6e41-6c2d-401e-90fe-baccb637a63e"
RELEASE = "06b282ca796f707497a62ff47047dadaecb667e2f0c30019ab75901850a98c75"
COUNT = 62
TITLE = "Lovely Complex"
ASSETS = Path("app/src/androidTest/assets")
OUT = Path("lovely-ptbr-preflight")


def sha(data):
    return hashlib.sha256(data).hexdigest()


HID_DIGEST = sha(("provider-binding:" + sha(
    ("app.tsuzuki.mangaall\0" + FACET + "\0" + HID).encode()
)).encode())
OWNER_DIGEST = sha(f"{OWNER}:{OWNER_ID}".encode())
CREATOR_DIGEST = sha(" ".join(creator_key("Aya Nakahara")).encode())


def check_evidence(editorial, facets):
    assert editorial["caseId"] == CASE and editorial["canonicalPromotion"] is False
    assert editorial["editionBinding"] == "NOT_ESTABLISHED" and editorial["oracleStatus"] == "UNREVIEWED"
    assert editorial["baseline"] == 99 and editorial["eligible"] == 112
    c, w = editorial["catalog"], editorial["source"]
    assert c["catalogIds"] == {"mal": "31", "kitsu": "81", "shikimori": "31"}
    assert c["malKitsuPublishedLink"] is True and c["shikimoriWorkDetailCorroborated"] is True
    assert c["shikimoriPublishedLink"] is False
    assert c["catalogChapterCounts"] == {"mal": 68, "kitsu": 66, "shikimori": 68}
    assert w["originalHid"] == HID and w["coloredRivalHid"] != HID
    assert w["sourceCatalogLinks"] == {"mal": "31", "kt": "81", "al": "30031"}
    assert w["sameSourceCreatorBothRoles"] is True
    assert w["originalWorkReference"] == "CORROBORATED_FOR_REVIEW"
    assert facets["source"] == "MANGADEX_OFFICIAL_API" and facets["ratings"] == ["safe"]
    assert facets["facets"] == ["pt-br", "pt", "es"] and facets["requests"] == 9
    assert facets["stopReason"] is None and len(facets["rows"]) == 9
    assert facets["canonicalPromotions"] == facets["mangaDotRequests"] == facets["imageRequests"] == facets["externalUrlRequests"] == 0
    rows = [r for r in facets["rows"] if r["caseId"] == CASE and r["facet"] == FACET]
    assert len(rows) == 1
    row = rows[0]
    assert row["hid"] == HID and row["state"] == "TERMINAL"
    assert row["reportedTotal"] == row["observed"] == row["numbered"] == COUNT
    assert row["chapterOne"] == 1 and row["chapterOneReleaseDigests"] == [RELEASE]
    assert row["chapterOneDelivery"] == {"NO_EXTERNAL_URL_OBSERVED": 1}
    assert row["canonicalPromotion"] is False and row["reader"] == "NOT_EXECUTED"
    assert row["oracleStatus"] == "UNREVIEWED"


def check_owner(lock, candidate, receipt, historical):
    assert lock == dict(index=INDEX, title=TITLE, format="manga", originalLanguage="ja", catalog=OWNER)
    assert candidate["index"] == receipt["index"] == INDEX
    assert candidate["eligible"] is True and candidate["catalog"] == receipt["catalog"] == OWNER
    assert candidate["query"] == TITLE and receipt["runId"] == OWNER_RUN
    assert candidate["creatorDigests"] == receipt["creatorDigests"] == [CREATOR_DIGEST]
    assert receipt["identityDigest"] == OWNER_DIGEST
    assert historical["schemaVersion"] == 1 and historical["scope"] == "FV30_CATALOG_FIRST_PASS_ONLY"
    assert historical["shard"] == 1 and historical["processOk"] is True and historical["invalidAttestations"] == 0
    assert [r["index"] for r in historical["works"]] == list(range(11, 21))
    row = historical["works"][INDEX - 11]
    assert row["status"] == "CATALOG_IDENTITY_ATTESTED" and row["catalog"] == OWNER
    assert row["identityDigest"] == OWNER_DIGEST and row["creatorDigests"] == [CREATOR_DIGEST]
    return dict(ownerEvidence="HISTORICAL_OWNER_CORROBORATED_FOR_DIAGNOSTIC",
                ownerCrosswalk="NOT_ESTABLISHED", ownerDigest=OWNER_DIGEST)


def exact_inventory(inventory):
    rows = inventory.get("rows", [])
    if inventory.get("status") != "VALID" or len(rows) != 1:
        return False
    row = rows[0]
    return (row.get("index") == INDEX and row.get("source") == "mangadex"
            and row.get("hidDigest") == HID_DIGEST and row.get("outcome") == "TERMINAL_MAPPED"
            and type(row.get("pages")) is int and 1 <= row["pages"] <= 6
            and row.get("observations") == row.get("mapped") == COUNT
            and row.get("chapterOneReleaseDigests") == [RELEASE])


def stage():
    editorial = json.loads(single("inputs/editorial", "lovely-editorial-report.json"))
    facets = json.loads(single("inputs/facets", "facet-report.json"))
    check_evidence(editorial, facets)
    lock_raw, plan_raw, receipt_raw = (
        single("inputs/plan", f"mangaall-{COHORT}-reading-{name}.json")
        for name in ("lock", "plan", "receipts")
    )
    lock, plan, receipts = map(json.loads, (lock_raw, plan_raw, receipt_raw))
    assert lock["cohort"] == "CANONICAL_DIAGNOSTIC_fv30b"
    assert plan["scope"] == "HISTORICAL_CANDIDATE_READING_DIAGNOSTIC"
    assert plan["corpusSha256"] == receipts["corpusSha256"] == sha(lock_raw)
    assert receipts["planSha256"] == sha(plan_raw)
    for doc in (lock, plan, receipts):
        assert [r["index"] for r in doc["works"]] == list(range(1, 31))
    historical = json.loads(single("inputs/owner", "verdict.json"))
    owner = check_owner(lock["works"][INDEX - 1], plan["works"][INDEX - 1],
                        receipts["works"][INDEX - 1], historical)
    plan["works"] = [r if r["index"] == INDEX else dict(index=r["index"], eligible=False)
                     for r in plan["works"]]
    receipts["works"] = [r if r["index"] == INDEX else dict(index=r["index"])
                         for r in receipts["works"]]
    new_plan = encode(plan)
    receipts["planSha256"] = sha(new_plan)
    ASSETS.mkdir(parents=True, exist_ok=True)
    for name, raw in (("lock", lock_raw), ("plan", new_plan), ("receipts", encode(receipts))):
        (ASSETS / f"mangaall-{COHORT}-reading-{name}.json").write_bytes(raw)
    OUT.mkdir(exist_ok=True)
    result = dict(caseId=CASE, facet=FACET, catalog=OWNER, **owner,
                  originalPlanSha256=sha(plan_raw), corpusSha256=sha(lock_raw),
                  planSha256=sha(new_plan), hidDigest=HID_DIGEST, releaseDigest=RELEASE,
                  expectedObservations=COUNT, eligible=1, baseline=99,
                  editionBinding="NOT_ESTABLISHED", canonicalPromotion=False,
                  canonicalSQLite="NOT_EXECUTED", reader="NOT_EXECUTED")
    (OUT / "preflight.json").write_bytes(encode(result))
    print("LOVELY_PTBR_PREFLIGHT|" + json.dumps(result, sort_keys=True))


class Tests(unittest.TestCase):
    def setUp(self):
        self.inv = dict(status="VALID", rows=[dict(index=INDEX, source="mangadex", hidDigest=HID_DIGEST,
            outcome="TERMINAL_MAPPED", pages=1, observations=COUNT, mapped=COUNT,
            chapterOneReleaseDigests=[RELEASE])])
        self.lock = dict(index=INDEX, title=TITLE, format="manga", originalLanguage="ja", catalog=OWNER)
        self.candidate = dict(index=INDEX, eligible=True, catalog=OWNER, query=TITLE, creatorDigests=[CREATOR_DIGEST])
        self.receipt = dict(index=INDEX, catalog=OWNER, runId=OWNER_RUN, identityDigest=OWNER_DIGEST,
                            creatorDigests=[CREATOR_DIGEST])
        self.historical = dict(schemaVersion=1, scope="FV30_CATALOG_FIRST_PASS_ONLY",
            shard=1, processOk=True, invalidAttestations=0,
            works=[dict(self.receipt, status="CATALOG_IDENTITY_ATTESTED") if i == INDEX else dict(index=i)
                   for i in range(11, 21)])

    def test_exact_inventory(self):
        self.assertTrue(exact_inventory(self.inv))

    def test_incomplete_mapping(self):
        self.inv["rows"][0]["mapped"] = 61
        self.assertFalse(exact_inventory(self.inv))

    def test_changed_count(self):
        self.inv["rows"][0].update(observations=63, mapped=63)
        self.assertFalse(exact_inventory(self.inv))

    def test_wrong_release(self):
        self.inv["rows"][0]["chapterOneReleaseDigests"] = ["0" * 64]
        self.assertFalse(exact_inventory(self.inv))

    def test_rival_hid(self):
        self.inv["rows"][0]["hidDigest"] = "f" * 64
        self.assertFalse(exact_inventory(self.inv))

    def test_nonterminal(self):
        self.inv["rows"][0]["outcome"] = "MAPPING_INCOMPLETE"
        self.assertFalse(exact_inventory(self.inv))

    def test_historical_owner(self):
        result = check_owner(self.lock, self.candidate, self.receipt, self.historical)
        self.assertEqual(result["ownerCrosswalk"], "NOT_ESTABLISHED")

    def test_wrong_namespace(self):
        self.receipt["identityDigest"] = sha(b"mal:31")
        with self.assertRaises(AssertionError):
            check_owner(self.lock, self.candidate, self.receipt, self.historical)

    def test_unattested_owner(self):
        self.historical["works"][6]["status"] = "AMBIGUOUS"
        with self.assertRaises(AssertionError):
            check_owner(self.lock, self.candidate, self.receipt, self.historical)


if __name__ == "__main__":
    if sys.argv[1:] == ["--selftest"]:
        unittest.main(argv=[sys.argv[0]])
    elif sys.argv[1:] == ["--stage"]:
        stage()
    else:
        raise SystemExit("expected --selftest or --stage")
