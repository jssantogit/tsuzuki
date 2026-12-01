#!/usr/bin/env python3
"""Eight pending cases only; title-based discovery is not identity proof."""
import argparse
import hashlib
import json
import re
import unicodedata
import subprocess
from pathlib import Path
from run_canonical_v2_capture import APP, RUNNER, adb

CASES = {"fv30a-10":"ja", "fv30a-28":"ko", "fv30c-14":"ja", "fv30c-26":"ko",
         "fv30c-29":"zh", "mk30-25":"ko", "mk30-26":"ko", "mk30-28":"ko"}
TEST = ("eu.kanade.tachiyomi.data.tsuzuki.instrumentation."
        "CanonicalV2PendingCaptureInstrumentedTest#capturePendingCandidates")
def sha(raw):
    return hashlib.sha256(raw).hexdigest()
def one(root,name):
    matches = list(Path(root).rglob(name))
    assert len(matches) == 1
    return matches[0]
def prepare(case):
    queue = json.loads(one("queue","queue.json").read_bytes())
    assert queue["historicalVerified"] == 99 and queue["eligible"] == 112
    assert {r["caseId"] for r in queue["pending"] if r["nextAction"] == "REVIEW_PRIOR_FAILURE_RECEIPTS"} == set(CASES)
    row = next(r for r in queue["pending"] if r["caseId"] == case)
    assert row["oracleStatus"] == "UNREVIEWED" and not row["canonicalPromotion"]
    profile = CASES[case]
    package = one("source-package",f"mangaall-fv30-{profile}-unsigned-research.zip")
    digest = sha(package.read_bytes())
    expected = [line.split()[0] for line in one("source-package","fv30-package-sha256.txt").read_text().splitlines()
                if line.split()[-1].endswith(package.name)]
    assert expected == [digest]
    report = json.loads(one(Path("bibliography") / case, "report.json").read_bytes())
    original = Path("original-catalog") / case
    raw = one(original, "capture.json").read_bytes()
    assert 0 < len(raw) <= 4_000_000
    receipt = json.loads(one(original, "receipt.json").read_bytes())
    assert receipt["caseId"] == case and receipt["captureSha256"] == sha(raw)
    assert receipt["oracleStatus"] == "UNREVIEWED" and receipt["chapterCanonical"] == "NOT_EXECUTED"
    assert json.loads(raw)["title"] == report["title"] == row["title"]
    assert report["captureSha256"] == receipt["captureSha256"]
    # The diagnostic report has no oracle/chapter fields; only the original receipt does.
    # If a newer report supplies them, contradictory evidence still fails closed.
    assert report.get("oracleStatus", "UNREVIEWED") == "UNREVIEWED"
    assert report.get("chapterCanonical", "NOT_EXECUTED") == "NOT_EXECUTED"
    queries = report["discoveryHints"]
    assert 1 <= len(queries) <= 3 and queries[0] == row["title"]
    assert len(set(queries)) == len(queries)
    assert all(isinstance(q,str) and 0 < len(q) <= 256 for q in queries)
    request = json.dumps(dict(caseId=case,queries=queries,profile=profile),ensure_ascii=False).encode()
    return profile, digest, report, queries, request

def access_refused(row):
    return (row.get("httpStatus") in (401, 403, 429)
            or row.get("sourceFailureCode", row.get("sourceFailure")) == "CHALLENGE_BLOCKED"
            or row.get("failureCode", row.get("code")) in
            ("AUTH_REQUIRED", "PERMISSION_DENIED", "SKIPPED_AFTER_REFUSAL"))


def discovery_key(value):
    # Match the Android NFKC + Locale.ROOT + Char.isLetterOrDigit policy.
    # Kotlin Char is a UTF-16 code unit; supplementary code points are excluded.
    normalized = unicodedata.normalize("NFKC", value).lower()
    return "".join(ch for ch in normalized if ord(ch) <= 0xffff
                   and (unicodedata.category(ch).startswith("L") or unicodedata.category(ch) == "Nd"))


