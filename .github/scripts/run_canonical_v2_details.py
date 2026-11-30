#!/usr/bin/env python3
"""Investigate only IDs justified by the two immutable MK27 captures."""
import argparse
import base64
import hashlib
import json
import subprocess
from pathlib import Path

from run_canonical_v2_capture import (
    APP, RUNNER, TEST, adb, stage_mal_client_id, validate_capture, validate_evidence_records,
)

DIGEST = "052a92ad86220a93064da3222a51d57dff687d5380850cf644ffbaa23835cfaf"
EXTRA_DIGEST = "68246a32f9242e6213c8021bc23cc5e284c2e3f7d25f048ceab5ffc28b8e71c4"

def one(root, name):
    matches = list(root.rglob(name))
    assert len(matches) == 1
    return matches[0]

def main(root, extra_root, plan_root):
    original = one(root, "capture.json").read_bytes()
    receipt = json.loads(one(root, "receipt.json").read_text())
    manifest = one(root, "manifest.json").read_bytes()
    assert hashlib.sha256(original).hexdigest() == receipt["captureSha256"] == DIGEST
    assert hashlib.sha256(manifest).hexdigest() == receipt["manifestSha256"]
    assert receipt["scope"] == "CANONICAL_V2_ANDROID_PAIRED_CATALOG_CAPTURE"
    assert receipt["caseId"] == "mk30-27"
    cases = [c for c in json.loads(manifest)["cases"] if c["caseId"] == "mk30-27"]
    assert len(cases) == 1 and cases[0]["captureEligible"]
    case = cases[0]
    validate_capture(original, case)
    extra = one(extra_root, "supplemental.json").read_bytes()
    extra_receipt = json.loads(one(extra_root, "receipt.json").read_text())
    assert hashlib.sha256(extra).hexdigest() == extra_receipt["supplementalSha256"] == EXTRA_DIGEST
    assert extra_receipt["originalSha256"] == DIGEST
    assert extra_receipt["caseId"] == "mk30-27"
    expected = json.loads(one(plan_root, "detail-investigation.json").read_text())
    assert expected["originalSha256"] == DIGEST and expected["supplementalSha256"] == EXTRA_DIGEST
    assert 0 < len(expected["targets"]) <= 16
    assert not expected["overflowProviders"]
    assert all(t["ref"]["provider"] in {"mal", "shikimori", "mangaupdates"} for t in expected["targets"])
    assert adb("shell", "getprop", "ro.kernel.qemu").stdout.strip() == "1"
    targets = [p for p in Path("app/build/outputs/apk/debug").rglob("*.apk")
               if p.name == "app-debug.apk" or "universal" in p.name]
    tests = list(Path("app/build/outputs/apk/androidTest/debug").rglob("*.apk"))
    assert len(targets) == len(tests) == 1
    try:
        adb("install", "-r", str(targets[0]))
        adb("install", "-r", str(tests[0]))
        assert "Success" in adb("shell", "pm", "clear", APP).stdout
        adb("shell", "cmd", "connectivity", "airplane-mode", "disable")
        stage_mal_client_id()
        command = f"run-as {APP} sh -c 'umask 077; mkdir -p files; cat > files/canonical-v2-original.json'"
        stage = subprocess.run(["adb", "shell", "-T", command], input=original,
                               capture_output=True, timeout=30, check=False)
        assert stage.returncode == 0
        command = f"run-as {APP} sh -c 'umask 077; cat > files/canonical-v2-supplemental.json'"
        stage = subprocess.run(["adb", "shell", "-T", command], input=extra,
                               capture_output=True, timeout=30, check=False)
        assert stage.returncode == 0
        request = dict(caseId="mk30-27", title=case["title"], format=case["format"].upper())
        payload = base64.b64encode(json.dumps(request, ensure_ascii=False).encode()).decode()
        result = adb("shell", "am", "instrument", "-w", "-r",
                     "-e", "canonicalV2CaptureOptIn", "I_ACCEPT_CANONICAL_V2_CAPTURE_ONLY",
                     "-e", "canonicalV2Request", payload,
                     "-e", "canonicalV2SupplementalSha256", DIGEST,
                     "-e", "canonicalV2DetailSha256", EXTRA_DIGEST,
                     "-e", "class", TEST, RUNNER, timeout=950, check=False)
        assert result.returncode == 0 and "INSTRUMENTATION_CODE: -1" in result.stdout
        assert "OK (1 test)" in result.stdout
        extracted = subprocess.run(
            ["adb", "exec-out", "run-as", APP, "cat", "files/canonical-v2-capture.json"],
            capture_output=True, check=False, timeout=30)
        assert extracted.returncode == 0 and 0 < len(extracted.stdout) <= 4_000_000
        data = json.loads(extracted.stdout)
        assert set(data) == {"plan", "details"}
        assert data["plan"] == expected
        assert [d["target"] for d in data["details"]] == expected["targets"]
        for detail in data["details"]:
            assert set(detail) == {"target", "work", "people"}
            ref = detail["target"]["ref"]
            assert detail["work"]["ref"] == ref
            validate_evidence_records(dict(works=[detail["work"]], people=detail["people"]), {ref["provider"]})
    finally:
        adb("shell", "am", "force-stop", APP, check=False)
        cleanup = adb("shell", "pm", "clear", APP, check=False)
        assert cleanup.returncode == 0 and "Success" in cleanup.stdout
    out = Path("canonical-v2-details")
    out.mkdir(exist_ok=False)
    (out / "details.json").write_bytes(extracted.stdout)
    summary = dict(schemaVersion=1, caseId="mk30-27", originalSha256=DIGEST,
                   supplementalSha256=EXTRA_DIGEST, detailsSha256=hashlib.sha256(extracted.stdout).hexdigest(),
                   records=[dict(ref=d["work"]["ref"], state=d["work"]["state"],
                                 titles=d["work"].get("titles", []), credits=d["work"].get("credits", []),
                                 publishedLinks=d["work"].get("publishedLinks", [])) for d in data["details"]],
                   searches="NOT_EXECUTED", oracleStatus="UNREVIEWED", chapterCanonical="NOT_EXECUTED")
    (out / "receipt.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n")
    print("CANONICAL_V2_DETAILS|" + json.dumps(summary, ensure_ascii=False, separators=(",", ":")))

if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--original", type=Path, required=True)
    parser.add_argument("--supplemental", type=Path, required=True)
    parser.add_argument("--plan", type=Path, required=True)
    args = parser.parse_args()
    main(args.original, args.supplemental, args.plan)
