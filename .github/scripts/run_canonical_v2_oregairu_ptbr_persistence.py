#!/usr/bin/env python3
"""Single-case, nonshipping PT-BR SQLite/Reader gate. Never promotes an edition."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import unittest

from mangaall_reader_release_evidence import collect_inventory_evidence
from run_mangaall_frozen30_canonical_persistence import (
    APP, RUNNER, TEST, adb, parse_phase, parse_reader,
    collect_diagnostics, collect_acquisition, collect_lookup_failures,
    collect_option_rejections, collect_reader_failures, collect_required_credits,
    collect_catalog_search_failures, collect_evidence_ranges, collect_ranges,
)
from run_mangaall_malkitsu30 import stage_mal_client_id

CASE = "fv30a-10"
COHORT = "fv30a"
INDEX = 10
INDICES = frozenset((INDEX,))
FACET = "pt-br"
HID = "mangadex:23b51846-bec4-41e4-a9a2-a034064d01eb"
RELEASE = "bb9f149b05def04d672cb08e7b4aeec661a754079d78b688b90cb5513f58fe83"
ASSETS = Path("app/src/androidTest/assets")
OUT = Path("oregairu-ptbr-persistence")
PACKAGE_SHA = "f8e5940edfe7b365c5ff7804225f851d9e8ca9bd900f884b3de1c01868b2d9cd"
HISTORICAL_RUN = 46107669239
HISTORICAL_OWNER = "shikimori"
HISTORICAL_ID = "80091"
HISTORICAL_TITLE = "Yahari Ore no Seishun Love Comedy wa Machigatteiru. @comic"
HISTORICAL_PROOF = "HISTORICAL_OWNER_CORROBORATED_FOR_DIAGNOSTIC"


def sha(data):
    return hashlib.sha256(data).hexdigest()


HID_DIGEST = sha(("provider-binding:" + sha(
    ("app.tsuzuki.mangaall\0" + FACET + "\0" + HID).encode()
)).encode())


def encode(obj):
    return (json.dumps(obj, ensure_ascii=False, indent=2) + "\n").encode()


def single(root, filename):
    matches = list(Path(root).rglob(filename))
    assert len(matches) == 1, (str(root), filename, len(matches))
    return matches[0].read_bytes()


def check_matrix(matrix, editorial, reader):
    assert matrix["baseline"] == 99 and matrix["eligible"] == 112
    assert len(matrix["cases"]) == 13
    matches = [r for r in matrix["cases"] if r["caseId"] == CASE]
    assert len(matches) == 1 and matches[0]["canonicalPromotion"] is False
    assert editorial["caseId"] == reader["caseId"] == CASE
    assert editorial["workIdentity"] == "CORROBORATED_FOR_REVIEW"
    assert editorial["catalog"]["mal"] == "80091" and editorial["catalog"]["kitsu"] == "27003"
    assert editorial["catalog"]["publishedCrosswalk"] is True
    assert editorial["source"]["hid"] == reader["hid"] == HID
    assert reader["facet"] == FACET and reader["releaseDigest"] == RELEASE
    assert reader["chapterOne"] == "EXACT_RELEASE_CORRELATED"
    assert reader["restartObserved"] is True and reader["reader"] == "FIRST_PAGE_DECODED"
    assert reader["canonicalSQLite"] == "NOT_EXECUTED"
    for row in (editorial, reader):
        assert row["canonicalPromotion"] is False
        assert row["editionBinding"] == "NOT_ESTABLISHED"


def check_historical_owner(lock_row, candidate, receipt, editorial, historical):
    """Corroboration of the original owner, never a published Shikimori crosswalk."""
    from mangaall_research_cohort import creator_key
    assert lock_row == dict(index=INDEX, title=HISTORICAL_TITLE, format="manga",
                            originalLanguage="ja", catalog=HISTORICAL_OWNER)
    assert historical["schemaVersion"] == 1
    assert historical["scope"] == "FV30_CATALOG_FIRST_PASS_ONLY"
    assert historical["shard"] == 0 and historical["processOk"] is True
    assert historical["invalidAttestations"] == 0
    assert [r["index"] for r in historical["works"]] == list(range(1, 11))
    row = historical["works"][INDEX - 1]
    assert row["status"] == "CATALOG_IDENTITY_ATTESTED"
    assert candidate["catalog"] == receipt["catalog"] == row["catalog"] == HISTORICAL_OWNER
    assert receipt["runId"] == HISTORICAL_RUN
    expected_digest = sha(f"{HISTORICAL_OWNER}:{HISTORICAL_ID}".encode())
    assert row["identityDigest"] == receipt["identityDigest"] == expected_digest
    credits = {(role, name) for role, name in editorial["catalog"]["credits"]}
    assert credits == {("AUTHOR", "Wataru Watari"), ("ARTIST", "Naomichi Io")}
    expected_creators = sorted(sha(" ".join(creator_key(name)).encode()) for _, name in credits)
    assert sorted(row["creatorDigests"]) == sorted(receipt["creatorDigests"]) == expected_creators
    assert sorted(candidate["creatorDigests"]) == expected_creators
    assert editorial["catalog"]["mal"] == HISTORICAL_ID
    assert editorial["catalog"]["publishedCrosswalk"] is True
    # Keep the original owner, credits and plan. A shared numerical ID and
    # corroborated creators justify this isolated diagnostic, not an asserted
    # Shikimori-published crosswalk, new binding or canonical promotion.
    return dict(ownerEvidence=HISTORICAL_PROOF,
                historicalRunId=HISTORICAL_RUN,
                publishedShikimoriCrosswalk="NOT_ESTABLISHED",
                ownerDigest=expected_digest, canonicalPromotion=False)


def stage():
    old = Path("inputs/oregairu-prior-plan")
    matrix_root = Path("inputs/oregairu-matrix")
    matrix, editorial, reader = (
        json.loads(single(matrix_root, name)) for name in (
            "report.json", "oregairu-editorial-report.json", "oregairu-reader-report.json")
    )
    check_matrix(matrix, editorial, reader)
    lock_raw, plan_raw, receipt_raw = (
        single(old, f"mangaall-{COHORT}-reading-{name}.json")
        for name in ("lock", "plan", "receipts")
    )
    lock, plan, receipts = map(json.loads, (lock_raw, plan_raw, receipt_raw))
    assert lock["cohort"] == "CANONICAL_DIAGNOSTIC_fv30a"
    assert plan["scope"] == "HISTORICAL_CANDIDATE_READING_DIAGNOSTIC"
    assert plan["corpusSha256"] == receipts["corpusSha256"] == sha(lock_raw)
    assert receipts["planSha256"] == sha(plan_raw)
    for doc in (lock, plan, receipts):
        assert [r["index"] for r in doc["works"]] == list(range(1, 31))
    assert lock["works"][INDEX - 1]["originalLanguage"] == "ja"
    candidate = plan["works"][INDEX - 1]
    receipt = receipts["works"][INDEX - 1]
    assert candidate["eligible"] is True and candidate["catalog"] == receipt["catalog"]
    owner = candidate["catalog"]
    assert owner in ("mal", "kitsu", "shikimori", "mangaupdates")
    assert receipt["creatorDigests"] == candidate["creatorDigests"]
    assert receipt["creatorDigests"]
    assert all(len(d) == 64 and all(c in "0123456789abcdef" for c in d)
               for d in [receipt["identityDigest"], *receipt["creatorDigests"]])
    OUT.mkdir(exist_ok=True)
    # Recover only the original attested provenance. An equal numeric ID in a
    # different namespace is NOT itself a published crosswalk.
    from mangaall_research_cohort import creator_key
    known = {name: sha(" ".join(creator_key(name)).encode())
             for _, name in editorial["catalog"]["credits"]}
    report = dict(caseId=CASE, historicalOwner=owner,
                  historicalOwnerDigest=receipt["identityDigest"],
                  historicalRunId=receipt.get("runId"),
                  originalPlanSha256=sha(plan_raw),
                  historicalCreatorDigests=receipt["creatorDigests"],
                  corroboratedCreatorDigests=known,
                  allCorroboratedCreatorsPresent=set(known.values()) <= set(receipt["creatorDigests"]),
                  candidateShikimoriMalIdDigestMatch=(owner == "shikimori" and
                      receipt["identityDigest"] == sha(b"shikimori:80091")),
                  ownerCrosswalk="NOT_ESTABLISHED",
                  canonicalPromotion=False, providerRequests=0)
    if owner in ("mal", "kitsu"):
        expected_owner = sha(f"{owner}:{editorial['catalog'][owner]}".encode())
        if receipt["identityDigest"] == expected_owner:
            report["ownerCrosswalk"] = "EXACT_ATTESTED_OWNER"
    if owner == HISTORICAL_OWNER:
        raw_historical = single("inputs/oregairu-original-owner", "verdict.json")
        report.update(check_historical_owner(lock["works"][INDEX - 1], candidate, receipt,
                                             editorial, json.loads(raw_historical)))
        report["historicalArtifactSha256"] = sha(raw_historical)
    else:
        assert report["ownerCrosswalk"] == "EXACT_ATTESTED_OWNER"
        report["ownerEvidence"] = "EXACT_ATTESTED_OWNER"
    (OUT / "owner-diagnostic.json").write_bytes(encode(report))
    print("OREGAIRU_OWNER_DIAGNOSTIC|" + json.dumps(report, sort_keys=True))
    expected_owner = receipt["identityDigest"]
    # Never rewrite the attested identity, creator requirements or the locked corpus.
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
    (OUT / "preflight.json").write_bytes(encode(dict(
        caseId=CASE, facet=FACET, catalog=owner, originalPlanSha256=sha(plan_raw),
        corpusSha256=sha(lock_raw), planSha256=sha(new_plan), ownerDigest=expected_owner,
        hidDigest=HID_DIGEST, releaseDigest=RELEASE, eligible=1,
        baseline=99, canonicalPromotion=False, editionBinding="NOT_ESTABLISHED",
        ownerEvidence=report["ownerEvidence"], ownerCrosswalk=report["ownerCrosswalk"],
    )))
    print("OREGAIRU_PTBR_PREFLIGHT|eligible=1|catalog=" + owner + "|promotions=0")


def exact_inventory(inventory):
    return inventory.get("status") == "VALID" and inventory.get("rows") == [
        dict(index=INDEX, source="mangadex", hidDigest=HID_DIGEST,
             outcome="TERMINAL_MAPPED", pages=1, observations=1, mapped=1,
             chapterOneReleaseDigests=[RELEASE])
    ]


def verdict(collect, restore, stopped):
    restart = bool(stopped and collect.get("pid") and restore.get("pid")
                   and collect["pid"] != restore["pid"])
    reader = restore.get("reader", {})
    exact = reader.get("releaseEvidence", {})
    passed = bool(restart and collect.get("complete") is True and restore.get("complete") is True
                  and collect.get("readingFacet") == restore.get("readingFacet") == FACET
                  and exact_inventory(collect.get("readerInventory", {}))
                  and reader.get("complete") is True and exact.get("status") == "CORRELATED"
                  and exact.get("rows") == [dict(index=INDEX, source="mangadex",
                       hidDigest=HID_DIGEST, releaseIdDigest=RELEASE,
                       outcome="FIRST_PAGE_DECODED", inventoryMatch="EXACT")])
    return dict(caseId=CASE, facet=FACET, releaseDigest=RELEASE, restartObserved=restart,
                outcome="PASS" if passed else "RED",
                canonicalSQLite="PASS" if passed else "NOT_VERIFIED",
                editionBinding="NOT_ESTABLISHED", oracleStatus="UNREVIEWED",
                canonicalPromotion=False, readerUI="NOT_TESTED", signed="NO",
                collect={k:v for k,v in collect.items() if k != "pid"},
                restore={k:v for k,v in restore.items() if k != "pid"})


def invoke(phase, preflight, inventory=None):
    args = ["shell", "am", "instrument", "-w", "-r",
            "-e", "mangaAllCanonicalOptIn", "I_ACCEPT_FROZEN30_CANONICAL_RESEARCH",
            "-e", "mangaAllCanonicalFacetOptIn", "I_ACCEPT_EXACT_OREGAIRU_PTBR",
            "-e", "mangaAllCanonicalReadingFacet", FACET,
            "-e", "mangaAllCanonicalPhase", phase,
            "-e", "mangaAllCanonicalCatalog", "explicit_plan",
            "-e", "mangaAllCanonicalCohort", COHORT,
            "-e", "mangaAllCanonicalOriginalLanguage", "ja",
            "-e", "mangaAllCanonicalCorpusSha256", preflight["corpusSha256"],
            "-e", "mangaAllCanonicalPlanSha256", preflight["planSha256"],
            "-e", "mangaAllFrozen30Shard", "0",
            "-e", "mangaAllCanonicalInventoryProbe", "1" if phase == "COLLECT" else "0",
            "-e", "mangaAllCanonicalReaderProbe", "1" if phase == "RESTORE" else "0",
            "-e", "class", TEST, RUNNER]
    try:
        result = adb(*args, timeout=1850, check=False)
        raw = result.stdout
        ok = result.returncode == 0 and "INSTRUMENTATION_CODE: -1" in raw and "OK (1 test)" in raw
    except subprocess.SubprocessError:
        raw, ok = "", False
    owners = {INDEX: preflight["catalog"]}
    parsed = parse_phase(raw, 0, phase, ok, "explicit_plan", owners, INDICES,
                         reading_facet=FACET)
    if phase == "COLLECT":
        parsed["readerInventory"] = collect_inventory_evidence(raw, INDICES)
        parsed["diagnostics"] = collect_diagnostics(raw, 0, INDICES)
        parsed["acquisition"] = collect_acquisition(raw, 0, INDICES)
        parsed["lookupFailures"] = collect_lookup_failures(raw, 0, INDICES)
        parsed["chapterFailures"] = collect_lookup_failures(raw, 0, INDICES, chapter=True)
        parsed["catalogSearchFailures"] = collect_catalog_search_failures(raw, 0, INDICES)
        parsed["requiredCredits"] = collect_required_credits(raw, 0, INDICES)
        parsed["ranges"] = collect_ranges(raw, 0, INDICES)
        parsed["evidenceRanges"] = collect_evidence_ranges(raw, 0, INDICES)
        parsed["optionRejections"] = collect_option_rejections(raw, 0, INDICES)
    else:
        parsed["reader"] = parse_reader(raw, 0, parsed, ok, "explicit_plan", owners,
                                        INDICES, reader_inventory=inventory)
        parsed["readerFailures"] = collect_reader_failures(raw, 0, parsed["reader"], INDICES)
    return parsed


def run():
    assert os.environ.get("MANGAALL_OREGAIRU_LIVE") == "I_ACCEPT_EXACT_OREGAIRU_PTBR"
    preflight = json.loads((OUT / "preflight.json").read_bytes())
    assert preflight["caseId"] == CASE and preflight["facet"] == FACET
    assert preflight["releaseDigest"] == RELEASE and preflight["hidDigest"] == HID_DIGEST
    assert preflight["eligible"] == 1 and preflight["canonicalPromotion"] is False
    assert (preflight["catalog"], preflight["ownerEvidence"]) in (
        ("mal", "EXACT_ATTESTED_OWNER"), ("kitsu", "EXACT_ATTESTED_OWNER"),
        (HISTORICAL_OWNER, HISTORICAL_PROOF),
    )
    if preflight["catalog"] == HISTORICAL_OWNER:
        assert preflight["ownerDigest"] == sha(f"{HISTORICAL_OWNER}:{HISTORICAL_ID}".encode())
        assert preflight["ownerCrosswalk"] == "NOT_ESTABLISHED"
    assert sha((ASSETS / "mangaall-fv30a-reading-lock.json").read_bytes()) == preflight["corpusSha256"]
    assert sha((ASSETS / "mangaall-fv30a-reading-plan.json").read_bytes()) == preflight["planSha256"]
    assert sha((ASSETS / "mangaall-fv30-ja-unsigned-research.zip").read_bytes()) == PACKAGE_SHA
    assert adb("shell", "getprop", "ro.kernel.qemu").stdout.strip() == "1"
    targets = [p for p in Path("app/build/outputs/apk/debug").rglob("*.apk")
               if p.name == "app-debug.apk" or "universal" in p.name]
    tests = list(Path("app/build/outputs/apk/androidTest/debug").rglob("*.apk"))
    assert len(targets) == len(tests) == 1
    assert not (OUT / "verdict.json").exists()
    try:
        adb("install", "-r", str(targets[0]))
        adb("install", "-r", str(tests[0]))
        assert "Success" in adb("shell", "pm", "clear", APP).stdout
        if preflight["catalog"] == "mal":
            stage_mal_client_id()
        collect = invoke("COLLECT", preflight)
        # No Reader access after failed collection or mismatched inventory.
        restore = {}
        stopped = False
        if collect["complete"] and exact_inventory(collect["readerInventory"]):
            adb("shell", "am", "force-stop", APP)
            stopped = not adb("shell", "pidof", APP, check=False).stdout.strip()
            if stopped:
                restore = invoke("RESTORE", preflight, collect["readerInventory"])
        report = verdict(collect, restore, stopped)
        (OUT / "verdict.json").write_bytes(encode(report))
        print("OREGAIRU_PTBR_CANONICAL|" + report["outcome"] + "|promotions=0")
        print("OREGAIRU_PTBR_RECEIPT|" + json.dumps(report, sort_keys=True))
        return report["outcome"] == "PASS"
    finally:
        adb("shell", "am", "force-stop", APP, check=False)
        cleanup = adb("shell", "pm", "clear", APP, check=False)
        assert cleanup.returncode == 0 and "Success" in cleanup.stdout


class HistoricalOwnerTests(unittest.TestCase):
    def setUp(self):
        from mangaall_research_cohort import creator_key
        self.lock = dict(index=INDEX, title=HISTORICAL_TITLE, format="manga",
                         originalLanguage="ja", catalog=HISTORICAL_OWNER)
        credits = [("AUTHOR", "Wataru Watari"), ("ARTIST", "Naomichi Io")]
        digests = sorted(sha(" ".join(creator_key(name)).encode()) for _, name in credits)
        self.editorial = dict(catalog=dict(mal=HISTORICAL_ID, credits=credits, publishedCrosswalk=True))
        self.candidate = dict(catalog=HISTORICAL_OWNER, creatorDigests=digests)
        self.receipt = dict(self.candidate, runId=HISTORICAL_RUN,
                            identityDigest=sha(b"shikimori:80091"))
        self.historical = dict(schemaVersion=1, scope="FV30_CATALOG_FIRST_PASS_ONLY",
                               shard=0, processOk=True, invalidAttestations=0,
                               works=[dict(index=i) for i in range(1, INDEX)] +
                               [dict(self.receipt, index=INDEX, status="CATALOG_IDENTITY_ATTESTED")])

    def check(self):
        return check_historical_owner(self.lock, self.candidate, self.receipt,
                                      self.editorial, self.historical)

    def test_corroborated_owner_does_not_assert_published_crosswalk(self):
        result = self.check()
        self.assertEqual(result["ownerEvidence"], HISTORICAL_PROOF)
        self.assertEqual(result["publishedShikimoriCrosswalk"], "NOT_ESTABLISHED")
        self.assertFalse(result["canonicalPromotion"])

    def test_rival_title(self):
        self.lock["title"] = "Monologue"
        with self.assertRaises(AssertionError):
            self.check()

    def test_same_id_wrong_namespace(self):
        self.receipt["identityDigest"] = sha(b"mal:80091")
        with self.assertRaises(AssertionError):
            self.check()

    def test_wrong_artifact_run(self):
        self.receipt["runId"] = 1
        with self.assertRaises(AssertionError):
            self.check()

    def test_missing_artist(self):
        self.historical["works"][-1]["creatorDigests"] = self.receipt["creatorDigests"][:1]
        with self.assertRaises(AssertionError):
            self.check()

    def test_unattested_owner(self):
        self.historical["works"][-1]["status"] = "AMBIGUOUS"
        with self.assertRaises(AssertionError):
            self.check()


class Tests(unittest.TestCase):
    def setUp(self):
        self.collect = dict(pid=1, complete=True, readingFacet=FACET, readerInventory=dict(
            status="VALID", rows=[dict(index=INDEX, source="mangadex", hidDigest=HID_DIGEST,
            outcome="TERMINAL_MAPPED", pages=1, observations=1, mapped=1,
            chapterOneReleaseDigests=[RELEASE])]))
        self.restore = dict(pid=2, complete=True, readingFacet=FACET, reader=dict(
            complete=True, releaseEvidence=dict(status="CORRELATED", rows=[dict(
            index=INDEX, source="mangadex", hidDigest=HID_DIGEST, releaseIdDigest=RELEASE,
            outcome="FIRST_PAGE_DECODED", inventoryMatch="EXACT")])))

    def result(self):
        return verdict(self.collect, self.restore, True)

    def test_exact_receipt_never_promotes_edition(self):
        self.assertEqual(self.result()["canonicalSQLite"], "PASS")
        self.assertFalse(self.result()["canonicalPromotion"])

    def test_wrong_language(self):
        self.restore["readingFacet"] = "en"
        self.assertEqual(self.result()["outcome"], "RED")

    def test_same_process(self):
        self.restore["pid"] = 1
        self.assertEqual(self.result()["outcome"], "RED")

    def test_wrong_release(self):
        self.restore["reader"]["releaseEvidence"]["rows"][0]["releaseIdDigest"] = "0" * 64
        self.assertEqual(self.result()["outcome"], "RED")

    def test_nonterminal_inventory(self):
        self.collect["readerInventory"]["rows"][0]["outcome"] = "MAPPING_INCOMPLETE"
        self.assertEqual(self.result()["outcome"], "RED")

    def test_mixed_source(self):
        self.collect["readerInventory"]["rows"][0]["source"] = "mangadot"
        self.assertEqual(self.result()["outcome"], "RED")

    def test_failed_reader(self):
        self.restore["reader"]["complete"] = False
        self.assertEqual(self.result()["outcome"], "RED")

    def test_missing_restore(self):
        self.restore = {}
        self.assertEqual(self.result()["outcome"], "RED")


if __name__ == "__main__":
    if sys.argv[1:] == ["--selftest"]:
        unittest.main(argv=[sys.argv[0]])
    elif sys.argv[1:] == ["--stage"]:
        stage()
    elif sys.argv[1:] == ["--run"]:
        raise SystemExit(0 if run() else 1)
    else:
        raise SystemExit("expected --selftest, --stage or --run")