def expected_inventory_plan(discovery):
    keys = {discovery_key(q) for q in discovery["queries"]} - {""}
    groups = {}
    for row in discovery["candidates"]:
        hid = row["hid"]
        if not re.fullmatch(r"mangadot:[1-9][0-9]{0,15}|mangadex:[a-fA-F0-9-]{36}", hid):
            continue
        if not any(discovery_key(t) in keys for t in [row["title"], *row["aliases"]]):
            continue
        groups.setdefault(hid.split(":")[0], set()).add(hid)
    overflow = sorted(source for source, hids in groups.items() if len(hids) > 3)
    planned = sorted(hid for source, hids in groups.items() if source not in overflow for hid in hids)
    return planned, overflow


def verify_inventory_partition(capture):
    """New collector only: distinguish skipped, attempted and overflow candidates."""
    discovery = capture["discovery"]
    ids = {r["hid"] for r in discovery["candidates"]}
    planned = capture["plannedInventoryHids"]
    skipped = capture.get("skippedInventoryHids", [])
    inventories = capture["inventories"]
    attempted = [r["hid"] for r in inventories]
    assert isinstance(planned, list) and isinstance(skipped, list)
    assert len(planned) == len(set(planned)) <= 6
    assert planned == sorted(planned) and set(planned) <= ids
    expected, overflow = expected_inventory_plan(discovery)
    assert planned == expected and sorted(capture["overflowSources"]) == overflow
    assert attempted + skipped == planned
    lookup_refusal = any(access_refused(r) for r in discovery["queryReceipts"])
    refusal_indices = [i for i, r in enumerate(inventories)
                       if access_refused(r.get("failure") or {})]
    if lookup_refusal:
        assert not attempted and skipped == planned
    elif refusal_indices:
        assert refusal_indices == [len(attempted) - 1]
        assert inventories[-1]["stop"] == "SOURCE_FAILURE"
    else:
        assert not skipped
    return planned, skipped


SNAPSHOT_STAGES = {"SCOPE", "TRANSPORT", "RESOURCE", "PARSE", "COMPACT",
                   "STORAGE_PREPARE", "STORAGE_WRITE", "INDEX", "CURSOR", "PAGE"}
SNAPSHOT_FAILURES = {"RESOURCE_LIMIT", "ACCESS_POLICY", "HOST_SERVICE", "UNEXPECTED"}
SNAPSHOT_HTTP_PHASES = {"STARTED", "SUCCEEDED", "FAILED"}
SNAPSHOT_HTTP_FAILURES = {"DNS", "CONNECT", "TLS", "READ_TIMEOUT", "HOST_DEADLINE",
                          "CANCELLED", "NETWORK_POLICY", "HTTP_STATUS", "RESPONSE_LIMIT", "UNKNOWN"}
HOST_UUID = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")


def verify_snapshot_diagnostics(capture):
    events = capture["snapshotFailures"]
    overflow = capture["snapshotFailureOverflow"]
    assert isinstance(events, list) and len(events) <= 24
    assert isinstance(overflow, bool) and (not overflow or len(events) == 24)
    for event in events:
        assert set(event) == {"operationId", "operation", "stage", "failure"}
        assert HOST_UUID.fullmatch(event["operationId"])
        assert event["operation"] in {"START", "NEXT"}
        assert event["stage"] in SNAPSHOT_STAGES
        assert event["failure"] in SNAPSHOT_FAILURES
    assert len({event["operationId"] for event in events}) == len(events)
    return events, overflow


