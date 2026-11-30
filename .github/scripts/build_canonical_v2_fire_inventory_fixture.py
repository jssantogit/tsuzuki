#!/usr/bin/env python3
"""Offline-only single-source research views of the pinned unsigned MangaALL ZIP."""
import hashlib
import io
import json
from pathlib import Path
import subprocess
import sys
import zipfile

from mangaall_code11_dual_source_unsigned import change_one

SOURCE_REPO_SHA = "eabf0f66578b8a34e863a34008d082a5a340c938"

SOURCES = {"mangadex": "mangaDex", "mangadot": "mangaDot", "mangafire": "mangaFire"}
DEX = {"https://api.mangadex.org", "https://uploads.mangadex.org", "https://*.mangadex.network"}
DOT = {"https://mangadot.net"}

def scoped(source_root, source):
    assert source in SOURCES
    sys.path.insert(0, str(source_root / "tooling"))
    from mangaall_future_code11_candidate import unsigned_candidate_zip
    raw = unsigned_candidate_zip(source_root)
    with zipfile.ZipFile(io.BytesIO(raw)) as archive:
        assert archive.testzip() is None
        files = {name: archive.read(name) for name in archive.namelist()}
    for other, variable in SOURCES.items():
        if other == source:
            continue
        module = "future-main.js" if other == "mangadot" else "main.js"
        files["main.js"] = change_one(files["main.js"],
            f'import {variable} from "./modules/sources/{other}/{module}";'.encode(), b"", "IMPORT_"+other)
        files["main.js"] = change_one(files["main.js"],
            f"    {other}: {variable}.reading,".encode(), b"", "ADAPTER_"+other)
        for name in list(files):
            if name.startswith(f"modules/sources/{other}/"):
                del files[name]
    old = b'["mangadex", "mangadot", "mangafire"]'
    new = json.dumps([source]).encode()
    for name, prefix in (("modules/router.js", b"const SOURCE_IDS = Object.freeze("),
                         ("modules/v2-candidate.js", b"export const SOURCE_ORDER = Object.freeze(")):
        files[name] = change_one(files[name], prefix+old+b");", prefix+new+b");", "SCOPE_"+name)
    manifest = json.loads(files["manifest.json"])
    assert manifest["id"] == "app.tsuzuki.mangaall" and manifest["version"]["code"] == 11
    assert "publication" not in manifest
    perms = manifest["permissions"]
    original = set(perms["network"]["origins"])
    assert DEX | DOT <= original
    chosen = DEX if source == "mangadex" else DOT if source == "mangadot" else original - DEX - DOT
    assert chosen and chosen <= original
    perms["network"]["origins"] = sorted(chosen)
    if source != "mangafire":
        perms.pop("browser", None)
    else:
        assert set(perms["browser"]["origins"]) <= chosen
    if source != "mangadot":
        perms.pop("mangaAllChapterSnapshot", None)
    manifest["name"] = "MangaALL — isolated unsigned research "+source
    manifest["contentLanguages"] = ["en"]
    files["manifest.json"] = json.dumps(manifest, ensure_ascii=False, indent=2).encode()
    assert len(files) <= 200 and sum(map(len,files.values())) <= 16_000_000
    out = io.BytesIO()
    with zipfile.ZipFile(out,"w",compression=zipfile.ZIP_DEFLATED,compresslevel=9) as archive:
        for name, data in sorted(files.items()):
            entry = zipfile.ZipInfo(name, date_time=(1980,1,1,0,0,0))
            entry.compress_type = zipfile.ZIP_DEFLATED
            entry.external_attr = 0o100644 << 16
            archive.writestr(entry,data)
    return out.getvalue()

def main():
    root = Path(sys.argv[1]).resolve()
    assert subprocess.check_output(["git","-C",str(root),"rev-parse","HEAD"],text=True).strip()==SOURCE_REPO_SHA
    output = Path("isolated-source-contracts")
    output.mkdir(exist_ok=False)
    for source in ["mangafire"]:
        raw = scoped(root, source)
        assert raw == scoped(root, source)
        folder = output/source
        folder.mkdir()
        with zipfile.ZipFile(io.BytesIO(raw)) as archive:
            assert archive.testzip() is None
            assert not any(name.startswith(f"modules/sources/{other}/") for name in archive.namelist() for other in SOURCES if other!=source)
            archive.extractall(folder)
        (folder/"package.json").write_text('{"type":"module"}')
        asset = Path("app/src/androidTest/assets/mangaall-fire-variants-unsigned.zip")
        asset.parent.mkdir(parents=True, exist_ok=True)
        assert not asset.exists()
        asset.write_bytes(raw)
        asset.with_suffix(".sha256").write_text(hashlib.sha256(raw).hexdigest()+"\n")
        print(f"ISOLATED_PACKAGE|source={source}|sha256={hashlib.sha256(raw).hexdigest()}|unsigned=YES|shipping=NO",flush=True)

if __name__=="__main__":
    main()
