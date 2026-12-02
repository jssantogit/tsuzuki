#!/usr/bin/env python3
"""Nonshipping mixed-corpus Android canonical collector. Never invoked by offline CI."""
import argparse
import hashlib
import json
import re
import subprocess
from pathlib import Path

from run_mangaall_malkitsu30 import stage_mal_client_id
from mangaall_reader_release_evidence import collect_inventory_evidence
from run_mangaall_frozen30_canonical_persistence import (
    APP, RUNNER, TEST, adb, parse_phase, parse_reader, collect_diagnostics,
    collect_ranges, collect_lookup_failures, collect_reader_failures,
    collect_catalog_search_failures, collect_evidence_ranges, collect_evidence_shapes,
    collect_acquisition, collect_option_rejections, source_diagnostics,
)

ASSETS = Path("app/src/androidTest/assets")
OUT = Path("fv30-reading-results")
SCOPE = "FV30_HISTORICAL_CANONICAL_SQLITE_RESTART_FIRST_PAGE"
COHORT = ""


def read_plan(cohort):
    lock_raw = (ASSETS / f"mangaall-{cohort}-reading-lock.json").read_bytes()
    plan_raw = (ASSETS / f"mangaall-{cohort}-reading-plan.json").read_bytes()
    receipts = json.loads((ASSETS / f"mangaall-{cohort}-reading-receipts.json").read_bytes())
    lock, plan = json.loads(lock_raw), json.loads(plan_raw)
    digest = hashlib.sha256(lock_raw).hexdigest()
    plan_digest = hashlib.sha256(plan_raw).hexdigest()
    assert lock["cohort"] == f"CANONICAL_DIAGNOSTIC_{cohort}"
    assert plan["scope"] == "HISTORICAL_CANDIDATE_READING_DIAGNOSTIC"
    assert plan["corpusSha256"] == receipts["corpusSha256"] == digest
    assert receipts["planSha256"] == plan_digest
    rows = lock["works"]
    owners = {r["index"]:r["catalog"] for r in plan["works"] if r["eligible"]}
    return rows, digest, plan_digest, owners


def slices(rows, owners):
    return {(shard, lang): tuple(r["index"] for r in rows
                                if (r["index"]-1)//10 == shard and r["originalLanguage"] == lang
                                and r["index"] in owners)
            for shard in range(3) for lang in ("ja", "ko", "zh")
            if any((r["index"]-1)//10 == shard and r["originalLanguage"] == lang
                   and r["index"] in owners for r in rows)}


def invoke(shard, lang, phase, digest, plan_digest, owners, indices, reader_inventory=None):
    args = ["shell", "am", "instrument", "-w", "-r",
            "-e", "mangaAllCanonicalOptIn", "I_ACCEPT_FROZEN30_CANONICAL_RESEARCH",
            "-e", "mangaAllCanonicalPhase", phase,
            "-e", "mangaAllCanonicalCatalog", "explicit_plan",
            "-e", "mangaAllCanonicalCohort", COHORT,
            "-e", "mangaAllCanonicalOriginalLanguage", lang,
            "-e", "mangaAllCanonicalCorpusSha256", digest,
            "-e", "mangaAllCanonicalPlanSha256", plan_digest,
            "-e", "mangaAllFrozen30Shard", str(shard),
            "-e", "mangaAllCanonicalReaderProbe", "1" if phase == "RESTORE" else "0",
            "-e", "mangaAllCanonicalInventoryProbe", "1" if phase == "COLLECT" else "0",
            "-e", "class", TEST, RUNNER]
    try:
        result = adb(*args, check=False, timeout=1850)
        raw = result.stdout
        ok = result.returncode == 0 and "INSTRUMENTATION_CODE: -1" in raw and "OK (1 test)" in raw
    except subprocess.SubprocessError:
        raw, ok = "", False
    return parse_evidence(raw, shard, phase, ok, owners, indices, reader_inventory)


