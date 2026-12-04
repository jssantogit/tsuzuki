#!/usr/bin/env python3
"""Prove opt-in language expansion against pinned unsigned provider bytes."""
import argparse
import hashlib
import io
import json
from pathlib import Path
import subprocess
import tempfile
import zipfile

from mangaall_code11_dual_source_unsigned import candidate_bytes

parser = argparse.ArgumentParser()
parser.add_argument("--source", required=True, type=Path)
args = parser.parse_args()
source = args.source.resolve()
kwargs = {"mangadex_internal_reading": True}
baseline = candidate_bytes(source, **kwargs)
expanded = candidate_bytes(source, mangadex_extra_languages=True, **kwargs)
assert baseline == candidate_bytes(source, mangadex_extra_languages=False, **kwargs)
assert expanded == candidate_bytes(source, mangadex_extra_languages=True, **kwargs)
router = "modules/router.js"
dex = "modules/sources/mangadex/modules/mangadex.js"
with zipfile.ZipFile(io.BytesIO(baseline)) as old, zipfile.ZipFile(io.BytesIO(expanded)) as new:
    assert old.namelist() == new.namelist()
    assert {n for n in old.namelist() if old.read(n) != new.read(n)} == {"manifest.json", router, dex}
    manifest = json.loads(old.read("manifest.json"))
    assert manifest["contentLanguages"] == ["en", "pt-br"]
    manifest["contentLanguages"] = ["en", "pt-br", "pt", "es"]
    assert json.loads(new.read("manifest.json")) == manifest
    assert "publication" not in manifest
    assert manifest["version"]["code"] == 11
    test = str(Path(__file__).with_name("test_mangaall_mangadex_languages.mjs").resolve())
    with tempfile.TemporaryDirectory() as temp:
        root = Path(temp)
        (root / "package.json").write_text('{"type":"module"}')
        (root / "http.js").write_text(
            'export const MANGAALL_USER_AGENT = "fixture";\n'
            'export const getMangaDexJson = (...args) => globalThis.mangaDexFixture(...args);\n'
        )
        for archive, mode in ((old, "--baseline"), (new, "--expanded")):
            (root / "router.js").write_bytes(archive.read(router))
            (root / "mangadex.js").write_bytes(archive.read(dex))
            subprocess.run(["node", test, str(root / "router.js"), str(root / "mangadex.js"), mode], check=True)
print("MANGADEX_LANGUAGE_PACKAGE|unsigned=TRUE|baselineUnchanged=TRUE|live=NOT_STARTED|promotion=false"
      "|sha256=" + hashlib.sha256(expanded).hexdigest())
