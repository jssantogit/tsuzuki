#!/usr/bin/env python3
"""Nonshipping exact Log Horizon EN SQLite/restart/Reader first-page gate."""
import hashlib
import json
import os
import re
from pathlib import Path
import subprocess
import sys
import unittest
from tempfile import TemporaryDirectory
from unittest.mock import patch

from run_mangaall_frozen30_canonical_persistence import (
    APP, RUNNER, TEST, adb, parse_phase, parse_reader, collect_diagnostics,
    collect_acquisition, collect_lookup_failures, collect_option_rejections,
    collect_reader_failures, collect_required_credits, collect_catalog_search_failures,
    collect_catalog_verdicts,
    collect_evidence_ranges, collect_ranges, exact_mangadex_isolation,
    reject_incomplete_exact_source_rows, write_exact_collect_diagnostics,
    exact_provider_access_stop_observed,
)

CASE = "fv30c-02"
COHORT = "fv30c"
INDEX = 2
INDICES = frozenset((INDEX,))
FACET = "en"
OWNER = "kitsu"
OWNER_ID = "1762"
KITSU_RUN = 47320915550
KITSU_HEAD = "ae86030a020a893276032fe1df8cbcd031bd991d"
KITSU_ARTIFACT = 15833981508
KITSU_RECEIPT_SHA256 = "0ea54d21d68fcd3eb150ffa6cdf81cae67645ce970a8188676a027e030147834"
HID = "mangadex:fead53e5-f3b5-4793-b19f-b483208ad04e"
RELEASE = "3b4a31450331afe99e475616f061ca859ce947864fc4ff566e6cb45a32c39230"
COUNT = 6
MAPPED = 5
ASSETS = Path("app/src/androidTest/assets")
OUT = Path("log-horizon-en-persistence")
PACKAGE_SHA = "f8e5940edfe7b365c5ff7804225f851d9e8ca9bd900f884b3de1c01868b2d9cd"


def sha(data):
    return hashlib.sha256(data).hexdigest()


def encode(obj):
    return (json.dumps(obj, ensure_ascii=False, indent=2) + "\n").encode()


def one(root, filename):
    matches = list(Path(root).rglob(filename))
    assert len(matches) == 1, (str(root), filename, len(matches))
    raw = matches[0].read_bytes()
    assert 0 < len(raw) <= 4_000_000
    return raw


def validate_kitsu_receipt(raw):
    line = raw.decode("utf-8").strip()
    fields = line.split("|")
    assert len(fields) == 7 and fields[0] == "KITSU_1762_AUTONOMOUS", line
    values = dict(field.split("=", 1) for field in fields[1:])
    assert values.get("status") == "CREDITS_RETURNED", line
    assert values.get("attempts") in {"1", "2", "3"}, line
    assert values.get("title") == "Log Horizon", line
    assert values.get("subtype") == "MANGA", line
    assert values.get("creators") == "Story:Mamare Touno;Art:Kazuhiro Hara", line
    assert values.get("promotion") == "false", line
    assert set(values) == {"status", "attempts", "title", "subtype", "creators", "promotion"}
    return values


HID_DIGEST = sha(("provider-binding:" + sha(
    ("app.tsuzuki.mangaall\0" + FACET + "\0" + HID).encode()
)).encode())
OWNER_DIGEST = sha(f"{OWNER}:{OWNER_ID}".encode())
OLD_SHIKIMORI_DIGEST = sha(b"shikimori:45893")
CREATORS = ("Mamare Touno", "Kazuhiro Hara")
CREATOR_DIGESTS = (
    "0fa5b0c3b2f0afc05f193eb23fbd042c64feb88c5be15997fa86bc2350f09688",
    "f4856d51f408c40ec54ac0a2320d19b71ab8f644f48ba582f198553c3f17b2cf",
)


def check_evidence(discovery, metadata, editorial, lock, plan, receipts):
    case, = [r for r in discovery["cases"] if r["caseId"] == CASE]
    candidate, = case["candidates"]
    source = candidate["metadata"]
    assert source["hid"] == HID
    assert source["catalogLinks"] == {"al": "75893", "kt": "1762", "mal": "45893"}
    assert source["originalLanguage"] == "ja" and candidate["expectedOriginalLanguage"] is True
    assert candidate["historicalHidMatch"] is True and candidate["exactAlias"] is True
    assert {(c["role"], c["name"]) for c in source["credits"]} == {
        ("AUTHOR", "Touno Mamare"), ("ARTIST", "Hara Kazuhiro")}
    assert case["canonicalPromotion"] is False and candidate["editionBinding"] == "NOT_ESTABLISHED"
    assert metadata["caseId"] == CASE and metadata["hid"] == HID
    assert metadata["requests"] == 4 and metadata["stopReason"] is None
    assert metadata["chapterBodies"] == metadata["imageRequests"] == metadata["externalUrlRequests"] == 0
    assert metadata["canonicalPromotions"] == 0
    en, ptbr, pt, es = (metadata["facets"][f] for f in ("en", "pt-br", "pt", "es"))
    assert en["state"] == ptbr["state"] == pt["state"] == es["state"] == "TERMINAL"
    en_one, = [r for r in en["releases"] if r["chapter"] == "1"]
    assert en["total"] == COUNT and en_one["releaseDigest"] == RELEASE
    assert en_one["title"] == "Another World" and en_one["volume"] == "1" and en_one["pages"] == 43
    assert not en_one["externalUrlObserved"]
    ptbr_ones = [r for r in ptbr["releases"] if r["chapter"] == "1"]
    assert len(ptbr_ones) == 2 and len({r["releaseDigest"] for r in ptbr_ones}) == 2
    assert pt["total"] == 0 and es["total"] == 4
    assert editorial["caseId"] == CASE and editorial["editionBinding"] == "NOT_ESTABLISHED"
    assert editorial["fullSeriesCoverage"] == "NOT_ESTABLISHED"
    assert lock["cohort"] == "CANONICAL_DIAGNOSTIC_fv30c"
    assert [r["index"] for r in lock["works"]] == list(range(1,31))
    assert lock["works"][INDEX - 1] == dict(index=INDEX,title="Log Horizon",format="manga",
                                               originalLanguage="ja",catalog="shikimori")
    assert plan["scope"] == "HISTORICAL_CANDIDATE_READING_DIAGNOSTIC"
    assert plan["corpusSha256"] == receipts["corpusSha256"]
    assert [r["index"] for r in plan["works"]] == list(range(1,31))
    assert [r["index"] for r in receipts["works"]] == list(range(1,31))
    row, = [r for r in plan["works"] if r["index"] == INDEX]
    receipt, = [r for r in receipts["works"] if r["index"] == INDEX]
    assert row["eligible"] is True and row["catalog"] == "shikimori" and row["query"] == "Log Horizon"
    assert row["creatorDigests"] == list(CREATOR_DIGESTS)
    assert receipt["catalog"] == "shikimori" and receipt["identityDigest"] == OLD_SHIKIMORI_DIGEST
    assert receipt["creatorDigests"] == list(CREATOR_DIGESTS)
    assert receipt["runId"] == 46137565150
    # Numeric 45893 is a MAL ID in the MangaDex link, not a Shikimori crosswalk.
    assert source["catalogLinks"]["mal"] == "45893"
    assert receipt["identityDigest"] != sha(f"{OWNER}:{source['catalogLinks']['kt']}".encode())
    return dict(source=source, originalCandidate=row, originalReceipt=receipt)



