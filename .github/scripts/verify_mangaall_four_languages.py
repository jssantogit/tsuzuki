#!/usr/bin/env python3
"""Verify the unsigned four-language overlay against pinned code10 sources."""
import io
import json
import sys
import tempfile
import subprocess
from pathlib import Path
import zipfile

from mangaall_code11_dual_source_unsigned import candidate_bytes

root = Path(sys.argv[1]).resolve()
with zipfile.ZipFile(io.BytesIO(candidate_bytes(root))) as baseline, zipfile.ZipFile(
        io.BytesIO(candidate_bytes(root, four_languages=True))) as candidate:
    manifest = json.loads(candidate.read("manifest.json"))
    assert manifest["contentLanguages"] == ["pt-br", "pt", "en", "es"]
    assert "publication" not in manifest
    assert json.loads(baseline.read("manifest.json"))["contentLanguages"] == ["en", "pt-br"]
    assert set(baseline.namelist()) == set(candidate.namelist())
    allowed = {"manifest.json", "modules/router.js", "modules/sources/mangadex/modules/mangadex.js"}
    assert {n for n in baseline.namelist() if baseline.read(n) != candidate.read(n)} == allowed
    with tempfile.TemporaryDirectory() as tmp:
        candidate.extractall(tmp)
        Path(tmp, "package.json").write_text('{"type":"module"}')
        subprocess.run(["node", str(Path(__file__).with_name("test_mangaall_four_languages.mjs")), tmp], check=True)
print("MANGAALL_FOUR_LANGUAGES|unsigned=TRUE|manifest=PASS|scope=MANGADEX|live=NOT_RUN")
