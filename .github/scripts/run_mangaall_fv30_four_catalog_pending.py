#!/usr/bin/env python3
"""Focused four-catalog diagnosis, independent of MK30 and original FV first pass."""
import argparse
import base64
import hashlib
import json
import re
import subprocess
from pathlib import Path
import run_mangaall_fv30_first_pass as first
import run_mangaall_fv30_parallel as parallel
from run_mangaall_frozen30_independent_catalog import APP, RUNNER, TEST, adb, classify
from run_mangaall_malkitsu30 import stage_mal_client_id
from mangaall_research_cohort import creator_key

CATALOGS = ("mal", "kitsu", "shikimori", "mangaupdates")
OUT = Path("fv30-four-catalog-results")
HISTORY = Path("fv30-four-catalog-history/summary.json")
SCOPE = "FV30_FOUR_CATALOG_PENDING_DIAGNOSTIC"
PENDING = (("fv30a", 29), ("fv30c", 10))
CONTEXT = {
    ("fv30a", 29): dict(query="妖神记", credits=[], aliases={}, minimum=None,
                       references=["https://anilist.org/manhua/2448-yao-shen-ji",
                                   "https://www.donghuafan.com/pt/donghua/tales-of-demons-and-gods/adaptations/manhua"]),
    ("fv30c", 10): dict(query="Seiken no Blacksmith", credits=["Kotaro Yamada", "Isao Miura"],
                        aliases={"Kotaro Yamada": ["Koutarou Yamada", "Kōtarō Yamada"]}, minimum=10,
                        references=["https://sevenseasentertainment.com/books/the-sacred-blacksmith-vol-10/",
                                    "https://nogitsu.com/manga/the-sacred-blacksmith",
                                    "https://en.wikipedia.org/wiki/The_Sacred_Blacksmith"]),
}
DIAG = re.compile(r"MANGAALL_CATALOG_DIAGNOSTIC\|index=(\d+)\|offset=\d+\|"
                  r"(?:MAL|KITSU|SHIKI|MU)_SEARCH_CONTRACT\|reason="
                  r"(?:CLIENT_ID_MISSING|HTTP_[1-5]\d{2}|NETWORK_FAILURE|SERIALIZATION_FAILURE|OTHER_FAILURE|OK|"
                  r"FIRST_GEOMETRY|PAGE_GEOMETRY|ROW_COUNT|INVALID_OR_REPEATED_ID)"
                  r"(?:\|page=-?\d+\|size=-?\d+\|total=-?\d+\|rows=\d+|\|total=-?\d+\|rows=\d+)?(?=\s|$)")


def load():
    rows_a, _ = first.locked()
    data = {"fv30a": rows_a}
    data.update({k: v[0] for k, v in parallel.locked().items()})
    history = json.loads(HISTORY.read_text())
    assert history["scope"] == "FV30_ABC_FOUR_CATALOG_BASELINE"
    assert history["uniqueCandidates"] == 88 and history["duplicateGroups"] == []
    assert {(c, i) for c, indices in history["remaining"].items() for i in indices} == set(PENDING)
    rows = []
    for c, i in PENDING:
        row = data[c][i-1]
        assert row["index"] == i
        rows.append(dict(cohort=c, index=i, title=row["title"], format=row["format"]))
    assert [(r["title"], r["format"]) for r in rows] == [
        ("Tales of Demons and Gods", "manhua"), ("The Sacred Blacksmith", "manga")]
    return rows


def b64(value):
    return base64.b64encode(json.dumps(value, ensure_ascii=False).encode()).decode()


def names_digest(value):
    return hashlib.sha256(" ".join(creator_key(value)).encode()).hexdigest()


def cases(rows, catalog, mode):
    group = []
    for row in rows:
        context = CONTEXT[row["cohort"], row["index"]] if mode == "editorial" else dict(
            query=row["title"], credits=[], aliases={}, minimum=None, references=[])
        group.append(dict(row, catalog=catalog, mode=mode, **context))
    return group


def parse(raw, group):
    by_query = {r["query"]: r for r in group}
    seen, invalid = {}, 0
    for match in re.finditer(r"MANGAALL_CATALOG_ATTESTATION\|([A-Za-z0-9+/=]+)", raw):
        try:
            record = json.loads(base64.b64decode(match.group(1), validate=True))
            row = by_query[record["query"]]
            key = (row["cohort"], row["index"])
            assert key not in seen and record["caseId"] == first.case_id(row["query"])
            assert record["retrievalHintUsed"] is False
            assert record["creatorConstraintUsed"] is bool(row["credits"])
            assert record["creatorAliasesUsed"] is bool(row["aliases"])
            assert record["editionExtentUsed"] is (row["minimum"] is not None)
            status, identity = classify(record, row["catalog"], row["format"].upper())
            assert status != "INVALID_ATTESTATION"
            credits = []
            if status == "CATALOG_IDENTITY_ATTESTED":
                credits = sorted({names_digest(n) for n in record["authors"] + record["artists"]})
                assert all(set(map(names_digest, [n] + row["aliases"].get(n, []))).intersection(credits)
                           for n in row["credits"])
            seen[key] = dict(cohort=row["cohort"], index=row["index"], catalog=row["catalog"],
                             mode=row["mode"], status=status, identityDigest=identity,
                             creatorDigests=credits)
        except (AssertionError, KeyError, ValueError, TypeError, AttributeError):
            invalid += 1
    return seen, invalid