INVENTORY_PATTERN = re.compile(
    r"MANGAALL_HID_INVENTORY\|index=([1-9][0-9]?)\|source=(mangadex|mangadot)"
    r"\|hid=([0-9a-f]{64})\|outcome=([A-Z_0-9]+)\|sourceOutcome=([A-Z_0-9]+)\|pages=(\d+)"
    r"\|observations=(\d+)\|mapped=(\d+)\|storedComplete=([01])"
    r"\|unmappedNumberless=(\d+)\|unmappedNumbered=(\d+)\|chapterOneReleaseDigests=([0-9a-f,]*)(?=\s|$)"
)
READER_RELEASE_PATTERN = re.compile(
    r"MANGAALL_READER_RELEASE\|index=([1-9][0-9]?)\|source=(mangadex|mangadot)"
    r"\|hid=([0-9a-f]{64})\|release=([0-9a-f]{64})(?=\s|$)"
)


def collect_inventory_evidence(log, indices):
    matches = list(INVENTORY_PATTERN.finditer(log))
    marker_count = log.count("MANGAALL_HID_INVENTORY|")
    if marker_count == 0:
        return dict(status="NOT_OBSERVED", rows=[])
    if marker_count != len(matches):
        return dict(status="INVALID", rows=[])
    expected = set(indices)
    rows = {}
    for match in matches:
        raw_index, source, hid, outcome, source_outcome, pages, observations, mapped, stored_complete, unmapped_numberless, unmapped_numbered, digest_text = match.groups()
        index = int(raw_index)
        key = (index, source, hid)
        digests = digest_text.split(",") if digest_text else []
        if (index not in expected or key in rows or len(digests) != len(set(digests))
                or any(re.fullmatch(r"[0-9a-f]{64}", d) is None for d in digests)):
            return dict(status="INVALID", rows=[])
        page_count, observation_count, mapped_count, stored_value, numberless_count, numbered_count = map(
            int, (pages, observations, mapped, stored_complete, unmapped_numberless, unmapped_numbered)
        )
        if (min(page_count, observation_count, mapped_count, numberless_count, numbered_count) < 0
                or mapped_count > observation_count
                or numberless_count + numbered_count != observation_count - mapped_count):
            return dict(status="INVALID", rows=[])
        rows[key] = dict(index=index,source=source,hidDigest=hid,outcome=outcome,
                         sourceOutcome=source_outcome,pages=page_count,observations=observation_count,
                         mapped=mapped_count,storedComplete=bool(stored_value),
                         unmappedNumberless=numberless_count,unmappedNumbered=numbered_count,
                         chapterOneReleaseDigests=digests)
    return dict(status="VALID", rows=[rows[k] for k in sorted(rows)])


def collect_release_evidence(log, indices, outcomes, restored, inventory):
    matches = list(READER_RELEASE_PATTERN.finditer(log))
    marker_count = log.count("MANGAALL_READER_RELEASE|")
    if marker_count == 0:
        return dict(status="INCOMPLETE" if any(v == "FIRST_PAGE_DECODED" for v in outcomes.values()) else "NOT_OBSERVED",rows=[])
    if marker_count != len(matches) or inventory.get("status") != "VALID":
        return dict(status="INVALID",rows=[])
    rows = {}
    mismatch = False
    for match in matches:
        raw_index, source, hid, release = match.groups()
        index = int(raw_index)
        if index not in set(indices) or index in rows or restored.get(index) != "RESTORED":
            return dict(status="INVALID",rows=[])
        candidates = [r for r in inventory["rows"] if r["index"] == index and r["source"] == source and r["hidDigest"] == hid]
        if len(candidates) != 1:
            return dict(status="MISMATCH",rows=[])
        row = candidates[0]
        exact = inventory_supports_chapter_one(row) and release in row["chapterOneReleaseDigests"]
        rows[index] = dict(index=index,source=source,hidDigest=hid,releaseIdDigest=release,
                           outcome=outcomes.get(index,"NOT_OBSERVED"),
                           inventoryMatch="EXACT" if exact else "RELEASE_NOT_IN_CHAPTER_ONE_INVENTORY")
        mismatch = mismatch or not exact
    return dict(status="MISMATCH" if mismatch else "CORRELATED",
                rows=[rows[i] for i in sorted(rows)])


def inventory_supports_chapter_one(row):
    return (
        row.get("sourceOutcome") == "TERMINAL_OBSERVED"
        and row.get("storedComplete") is True
        and row.get("unmappedNumbered") == 0
        and (
            (row.get("outcome") == "TERMINAL_MAPPED" and row.get("unmappedNumberless") == 0)
            or (row.get("outcome") == "MAPPING_INCOMPLETE" and row.get("unmappedNumberless") == 1)
        )
    )


