#!/usr/bin/env python3
"""Independent MAL/Kitsu parity first pass. No other catalog or hints."""
import argparse
import base64
import hashlib
import json
import os
import re
import subprocess
from pathlib import Path

import run_mangaall_fv30_first_pass as core
from run_mangaall_fv30_parallel import locked as lock_bc, title_key
from run_mangaall_frozen30_independent_catalog import APP, RUNNER, TEST, adb

LOCK = Path(".github/mangaall-malkitsu30-cohort-lock.json")
LOCK_BLOB = "6d3d160d9db8f30e9ccf12ccba88849d075ca90b"
BASELINE = "ba0b6c7308870f80a4d4dca5b852ecc07ce55370"
CATALOGS = ("mal", "kitsu")
OUT = Path("mk30-results")
SCOPE = "MK30_INDEPENDENT_CATALOG_FIRST_PASS"
HASH = re.compile(r"[0-9a-f]{64}")
DIAGNOSTIC = re.compile(
    r"MANGAALL_CATALOG_DIAGNOSTIC\|index=(\d+)\|offset=\d+\|"
    r"(MAL|KITSU)_SEARCH_CONTRACT\|reason="
    r"(?:CLIENT_ID_MISSING|HTTP_[1-5]\d{2}|NETWORK_FAILURE|SERIALIZATION_FAILURE|OTHER_FAILURE|OK)"
    r"(?:\|total=-?\d+\|rows=\d+)?(?=\s|$)"
)


def locked():
    raw = LOCK.read_bytes()
    assert hashlib.sha1(b"blob " + str(len(raw)).encode() + b"\0" + raw).hexdigest() == LOCK_BLOB
    doc = json.loads(raw)
    assert doc["schemaVersion"] == 1 and doc["baselineSha"] == BASELINE
    assert doc["cohort"] == "MK30_FIXED_20261128"
    assert doc["purpose"] == "MAL_KITSU_INDEPENDENT_PARITY_FIRST_PASS"
    assert doc["oracleStatus"] == "EDITION_AND_CREDIT_REVIEW_PENDING"
    assert tuple(doc["catalogs"]) == CATALOGS
    rows = doc["works"]
    assert [r["index"] for r in rows] == list(range(1, 31))
    assert all(set(r) == {"index", "title", "format", "originalLanguage"} for r in rows)
    assert [sum(r["format"] == f for r in rows) for f in ("manga", "manhwa", "manhua")] == [24, 4, 2]
    assert all({"manga": "ja", "manhwa": "ko", "manhua": "zh"}[r["format"]] == r["originalLanguage"] for r in rows)
    names = {title_key(r["title"]) for r in rows}
    assert len(names) == 30
    a, _ = core.locked()
    prior = {title_key(r["title"]) for r in a}
    for other, _ in lock_bc().values():
        prior.update(title_key(r["title"]) for r in other)
    for path in (".github/mangaall-dual-source-30-cohort-lock.json",
                 ".github/mangaall-japanese-manga-30-cohort-lock.json"):
        prior.update(title_key(t) for t in json.loads(Path(path).read_text())["works"])
    assert not names.intersection(prior)
    return rows, hashlib.sha256(raw).hexdigest()


def catalog_rows(rows, catalog):
    assert catalog in CATALOGS
    return [dict(r, catalog=catalog) for r in rows]


def stage_mal_client_id():
    # Never put the credential in argv, an APK, an artifact, stdout or stderr.
    value = os.environ.get("MAL_CLIENT_ID", "").strip()
    if not re.fullmatch(r"[A-Za-z0-9_-]{8,256}", value):
        raise RuntimeError("MAL_CLIENT_ID_MISSING_OR_INVALID")
    command = ("run-as " + APP + " sh -c 'umask 077; mkdir -p files && "
               "cat > files/mangaall-mal-client-id.ci'")
    result = subprocess.run(["adb", "shell", "-T", command], input=value,
                            text=True, stdout=subprocess.DEVNULL,
                            stderr=subprocess.DEVNULL, timeout=30, check=False)
    if result.returncode:
        raise RuntimeError("MAL_PRIVATE_STAGING_FAILED")