def parse_evidence(raw, shard, phase, ok, owners, indices, reader_inventory=None):
    parsed = parse_phase(raw, shard, phase, ok, "explicit_plan", owners, indices)
    if phase == "COLLECT":
        parsed["catalogVerdicts"] = [
            dict(index=int(i), status=status, candidates=int(n), reasons=reasons)
            for i, status, n, reasons in re.findall(
                r"MANGAALL_CATALOG_VERDICT\|index=(\d+)\|status=([A-Z_]+)\|candidates=(\d+)\|reasons=([A-Z_0-9:,]*)", raw
            ) if int(i) in indices
        ]
        for verdict in parsed["catalogVerdicts"]:
            print("MANGAALL_CATALOG_VERDICT|" + "|".join(f"{k}={v}" for k,v in verdict.items()))
        parsed["reconciliation"] = []
        for line in re.findall(r"MANGAALL_RECONCILIATION\|index=(\d+)\|stage=(RECONCILIATION|PERSISTENCE)\|outcome=([A-Z_]+)\|received=(\d+)\|accepted=(\d+)\|provisional=(\d+)\|discarded=(\d+)\|reasons=([A-Z_0-9:,]+)", raw):
            index, stage, outcome, received, accepted, provisional, discarded, reasons = line
            if int(index) not in indices:
                continue
            fact = dict(index=int(index), stage=stage, outcome=outcome, received=int(received),
                        accepted=int(accepted), provisional=int(provisional), discarded=int(discarded),
                        reasons=reasons)
            parsed["reconciliation"].append(fact)
            print("MANGAALL_RECONCILIATION|" + "|".join(f"{k}={v}" for k,v in fact.items()))
        parsed["diagnostics"] = collect_diagnostics(raw, shard, indices)
        parsed["ranges"] = collect_ranges(raw, shard, indices)
        parsed["lookupFailures"] = collect_lookup_failures(raw, shard, indices)
        parsed["chapterFailures"] = collect_lookup_failures(raw, shard, indices, chapter=True)
        parsed["catalogSearchFailures"] = collect_catalog_search_failures(raw, shard, indices)
        parsed["evidenceRanges"] = collect_evidence_ranges(raw, shard, indices)
        parsed["evidenceShapes"] = collect_evidence_shapes(raw, shard, indices)
        parsed["acquisition"] = collect_acquisition(raw, shard, frozenset(indices))
        for fact in parsed["acquisition"]:
            print("CANONICAL_ACQUISITION|" + "|".join(f"{k}={v}" for k,v in fact.items()))
        parsed["optionRejections"] = collect_option_rejections(raw, shard, indices)
        parsed["readerInventory"] = collect_inventory_evidence(raw, indices)
        pattern = r"MANGAALL_HID_INVENTORY\|index=(\d+)\|source=(mangadex|mangadot)\|hid=([0-9a-f]{64})\|outcome=([A-Z_]+)\|pages=(\d+)\|observations=(\d+)\|mapped=(\d+)"
        parsed["hidInventory"] = [dict(index=int(i), source=src, hid=hid, outcome=status, pages=int(p), observations=int(o), mapped=int(m)) for i,src,hid,status,p,o,m in re.findall(pattern, raw) if int(i) in indices]
        for row in parsed["hidInventory"]:
            print("CANONICAL_HID|" + "|".join(f"{k}={v}" for k,v in row.items()))
    else:
        parsed["reader"] = parse_reader(raw, shard, parsed, ok, "explicit_plan", owners, indices,
                                        reader_inventory=reader_inventory)
        parsed["readerFailures"] = collect_reader_failures(raw, shard, parsed["reader"], indices)
    return parsed


def report(shard, lang, digest, plan_digest, collect, restore, stopped):
    restart = stopped and collect["pid"] is not None and restore["pid"] is not None and collect["pid"] != restore["pid"]
    passed = (restart and collect["complete"] and restore["complete"] and restore["reader"]["complete"]
              and collect.get("readerInventory", {}).get("status") == "VALID"
              and restore["reader"].get("releaseEvidence", {}).get("status") == "CORRELATED")
    return dict(schemaVersion=1, releaseCorrelationVersion=2, scope=SCOPE, cohort=COHORT, corpusSha256=digest, planSha256=plan_digest,
                shard=shard, originalLanguage=lang, restartObserved=restart,
                outcome="PASS" if passed else "RED",
                collect={k: v for k, v in collect.items() if k != "pid"},
                restore={k: v for k, v in restore.items() if k != "pid"},
                readerProbe="RESTORED_FIRST_PAGE", inventory="NOT_PROVEN", readerUI="NOT_TESTED", signed="NO")