def verify_snapshot_http_diagnostics(capture):
    events = capture["snapshotHttpDiagnostics"]
    overflow = capture["snapshotHttpDiagnosticOverflow"]
    assert isinstance(events, list) and len(events) <= 64
    assert isinstance(overflow, bool) and (not overflow or len(events) == 64)
    groups = {}
    for event in events:
        assert set(event) == {"operationId", "requestContextId", "phase", "statusCode",
                              "failureFamily", "elapsedMs", "timeoutMs"}
        assert HOST_UUID.fullmatch(event["operationId"])
        assert HOST_UUID.fullmatch(event["requestContextId"])
        assert event["phase"] in SNAPSHOT_HTTP_PHASES
        assert event["failureFamily"] is None or event["failureFamily"] in SNAPSHOT_HTTP_FAILURES
        assert event["statusCode"] is None or type(event["statusCode"]) is int and 100 <= event["statusCode"] <= 599
        assert type(event["elapsedMs"]) is int and 0 <= event["elapsedMs"] <= 86_400_000
        assert type(event["timeoutMs"]) is int and 1 <= event["timeoutMs"] <= 86_400_000
        if event["phase"] == "STARTED":
            assert event["statusCode"] is None and event["failureFamily"] is None
        elif event["phase"] == "SUCCEEDED":
            assert event["failureFamily"] is None
        else:
            assert event["failureFamily"] is not None
        groups.setdefault(event["operationId"], []).append(event)
    # Even a truncated stream is a prefix, never permission to accept
    # duplicate terminal events, mismatched contexts or terminal-only hops.
    for group in groups.values():
        assert 1 <= len(group) <= 2
        assert group[0]["phase"] == "STARTED"
        if len(group) == 1:
            assert overflow
        else:
            assert group[1]["phase"] in {"SUCCEEDED", "FAILED"}
            assert group[0]["requestContextId"] == group[1]["requestContextId"]
            assert group[0]["timeoutMs"] == group[1]["timeoutMs"]
    return events, overflow


def correlate_snapshot_http(snapshot_failures, http_events, http_overflow=False):
    correlations = []
    for failure in snapshot_failures:
        matched = [event for event in http_events
                   if event["requestContextId"] == failure["operationId"]]
        terminal = [event for event in matched if event["phase"] in {"SUCCEEDED", "FAILED"}]
        # A successful redirect is not the final outcome; an overflowed
        # trace can hide the decisive hop. Report observed refusal separately.
        last = terminal[-1] if terminal else None
        complete = bool(matched) and not http_overflow and matched[-1]["phase"] in {"SUCCEEDED", "FAILED"}
        if complete and last["phase"] == "SUCCEEDED" and failure["stage"] == "TRANSPORT":
            complete = False
        final = last if complete else None
        refusals = sorted({event["statusCode"] for event in terminal
                           if event["statusCode"] in (401, 403, 429)})
        correlations.append(dict(
            operationId=failure["operationId"],
            stage=failure["stage"],
            hostFailure=failure["failure"],
            httpDiagnosticObserved=bool(matched),
            httpTraceComplete=complete,
            observedRefusalStatuses=refusals,
            httpOutcome=final["phase"] if final else None,
            httpFailureFamily=final["failureFamily"] if final and final["phase"] == "FAILED" else None,
            httpStatus=final["statusCode"] if final else None,
        ))
    return correlations


