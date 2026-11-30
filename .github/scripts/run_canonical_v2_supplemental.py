#!/usr/bin/env python3
"""Supplement only missing catalog observations from the immutable MK27 pilot."""
import argparse
import base64
import hashlib
import json
import subprocess
from pathlib import Path

from run_canonical_v2_capture import APP, RUNNER, TEST, adb, stage_mal_client_id, validate_capture

DIGEST = "052a92ad86220a93064da3222a51d57dff687d5380850cf644ffbaa23835cfaf"
PROVIDERS = {"mal", "shikimori", "mangaupdates"}
QUERY = "Nae ID neun Gangnam Miin!"

def one(root, name):
    matches = list(root.rglob(name))
    assert len(matches) == 1
    return matches[0]

def main(root):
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
    paired = validate_capture(original, case)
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
        request = dict(caseId="mk30-27", title=case["title"], format=case["format"].upper())
        payload = base64.b64encode(json.dumps(request, ensure_ascii=False).encode()).decode()
        result = adb("shell", "am", "instrument", "-w", "-r",
                     "-e", "canonicalV2CaptureOptIn", "I_ACCEPT_CANONICAL_V2_CAPTURE_ONLY",
                     "-e", "canonicalV2Request", payload,
                     "-e", "canonicalV2SupplementalSha256", DIGEST,
                     "-e", "class", TEST, RUNNER, timeout=950, check=False)
        assert result.returncode == 0 and "INSTRUMENTATION_CODE: -1" in result.stdout
        assert "OK (1 test)" in result.stdout
        extracted = subprocess.run(
            ["adb", "exec-out", "run-as", APP, "cat", "files/canonical-v2-capture.json"],
            capture_output=True, check=False, timeout=30)
        assert extracted.returncode == 0 and 0 < len(extracted.stdout) <= 4_000_000
        data = json.loads(extracted.stdout)
        assert set(data) == {"plan", "capture"}
        plan = data["plan"]
        assert plan["originalSha256"] == DIGEST and plan["originalTitle"] == case["title"]
        assert plan["queries"] == [QUERY] and set(plan["providers"]) == PROVIDERS
        capture = data["capture"]
        assert set(capture) == {"replay", "reports"}
        reports = capture["reports"]
        assert len(reports) == 3 and {r["provider"] for r in reports} == PROVIDERS
        assert all(r["query"] == QUERY for r in reports)
        # Reuse the original strict structural validator with a placeholder
        # fourth catalog report from the immutable capture. Never publish it
        # as part of the supplemental response.
        combined = dict(paired)
        combined["v2"] = dict(capture, reports=reports + [
            dict(r, query=QUERY) for r in paired["v2"]["reports"] if r["provider"] == "kitsu"
        ])
        # The placeholder's original details must remain available to validation.
        combined["v2"]["replay"] = dict(capture["replay"],
            works=capture["replay"]["works"] + [
                w for w in paired["v2"]["replay"]["works"] if w["ref"]["provider"] == "kitsu"
            ])
        # Query validation in the paired validator is tied to the original
        # requested title, so normalize report labels only in this temporary copy.
        combined["v2"]["reports"] = [dict(r, query=case["title"]) for r in combined["v2"]["reports"]]
        validate_capture(json.dumps(combined).encode(), case)
        assert all(w["ref"]["provider"] in PROVIDERS for w in capture["replay"]["works"])
        assert all(p["ref"]["provider"] in PROVIDERS for p in capture["replay"].get("people", []))
    finally:
        adb("shell", "am", "force-stop", APP, check=False)
        cleanup = adb("shell", "pm", "clear", APP, check=False)
        assert cleanup.returncode == 0 and "Success" in cleanup.stdout
    out = Path("canonical-v2-supplemental")
    out.mkdir(exist_ok=False)
    (out / "supplemental.json").write_bytes(extracted.stdout)
    summary = dict(schemaVersion=1, caseId="mk30-27", originalSha256=DIGEST,
                   supplementalSha256=hashlib.sha256(extracted.stdout).hexdigest(),
                   query=QUERY, providers=[dict(provider=r["provider"], state=r["state"],
                      observed=len(r["observed"]), verifiedDetails=len(r["verifiedDetails"])) for r in reports],
                   oracleStatus="UNREVIEWED", chapterCanonical="NOT_EXECUTED")
    (out / "receipt.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n")
    print("CANONICAL_V2_SUPPLEMENTAL|" + json.dumps(summary, ensure_ascii=False, separators=(",", ":")))

if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--original", type=Path, required=True)
    main(parser.parse_args().original)
