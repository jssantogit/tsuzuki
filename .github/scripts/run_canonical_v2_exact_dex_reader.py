#!/usr/bin/env python3
"""Exact unbound release replay across process restart, no canonical SQLite gate."""
import json
from pathlib import Path
import re
from run_mangaall_frozen30_independent_catalog import APP, RUNNER, adb

TEST = ("eu.kanade.tachiyomi.provider.runtime."
        "CanonicalV2ExactDexReaderInstrumentedTest")
RELEASE = "bb9f149b05def04d672cb08e7b4aeec661a754079d78b688b90cb5513f58fe83"

def parse(log, phase):
    markers = re.findall(r"EXACT_DEX_READER\|[^\r\n]+", log)
    assert len(markers) == 1
    pairs = [part.split("=", 1) for part in markers[0].split("|")[1:]]
    row = dict(pairs)
    assert len(pairs) == len(row)
    assert row["phase"] == phase and row["case"] == "fv30a-10" and row["facet"] == "pt-br"
    assert row["canonical"] == "NOT_EXECUTED" and int(row["pid"]) > 0
    assert row["rejected"] == "0"
    return row

def invoke(method, phase):
    r = adb("shell", "am", "instrument", "-w", "-r",
            "-e", "canonicalV2DexFacetOptIn", "I_ACCEPT_EXACT_DEX_READER_DIAGNOSTIC",
            "-e", "class", TEST + "#" + method, RUNNER, timeout=200, check=False)
    row = parse(r.stdout, phase)
    print("EXACT_DEX_READER_RESULT|" + json.dumps(row, separators=(",", ":")))
    Path("exact-reader", phase.lower() + ".json").write_text(json.dumps(row, indent=2) + "\n")
    assert r.returncode == 0 and "OK (1 test)" in r.stdout
    return row

def main():
    assert adb("shell", "getprop", "ro.kernel.qemu").stdout.strip() == "1"
    target = [p for p in Path("app/build/outputs/apk/debug").rglob("*.apk")
              if p.name == "app-debug.apk" or "universal" in p.name]
    tests = list(Path("app/build/outputs/apk/androidTest/debug").rglob("*.apk"))
    assert len(target) == len(tests) == 1
    Path("exact-reader").mkdir(exist_ok=False)
    try:
        adb("install", "-r", str(target[0]))
        adb("install", "-r", str(tests[0]))
        assert "Success" in adb("shell", "pm", "clear", APP).stdout
        c = invoke("collectExactRelease", "COLLECT")
        assert c["outcome"] == "EXACT_RELEASE_OBSERVED"
        assert c["terminal"] == c["expectedMatch"] == "true"
        assert c["observed"] == c["chapterOne"] == "1"
        assert c["lastStatus"] == "200" and 1 <= int(c["requests"]) <= 4
        adb("shell", "am", "force-stop", APP)
        r = invoke("readRestoredExactRelease", "RESTORE")
        assert c["pid"] != r["pid"]
        assert r["release"] == RELEASE and r["outcome"] == "FIRST_PAGE_DECODED"
        assert r["sqlite"] == "NOT_EXECUTED" and r["imageRequests"] == "1"
        assert 1 <= int(r["requests"]) <= 2 and int(r["pages"]) > 0
        report = dict(caseId="fv30a-10", facet="pt-br", releaseDigest=RELEASE,
                      restartObserved=True, sourceReceiptRestored=True,
                      firstPageDecoded=True, canonicalSQLite="NOT_EXECUTED",
                      canonicalPromotion=False, readerUI="NOT_TESTED")
        Path("exact-reader/report.json").write_text(json.dumps(report, indent=2) + "\n")
    finally:
        adb("shell", "am", "force-stop", APP, check=False)
        cleanup = adb("shell", "pm", "clear", APP, check=False)
        assert cleanup.returncode == 0 and "Success" in cleanup.stdout

if __name__ == "__main__":
    main()