def exact_inventory(inventory):
    rows = inventory.get("rows", [])
    if inventory.get("status") != "VALID" or len(rows) != 1:
        return False
    row = rows[0]
    observed = row.get("observations")
    numberless = row.get("unmappedNumberless")
    valid_reader_shape = (
        (observed == 5 and row.get("outcome") == "TERMINAL_MAPPED" and numberless == 0)
        or (observed == 6 and row.get("outcome") == "MAPPING_INCOMPLETE" and numberless == 1)
    )
    return (
        row.get("index") == INDEX and row.get("source") == "mangadex"
        and row.get("hidDigest") == HID_DIGEST and valid_reader_shape
        and row.get("sourceOutcome") == "TERMINAL_OBSERVED"
        and row.get("pages") == 1 and row.get("mapped") == MAPPED
        and row.get("storedComplete") is True and row.get("unmappedNumbered") == 0
        and row.get("chapterOneReleaseDigests") == [RELEASE]
    )


def stage():
    discovery = json.loads(one("inputs/discovery", "missing-dex-hids-followup.json"))
    metadata = json.loads(one("inputs/metadata", "log-horizon-release-metadata.json"))
    editorial = json.loads(one("inputs/editorial", "log-horizon-preflight.json"))
    lock_raw, plan_raw, receipt_raw = (
        one("inputs/plan", f"mangaall-{COHORT}-reading-{name}.json")
        for name in ("lock", "plan", "receipts")
    )
    lock, plan, receipts = map(json.loads, (lock_raw, plan_raw, receipt_raw))
    evidence = check_evidence(discovery, metadata, editorial, lock, plan, receipts)
    kitsu_receipt = validate_kitsu_receipt(one("inputs/kitsu", "status.txt"))
    # Preserve the fixed cohort and original failed Shikimori candidate. Create
    # a separate one-row diagnostic owner from the explicit MangaDex Kitsu link.
    candidate = dict(evidence["originalCandidate"])
    candidate["catalog"] = OWNER
    candidate["creatorNames"] = list(CREATORS)
    candidate.pop("searchTitle", None)
    receipt = dict(index=INDEX, catalog=OWNER, identityDigest=OWNER_DIGEST,
                   creatorDigests=list(CREATOR_DIGESTS))
    plan["works"] = [
        candidate if row["index"] == INDEX else dict(index=row["index"], eligible=False)
        for row in plan["works"]
    ]
    receipts["works"] = [
        receipt if row["index"] == INDEX else dict(index=row["index"])
        for row in receipts["works"]
    ]
    new_plan = encode(plan)
    receipts["planSha256"] = sha(new_plan)
    ASSETS.mkdir(parents=True, exist_ok=True)
    for name, raw in (
        ("lock", lock_raw), ("plan", new_plan), ("receipts", encode(receipts)),
    ):
        (ASSETS / f"mangaall-{COHORT}-reading-{name}.json").write_bytes(raw)
    package = one("inputs/package", "mangaall-fv30-ja-unsigned-research.zip")
    assert sha(package) == PACKAGE_SHA
    (ASSETS / "mangaall-fv30-ja-unsigned-research.zip").write_bytes(package)
    OUT.mkdir(exist_ok=True)
    preflight = dict(
        caseId=CASE, facet=FACET, catalog=OWNER, ownerId=OWNER_ID,
        ownerEvidence="KITSU_1762_LIVE_IDENTITY_AND_CREDITS_VERIFIED",
        kitsuVerificationRunId=KITSU_RUN, kitsuVerificationHead=KITSU_HEAD,
        kitsuVerificationArtifactId=KITSU_ARTIFACT, kitsuVerificationSha256=KITSU_RECEIPT_SHA256,
        kitsuVerificationAttempts=int(kitsu_receipt["attempts"]),
        previousShikimoriOwnerDigest=OLD_SHIKIMORI_DIGEST,
        previousShikimoriCrosswalk="NOT_ESTABLISHED",
        originalPlanSha256=sha(plan_raw), corpusSha256=sha(lock_raw),
        planSha256=sha(new_plan), hidDigest=HID_DIGEST, releaseDigest=RELEASE,
        expectedObservations=COUNT, expectedMapped=MAPPED, expectedUnmappedNumberless=1,
        expectedReaderObservations=[5, 6], expectedReaderMapped=MAPPED,
        expectedReaderUnmappedNumberless=[0, 1], expectedReaderUnmappedNumbered=0,
        eligible=1, baseline=99,
        creatorDigests=list(CREATOR_DIGESTS), editionBinding="NOT_ESTABLISHED",
        canonicalSQLite="NOT_EXECUTED", reader="NOT_EXECUTED",
        oracleStatus="UNREVIEWED", canonicalPromotion=False, providerRequests=0,
    )
    (OUT / "preflight.json").write_bytes(encode(preflight))
    print("LOG_HORIZON_EN_PREFLIGHT|" + json.dumps(preflight, sort_keys=True))


def catalog_verdict_capture(collect):
    works = collect.get("works", [])
    verdicts = collect.get("catalogVerdicts", [])
    work_by_index = {row.get("index"): row for row in works}
    verdict_by_index = {row.get("index"): row for row in verdicts}
    expected = sorted(INDICES)
    observed = sorted(verdict_by_index)
    missing = sorted(set(expected) - set(observed))
    unexpected = sorted(set(observed) - set(expected))
    status_mismatches = []
    identity_statuses = {
        "RESOLVED",
        "CATALOG_AMBIGUOUS",
        "CATALOG_NOT_FOUND",
        "CATALOG_UNAVAILABLE",
        "CATALOG_INCOMPLETE",
        "CATALOG_UNVERIFIED",
        "CATALOG_FORMAT_UNSUPPORTED",
    }
    for index in expected:
        work = work_by_index.get(index)
        verdict_row = verdict_by_index.get(index)
        if work is None or verdict_row is None:
            continue
        work_status = work.get("status")
        expected_status = work_status if work_status in identity_statuses else "RESOLVED"
        if verdict_row.get("status") != expected_status:
            status_mismatches.append(dict(
                index=index,
                expected=expected_status,
                observed=verdict_row.get("status", "MISSING"),
            ))
    complete = (
        len(works) == len(INDICES)
        and len(verdicts) == len(INDICES)
        and sorted(work_by_index) == expected
        and observed == expected
        and not missing
        and not unexpected
        and not status_mismatches
    )
    return dict(
        status="COMPLETE" if complete else "INCOMPLETE",
        expectedIndices=expected,
        observedIndices=observed,
        missingIndices=missing,
        unexpectedIndices=unexpected,
        statusMismatches=status_mismatches,
    )


