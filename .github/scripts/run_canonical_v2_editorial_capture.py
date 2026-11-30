#!/usr/bin/env python3
"""One pending case per emulator; historical digests gate inventory capture."""
import argparse
import hashlib
import json
import subprocess
from pathlib import Path

from run_canonical_v2_capture import APP, RUNNER, adb

CASES = ("fv30b-17", "fv30c-01", "fv30c-02", "fv30c-07")
QUEUE = "58663ee27472e4127c5bfbeb615d284a68baa7e2f71692f97f2f1c2d7b2c990b"
MATRIX = "7948ba33eadb3f7ba16f0d323b46e7b894091ffd0516e58b4cf8f6c4ad38ac96"
TEST = ("eu.kanade.tachiyomi.data.tsuzuki.instrumentation."
        "CanonicalV2EditorialCaptureInstrumentedTest#captureEditorialCandidates")

def sha(raw):
    return hashlib.sha256(raw).hexdigest()

def producer_digest(hid):
    producer = "provider-binding:" + sha(("app.tsuzuki.mangaall\0en\0" + hid).encode())
    return sha(producer.encode())

def one(root, name):
    matches = list(Path(root).rglob(name))
    assert len(matches) == 1
    return matches[0]

def main(case):
    q = one("queue", "queue.json").read_bytes()
    m = Path("docs/research/canonical-v2/editorial-reference-matrix.json").read_bytes()
    assert sha(q) == QUEUE and sha(m) == MATRIX
    queue, matrix = json.loads(q), json.loads(m)
    assert queue["historicalVerified"] == 99 and len(queue["pending"]) == 13
    row = next(r for r in queue["pending"] if r["caseId"] == case)
    reference = next(r for r in matrix["works"] if r["caseId"] == case)
    assert not row["canonicalPromotion"] and row["oracleStatus"] == "UNREVIEWED"
    expected = sorted({r["hidDigest"] for r in row["inventories"] + row["explicitOptions"]})
    assert 1 <= len(expected) <= 8
    queries = list(dict.fromkeys([row["title"], reference["nativeTitle"], reference["englishTitle"]]))
    request = json.dumps(dict(caseId=case,queries=queries,expectedDigests=expected), ensure_ascii=False).encode()
    package = one("source-package", "mangaall-fv30-ja-unsigned-research.zip")
    digest = sha(package.read_bytes())
    assert digest == one("source-package", "package.sha256").read_text().strip()
    assert adb("shell","getprop","ro.kernel.qemu").stdout.strip() == "1"
    targets = [p for p in Path("app/build/outputs/apk/debug").rglob("*.apk")
               if p.name == "app-debug.apk" or "universal" in p.name]
    tests = list(Path("app/build/outputs/apk/androidTest/debug").rglob("*.apk"))
    assert len(targets) == len(tests) == 1
    try:
        adb("install","-r",str(targets[0]))
        adb("install","-r",str(tests[0]))
        assert "Success" in adb("shell","pm","clear",APP).stdout
        cmd = f"run-as {APP} sh -c 'umask 077; mkdir -p files; cat > files/canonical-v2-editorial-request.json'"
        result = subprocess.run(["adb","shell","-T",cmd],input=request,capture_output=True,timeout=30)
        assert result.returncode == 0
        result = adb("shell","am","instrument","-w","-r",
            "-e","canonicalV2EditorialOptIn","I_ACCEPT_EDITORIAL_METADATA_ONLY",
            "-e","canonicalV2RequestSha256",sha(request),"-e","canonicalV2PackageSha256",digest,
            "-e","class",TEST,RUNNER,timeout=1850,check=False)
        assert result.returncode == 0 and "INSTRUMENTATION_CODE: -1" in result.stdout and "OK (1 test)" in result.stdout
        result = subprocess.run(["adb","exec-out","run-as",APP,"cat","files/canonical-v2-editorial-capture.json"],
                                capture_output=True,timeout=30)
        assert result.returncode == 0 and 0 < len(result.stdout) <= 4_000_000
        raw = result.stdout
        capture = json.loads(raw)
        assert capture["caseId"] == case and capture["requestSha256"] == sha(request) and capture["packageSha256"] == digest
        discovery = capture["discovery"]
        assert discovery["provider"] == "app.tsuzuki.mangaall" and discovery["language"] == "en"
        assert discovery["queries"] == queries
        observed = {r["hid"] for r in discovery["candidates"]}
        recovered = set(capture["recoveredDigests"])
        assert recovered <= set(expected) and set(capture["missingDigests"]) == set(expected) - recovered
        inventory = capture["inventories"]
        assert {producer_digest(r["hid"]) for r in inventory} == recovered
        assert len(inventory) == len(recovered)
        assert all(r["hid"] in observed and r["facet"] == "en" and r["provider"] == discovery["provider"] for r in inventory)
    finally:
        adb("shell","am","force-stop",APP,check=False)
        assert "Success" in adb("shell","pm","clear",APP).stdout
    output = Path("canonical-v2-editorial-capture") / case
    output.mkdir(parents=True,exist_ok=False)
    (output/"capture.json").write_bytes(raw)
    (output/"request.json").write_bytes(request)
    receipt = dict(caseId=case,queueSha256=QUEUE,matrixSha256=MATRIX,packageSha256=digest,
        captureSha256=sha(raw),expected=len(expected),recovered=len(recovered),discoveryStop=discovery["stop"],
        inventories=[dict(hidDigest=producer_digest(r["hid"]),stop=r["stop"],releases=len(r["releases"]))
                     for r in inventory],oracleStatus="UNREVIEWED",chapterCanonical="NOT_EXECUTED",reader="NOT_EXECUTED")
    (output/"receipt.json").write_text(json.dumps(receipt,indent=2)+"\n")
    print("CANONICAL_V2_EDITORIAL_CAPTURE|" + json.dumps(receipt,separators=(",",":")))

if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("--case",choices=CASES,required=True)
    main(p.parse_args().case)
