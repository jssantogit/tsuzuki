#!/usr/bin/env python3
"""Collect MK27 source observations with the pinned, unsigned research package."""
import hashlib
import json
import subprocess
from pathlib import Path

from run_canonical_v2_capture import APP, RUNNER, adb

FIRST = "052a92ad86220a93064da3222a51d57dff687d5380850cf644ffbaa23835cfaf"
DETAILS = "4746a3efd445a97955eab56e3ab5fb897055e9c3225fe077b42705b5c91da12f"
TEST = ("eu.kanade.tachiyomi.data.tsuzuki.instrumentation."
        "CanonicalV2SourceCaptureInstrumentedTest#captureSourceInventories")

def one(root, name):
    matches = list(Path(root).rglob(name))
    assert len(matches) == 1
    return matches[0]

def sha(raw):
    return hashlib.sha256(raw).hexdigest()

def main():
    first = one("original", "capture.json").read_bytes()
    details = one("details", "details.json").read_bytes()
    assert sha(first) == FIRST and sha(details) == DETAILS
    receipt = json.loads(one("details", "receipt.json").read_text())
    assert receipt["originalSha256"] == FIRST and receipt["detailsSha256"] == DETAILS
    assert receipt["caseId"] == "mk30-27" and receipt["chapterCanonical"] == "NOT_EXECUTED"
    package = one("source-package", "mangaall-fv30-ko-unsigned-research.zip")
    digest = sha(package.read_bytes())
    assert digest == one("source-package", "package.sha256").read_text().strip()
    assert adb("shell", "getprop", "ro.kernel.qemu").stdout.strip() == "1"
    targets = [p for p in Path("app/build/outputs/apk/debug").rglob("*.apk")
               if p.name == "app-debug.apk" or "universal" in p.name]
    tests = list(Path("app/build/outputs/apk/androidTest/debug").rglob("*.apk"))
    assert len(targets) == len(tests) == 1
    try:
        adb("install", "-r", str(targets[0]))
        adb("install", "-r", str(tests[0]))
        assert "Success" in adb("shell", "pm", "clear", APP).stdout
        for name, raw in (("canonical-v2-original.json", first), ("canonical-v2-details.json", details)):
            command = f"run-as {APP} sh -c 'umask 077; mkdir -p files; cat > files/{name}'"
            result = subprocess.run(["adb", "shell", "-T", command], input=raw,
                                    capture_output=True, timeout=30)
            assert result.returncode == 0
        result = adb("shell", "am", "instrument", "-w", "-r",
                     "-e", "canonicalV2SourceOptIn", "I_ACCEPT_UNBOUND_SOURCE_CAPTURE_ONLY",
                     "-e", "canonicalV2OriginalSha256", FIRST,
                     "-e", "canonicalV2DetailsSha256", DETAILS,
                     "-e", "canonicalV2PackageSha256", digest,
                     "-e", "class", TEST, RUNNER, timeout=1850, check=False)
        assert result.returncode == 0 and "INSTRUMENTATION_CODE: -1" in result.stdout
        assert "OK (1 test)" in result.stdout
        extracted = subprocess.run(["adb", "exec-out", "run-as", APP, "cat", "files/canonical-v2-source.json"],
                                   capture_output=True, timeout=30)
        assert extracted.returncode == 0 and 0 < len(extracted.stdout) <= 4_000_000
        doc = json.loads(extracted.stdout)
        assert set(doc) == {"originalSha256", "detailsSha256", "packageSha256", "discovery", "inventories", "overflowSources"}
        assert doc["originalSha256"] == FIRST and doc["detailsSha256"] == DETAILS and doc["packageSha256"] == digest
        discovery = doc["discovery"]
        assert discovery["provider"] == "app.tsuzuki.mangaall" and discovery["language"] == "en"
        assert len(discovery["candidates"]) <= 256 and len(doc["inventories"]) <= 6
        observed = {r["hid"] for r in discovery["candidates"]}
        for inventory in doc["inventories"]:
            assert inventory["provider"] == discovery["provider"] and inventory["facet"] == "en"
            assert inventory["hid"] in observed and len(inventory["releases"]) <= 10000
            assert len({r["id"] for r in inventory["releases"]}) == len(inventory["releases"])
    finally:
        adb("shell", "am", "force-stop", APP, check=False)
        assert "Success" in adb("shell", "pm", "clear", APP).stdout
    out = Path("canonical-v2-source")
    out.mkdir(exist_ok=False)
    (out / "source.json").write_bytes(extracted.stdout)
    receipt = dict(caseId="mk30-27", sourceSha256=sha(extracted.stdout), packageSha256=digest,
                   packageOrigin="PINNED_UNSIGNED_RESEARCH", discoveryStop=discovery["stop"],
                   candidates=len(observed), overflowSources=doc["overflowSources"],
                   inventories=[dict(hid=r["hid"], stop=r["stop"], releases=len(r["releases"]))
                                for r in doc["inventories"]], chapterCanonical="NOT_EXECUTED",
                   reader="NOT_EXECUTED", oracleStatus="UNREVIEWED")
    (out / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
    print("CANONICAL_V2_SOURCE|" + json.dumps(receipt, separators=(",", ":")))

if __name__ == "__main__":
    main()