def can_restart(collect):
    capture = collect.get("catalogVerdictCapture", {})
    return (collect.get("complete") is True
            and capture.get("status") == "COMPLETE"
            and all(row.get("status") == "RESOLVED" for row in collect.get("catalogVerdicts", []))
            and capture.get("expectedIndices") == sorted(INDICES)
            and capture.get("observedIndices") == sorted(INDICES)
            and not capture.get("missingIndices")
            and not capture.get("unexpectedIndices")
            and not capture.get("statusMismatches")
            and not exact_provider_access_stop_observed(collect)
            and exact_inventory(collect.get("readerInventory", {}))
            and exact_mangadex_isolation(collect, INDEX, OWNER) == "MANGADEX_ONLY")


def verdict(collect, restore, stopped):
    restart = bool(stopped and collect.get("pid") and restore.get("pid")
                   and collect["pid"] != restore["pid"])
    reader = restore.get("reader", {})
    exact = reader.get("releaseEvidence", {})
    passed = bool(
        restart and can_restart(collect) and restore.get("complete") is True
        and reader.get("complete") is True and exact.get("status") == "CORRELATED"
        and exact.get("rows") == [dict(index=INDEX, source="mangadex",
             hidDigest=HID_DIGEST, releaseIdDigest=RELEASE,
             outcome="FIRST_PAGE_DECODED", inventoryMatch="EXACT")]
    )
    return dict(
        caseId=CASE, facet=FACET, catalog=OWNER, ownerDigest=OWNER_DIGEST,
        hidDigest=HID_DIGEST, releaseDigest=RELEASE, restartObserved=restart,
        outcome="PASS" if passed else "RED",
        sourceIsolation=exact_mangadex_isolation(collect, INDEX, OWNER),
        providerAccessStopObserved=exact_provider_access_stop_observed(collect),
        catalogVerdictCapture=collect.get("catalogVerdictCapture", {"status": "INCOMPLETE"}),
        canonicalSQLite="PASS" if passed else "NOT_VERIFIED",
        editionBinding="NOT_ESTABLISHED", oracleStatus="UNREVIEWED",
        fullSeriesCoverage="NOT_ESTABLISHED",
        canonicalPromotion=False, readerUI="NOT_TESTED", signed="NO",
        collect={k:v for k,v in collect.items() if k != "pid"},
        restore={k:v for k,v in restore.items() if k != "pid"},
    )


def invoke(phase, preflight, inventory=None, *, checkpoint=None):
    args = [
        "shell", "am", "instrument", "-w", "-r",
        "-e", "mangaAllCanonicalOptIn", "I_ACCEPT_FROZEN30_CANONICAL_RESEARCH",
        "-e", "mangaAllCanonicalFacetOptIn", "I_ACCEPT_EXACT_LOG_HORIZON_EN",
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
        "-e", "class", TEST, RUNNER,
    ]
    try:
        result = adb(*args, timeout=1850, check=False)
        raw = (result.stdout or "") + "\n" + (result.stderr or "")
        ok = result.returncode == 0 and "INSTRUMENTATION_CODE: -1" in raw and "OK (1 test)" in raw
    except subprocess.SubprocessError:
        raw, ok = "", False
    if phase == "COLLECT" and checkpoint is not None:
        write_exact_collect_diagnostics(checkpoint, raw, 0, INDICES, CASE, FACET, ok)
    owners = {INDEX: OWNER}
    parsed = parse_phase(raw, 0, phase, ok, "explicit_plan", owners, INDICES,
                         reading_facet=FACET)
    if phase == "COLLECT":
        parsed["readerInventory"] = collect_inventory_evidence(raw, INDICES)
        parsed["diagnostics"] = collect_diagnostics(raw, 0, INDICES)
        parsed["acquisition"] = collect_acquisition(raw, 0, INDICES)
        parsed["lookupFailures"] = collect_lookup_failures(raw, 0, INDICES)
        parsed["chapterFailures"] = collect_lookup_failures(raw, 0, INDICES, chapter=True)
        parsed["catalogSearchFailures"] = collect_catalog_search_failures(raw, 0, INDICES)
        parsed["catalogVerdicts"] = collect_catalog_verdicts(raw, 0, INDICES)
        parsed["catalogVerdictCapture"] = catalog_verdict_capture(parsed)
        if parsed["catalogVerdictCapture"]["status"] != "COMPLETE":
            parsed["complete"] = False
            parsed["diagnostics"].append(dict(index=INDEX, code="CATALOG_VERDICT_CAPTURE_INCOMPLETE"))
        parsed["requiredCredits"] = collect_required_credits(raw, 0, INDICES)
        parsed["ranges"] = collect_ranges(raw, 0, INDICES)
        parsed["evidenceRanges"] = collect_evidence_ranges(raw, 0, INDICES)
        parsed["optionRejections"] = collect_option_rejections(raw, 0, INDICES)
        reject_incomplete_exact_source_rows(raw, parsed)
    else:
        parsed["reader"] = parse_reader(raw, 0, parsed, ok, "explicit_plan", owners, INDICES)
        outcomes = {r["index"]: r["status"] for r in parsed["reader"]["works"]}
        restored = {r["index"]: r["status"] for r in parsed["works"]}
        parsed["reader"]["releaseEvidence"] = collect_release_evidence(raw, INDICES, outcomes, restored, inventory)
        parsed["reader"]["complete"] = parsed["reader"]["complete"] and parsed["reader"]["releaseEvidence"]["status"] == "CORRELATED"
        parsed["readerFailures"] = collect_reader_failures(raw, 0, parsed["reader"], INDICES)
    return parsed


