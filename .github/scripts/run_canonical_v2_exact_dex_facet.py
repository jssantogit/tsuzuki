#!/usr/bin/env python3
"""Run the single metadata-only Android test; never automatically retry."""
import json
from pathlib import Path
import re
from run_mangaall_frozen30_independent_catalog import APP, RUNNER, adb

TEST = ("eu.kanade.tachiyomi.provider.runtime."
        "CanonicalV2ExactDexFacetInstrumentedTest#captureExactPortugueseChapter")

def main():
    assert adb("shell", "getprop", "ro.kernel.qemu").stdout.strip() == "1"
    target = [p for p in Path("app/build/outputs/apk/debug").rglob("*.apk")
              if p.name == "app-debug.apk" or "universal" in p.name]
    tests = list(Path("app/build/outputs/apk/androidTest/debug").rglob("*.apk"))
    assert len(target) == len(tests) == 1
    Path("exact-facet").mkdir(exist_ok=False)
    try:
        adb("install", "-r", str(target[0]))
        adb("install", "-r", str(tests[0]))
        assert "Success" in adb("shell", "pm", "clear", APP).stdout
        result = adb("shell", "am", "instrument", "-w", "-r",
                     "-e", "canonicalV2DexFacetOptIn", "I_ACCEPT_EXACT_DEX_METADATA_ONLY",
                     "-e", "class", TEST, RUNNER, timeout=200, check=False)
        markers = re.findall(r"EXACT_DEX_FACET\|[^\r\n]+", result.stdout)
        assert len(markers) == 1
        receipt = dict(part.split("=", 1) for part in markers[0].split("|")[1:])
        assert receipt["case"] == "fv30a-10" and receipt["facet"] == "pt-br"
        assert receipt["reader"] == receipt["canonical"] == "NOT_EXECUTED"
        Path("exact-facet/receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
        print(markers[0])
        assert result.returncode == 0 and "OK (1 test)" in result.stdout
        assert receipt["outcome"] == "EXACT_RELEASE_OBSERVED"
        assert receipt["terminal"] == receipt["expectedMatch"] == "true"
        assert receipt["observed"] == receipt["chapterOne"] == "1"
        assert receipt["rejected"] == "0" and 1 <= int(receipt["requests"]) <= 4
    finally:
        adb("shell", "am", "force-stop", APP, check=False)
        cleanup = adb("shell", "pm", "clear", APP, check=False)
        assert cleanup.returncode == 0 and "Success" in cleanup.stdout

if __name__ == "__main__":
    main()
