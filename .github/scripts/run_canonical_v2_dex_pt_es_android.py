#!/usr/bin/env python3
"""Run isolated real Android/QuickJS contract against entirely mocked transport."""
import json
from pathlib import Path
import sys
import unittest

from run_mangaall_frozen30_canonical_persistence import APP, RUNNER, adb

TEST = "eu.kanade.tachiyomi.provider.runtime.CanonicalV2DexPtEsInstrumentedTest"

PREFIX = "DEX_PT_ES_ANDROID|"
EXPECTED = [f"{PREFIX}facet={facet}|lookup=PASS|cursor=PASS|chapters=PASS|pages=PASS|hid=PASS|network=MOCK_ONLY"
            for facet in ("pt", "es")]


def assess(raw, returncode):
    rows = []
    malformed = False
    for line in raw.splitlines():
        if PREFIX not in line:
            continue
        if line.startswith("INSTRUMENTATION_STATUS: stream=" + PREFIX):
            rows.append(line.removeprefix("INSTRUMENTATION_STATUS: stream="))
        elif line.startswith(PREFIX):
            rows.append(line)
        else:
            malformed = True
    passed = (returncode == 0 and "INSTRUMENTATION_CODE: -1" in raw
              and "OK (1 test)" in raw and "FAILURES!!!" not in raw
              and not malformed and rows == EXPECTED)
    return passed, rows


class VerdictTest(unittest.TestCase):
    def setUp(self):
        self.log = "\n".join("INSTRUMENTATION_STATUS: stream=" + row for row in EXPECTED)
        self.log += "\nOK (1 test)\nINSTRUMENTATION_CODE: -1"

    def test_real_android_stream_prefix(self):
        self.assertEqual(assess(self.log, 0), (True, EXPECTED))

    def test_duplicate_rejected(self):
        self.assertFalse(assess(self.log + "\n" + EXPECTED[0], 0)[0])

    def test_missing_hid_rejected(self):
        self.assertFalse(assess(self.log.replace("|hid=PASS", ""), 0)[0])

    def test_failed_instrumentation_rejected(self):
        self.assertFalse(assess(self.log, 1)[0])
        self.assertFalse(assess(self.log.replace("CODE: -1", "CODE: 0"), 0)[0])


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
        passed, rows = assess(raw, result.returncode)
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
    if sys.argv[1:] == ["--selftest"]:
        unittest.main(argv=[sys.argv[0]])
    elif not sys.argv[1:]:
        main()
    else:
        raise SystemExit("unexpected arguments")