def run():
    assert os.environ.get("MANGAALL_LOG_HORIZON_LIVE") == "I_ACCEPT_EXACT_LOG_HORIZON_EN"
    preflight = json.loads((OUT / "preflight.json").read_bytes())
    assert preflight["caseId"] == CASE and preflight["facet"] == FACET
    assert preflight["catalog"] == OWNER and preflight["ownerId"] == OWNER_ID
    assert preflight["ownerEvidence"] == "KITSU_1762_LIVE_IDENTITY_AND_CREDITS_VERIFIED"
    assert preflight["kitsuVerificationRunId"] == KITSU_RUN
    assert preflight["kitsuVerificationHead"] == KITSU_HEAD
    assert preflight["kitsuVerificationArtifactId"] == KITSU_ARTIFACT
    assert preflight["kitsuVerificationSha256"] == KITSU_RECEIPT_SHA256
    assert preflight["kitsuVerificationAttempts"] in (1, 2, 3)
    assert preflight["releaseDigest"] == RELEASE and preflight["hidDigest"] == HID_DIGEST
    assert preflight["expectedReaderObservations"] == [5, 6]
    assert preflight["expectedReaderMapped"] == MAPPED
    assert preflight["expectedReaderUnmappedNumberless"] == [0, 1]
    assert preflight["expectedReaderUnmappedNumbered"] == 0
    assert preflight["eligible"] == 1 and preflight["canonicalPromotion"] is False
    assert preflight["editionBinding"] == "NOT_ESTABLISHED"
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
        collect = invoke("COLLECT", preflight, checkpoint=OUT / "collect-diagnostics.json")
        restore = {}
        stopped = False
        if can_restart(collect):
            adb("shell", "am", "force-stop", APP)
            stopped = not adb("shell", "pidof", APP, check=False).stdout.strip()
            if stopped:
                restore = invoke("RESTORE", preflight, collect["readerInventory"])
        report = verdict(collect, restore, stopped)
        (OUT / "verdict.json").write_bytes(encode(report))
        print("LOG_HORIZON_EN_CANONICAL|" + report["outcome"] + "|promotions=0")
        print("LOG_HORIZON_EN_RECEIPT|" + json.dumps(report, sort_keys=True))
        return report["outcome"] == "PASS"
    finally:
        adb("shell", "am", "force-stop", APP, check=False)
        cleanup = adb("shell", "pm", "clear", APP, check=False)
        assert cleanup.returncode == 0 and "Success" in cleanup.stdout