def run(rows, catalog):
    target = [p for p in Path("app/build/outputs/apk/debug").rglob("*.apk")
              if p.name == "app-debug.apk" or "universal" in p.name]
    tests = list(Path("app/build/outputs/apk/androidTest/debug").rglob("*.apk"))
    assert len(target) == len(tests) == 1
    assert adb("shell", "getprop", "ro.kernel.qemu").stdout.strip() == "1"
    folder = OUT / catalog
    folder.mkdir(parents=True, exist_ok=True)
    output, valid, diagnostics = [], True, []
    try:
        adb("install", "-r", str(target[0]))
        adb("install", "-r", str(tests[0]))
        for mode in ("original", "editorial"):
            adb("shell", "pm", "clear", APP)
            adb("shell", "cmd", "connectivity", "airplane-mode", "disable")
            if catalog == "mal":
                stage_mal_client_id()
            group = cases(rows, catalog, mode)
            payload = base64.b64encode("\n".join(r["format"]+"::"+r["query"] for r in group).encode()).decode()
            flags = ["-e", "mangaAllMalClientIdFileOptIn", "true"] if catalog == "mal" else []
            # Each mode and catalog runs independently; no catalog fallback or preselected IDs.
            result = adb("shell", "am", "instrument", "-w", "-r",
                         "-e", "mangaAllLiveCatalogOptIn", "true",
                         "-e", "mangaAllLiveCatalogSource", catalog,
                         "-e", "worksBase64", payload, "-e", "shardIndex", "0", "-e", "shardCount", "1",
                         "-e", "catalogRequiredCreditsBase64", b64({r["query"]:r["credits"] for r in group if r["credits"]}),
                         "-e", "catalogRequiredCreatorAliasesBase64", b64({r["query"]:r["aliases"] for r in group if r["aliases"]}),
                         "-e", "catalogMinimumVolumesBase64", b64({r["query"]:r["minimum"] for r in group if r["minimum"]}),
                         *flags, "-e", "class", TEST, RUNNER, timeout=950, check=False)
            raw = result.stdout
            seen, invalid = parse(raw, group)
            valid &= (result.returncode == 0 and "INSTRUMENTATION_CODE: -1" in raw
                      and "OK (1 test)" in raw and invalid == 0 and len(seen) == 2)
            output.extend(seen.values())
            for match in DIAG.finditer(raw):
                local = int(match.group(1))
                if 0 <= local < len(group) and len(diagnostics) < 256:
                    line = match.group(0).replace(f"index={local}|", f"index={group[local]['index']}|", 1)
                    diagnostics.append(f"{mode}|{line}")
            adb("shell", "am", "force-stop", APP, check=False)
    except (RuntimeError, subprocess.SubprocessError):
        valid = False
        print(f"FV30_FOUR|catalog={catalog}|instrumentation=FAILED_OR_TIMED_OUT")
    finally:
        adb("shell", "am", "force-stop", APP, check=False)
        cleanup = adb("shell", "pm", "clear", APP, check=False)
        valid &= cleanup.returncode == 0 and "Success" in cleanup.stdout
    (folder / "pagination.txt").write_text("\n".join(diagnostics)+"\n")
    for line in diagnostics:
        print(line)
    for r in output:
        print(f"FV30_FOUR|catalog={catalog}|cohort={r['cohort']}|index={r['index']}|mode={r['mode']}|outcome={r['status']}")
    (folder / "verdict.json").write_text(json.dumps(dict(schemaVersion=1, scope=SCOPE,
        catalog=catalog, complete=valid, historySha256=hashlib.sha256(HISTORY.read_bytes()).hexdigest(),
        works=output), indent=2)+"\n")
    return valid


def aggregate(rows):
    observed, valid = [], True
    digest = hashlib.sha256(HISTORY.read_bytes()).hexdigest()
    for catalog in CATALOGS:
        p = OUT / catalog / "verdict.json"
        if not p.is_file():
            valid = False
            continue
        doc = json.loads(p.read_text())
        works = doc.get("works", [])
        expected = {(r["cohort"],r["index"],mode) for r in rows for mode in ("original","editorial")}
        valid &= (doc.get("schemaVersion") == 1 and doc.get("scope") == SCOPE
                  and doc.get("historySha256") == digest and doc.get("catalog") == catalog
                  and doc.get("complete") is True and len(works) == 4
                  and {(r["cohort"],r["index"],r["mode"]) for r in works} == expected
                  and all(r["catalog"] == catalog for r in works))
        observed.extend(works)
    accepted = [r for r in observed if r["status"] == "CATALOG_IDENTITY_ATTESTED"]
    found = {(r["cohort"],r["index"]) for r in accepted}
    OUT.mkdir(exist_ok=True)
    (OUT / "summary.json").write_text(json.dumps(dict(schemaVersion=1, scope=SCOPE, complete=valid,
        observations=len(observed), expected=16, candidateWorks=len(found), works=observed,
        crossCatalogEditionEquivalence="NOT_PROVEN", reading="NOT_RUN"), indent=2)+"\n")
    print(f"FV30_FOUR|complete={valid}|observations={len(observed)}/16|candidateWorks={len(found)}/2")
    return valid and len(observed) == 16


def main():
    p = argparse.ArgumentParser()
    m = p.add_mutually_exclusive_group(required=True)
    m.add_argument("--check", action="store_true")
    m.add_argument("--catalog", choices=CATALOGS)
    m.add_argument("--aggregate", action="store_true")
    a = p.parse_args()
    rows = load()
    if a.check:
        assert len(rows) == 2
        print("FV30_FOUR|preflight=PASS|pending=2|catalogs=4|observations=16|approvedReexecuted=0")
        return True
    return aggregate(rows) if a.aggregate else run(rows, a.catalog)


if __name__ == "__main__":
    raise SystemExit(0 if main() else 1)