def run(rows, digest, plan_digest, owners, shard, lang):
    indices = frozenset(slices(rows, owners)[shard, lang])
    assert (ASSETS / f"mangaall-fv30-{lang}-unsigned-research.zip").is_file()
    assert adb("shell", "getprop", "ro.kernel.qemu").stdout.strip() == "1"
    targets = [p for p in Path("app/build/outputs/apk/debug").rglob("*.apk")
               if p.name == "app-debug.apk" or "universal" in p.name]
    tests = list(Path("app/build/outputs/apk/androidTest/debug").rglob("*.apk"))
    assert len(targets) == len(tests) == 1
    folder = OUT / f"shard-{shard}-{lang}"
    folder.mkdir(parents=True, exist_ok=True)
    try:
        adb("install", "-r", str(targets[0]))
        adb("install", "-r", str(tests[0]))
        assert "Success" in adb("shell", "pm", "clear", APP).stdout
        adb("shell", "cmd", "connectivity", "airplane-mode", "disable")
        assert adb("shell", "settings", "get", "global", "airplane_mode_on").stdout.strip() == "0"
        if any(owners[i] == "mal" for i in indices):
            stage_mal_client_id()
        collect = invoke(shard, lang, "COLLECT", digest, plan_digest, owners, indices)
        adb("shell", "am", "force-stop", APP)
        stopped = not adb("shell", "pidof", APP, check=False).stdout.strip()
        restore = invoke(shard, lang, "RESTORE", digest, plan_digest, owners, indices,
                         reader_inventory=collect.get("readerInventory"))
        result = report(shard, lang, digest, plan_digest, collect, restore, stopped)
        (folder / "verdict.json").write_text(json.dumps(result, indent=2) + "\n")
        for stage in (collect, restore, restore["reader"]):
            for row in stage["works"]:
                print(f"FV30_READING|index={row['index']}|language={lang}|outcome={row['status']}")
        for row in source_diagnostics(collect):
            print("FV30_SOURCE|" + "|".join(f"{k}={v}" for k, v in row.items()))
        print(f"FV30_READING|shard={shard}|language={lang}|outcome={result['outcome']}|restart={result['restartObserved']}")
        return result["outcome"] == "PASS"
    finally:
        adb("shell", "am", "force-stop", APP, check=False)
        adb("shell", "pm", "clear", APP, check=False)


def verify_slice(doc, shard, lang, digest, plan_digest, owners, indices):
    if not (doc.get("schemaVersion") == 1 and doc.get("releaseCorrelationVersion") == 2
            and doc.get("scope") == SCOPE
            and doc.get("cohort") == COHORT and doc.get("corpusSha256") == digest and doc.get("planSha256") == plan_digest
            and doc.get("shard") == shard and doc.get("originalLanguage") == lang
            and doc.get("restartObserved") is True and doc.get("outcome") == "PASS"
            and doc.get("readerProbe") == "RESTORED_FIRST_PAGE"):
        return False
    for stage, status in ((doc.get("collect", {}), "COLLECTED"),
                          (doc.get("restore", {}), "RESTORED"),
                          (doc.get("restore", {}).get("reader", {}), "FIRST_PAGE_DECODED")):
        rows = stage.get("works", [])
        if not (stage.get("complete") is True and stage.get("processOk") is True and stage.get("invalid") == 0
                and [r.get("index") for r in rows] == sorted(indices)
                and all(r.get("status") == status and r.get("catalog") == owners[r["index"]] for r in rows)):
            return False
    return correlated_indices(doc, indices) == set(indices)


def correlated_indices(doc, indices):
    """Recheck every selected release against its terminal chapter-one inventory."""
    if doc.get("releaseCorrelationVersion") != 2 or doc.get("restartObserved") is not True:
        return set()
    c, r = doc.get("collect", {}), doc.get("restore", {})
    inventory = c.get("readerInventory", {})
    reader = r.get("reader", {}).get("releaseEvidence", {})
    if inventory.get("status") != "VALID" or reader.get("status") not in ("CORRELATED", "INCOMPLETE", "MISMATCH"):
        return set()
    rows = reader.get("rows", [])
    if len({row.get("index") for row in rows}) != len(rows):
        return set()
    by_key = {}
    for row in inventory.get("rows", []):
        key = (row.get("index"), row.get("source"), row.get("hidDigest"))
        if key in by_key or key[0] not in indices:
            return set()
        by_key[key] = row
    passed = set()
    for row in rows:
        index, source, hid, release = (row.get(k) for k in ("index", "source", "hidDigest", "releaseIdDigest"))
        if index not in indices or source not in ("mangadex", "mangadot"):
            return set()
        if not all(isinstance(v, str) and re.fullmatch(r"[0-9a-f]{64}", v) for v in (hid, release)):
            return set()
        candidate = by_key.get((index, source, hid), {})
        releases = candidate.get("chapterOneReleaseDigests", [])
        if (row.get("outcome") == "FIRST_PAGE_DECODED" and row.get("inventoryMatch") == "EXACT"
                and candidate.get("outcome") == "TERMINAL_MAPPED" and release in releases
                and len(releases) == len(set(releases))
                and isinstance(candidate.get("observations"), int)
                and candidate.get("observations") == candidate.get("mapped") > 0
                and isinstance(candidate.get("pages"), int) and candidate["pages"] > 0):
            passed.add(index)
    return passed