def run_shard(rows, digest, catalog, shard):
    group = catalog_rows(rows, catalog)[shard*10:(shard+1)*10]
    folder = OUT / catalog / f"shard-{shard}"
    folder.mkdir(parents=True, exist_ok=True)
    target = [p for p in Path("app/build/outputs/apk/debug").rglob("*.apk")
              if p.name == "app-debug.apk" or "universal" in p.name]
    tests = list(Path("app/build/outputs/apk/androidTest/debug").rglob("*.apk"))
    assert len(target) == len(tests) == 1
    assert adb("shell", "getprop", "ro.kernel.qemu").stdout.strip() == "1"
    seen, invalid, process_ok, raw = {}, 0, False, ""
    try:
        adb("install", "-r", str(target[0]))
        adb("install", "-r", str(tests[0]))
        adb("shell", "pm", "clear", APP)
        adb("shell", "cmd", "connectivity", "airplane-mode", "disable")
        if catalog == "mal":
            stage_mal_client_id()
        payload = base64.b64encode("\n".join(r["format"] + "::" + r["title"] for r in group).encode()).decode()
        flags = ["-e", "mangaAllMalClientIdFileOptIn", "true"] if catalog == "mal" else []
        result = adb("shell", "am", "instrument", "-w", "-r",
                     "-e", "mangaAllLiveCatalogOptIn", "true",
                     "-e", "mangaAllLiveCatalogSource", catalog,
                     "-e", "worksBase64", payload, "-e", "shardIndex", "0",
                     "-e", "shardCount", "1", *flags, "-e", "class", TEST, RUNNER,
                     timeout=950, check=False)
        raw = result.stdout
        process_ok = result.returncode == 0 and "INSTRUMENTATION_CODE: -1" in raw and "OK (1 test)" in raw
        seen, invalid = core.parse(raw, group)
    except (RuntimeError, subprocess.SubprocessError):
        print(f"MK30|catalog={catalog}|shard={shard}|instrumentation=FAILED_OR_TIMED_OUT")
    finally:
        adb("shell", "am", "force-stop", APP, check=False)
        # Remove stored credential and all staged data, even on failure.
        cleanup = adb("shell", "pm", "clear", APP, check=False)
        process_ok &= cleanup.returncode == 0 and "Success" in cleanup.stdout
    works = [seen.get(r["index"], dict(index=r["index"], catalog=catalog,
        status="NOT_OBSERVED", identityDigest=None, creatorDigests=[])) for r in group]
    complete = process_ok and invalid == 0 and len(seen) == len(group)
    accepted = [r for r in works if r["status"] == "CATALOG_IDENTITY_ATTESTED"]
    ok = complete and len(accepted) == len({r["identityDigest"] for r in accepted}) == 10
    diagnostics = []
    for match in DIAGNOSTIC.finditer(raw):
        local = int(match.group(1))
        if 0 <= local < len(group) and match.group(2).lower() == catalog and len(diagnostics) < 256:
            line = match.group(0).replace(f"index={local}|", f"index={group[local]['index']}|", 1)
            diagnostics.append(line)
            print(line)
    (folder / "pagination.txt").write_text("\n".join(diagnostics) + "\n")
    (folder / "verdict.json").write_text(json.dumps(dict(schemaVersion=1, corpusSha256=digest,
        scope=SCOPE, catalog=catalog, shard=shard, complete=complete, processOk=process_ok,
        invalidAttestations=invalid, outcome="PASS" if ok else "RED", works=works), indent=2) + "\n")
    for row in works:
        print(f"MK30|catalog={catalog}|index={row['index']}|outcome={row['status']}")
    return ok