def main(case, preflight_only=False):
    profile, digest, report, queries, request = prepare(case)
    if preflight_only:
        print("PENDING_PREFLIGHT|" + json.dumps(dict(caseId=case, requestSha256=sha(request),
              captureSha256=report["captureSha256"], packageSha256=digest, queries=len(queries))))
        return
    assert adb("shell","getprop","ro.kernel.qemu").stdout.strip() == "1"
    targets = [p for p in Path("app/build/outputs/apk/debug").rglob("*.apk") if p.name == "app-debug.apk" or "universal" in p.name]
    tests = list(Path("app/build/outputs/apk/androidTest/debug").rglob("*.apk"))
    assert len(targets) == len(tests) == 1
    try:
        adb("install","-r",str(targets[0]))
        adb("install","-r",str(tests[0]))
        assert "Success" in adb("shell","pm","clear",APP).stdout
        cmd = f"run-as {APP} sh -c 'umask 077; mkdir -p files; cat > files/canonical-v2-pending-request.json'"
        assert subprocess.run(["adb","shell","-T",cmd],input=request,capture_output=True,timeout=30).returncode == 0
        result = adb("shell","am","instrument","-w","-r",
            "-e","canonicalV2EditorialOptIn","I_ACCEPT_EDITORIAL_METADATA_ONLY",
            "-e","canonicalV2RequestSha256",sha(request),"-e","canonicalV2PackageSha256",digest,
            "-e","class",TEST,RUNNER,timeout=1850,check=False)
        assert result.returncode == 0 and "INSTRUMENTATION_CODE: -1" in result.stdout and "OK (1 test)" in result.stdout, result.stdout[-4000:]
        result = subprocess.run(["adb","exec-out","run-as",APP,"cat","files/canonical-v2-pending-capture.json"],capture_output=True,timeout=30)
        assert result.returncode == 0 and 0 < len(result.stdout) <= 4_000_000
        raw = result.stdout
        capture = json.loads(raw)
        assert capture["caseId"] == case and capture["requestSha256"] == sha(request) and capture["packageSha256"] == digest
        discovery = capture["discovery"]
        assert discovery["queries"] == queries and discovery["language"] == "en"
        assert discovery["provider"] == "app.tsuzuki.mangaall"
        assert [r["query"] for r in discovery["queryReceipts"]] == queries
        ids = {r["hid"] for r in discovery["candidates"]}
        inventories = capture["inventories"]
        assert len({r["hid"] for r in inventories}) == len(inventories) <= 6
        assert all(r["hid"] in ids and r["facet"] == "en" and r["provider"] == discovery["provider"] for r in inventories)
        planned, skipped = verify_inventory_partition(capture)
        snapshot_failures, snapshot_overflow = verify_snapshot_diagnostics(capture)
        snapshot_http, snapshot_http_overflow = verify_snapshot_http_diagnostics(capture)
        snapshot_correlations = correlate_snapshot_http(snapshot_failures, snapshot_http, snapshot_http_overflow)
    finally:
        adb("shell","am","force-stop",APP,check=False)
        adb("shell","pm","clear",APP,check=False)
    output = Path("canonical-v2-pending-capture") / case
    output.mkdir(parents=True,exist_ok=False)
    (output/"capture.json").write_bytes(raw)
    (output/"request.json").write_bytes(request)
    receipt = dict(caseId=case,captureSha256=sha(raw),packageSha256=digest,profile=profile,
        candidates=len(discovery["candidates"]),discoveryStop=discovery["stop"],overflow=capture["overflowSources"],
        bibliographySha256=report["captureSha256"],queryReceipts=discovery["queryReceipts"],
        plannedInventoryHids=planned,skippedInventoryHids=skipped,
        snapshotFailures=snapshot_failures,snapshotFailureOverflow=snapshot_overflow,
        snapshotHttpDiagnostics=snapshot_http,snapshotHttpDiagnosticOverflow=snapshot_http_overflow,
        snapshotCorrelations=snapshot_correlations,
        inventories=[dict(hid=r["hid"],stop=r["stop"],releases=len(r["releases"]),failure=r.get("failure")) for r in inventories],
        oracleStatus="UNREVIEWED",chapterCanonical="NOT_EXECUTED",reader="NOT_EXECUTED")
    (output/"receipt.json").write_text(json.dumps(receipt,indent=2)+"\n")
    print("PENDING_CAPTURE|"+json.dumps(receipt,separators=(",",":")))
if __name__ == "__main__":
    p=argparse.ArgumentParser()
    p.add_argument("--case",choices=CASES,required=True)
    p.add_argument("--preflight-only", action="store_true")
    args = p.parse_args()
    main(args.case, args.preflight_only)
