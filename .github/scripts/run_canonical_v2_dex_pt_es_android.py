#!/usr/bin/env python3
"""Run isolated real Android/QuickJS contract against entirely mocked transport."""
import json
from pathlib import Path
import subprocess

from run_mangaall_frozen30_canonical_persistence import APP, RUNNER, adb

TEST = "eu.kanade.tachiyomi.provider.runtime.CanonicalV2DexPtEsInstrumentedTest"

def main():
    assert adb("shell", "getprop", "ro.kernel.qemu").stdout.strip() == "1"
    targets = [p for p in Path("app/build/outputs/apk/debug").rglob("*.apk")
               if p.name == "app-debug.apk" or "universal" in p.name]
    tests = list(Path("app/build/outputs/apk/androidTest/debug").rglob("*.apk"))
    assert len(targets) == len(tests) == 1
    out = Path("dex-pt-es-android")
    out.mkdir(exist_ok=True)
    try:
        adb("install", "-r", str(targets[0]))
        adb("install", "-r", str(tests[0]))
        assert "Success" in adb("shell", "pm", "clear", APP).stdout
        # No live source access: explicitly disable network in the emulator.
        adb("shell", "cmd", "connectivity", "airplane-mode", "enable")
        assert adb("shell", "settings", "get", "global", "airplane_mode_on").stdout.strip() == "1"
        result = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", TEST, RUNNER,
                     check=False, timeout=240)
        raw = result.stdout
        rows = [line.strip() for line in raw.splitlines() if line.startswith("DEX_PT_ES_ANDROID|")]
        expected = [f"DEX_PT_ES_ANDROID|facet={facet}|lookup=PASS|cursor=PASS|chapters=PASS|pages=PASS|network=MOCK_ONLY"
                    for facet in ("pt", "es")]
        passed = (result.returncode == 0 and "INSTRUMENTATION_CODE: -1" in raw and
                  "OK (1 test)" in raw and rows == expected)
        (out / "verdict.json").write_text(json.dumps(dict(outcome="PASS" if passed else "RED",
            facets=["pt", "es"], observations=rows, synthetic=True, providerRequests=0,
            canonicalPromotion=False), indent=2) + "\n")
        # The fixture contains no personal or actual source content.
        print(raw)
        assert passed
    finally:
        adb("shell", "am", "force-stop", APP, check=False)
        adb("shell", "pm", "clear", APP, check=False)
        adb("shell", "cmd", "connectivity", "airplane-mode", "disable", check=False)

if __name__ == "__main__":
    main()