def aggregate(rows, digest):
    result = {}
    for catalog in CATALOGS:
        actual, valid = [], True
        for shard in range(3):
            path = OUT / catalog / f"shard-{shard}" / "verdict.json"
            if not path.is_file():
                valid = False
                continue
            doc = json.loads(path.read_text())
            works = doc.get("works", [])
            valid &= (doc.get("schemaVersion") == 1 and doc.get("corpusSha256") == digest
                      and doc.get("scope") == SCOPE and doc.get("catalog") == catalog
                      and doc.get("shard") == shard and doc.get("complete") is True
                      and doc.get("processOk") is True and doc.get("invalidAttestations") == 0
                      and [(r["index"], r["catalog"]) for r in works] ==
                          [(i, catalog) for i in range(shard*10+1, shard*10+11)])
            actual.extend(works)
        accepted = [r for r in actual if r["status"] == "CATALOG_IDENTITY_ATTESTED"
                    and HASH.fullmatch(r.get("identityDigest") or "")
                    and r.get("creatorDigests")
                    and all(HASH.fullmatch(v) for v in r["creatorDigests"])]
        unique = len({r["identityDigest"] for r in accepted})
        result[catalog] = dict(complete=valid and len(actual) == 30, attested=len(accepted), unique=unique,
                               works=actual, acceptedIndices=[r["index"] for r in accepted])
        print(f"MK30|catalog={catalog}|attested={len(accepted)}/30|unique={unique}|complete={valid}")
    a, b = (set(result[c]["acceptedIndices"]) for c in CATALOGS)
    ok = all(v["complete"] and v["unique"] == v["attested"] == 30 for v in result.values())
    OUT.mkdir(exist_ok=True)
    (OUT / "summary.json").write_text(json.dumps(dict(schemaVersion=1, scope=SCOPE,
        corpusSha256=digest, outcome="PASS" if ok else "RED", catalogs=result,
        both=sorted(a & b), onlyMal=sorted(a - b), onlyKitsu=sorted(b - a),
        neither=sorted(set(range(1,31)) - (a|b)), independentEditionOracle="PENDING",
        crossCatalogEditionEquivalence="NOT_PROVEN", reading="NOT_RUN"), indent=2) + "\n")
    print(f"MK30|outcome={'PASS' if ok else 'RED'}|both={len(a & b)}/30|observations={sum(len(v['works']) for v in result.values())}/60")
    return ok


def main():
    p = argparse.ArgumentParser()
    m = p.add_mutually_exclusive_group(required=True)
    m.add_argument("--check-lock", action="store_true")
    m.add_argument("--shard", type=int, choices=range(3))
    m.add_argument("--aggregate", action="store_true")
    p.add_argument("--catalog", choices=CATALOGS)
    a = p.parse_args()
    rows, digest = locked()
    if a.check_lock:
        for catalog in CATALOGS:
            # Same exact format, provenance, creator and no-hints parser as FV30.
            row = catalog_rows(rows, catalog)[0]
            record = dict(schemaVersion=1, mode="DIRECT_LIVE_ANDROID_CATALOG_ONLY",
                catalogSource=catalog, canonical="NOT_EXECUTED_HOST", status="RESOLVED",
                provider=catalog, providerId="42", externalIds={}, catalogsQueried=1, catalogsFailed=0,
                format="MANGA", creatorsAttested=True, authors=["Fixture"], artists=[], query=row["title"],
                caseId=core.case_id(row["title"]), retrievalHintUsed=False,
                creatorConstraintUsed=False, creatorAliasesUsed=False, editionExtentUsed=False)
            def line(data):
                return "MANGAALL_CATALOG_ATTESTATION|" + base64.b64encode(json.dumps(data).encode()).decode()
            assert core.parse(line(record), [row])[0][1]["status"] == "CATALOG_IDENTITY_ATTESTED"
            assert core.parse(line(dict(record, catalogSource="shikimori")), [row])[1] == 1
            assert core.parse(line(dict(record, editionExtentUsed=True)), [row])[1] == 1
            assert core.parse(line(dict(record, creatorsAttested=False)), [row])[0][1]["status"] == "CREATOR_PROVENANCE_UNVERIFIED"
        print("MK30|preflight=PASS|works=30|observations=60|owners=MAL,KITSU|hints=NONE")
        return True
    if a.aggregate:
        return aggregate(rows, digest)
    if a.catalog is None:
        p.error("--catalog required for shard")
    return run_shard(rows, digest, a.catalog, a.shard)


if __name__ == "__main__":
    raise SystemExit(0 if main() else 1)
