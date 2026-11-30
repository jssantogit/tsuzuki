#!/usr/bin/env python3
"""Paired bibliographic capture: no chapter collection or Reader."""
import argparse
import base64
import hashlib
import json
import re
import subprocess
from pathlib import Path

from run_mangaall_malkitsu30 import stage_mal_client_id
from run_mangaall_frozen30_independent_catalog import APP, RUNNER, adb

TEST = ("eu.kanade.tachiyomi.data.tsuzuki.instrumentation."
        "CanonicalV2CatalogCaptureInstrumentedTest#captureOneFrozenCase")
CATALOGS = {"mal", "kitsu", "shikimori", "mangaupdates"}
OUT = Path("canonical-v2-captures")

def validate_capture(raw, case):
    assert 0 < len(raw) <= 4_000_000
    paired = json.loads(raw)
    assert set(paired) <= {"schemaVersion", "title", "format", "v1", "v2", "acquisition"}
    assert paired.get("schemaVersion", 1) == 1
    assert paired["title"] == case["title"] and paired["format"] == case["format"].upper()
    tape = paired["v1"]
    assert set(tape) <= {"schemaVersion", "providers", "calls", "metadataProviders"}
    assert tape.get("schemaVersion", 1) == 1
    assert len(tape["providers"]) == 4 and set(tape["providers"]) == CATALOGS
    assert set(tape.get("metadataProviders", tape["providers"])) <= CATALOGS
    assert len(tape["calls"]) <= 512
    for call in tape["calls"]:
        assert set(call) <= {"provider", "query", "detailId", "state", "rows", "hasNext", "total"}
        assert call["provider"] in CATALOGS
        assert call["state"] in {"SUCCESS", "FAILURE", "CANCELLED"}
        assert (call.get("query") is None) != (call.get("detailId") is None)
        if call.get("query") is not None:
            assert set(call["query"]) <= {"query", "sort", "genres", "format", "status", "offset", "limit"}
            assert call["query"]["query"] == case["title"]
        rows = call.get("rows", [])
        assert len(rows) <= 100
        if call["state"] != "SUCCESS":
            assert not rows and call.get("hasNext") is None and call.get("total") is None
        for row in rows:
            assert set(row) <= {"provider", "id", "title", "titles", "format", "status",
                                "externalIds", "authors", "artists", "chapterCount", "volumeCount"}
    assert set(paired["acquisition"]) == {"searches", "details", "aliases"}
    for counts in paired["acquisition"].values():
        assert set(counts) <= {"requests", "reused", "upstream", "failed", "blocked"}
        assert all(type(n) is int and n >= 0 for n in counts.values())
        assert counts["requests"] == counts["reused"] + counts["upstream"] + counts.get("blocked", 0)
        assert counts["failed"] <= counts["upstream"]
    validate_normalized_capture(paired["v2"], CATALOGS, {case["title"]})
    return paired

def validate_normalized_capture(doc, providers, queries):
    assert set(doc) == {"replay", "reports"}
    replay = doc["replay"]
    assert set(replay) <= {"schemaVersion", "works", "people"}
    assert replay.get("schemaVersion", 1) == 1
    assert len(replay["works"]) <= 128 and len(replay.get("people", [])) <= 256
    reports = doc["reports"]
    assert len(reports) == len(providers) * len(queries)
    assert {(r["provider"], r["query"]) for r in reports} == {(p, q) for p in providers for q in queries}
    for row in reports:
        assert set(row) == {"provider", "query", "state", "pages", "observed",
                            "detailCandidates", "verifiedDetails"}
        assert row["query"] in queries
        assert row["state"] in {"COMPLETE", "PARTIAL", "UNAVAILABLE", "NOT_REGISTERED"}
        assert 0 <= row["pages"] <= 6
        for key in ("observed", "detailCandidates", "verifiedDetails"):
            assert all(ref["provider"] == row["provider"] and ref["entity"] == "WORK"
                       for ref in row[key])
    validate_evidence_records(replay, providers)
    return doc