def aggregate():
    global COHORT, OUT
    results = {}
    for COHORT in ("fv30a", "fv30b", "fv30c", "mk30"):
        OUT = Path("fv30-canonical-live-results") / COHORT
        rows, digest, plan_digest, owners = read_plan(COHORT)
        passed, observed = set(), set()
        stage_counts = {"COLLECTED": 0, "RESTORED": 0, "FIRST_PAGE_DECODED": 0}
        for (shard, lang), indices in slices(rows, owners).items():
            path = OUT / f"shard-{shard}-{lang}" / "verdict.json"
            if not path.is_file():
                continue
            doc = json.loads(path.read_text())
            if (doc.get("scope") != SCOPE or doc.get("cohort") != COHORT
                    or doc.get("corpusSha256") != digest or doc.get("planSha256") != plan_digest
                    or doc.get("shard") != shard or doc.get("originalLanguage") != lang):
                continue
            c, r = doc.get("collect", {}), doc.get("restore", {})
            stages = (c, r, r.get("reader", {}))
            status_rows = []
            for stage, status in zip(stages, stage_counts):
                items = stage.get("works", [])
                if (stage.get("processOk") is not True or stage.get("invalid") != 0
                        or [item.get("index") for item in items] != sorted(indices)
                        or any(item.get("catalog") != owners[item["index"]] for item in items)):
                    status_rows.append(set())
                    continue
                observed.update(item["index"] for item in items)
                good = {item["index"] for item in items if item["status"] == status}
                stage_counts[status] += len(good)
                status_rows.append(good)
            if doc.get("restartObserved") is True:
                passed.update(set.intersection(*status_rows) & correlated_indices(doc, indices))
        results[COHORT] = dict(eligible=len(owners), observed=len(observed), passed=len(passed),
                              passedIndices=sorted(passed), pending=sorted(set(owners)-passed),
                              stageCounts=stage_counts)
        print(f"FV30_CANONICAL_LIVE|cohort={COHORT}|verified={len(passed)}/{len(owners)}|observed={len(observed)}")
    total = sum(r["passed"] for r in results.values())
    eligible = sum(r["eligible"] for r in results.values())
    assert 1 <= eligible <= 112
    root = Path("fv30-canonical-live-results")
    root.mkdir(exist_ok=True)
    (root / "summary.json").write_text(json.dumps(dict(scope=SCOPE, releaseCorrelationVersion=2, verified=total, eligible=eligible,
        originalCorpus=120, cohorts=results, independentEditionOracle="PENDING",
        inventory="NOT_PROVEN", readerUI="NOT_TESTED"), indent=2) + "\n")
    print(f"FV30_CANONICAL_LIVE|verified={total}/{eligible}|originalCorpus=120|inventory=NOT_PROVEN|readerUI=NOT_TESTED")
    print(f"CANONICAL_FOCUSED|recovered={total}/{eligible}|historical_baseline=99|separate_receipt=TRUE|inventory=NOT_PROVEN")
    return total == eligible


def main():
    global COHORT, OUT
    p = argparse.ArgumentParser()
    p.add_argument("--aggregate", action="store_true")
    p.add_argument("--cohort", choices=("fv30a", "fv30b", "fv30c", "mk30"))
    p.add_argument("--shard", type=int, choices=range(3))
    p.add_argument("--profile", choices=("ja", "ko", "zh"))
    a = p.parse_args()
    if a.aggregate:
        return aggregate()
    assert a.cohort and a.shard is not None and a.profile
    COHORT = a.cohort
    OUT = Path("fv30-canonical-live-results") / COHORT
    rows, digest, plan_digest, owners = read_plan(COHORT)
    return run(rows, digest, plan_digest, owners, a.shard, a.profile)


if __name__ == "__main__":
    raise SystemExit(0 if main() else 1)
