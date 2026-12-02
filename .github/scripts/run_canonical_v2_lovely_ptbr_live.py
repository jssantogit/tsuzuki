#!/usr/bin/env python3
"""Exact nonshipping Lovely Complex PT-BR gate. Requires separately approved APKs."""
import json
import os
from pathlib import Path
import subprocess
import sys
import unittest

from run_canonical_v2_lovely_ptbr_persistence import (
    CASE, COHORT, FACET, INDEX, COUNT, OWNER, OWNER_DIGEST, HID_DIGEST, RELEASE,
    ASSETS, OUT, exact_inventory, sha,
)
from run_canonical_v2_oregairu_ptbr_persistence import encode
from mangaall_reader_release_evidence import collect_inventory_evidence
from run_mangaall_frozen30_canonical_persistence import (
    APP, RUNNER, TEST, adb, parse_phase, parse_reader,
    collect_diagnostics, collect_acquisition, collect_lookup_failures,
    collect_option_rejections, collect_reader_failures, collect_required_credits,
    collect_catalog_search_failures, collect_evidence_ranges, collect_ranges,
)

SHARD = 1
INDICES = frozenset((INDEX,))
OPT_IN = "I_ACCEPT_EXACT_LOVELY_PTBR"
PACKAGE_SHA = "f8e5940edfe7b365c5ff7804225f851d9e8ca9bd900f884b3de1c01868b2d9cd"


def may_restore(collect):
    return (collect.get("phase") == "COLLECT" and collect.get("readingFacet") == FACET
            and collect.get("complete") is True and collect.get("processOk") is True
            and collect.get("invalid") == 0
            and collect.get("works") == [dict(index=INDEX, catalog=OWNER, status="COLLECTED")]
            and exact_inventory(collect.get("readerInventory", {}))
            and bool(collect.get("acquisition"))
            and all(row.get("source") == "MANGADEX" for row in collect["acquisition"]))


def verdict(collect, restore, stopped):
    restart = bool(stopped and collect.get("pid") and restore.get("pid")
                   and collect["pid"] != restore["pid"])
    reader = restore.get("reader", {})
    release = reader.get("releaseEvidence", {})
    passed = (restart and may_restore(collect)
              and restore.get("phase") == "RESTORE" and restore.get("readingFacet") == FACET
              and restore.get("complete") is True and restore.get("processOk") is True
              and restore.get("invalid") == 0
              and restore.get("works") == [dict(index=INDEX, catalog=OWNER, status="RESTORED")]
              and reader.get("complete") is True and reader.get("processOk") is True
              and reader.get("invalid") == 0
              and reader.get("works") == [dict(index=INDEX, catalog=OWNER, status="FIRST_PAGE_DECODED")]
              and release.get("status") == "CORRELATED"
              and release.get("rows") == [dict(index=INDEX, source="mangadex", hidDigest=HID_DIGEST,
                  releaseIdDigest=RELEASE, outcome="FIRST_PAGE_DECODED", inventoryMatch="EXACT")])
    return dict(caseId=CASE, facet=FACET, releaseDigest=RELEASE,
                expectedObservations=COUNT, restartObserved=restart,
                outcome="PASS" if passed else "RED",
                canonicalSQLite="PASS" if passed else "NOT_VERIFIED",
                editionBinding="NOT_ESTABLISHED", oracleStatus="UNREVIEWED",
                canonicalPromotion=False, readerUI="NOT_TESTED", signed="NO",
                collect={k:v for k,v in collect.items() if k != "pid"},
                restore={k:v for k,v in restore.items() if k != "pid"})


def invoke(phase, preflight, inventory=None):
    args = ["shell", "am", "instrument", "-w", "-r",
            "-e", "mangaAllCanonicalOptIn", "I_ACCEPT_FROZEN30_CANONICAL_RESEARCH",
            "-e", "mangaAllCanonicalFacetOptIn", OPT_IN,
            "-e", "mangaAllCanonicalReadingFacet", FACET,
            "-e", "mangaAllCanonicalPhase", phase,
            "-e", "mangaAllCanonicalCatalog", "explicit_plan",
            "-e", "mangaAllCanonicalCohort", COHORT,
            "-e", "mangaAllCanonicalOriginalLanguage", "ja",
            "-e", "mangaAllCanonicalCorpusSha256", preflight["corpusSha256"],
            "-e", "mangaAllCanonicalPlanSha256", preflight["planSha256"],
            "-e", "mangaAllFrozen30Shard", str(SHARD),
            "-e", "mangaAllCanonicalInventoryProbe", "1" if phase == "COLLECT" else "0",
            "-e", "mangaAllCanonicalReaderProbe", "1" if phase == "RESTORE" else "0",
            "-e", "class", TEST, RUNNER]
    try:
        result = adb(*args, timeout=1850, check=False)
        raw = result.stdout
        ok = result.returncode == 0 and "INSTRUMENTATION_CODE: -1" in raw and "OK (1 test)" in raw
    except subprocess.SubprocessError:
        raw, ok = "", False
    owners = {INDEX: OWNER}
    parsed = parse_phase(raw, SHARD, phase, ok, "explicit_plan", owners, INDICES,
                         reading_facet=FACET)
    if phase == "COLLECT":
        parsed["readerInventory"] = collect_inventory_evidence(raw, INDICES)
        parsed["diagnostics"] = collect_diagnostics(raw, SHARD, INDICES)
        parsed["acquisition"] = collect_acquisition(raw, SHARD, INDICES)
        parsed["lookupFailures"] = collect_lookup_failures(raw, SHARD, INDICES)
        parsed["chapterFailures"] = collect_lookup_failures(raw, SHARD, INDICES, chapter=True)
        parsed["catalogSearchFailures"] = collect_catalog_search_failures(raw, SHARD, INDICES)
        parsed["requiredCredits"] = collect_required_credits(raw, SHARD, INDICES)
        parsed["ranges"] = collect_ranges(raw, SHARD, INDICES)
        parsed["evidenceRanges"] = collect_evidence_ranges(raw, SHARD, INDICES)
        parsed["optionRejections"] = collect_option_rejections(raw, SHARD, INDICES)
    else:
        parsed["reader"] = parse_reader(raw, SHARD, parsed, ok, "explicit_plan", owners,
                                        INDICES, reader_inventory=inventory)
        parsed["readerFailures"] = collect_reader_failures(raw, SHARD, parsed["reader"], INDICES)
    return parsed