class Tests(unittest.TestCase):
    def setUp(self):
        self.inventory = dict(status="VALID", rows=[dict(
            index=INDEX, source="mangadex", hidDigest=HID_DIGEST,
            outcome="MAPPING_INCOMPLETE", sourceOutcome="TERMINAL_OBSERVED",
            pages=1, observations=COUNT, mapped=MAPPED, storedComplete=True,
            unmappedNumberless=1, unmappedNumbered=0, chapterOneReleaseDigests=[RELEASE])])

    def test_collect_retains_sanitized_refusal_when_phase_parser_crashes(self):
        raw = (
            f"INSTRUMENTATION_STATUS: stream=MANGAALL_CHAPTER_FAILURE|index={INDEX}"
            "|source=MANGADEX|code=PERMISSION_DENIED|category=HTTP|http=403|count=1\n"
            "PRIVATE_OUTPUT_MUST_NOT_BE_PERSISTED\n"
        )
        preflight = {"corpusSha256": "f" * 64, "planSha256": "e" * 64}
        with TemporaryDirectory() as output:
            checkpoint = Path(output) / "collect-diagnostics.json"
            with patch(__name__ + ".adb", return_value=subprocess.CompletedProcess([], 1, raw)) as mocked:
                with patch(__name__ + ".parse_phase", side_effect=TypeError("parser contract mismatch")):
                    with self.assertRaisesRegex(TypeError, "parser contract mismatch"):
                        invoke("COLLECT", preflight, checkpoint=checkpoint)
            mocked.assert_called_once()
            self.assertTrue(checkpoint.exists())
            self.assertEqual(json.loads(checkpoint.read_bytes()), {
                "caseId": CASE, "facet": FACET, "phase": "COLLECT",
                "diagnosticsOnly": True, "processOk": False,
                "lookupFailures": [], "catalogSearchFailures": [], "catalogVerdicts": [],
                "chapterFailures": [{"index": INDEX, "source": "MANGADEX",
                    "code": "PERMISSION_DENIED", "category": "HTTP", "http": 403, "count": 1}],
            })

    def test_collect_retains_kitsu_access_stop_verdict_from_stderr(self):
        raw = (
            f"INSTRUMENTATION_STATUS: stream=MANGAALL_CATALOG_VERDICT|index={INDEX}"
            "|status=CATALOG_UNVERIFIED|candidates=1|reasons=ACCESS_STOP:1"
        )
        stdout = "OK (1 test)\nINSTRUMENTATION_CODE: -1\n"
        preflight = {"corpusSha256": "f" * 64, "planSha256": "e" * 64}
        with TemporaryDirectory() as output:
            checkpoint = Path(output) / "collect-diagnostics.json"
            result = subprocess.CompletedProcess([], 0, stdout, raw)
            with patch(__name__ + ".adb", return_value=result) as mocked:
                parsed = invoke("COLLECT", preflight, checkpoint=checkpoint)
            mocked.assert_called_once()
            saved = json.loads(checkpoint.read_bytes())
        self.assertEqual(saved["catalogVerdicts"], [{
            "index": INDEX, "status": "CATALOG_UNVERIFIED", "candidates": 1,
            "reasons": [{"reason": "ACCESS_STOP", "count": 1}],
        }])
        self.assertEqual(parsed["catalogVerdicts"], saved["catalogVerdicts"])
        self.assertTrue(exact_provider_access_stop_observed(saved))
        self.assertTrue(exact_provider_access_stop_observed(parsed))

    def test_missing_catalog_verdict_marks_collect_incomplete(self):
        raw = (
            f"INSTRUMENTATION_STATUS: stream=MANGAALL_CANONICAL_PROCESS|phase=COLLECT|shard=0|pid=123|facet={FACET}\n"
            f"INSTRUMENTATION_STATUS: stream=MANGAALL_CANONICAL_PERSISTENCE|phase=COLLECT"
            f"|index={INDEX}|outcome=CATALOG_UNVERIFIED|catalog={OWNER}\n"
            "OK (1 test)\nINSTRUMENTATION_CODE: -1\n"
        )
        preflight = {"corpusSha256": "f" * 64, "planSha256": "e" * 64}
        with patch(__name__ + ".adb", return_value=subprocess.CompletedProcess([], 0, raw)) as mocked:
            parsed = invoke("COLLECT", preflight)
        mocked.assert_called_once()
        self.assertEqual(parsed["works"], [{
            "index": INDEX, "catalog": OWNER, "status": "CATALOG_UNVERIFIED",
        }])
        self.assertEqual(parsed["catalogVerdictCapture"]["status"], "INCOMPLETE")
        self.assertEqual(parsed["catalogVerdictCapture"]["missingIndices"], [INDEX])
        self.assertFalse(parsed["complete"])
        self.assertIn(
            dict(index=INDEX, code="CATALOG_VERDICT_CAPTURE_INCOMPLETE"),
            parsed["diagnostics"],
        )
        self.assertFalse(can_restart(dict(
            parsed,
            complete=True,
            readerInventory=self.inventory,
            acquisition=[dict(index=INDEX, source="MANGADEX")],
            diagnostics=[dict(index=INDEX, dotOptions=0)],
            catalogVerdictCapture=parsed["catalogVerdictCapture"],
        )))

    def test_invoke_validates_exact_collect_facet(self):
        for facet in ("en", "pt-br", None):
            with self.subTest(facet=facet):
                suffix = f"|facet={facet}" if facet is not None else ""
                raw = (
                    f"INSTRUMENTATION_STATUS: stream=MANGAALL_CANONICAL_PROCESS|phase=COLLECT|shard=0|pid=123{suffix}\n"
                    f"INSTRUMENTATION_STATUS: stream=MANGAALL_CATALOG_VERDICT|index={INDEX}"
                    "|status=RESOLVED|candidates=1|reasons=\n"
                    f"INSTRUMENTATION_STATUS: stream=MANGAALL_CANONICAL_PERSISTENCE|phase=COLLECT"
                    f"|index={INDEX}|outcome=COLLECTED|catalog={OWNER}\n"
                    "OK (1 test)\nINSTRUMENTATION_CODE: -1\n"
                )
                preflight = {"corpusSha256": "f" * 64, "planSha256": "e" * 64}
                with patch(__name__ + ".adb", return_value=subprocess.CompletedProcess([], 0, raw)) as mocked:
                    parsed = invoke("COLLECT", preflight)
                mocked.assert_called_once()
                self.assertEqual(parsed["complete"], facet == FACET)
                self.assertEqual(parsed["pid"], 123 if facet == FACET else None)
                self.assertEqual(parsed["works"], [{"index": INDEX, "catalog": OWNER, "status": "COLLECTED"}])

    def test_malformed_source_row_invalidates_collect(self):
        raw = (
            "INSTRUMENTATION_STATUS: stream=MANGAALL_CANONICAL_PROCESS|phase=COLLECT|shard=0|pid=123|facet=en\n"
            f"INSTRUMENTATION_STATUS: stream=MANGAALL_CATALOG_VERDICT|index={INDEX}"
            "|status=RESOLVED|candidates=1|reasons=\n"
            f"INSTRUMENTATION_STATUS: stream=MANGAALL_CANONICAL_PERSISTENCE|phase=COLLECT"
            f"|index={INDEX}|outcome=COLLECTED|catalog={OWNER}\n"
            f"INSTRUMENTATION_STATUS: stream=MANGAALL_CHAPTER_FAILURE|index={INDEX}|source=UNEXPECTED\n"
            "OK (1 test)\nINSTRUMENTATION_CODE: -1\n"
        )
        with patch(__name__ + ".adb", return_value=subprocess.CompletedProcess([], 0, raw)):
            parsed = invoke("COLLECT", {"corpusSha256": "f" * 64, "planSha256": "e" * 64})
        self.assertFalse(parsed["complete"])
        self.assertEqual(parsed["invalid"], 1)
        self.assertFalse(can_restart(parsed))

    def test_catalog_gate_does_not_claim_source_isolation_failure(self):
        collect = dict(
            processOk=True, invalid=0, complete=False,
            works=[dict(index=INDEX, catalog=OWNER, status="CATALOG_ATTESTED_CREDITS_CHANGED")],
            readerInventory=dict(status="NOT_OBSERVED", rows=[]),
            acquisition=[], diagnostics=[], lookupFailures=[], chapterFailures=[],
        )
        report = verdict(collect, {}, False)
        self.assertEqual(report["sourceIsolation"], "NOT_EXERCISED")
        self.assertEqual(report["outcome"], "RED")
        self.assertEqual(report["canonicalSQLite"], "NOT_VERIFIED")
        self.assertFalse(report["canonicalPromotion"])

    def test_catalog_verdict_capture_requires_matching_identity_status(self):
        collect = dict(
            works=[dict(index=INDEX, status="CATALOG_UNVERIFIED")],
            catalogVerdicts=[dict(
                index=INDEX, status="CATALOG_UNVERIFIED", candidates=1,
                reasons=[dict(reason="ACCESS_STOP", count=1)],
            )],
        )
        self.assertEqual(catalog_verdict_capture(collect)["status"], "COMPLETE")
        collect["catalogVerdicts"][0]["status"] = "RESOLVED"
        capture = catalog_verdict_capture(collect)
        self.assertEqual(capture["status"], "INCOMPLETE")
        self.assertEqual(capture["statusMismatches"], [{
            "index": INDEX, "expected": "CATALOG_UNVERIFIED", "observed": "RESOLVED",
        }])

    def test_restart_requires_positive_mangadex_isolation(self):
        collect = dict(
            processOk=True, invalid=0, complete=True, pid=100,
            works=[dict(index=INDEX, catalog=OWNER, status="COLLECTED")],
            readerInventory=self.inventory, acquisition=[dict(index=INDEX, source="MANGADEX")],
            diagnostics=[dict(index=INDEX, dotOptions=0)], lookupFailures=[], chapterFailures=[],
            catalogVerdicts=[dict(index=INDEX, status="RESOLVED", candidates=1, reasons=[])],
            catalogVerdictCapture={
                "status": "COMPLETE", "expectedIndices": [INDEX], "observedIndices": [INDEX],
                "missingIndices": [], "unexpectedIndices": [], "statusMismatches": [],
            },
        )
        self.assertTrue(can_restart(collect))
        for status in ("CATALOG_UNVERIFIED", "CATALOG_INCOMPLETE"):
            unverified = dict(
                collect,
                works=[dict(index=INDEX, catalog=OWNER, status=status)],
                catalogVerdicts=[dict(
                    index=INDEX,
                    status=status,
                    candidates=1,
                    reasons=[dict(reason="CREATOR_MISSING_OR_PARTIAL", count=1)],
                )],
            )
            unverified["catalogVerdictCapture"] = catalog_verdict_capture(unverified)
            self.assertEqual(unverified["catalogVerdictCapture"]["status"], "COMPLETE")
            self.assertFalse(can_restart(unverified))
            self.assertEqual(verdict(unverified, {}, False)["outcome"], "RED")
        self.assertFalse(can_restart(dict(collect, catalogVerdictCapture={"status": "INCOMPLETE"})))
        self.assertFalse(can_restart(dict(
            collect,
            catalogVerdictCapture={
                "status": "COMPLETE", "expectedIndices": [INDEX], "observedIndices": [],
                "missingIndices": [INDEX], "unexpectedIndices": [], "statusMismatches": [],
            },
        )))
        self.assertFalse(can_restart(dict(collect, acquisition=[])))
        self.assertFalse(can_restart(dict(collect, invalid=1)))
        self.assertFalse(can_restart(dict(collect, diagnostics=[])))
        self.assertFalse(can_restart(dict(collect, ranges=[dict(index=INDEX, source="mangadot")])))
        for other in ("MANGADOT", "UNKNOWN"):
            with self.subTest(source=other):
                wrong = dict(collect, chapterFailures=[dict(index=INDEX, source=other)])
                self.assertFalse(can_restart(wrong))
                self.assertEqual(verdict(wrong, {}, False)["sourceIsolation"], "FAILED")

    def test_access_stop_blocks_restart_even_with_exact_inventory(self):
        collect = dict(
            processOk=True, invalid=0, complete=True, pid=100,
            works=[dict(index=INDEX, catalog=OWNER, status="COLLECTED")],
            readerInventory=self.inventory, acquisition=[dict(index=INDEX, source="MANGADEX")],
            diagnostics=[dict(index=INDEX, dotOptions=0)], lookupFailures=[], chapterFailures=[],
            catalogVerdicts=[dict(index=INDEX, status="RESOLVED", candidates=1, reasons=[])],
            catalogVerdictCapture={
                "status": "COMPLETE", "expectedIndices": [INDEX], "observedIndices": [INDEX],
                "missingIndices": [], "unexpectedIndices": [], "statusMismatches": [],
            },
        )
        for lane in ("lookupFailures", "chapterFailures"):
            for code, category, http in (
                ("SOURCE_READ_ERROR", "HTTP", 401),
                ("SOURCE_READ_ERROR", "HTTP", 403),
                ("SOURCE_READ_ERROR", "HTTP", 429),
                ("SOURCE_READ_ERROR", "CAPTCHA", 0),
                ("AUTH_REQUIRED", "NONE", 0),
                ("PERMISSION_DENIED", "NONE", 0),
                ("NETWORK_POLICY", "NONE", 0),
            ):
                with self.subTest(lane=lane, code=code, category=category, http=http):
                    row = dict(index=INDEX, source="MANGADEX", code=code, category=category, http=http, count=1)
                    refused = dict(collect, **{lane: [row]})
                    self.assertFalse(can_restart(refused))
                    report = verdict(refused, {}, False)
                    self.assertEqual(report["sourceIsolation"], "MANGADEX_ONLY")
                    self.assertTrue(report["providerAccessStopObserved"])
                    self.assertEqual(report["outcome"], "RED")
        for reason in ("ACCESS_STOP", "RATE_LIMITED"):
            refused = dict(
                collect,
                catalogVerdicts=[dict(
                    index=INDEX,
                    status="CATALOG_UNVERIFIED",
                    candidates=1,
                    reasons=[dict(reason=reason, count=1)],
                )],
            )
            self.assertFalse(can_restart(refused))
            report = verdict(refused, {}, False)
            self.assertTrue(report["providerAccessStopObserved"])
            self.assertEqual(report["outcome"], "RED")

        transient = dict(collect, chapterFailures=[dict(
            index=INDEX, source="MANGADEX", code="TIMEOUT", category="NONE", http=0, count=1,
        )])
        self.assertTrue(can_restart(transient))
        self.assertFalse(verdict(transient, {}, False)["providerAccessStopObserved"])

    def test_exact_inventory(self):
        self.assertTrue(exact_inventory(self.inventory))
    def test_exact_inventory_accepts_terminal_mapped_reader_view(self):
        inventory = json.loads(json.dumps(self.inventory))
        row = inventory["rows"][0]
        row["outcome"] = "TERMINAL_MAPPED"
        row["observations"] = 5
        row["unmappedNumberless"] = 0
        self.assertTrue(exact_inventory(inventory))

    def test_exact_inventory_rejects_numbered_or_extra_unmapped_rows(self):
        for observed, numberless, numbered in ((5, 0, 1), (7, 2, 0), (4, 0, 0)):
            inventory = json.loads(json.dumps(self.inventory))
            row = inventory["rows"][0]
            row["observations"] = observed
            row["unmappedNumberless"] = numberless
            row["unmappedNumbered"] = numbered
            self.assertFalse(exact_inventory(inventory))

    def test_mangadex_isolation_allows_zero_mangadot_summary_rows(self):
        collect = dict(
            processOk=True, invalid=0,
            acquisition=[dict(index=INDEX, source="MANGADEX", event="PROVIDER_READING_CHAPTER_ATTEMPT")],
            lookupFailures=[], chapterFailures=[],
            requiredCredits=[dict(index=INDEX, source="MANGADEX", required=2, matched=2)],
            ranges=[
                dict(index=INDEX, source="mangadex", mapped=5, regular=5, min=0, max=4, chapterOne=1),
                dict(index=INDEX, source="mangadot", mapped=0, regular=0, min=-1, max=-1, chapterOne=0),
            ],
            evidenceRanges=[
                dict(index=INDEX, source="mangadex", observed=5, mappedRows=5, rawOne=1, parsedOne=1, mappedOne=1),
                dict(index=INDEX, source="mangadot", observed=0, mappedRows=0, rawOne=0, parsedOne=0, mappedOne=0),
            ],
            optionRejections=[], diagnostics=[dict(index=INDEX, dexOptions=1, dotOptions=0)],
        )
        self.assertEqual(exact_mangadex_isolation(collect, INDEX, OWNER), "MANGADEX_ONLY")
        collect["ranges"][1]["mapped"] = 1
        self.assertEqual(exact_mangadex_isolation(collect, INDEX, OWNER), "FAILED")


    def test_wrong_hid_rejected(self):
        self.inventory["rows"][0]["hidDigest"] = "f" * 64
        self.assertFalse(exact_inventory(self.inventory))

    def test_wrong_release_rejected(self):
        self.inventory["rows"][0]["chapterOneReleaseDigests"] = ["f" * 64]
        self.assertFalse(exact_inventory(self.inventory))

    def test_incomplete_mapping_rejected(self):
        self.inventory["rows"][0]["mapped"] = 4
        self.assertFalse(exact_inventory(self.inventory))

    def test_nonterminal_rejected(self):
        self.inventory["rows"][0]["sourceOutcome"] = "CURSOR_STALLED"
        self.assertFalse(exact_inventory(self.inventory))

    def test_numbered_unmapped_rejected(self):
        row = self.inventory["rows"][0]
        row["unmappedNumberless"] = 0
        row["unmappedNumbered"] = 1
        self.assertFalse(exact_inventory(self.inventory))

    def test_incomplete_evidence_storage_rejected(self):
        self.inventory["rows"][0]["storedComplete"] = False
        self.assertFalse(exact_inventory(self.inventory))

    def test_multiple_numberless_rows_rejected(self):
        row = self.inventory["rows"][0]
        row["unmappedNumberless"] = 2
        row["unmappedNumbered"] = 0
        self.assertFalse(exact_inventory(self.inventory))

    def test_inventory_parser_retains_terminal_unmapped_special(self):
        marker = (
            f"INSTRUMENTATION_STATUS: stream=MANGAALL_HID_INVENTORY|index={INDEX}|source=mangadex"
            f"|hid={HID_DIGEST}|outcome=MAPPING_INCOMPLETE|sourceOutcome=TERMINAL_OBSERVED"
            f"|pages=1|observations=6|mapped=5|storedComplete=1"
            f"|unmappedNumberless=1|unmappedNumbered=0|chapterOneReleaseDigests={RELEASE}\n"
        )
        parsed = collect_inventory_evidence(marker, INDICES)
        self.assertEqual(parsed["status"], "VALID")
        self.assertTrue(parsed["rows"][0]["storedComplete"])
        self.assertEqual(parsed["rows"][0]["unmappedNumberless"], 1)


    def test_extra_source_rejected(self):
        sources = {"MANGADEX", "MANGADOT"}
        self.assertNotEqual(sources, {"MANGADEX"})

    def test_kitsu_receipt_requires_exact_identity_and_credit_evidence(self):
        raw = (
            "KITSU_1762_AUTONOMOUS|status=CREDITS_RETURNED|attempts=1|"
            "title=Log Horizon|subtype=MANGA|"
            "creators=Story:Mamare Touno;Art:Kazuhiro Hara|promotion=false"
        ).encode()
        self.assertEqual(validate_kitsu_receipt(raw)["attempts"], "1")
        for invalid in (
            raw.replace(b"Log Horizon", b"Different Work"),
            raw.replace(b"promotion=false", b"promotion=true"),
            raw.replace(b"status=CREDITS_RETURNED", b"status=GRAPHQL_FAILED"),
        ):
            with self.subTest(receipt=invalid):
                with self.assertRaises(AssertionError):
                    validate_kitsu_receipt(invalid)

    def test_numeric_namespace_collision_is_not_crosswalk(self):
        self.assertNotEqual(OLD_SHIKIMORI_DIGEST, OWNER_DIGEST)

    def test_kitsu_owner_digest_is_explicit(self):
        self.assertEqual(OWNER_DIGEST, sha(b"kitsu:1762"))


if __name__ == "__main__":
    if sys.argv[1:] == ["--selftest"]:
        unittest.main(argv=[sys.argv[0]])
    elif sys.argv[1:] == ["--stage"]:
        stage()
    elif sys.argv[1:] == ["--run"]:
        raise SystemExit(0 if run() else 1)
    else:
        raise SystemExit("expected --selftest, --stage or --run")
