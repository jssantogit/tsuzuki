#!/usr/bin/env python3
"""Eight pending cases only; title-based discovery is not identity proof."""
import argparse
import hashlib
import json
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