def validate_evidence_records(replay, providers):
    # Fail closed on structural additions that could leak raw network or user data.
    def ref_ok(ref, entity=None):
        assert set(ref) == {"provider", "entity", "id"}
        assert re.fullmatch(r"[a-z][a-z0-9.-]{0,127}", ref["provider"])
        assert isinstance(ref["id"], str) and 0 < len(ref["id"]) <= 512
        assert entity is None or ref["entity"] == entity
    for work in replay["works"]:
        assert set(work) <= {"ref", "state", "observedAt", "titles", "nativeTitles", "format",
                             "startYear", "credits", "creditsComplete", "publishedLinks", "edition"}
        ref_ok(work["ref"], "WORK")
        assert work["ref"]["provider"] in providers
        assert work.get("edition") is None
        for link in work.get("publishedLinks", []):
            ref_ok(link, "WORK")
        for credit in work.get("credits", []):
            assert set(credit) <= {"role", "name", "person"}
            if credit.get("person"):
                ref_ok(credit["person"], "PERSON")
    for person in replay.get("people", []):
        assert set(person) <= {"ref", "state", "observedAt", "names", "publishedLinks"}
        ref_ok(person["ref"], "PERSON")
        assert person["ref"]["provider"] in providers
        for link in person.get("publishedLinks", []):
            ref_ok(link, "PERSON")
    return replay

def run(manifest_path, case_id):
    manifest_raw = manifest_path.read_bytes()
    manifest = json.loads(manifest_raw)
    assert manifest["scope"] == "CANONICAL_V2_REPLAY_STAGING"
    assert len(manifest["cases"]) == 112
    assert sum(c["captureEligible"] for c in manifest["cases"]) == 13
    selected = [c for c in manifest["cases"] if c["caseId"] == case_id]
    assert len(selected) == 1 and selected[0]["captureEligible"]
    case = selected[0]
    assert case["historical"] == "PENDING" and case["captureStatus"] == "NOT_CAPTURED"
    assert adb("shell", "getprop", "ro.kernel.qemu").stdout.strip() == "1"
    target = [p for p in Path("app/build/outputs/apk/debug").rglob("*.apk")
              if p.name == "app-debug.apk" or "universal" in p.name]
    tests = list(Path("app/build/outputs/apk/androidTest/debug").rglob("*.apk"))
    assert len(target) == len(tests) == 1
    raw = None
    try:
        adb("install", "-r", str(target[0]))
        adb("install", "-r", str(tests[0]))
        assert "Success" in adb("shell", "pm", "clear", APP).stdout
        adb("shell", "cmd", "connectivity", "airplane-mode", "disable")
        stage_mal_client_id()
        request = dict(caseId=case_id, title=case["title"], format=case["format"].upper())
        payload = base64.b64encode(json.dumps(request, ensure_ascii=False).encode()).decode()
        result = adb("shell", "am", "instrument", "-w", "-r",
                     "-e", "canonicalV2CaptureOptIn", "I_ACCEPT_CANONICAL_V2_CAPTURE_ONLY",
                     "-e", "canonicalV2Request", payload,
                     "-e", "class", TEST, RUNNER, timeout=950, check=False)
        assert result.returncode == 0 and "INSTRUMENTATION_CODE: -1" in result.stdout
        assert "OK (1 test)" in result.stdout
        extracted = subprocess.run(
            ["adb", "exec-out", "run-as", APP, "cat", "files/canonical-v2-capture.json"],
            capture_output=True, check=False, timeout=30)
        assert extracted.returncode == 0
        raw = extracted.stdout
        doc = validate_capture(raw, case)
    finally:
        adb("shell", "am", "force-stop", APP, check=False)
        cleanup = adb("shell", "pm", "clear", APP, check=False)
        assert cleanup.returncode == 0 and "Success" in cleanup.stdout
    folder = OUT / case_id
    folder.mkdir(parents=True, exist_ok=False)
    (folder / "capture.json").write_bytes(raw)
    receipt = dict(schemaVersion=1, scope="CANONICAL_V2_ANDROID_PAIRED_CATALOG_CAPTURE",
                   caseId=case_id, manifestSha256=hashlib.sha256(manifest_raw).hexdigest(),
                   captureSha256=hashlib.sha256(raw).hexdigest(), origin="PROVIDER_CAPTURE",
                   catalogStates={r["provider"]: r["state"] for r in doc["v2"]["reports"]},
                   acquisition=doc["acquisition"], v1Calls=len(doc["v1"]["calls"]),
                   oracleStatus="UNREVIEWED", chapterCanonical="NOT_EXECUTED", reader="NOT_EXECUTED")
    (folder / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
    print(f"CANONICAL_V2_CAPTURE|case={case_id}|observed=4|oracle=UNREVIEWED|chapterCanonical=NOT_EXECUTED")

if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--manifest", type=Path, required=True)
    parser.add_argument("--case", required=True)
    args = parser.parse_args()
    run(args.manifest, args.case)