def run():
    assert os.environ.get("MANGAALL_LOVELY_LIVE") == OPT_IN
    preflight = json.loads((OUT / "preflight.json").read_bytes())
    assert preflight["caseId"] == CASE and preflight["facet"] == FACET
    assert preflight["releaseDigest"] == RELEASE and preflight["hidDigest"] == HID_DIGEST
    assert preflight["expectedObservations"] == COUNT and preflight["eligible"] == 1
    assert preflight["catalog"] == OWNER and preflight["ownerDigest"] == OWNER_DIGEST
    assert preflight["ownerEvidence"] == "HISTORICAL_OWNER_CORROBORATED_FOR_DIAGNOSTIC"
    assert preflight["ownerCrosswalk"] == "NOT_ESTABLISHED"
    assert preflight["canonicalPromotion"] is False and preflight["editionBinding"] == "NOT_ESTABLISHED"
    assert sha((ASSETS / f"mangaall-{COHORT}-reading-lock.json").read_bytes()) == preflight["corpusSha256"]
    assert sha((ASSETS / f"mangaall-{COHORT}-reading-plan.json").read_bytes()) == preflight["planSha256"]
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
        collect = invoke("COLLECT", preflight)
        restore = {}
        stopped = False
        if may_restore(collect):
            adb("shell", "am", "force-stop", APP)
            stopped = not adb("shell", "pidof", APP, check=False).stdout.strip()
            if stopped:
                restore = invoke("RESTORE", preflight, collect["readerInventory"])
        report = verdict(collect, restore, stopped)
        (OUT / "verdict.json").write_bytes(encode(report))
        print("LOVELY_PTBR_CANONICAL|" + report["outcome"] + "|promotions=0")
        print("LOVELY_PTBR_RECEIPT|" + json.dumps(report, sort_keys=True))
        return report["outcome"] == "PASS"
    finally:
        adb("shell", "am", "force-stop", APP, check=False)
        cleanup = adb("shell", "pm", "clear", APP, check=False)
        assert cleanup.returncode == 0 and "Success" in cleanup.stdout


class Tests(unittest.TestCase):
    def setUp(self):
        self.collect = dict(pid=10, phase="COLLECT", readingFacet=FACET, complete=True, processOk=True,
            invalid=0, works=[dict(index=INDEX, catalog=OWNER, status="COLLECTED")],
            acquisition=[dict(index=INDEX, source="MANGADEX")],
            readerInventory=dict(status="VALID", rows=[dict(index=INDEX, source="mangadex",
                hidDigest=HID_DIGEST, outcome="TERMINAL_MAPPED", pages=1, observations=COUNT,
                mapped=COUNT, chapterOneReleaseDigests=[RELEASE])]))
        self.restore = dict(pid=11, phase="RESTORE", readingFacet=FACET, complete=True, processOk=True,
            invalid=0, works=[dict(index=INDEX, catalog=OWNER, status="RESTORED")],
            reader=dict(complete=True, processOk=True, invalid=0,
                works=[dict(index=INDEX, catalog=OWNER, status="FIRST_PAGE_DECODED")],
                releaseEvidence=dict(status="CORRELATED", rows=[dict(index=INDEX, source="mangadex",
                    hidDigest=HID_DIGEST, releaseIdDigest=RELEASE, outcome="FIRST_PAGE_DECODED", inventoryMatch="EXACT")])))

    def test_exact_restart(self):
        self.assertTrue(may_restore(self.collect))
        r = verdict(self.collect, self.restore, True)
        self.assertEqual(r["outcome"], "PASS")
        self.assertFalse(r["canonicalPromotion"])

    def test_other_source_never_restores(self):
        self.collect["acquisition"].append(dict(source="MANGADOT"))
        self.assertFalse(may_restore(self.collect))

    def test_wrong_facet_never_restores(self):
        self.collect["readingFacet"] = "en"
        self.assertFalse(may_restore(self.collect))

    def test_partial_mapping_never_restores(self):
        self.collect["readerInventory"]["rows"][0]["mapped"] = 61
        self.assertFalse(may_restore(self.collect))

    def test_wrong_release(self):
        self.restore["reader"]["releaseEvidence"]["rows"][0]["releaseIdDigest"] = "f" * 64
        self.assertEqual(verdict(self.collect, self.restore, True)["outcome"], "RED")

    def test_same_process(self):
        self.restore["pid"] = self.collect["pid"]
        self.assertEqual(verdict(self.collect, self.restore, True)["outcome"], "RED")

    def test_failed_process(self):
        self.restore["processOk"] = False
        self.assertEqual(verdict(self.collect, self.restore, True)["outcome"], "RED")


if __name__ == "__main__":
    if sys.argv[1:] == ["--selftest"]:
        unittest.main(argv=[sys.argv[0]])
    elif sys.argv[1:] == ["--run"]:
        raise SystemExit(0 if run() else 1)
    else:
        raise SystemExit("expected --selftest or --run")
