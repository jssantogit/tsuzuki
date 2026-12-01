#!/usr/bin/env python3
"""Offline reconciliation of eight frozen MangaALL pending cases."""
import hashlib
import io
import json
import os
import re
import subprocess
import unicodedata
import zipfile
from pathlib import Path

REPO = os.environ["GH_REPO"]
OUT = Path("pending-eight-reconciliation")
CASES = {
    "fv30a-10": (15405507517, "sha256:371e2067eaa322d6372d580d2e46d97cca47c26967b26605f9dcef0d7cec155f", "5f6a064590c8fc1e813fbb3ce4a58cf86ae5eb430531c5919b8de1855b901104"),
    "fv30a-28": (15406951405, "sha256:21601f6bf89be16e762bac0944754d00852259ccb743fe223d9d336f93404923", "584ef075a7a62dba9acc44c6141d16827b24a78c8a3e1ede7cfe0b215c5972d6"),
    "fv30c-14": (15405707117, "sha256:a33b65ba4fcce017c553822aa76aa129ffea8657010b9bb4a0fcf7a77d1ca6e5", "4199510a4addb3fcfe4823deb825a8effa617653b79ff614f9e0a48f2f4c8aed"),
    "fv30c-26": (15406921304, "sha256:29d3d4519f8a4af898cc70695e15c133d95da56b91ea061202aba92514fdf0a5", "132ba8e2dbfb888f843bcc0afdf5b6d13ab073363f51f4231f8f56ad2a377515"),
    "fv30c-29": (15407210063, "sha256:c82f2a660615be81c82ccd9ff6e48a765309fc17bd0ffd85901ae359457a526b", "a507cab55c25ca730674e284229e53734c4ec7e716c127c1f3edb0ae07f484d0"),
    "mk30-25": (15405117892, "sha256:cc81175a348b8156e8ba76965117bff5dcd9fd3f2f9aa9cb6761556c1b4379dc", "a71171ff32dd33a0309373df15c34fde05f0b7219685d2a0b68af70c9e619db3"),
    "mk30-26": (15404863900, "sha256:2bc7c3f76c19dd7348e13636e25d5ba5034320f7a4b94c411da0ed054bb0f05c", "16be8e68e479eb56b89fc4f318a24c2506fe3f9f6431f95528039e6234fa5d42"),
    "mk30-28": (15404913839, "sha256:41b57c8d618e6115203d5cb88774ac19a5b197470e1db04b954f05d8893370a1", "66c354464c9bc3a46d588bc76c8fb21e3c450deb74297480c7a3e21bd80cc9e6"),
}
ARTIFACTS = {
    "queue": (15377293298, 46418232436, "canonical-v2-pending-editorial-queue", "sha256:61f34a862d9dc90b12485798d98dbdc456554423e9f8356477886e5127b22d28"),
    "receipts": (15401213697, 46468879715, "canonical-v2-eight-pending-receipts", "sha256:8f23d1de6542cc348ae202c8e63e96f36fc90b7ab1561267515a4284134af287"),
    "wire": (15405999235, 46480266838, "canonical-v2-pending-eight-wire", "sha256:056489d789a35db88088e334f9062ba11e2163f8a73f8bb4939177532678b2c6"),
    "aliases": (15476450217, 46627218606, "pending-aliases-candidate-diagnostics", "sha256:46cb5f7dbd1fd4389a0569421feaf4f7d1fbef991bb883174c79965234289a01"),
    "airGearComparison": (15480146958, 46633717817, "air-gear-historical-fresh-replay", "sha256:8746dd848ed2fcef76d0e70e1ae8e4b5a39d7735a4e690db8265165e4205e287"),
    "latestAirGear": (15490072455, 46648855594, "native-host-air-gear-capture", "sha256:2cb31cfe8ba526c32a264a03c29b68038768626bfd0579085af51ca402b3e35e"),
}
RUNS = {
    46418232436: "6bb2ff8f913321d9533197772f7d2de38b2a042b",
    46468879715: "1e7648e71531b22d6a1d617ccb970c752da40c79",
    46475588278: "58ffec4df546d5add4384a0d15ff1da8b54136c9",
    46480266838: "db32d37c83ccbaf1a379feab171458476a771bbe",
    46627218606: "dc63afb3ca51f6233c03e9646cef54bcb106fcd8",
    46633717817: "d51a3549eeaa7ed14cf3d3d79a0deae965b877a0",
    46648855594: "83cf99dec1e4f418081674e67072d60851e1b619",
}
HID = re.compile(r"mangadot:[1-9][0-9]{0,15}|mangadex:[a-fA-F0-9-]{36}")


def gh_json(path):
    result = subprocess.run(["gh", "api", path], check=True, capture_output=True, text=True)
    return json.loads(result.stdout)


def verify_runs():
    for run_id, sha in RUNS.items():
        run = gh_json(f"repos/{REPO}/actions/runs/{run_id}")
        assert run["head_sha"] == sha and run["conclusion"] == "success", run_id


def download(artifact_id, run_id, name, digest, target):
    meta = gh_json(f"repos/{REPO}/actions/artifacts/{artifact_id}")
    assert not meta["expired"] and meta["name"] == name
    assert meta["workflow_run"]["id"] == run_id and meta["digest"] == digest
    raw = subprocess.run(
        ["gh", "api", f"repos/{REPO}/actions/artifacts/{artifact_id}/zip"],
        check=True, capture_output=True,
    ).stdout
    assert hashlib.sha256(raw).hexdigest() == digest.removeprefix("sha256:")
    target.mkdir(parents=True, exist_ok=False)
    with zipfile.ZipFile(io.BytesIO(raw)) as archive:
        for member in archive.infolist():
            path = Path(member.filename)
            assert not path.is_absolute() and ".." not in path.parts
        archive.extractall(target)
    return target


def one(root, name):
    matches = list(root.rglob(name))
    assert len(matches) == 1, (root, name, len(matches))
    return matches[0]


def read_json(path):
    raw = path.read_bytes()
    assert 0 < len(raw) <= 8_000_000
    return json.loads(raw), hashlib.sha256(raw).hexdigest()


def norm(value):
    value = unicodedata.normalize("NFKC", value).lower()
    return "".join(c for c in value if ord(c) <= 0xFFFF and
                   (unicodedata.category(c).startswith("L") or unicodedata.category(c) == "Nd"))


def wire_summary(observations):
    exact = next((x for x in observations if x["endpoint"] == "EXACT_EN_FILTER"), None)
    detail = next((x for x in observations if x["endpoint"] == "WORK_DETAIL"), None)
    dot = [x for x in observations if x["endpoint"] in ("CHAPTER_LIST_EN", "SKIPPED_AFTER_REFUSAL")]
    if exact and exact.get("status") == "HTTP200":
        if exact.get("total") == 0:
            en = "NO_EN_ROWS_OBSERVED"
        elif exact.get("numbered") == 0 and exact.get("unnumbered", 0) > 0:
            en = "UNNUMBERED_ONLY_NO_CHAPTER_ONE"
        elif exact.get("chapterOne", 0) > 0:
            en = "CHAPTER_ONE_PRESENT"
        else:
            en = "EN_ROWS_WITHOUT_CHAPTER_ONE"
    else:
        en = "NOT_OBSERVED"
    if any(x.get("status") == "HTTP403" for x in dot):
        manga_dot = "HTTP403_REFUSAL"
    elif any(x["endpoint"] == "SKIPPED_AFTER_REFUSAL" for x in dot):
        manga_dot = "SKIPPED_AFTER_PROVIDER_REFUSAL"
    elif any(x["endpoint"] == "CHAPTER_LIST_EN" for x in dot):
        manga_dot = "REQUESTED"
    else:
        manga_dot = "NOT_OBSERVED"
    return dict(
        mangaDexDetail=detail,
        mangaDexEnglishState=en,
        mangaDexEnglishTotal=exact.get("total") if exact else None,
        mangaDexNumbered=exact.get("numbered") if exact else None,
        mangaDexUnnumbered=exact.get("unnumbered") if exact else None,
        mangaDexChapterOne=exact.get("chapterOne") if exact else None,
        mangaDotState=manga_dot,
    )


def main():
    verify_runs()
    OUT.mkdir(exist_ok=False)
    roots = {
        name: download(*spec, OUT / "inputs" / name)
        for name, spec in ARTIFACTS.items()
    }
    capture_roots = {
        case: download(meta[0], 46475588278, f"pending-capture-{case}", meta[1],
                       OUT / "inputs" / "captures" / case)
        for case, meta in CASES.items()
    }

    queue, _ = read_json(one(roots["queue"], "queue.json"))
    assert queue["historicalVerified"] == 99 and queue["eligible"] == 112
    pending = {row["caseId"]: row for row in queue["pending"]}
    assert {k for k, v in pending.items() if v["nextAction"] == "REVIEW_PRIOR_FAILURE_RECEIPTS"} == set(CASES)

    receipt_rows, _ = read_json(one(roots["receipts"], "report.json"))
    receipt_by_case = {row["caseId"]: row for row in receipt_rows}
    assert set(receipt_by_case) == set(CASES) and len(receipt_rows) == 8
    wire, _ = read_json(one(roots["wire"], "report.json"))
    assert wire["scope"] == "PUBLIC_METADATA_SAMPLE"
    assert wire["oracleStatus"] == "UNREVIEWED" and wire["canonicalPromotion"] is False
    wire_by_case = {row["caseId"]: row for row in wire["cases"]}
    assert set(wire_by_case) == set(CASES) and len(wire["cases"]) == 8

    rows = []
    for case, meta in sorted(CASES.items()):
        capture, digest = read_json(one(capture_roots[case], "capture.json"))
        receipt, _ = read_json(one(capture_roots[case], "receipt.json"))
        request, _ = read_json(one(capture_roots[case], "request.json"))
        assert digest == meta[2] == receipt["captureSha256"]
        assert capture["caseId"] == receipt["caseId"] == request["caseId"] == case
        assert receipt["oracleStatus"] == "UNREVIEWED"
        assert receipt["chapterCanonical"] == receipt["reader"] == "NOT_EXECUTED"
        discovery = capture["discovery"]
        assert discovery["provider"] == "app.tsuzuki.mangaall" and discovery["language"] == "en"
        candidates = discovery["candidates"]
        inventories = capture["inventories"]
        candidate_hids = {row["hid"] for row in candidates}
        assert all(HID.fullmatch(hid) for hid in candidate_hids)
        assert len({row["hid"] for row in inventories}) == len(inventories) <= 6
        assert all(row["hid"] in candidate_hids and row["facet"] == "en" for row in inventories)
        by_hid = {row["hid"]: row for row in inventories}
        hints = {norm(q) for q in request["queries"]} - {""}
        candidate_rows = []
        for candidate in candidates:
            matches = [name for name in [candidate["title"], *candidate["aliases"]] if norm(name) in hints]
            inventory = by_hid.get(candidate["hid"])
            candidate_rows.append(dict(
                hid=candidate["hid"], title=candidate["title"], aliases=candidate["aliases"],
                authors=candidate["authors"], detailOutcome=candidate.get("detailOutcome"),
                exactMatchingNames=matches, inventoryStop=inventory["stop"] if inventory else None,
                inventoryFailure=inventory.get("failure") if inventory else None,
                observedReleases=len(inventory["releases"]) if inventory else None,
            ))
        wire_row = wire_by_case[case]
        assert wire_row["captureSha256"] == digest
        assert wire_row["candidateCount"] == len(candidate_hids)
        old = receipt_by_case[case]
        assert old["oracleStatus"] == "UNREVIEWED" and old["canonicalPromotion"] is False
        assert old["restartObserved"] is True
        assert old["phaseValidity"]["collect"] == {"processOk": True, "invalid": 0}
        assert old["phaseValidity"]["restore"] == {"processOk": True, "invalid": 0}
        assert old["phaseValidity"]["reader"] == {"processOk": True, "invalid": 0}
        stages = old["stages"]
        reader_verified = (
            any(x["status"] == "RESTORED" for x in stages["restore"]) and
            any(x["status"] == "READER_VERIFIED" for x in stages["reader"])
        )
        failures = old["details"].get("lookupFailures", [])
        host_failures = [
            {"hid": inv["hid"], "failure": inv.get("failure")}
            for inv in inventories if (inv.get("failure") or {}).get("code") == "HOST_ERROR"
        ]
        rows.append(dict(
            caseId=case, title=pending[case]["title"], originalLanguage=old["originalLanguage"],
            oldDiscoveryStop=discovery["stop"], candidateObservations=len(candidates),
            uniqueHids=len(candidate_hids), candidates=candidate_rows,
            inventories=[dict(hid=x["hid"], stop=x["stop"], releases=len(x["releases"]),
                              failure=x.get("failure")) for x in inventories],
            sourceWire=wire_summary(wire_row["observations"]),
            historicalReceipt=dict(
                restartObserved=True, collect=stages["collect"], restore=stages["restore"],
                reader=stages["reader"], readerGateVerified=reader_verified,
                resourceLimitFailures=[x for x in failures if x.get("code") == "RESOURCE_LIMIT"],
                catalogSearchFailures=old["details"].get("catalogSearchFailures", []),
                hostFailures=host_failures,
            ),
            oracleStatus="UNREVIEWED", chapterCanonical="NOT_EXECUTED", promotion=False,
        ))

    aliases, _ = read_json(one(roots["aliases"], "report.json"))
    assert aliases["baseline"] == 99 and aliases["eligible"] == 112
    assert aliases["promotions"] == aliases["providerRequests"] == 0
    alias_cases = {x["caseId"]: x for x in aliases["cases"]}
    assert set(alias_cases) == {"fv30a-10", "fv30c-14", "fv30c-29"}
    yahari = alias_cases["fv30a-10"]
    assert yahari["candidates"] == 2 and len({x["hid"] for x in yahari["candidateDiagnostics"]}) == 1
    assert len(yahari["inventories"]) == 1 and yahari["inventories"][0]["releases"] == 0
    air = alias_cases["fv30c-14"]
    assert air["candidates"] == 2 and len(air["inventories"]) == 2
    assert sum(x["releases"] for x in air["inventories"]) == 3
    feng = alias_cases["fv30c-29"]
    assert feng["candidates"] == 0 and feng["discoveryStop"] == "TERMINAL"

    comparison, _ = read_json(one(roots["airGearComparison"], "report.json"))
    assert comparison["promotions"] == comparison["sourceRequests"] == 0
    dex = next(x for x in comparison["comparisons"] if x["hid"].startswith("mangadex:"))
    dot = next(x for x in comparison["comparisons"] if x["hid"].startswith("mangadot:"))
    assert len(dex["commonReleaseIds"]) == 3 and not dex["added"] and not dex["removed"]
    assert len(dex["fieldChanges"]) == 9
    assert dot["priorFailure"]["code"] == dot["freshFailure"]["code"] == "HOST_ERROR"

    latest, latest_digest = read_json(one(roots["latestAirGear"], "capture.json"))
    latest_receipt, _ = read_json(one(roots["latestAirGear"], "receipt.json"))
    assert latest_digest == "1cbdd8218cb3b38110cf35dc39da2cc3637a9e2fbe9ebbd419aeaa2ccc1929ec"
    assert latest["caseId"] == latest_receipt["caseId"] == "fv30c-14"
    assert latest_receipt["oracleStatus"] == "UNREVIEWED"
    assert latest_receipt["chapterCanonical"] == latest_receipt["reader"] == "NOT_EXECUTED"
    assert latest["plannedInventoryHids"] == sorted(x["hid"] for x in latest["inventories"])
    assert latest.get("skippedInventoryHids", []) == []
    assert latest["snapshotFailures"] == [{"operation": "START", "stage": "TRANSPORT", "failure": "HOST_SERVICE"}]
    assert latest["snapshotFailureOverflow"] is False
    assert sum(len(x["releases"]) for x in latest["inventories"]) == 3

    findings = {
        "fv30a-10": "Later aliases resolve two observations to one MangaDex HID; one observation has author evidence and one is incomplete. English inventory is terminal empty; do not count duplicate observations as separate editions.",
        "fv30a-28": "MangaDex work detail is verified, but the exact English chapter filter returned zero rows. This is facet coverage evidence, not global absence.",
        "fv30c-14": "Later capture resolves MangaDex and MangaDot HIDs. MangaDex has three stable releases with raw numbers 1–3; MangaDot repeatedly fails at Host transport. HTTP family/status is still uncorrelated.",
        "fv30c-26": "MangaDex English filter returned two unnumbered rows and no chapter 1. MangaDot returned HTTP 403; later MangaDot requests were correctly skipped. Unnumbered rows are not chapter 1.",
        "fv30c-29": "No candidates in the later alias capture. Historical MangaDot lookup recorded RESOURCE_LIMIT; do not interpret this as confirmed catalog absence.",
        "mk30-25": "MangaDex exact English filter returned zero rows. MangaDot was skipped after the provider-level refusal observed earlier in the wire batch. One catalog-search attempt failed.",
        "mk30-26": "MangaDex identifies White Blood with Unholy Blood as an alias, but the exact English filter returned zero rows. MangaDot was skipped after provider-level refusal.",
        "mk30-28": "MangaDex work detail is present but the exact English filter returned zero rows. MangaDot was not observed after the earlier provider refusal.",
    }
    for row in rows:
        row["interpretation"] = findings[row["caseId"]]

    report = dict(
        baseline={"historicalVerified": 99, "eligible": 112, "pending": 13},
        auditedCases=rows,
        laterAliasEvidence=[
            {"caseId": "fv30a-10", "observations": 2, "uniqueHids": 1, "englishReleases": 0},
            {"caseId": "fv30c-14", "hids": 2, "mangaDexReleases": 3, "mangaDotFailure": "HOST_ERROR"},
            {"caseId": "fv30c-29", "candidates": 0, "discoveryStop": "TERMINAL"},
        ],
        airGear={
            "stableMangaDexReleaseIds": 3, "metadataFieldsRecovered": 9,
            "mangaDotStage": "TRANSPORT", "mangaDotFailure": "HOST_SERVICE",
            "httpFailureFamily": None, "httpStatus": None,
        },
        auditNetworkRequests=0, newCanonicalPromotions=0,
    )
    (OUT / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
    md = [
        "# MangaALL — eight historical pending cases",
        "",
        "Offline reconciliation of pinned historical receipts and public-metadata wire artifacts. No provider requests, Reader page requests, edition binding or canonical promotion were performed by this audit.",
        "",
        "**Baseline: 99/112 (88.4%).** The eight cases are the REVIEW_PRIOR_FAILURE_RECEIPTS subset; four independent editorial-review cases and one alternate-source case remain outside this report.",
        "",
        "| Case | MangaDex English evidence | MangaDot evidence |",
        "|---|---|---|",
    ]
    for row in rows:
        md.append(f'| {row["caseId"]} — {row["title"]} | {row["sourceWire"]["mangaDexEnglishState"]} | {row["sourceWire"]["mangaDotState"]} |')
    md += [
        "",
        "## Cross-case conclusions",
        "",
        "- The eight cases do not share one identity-matching failure. Several have verified work identities but no numbered English chapter 1; Spirit Fingers has only unnumbered English rows; Feng Shen Ji has a historical MangaDot resource-limit failure.",
        "- MangaDot returned HTTP 403 once in the batch; later MangaDot requests were skipped after that refusal. This is not evidence that each skipped title has no chapters.",
        "- Yahari's later alias evidence contains two observations of one HID, not two editions. Missing authors on one observation are not contradictory authorship.",
        "- Air Gear's MangaDex release IDs stayed stable. Nine metadata fields were recovered: raw numbers 1–3, scanlation group and publication timestamps.",
        "- Air Gear's latest Host diagnostic isolates the MangaDot error to START/TRANSPORT/HOST_SERVICE, but not the HTTP failure family or status.",
        "- restartObserved=true is not a persistence pass: restore says NO_COLLECTED_RECEIPT and Reader says PERSISTENCE_NOT_VERIFIED.",
        "",
        "## Next work",
        "",
        "1. Correlate Air Gear's snapshot operation ID with Host HTTP diagnostics.",
        "2. Preserve unnumbered chapter observations as noncanonical evidence, never as chapter 1.",
        "3. Keep an empty English filter separate from global catalog absence; test other facets only when supported and authorized.",
        "4. Do not retry MangaDot after the observed 403 without a new authorized access basis.",
        "5. Keep all 13 pending cases fail-closed.",
        "",
        "New canonical promotions: 0. Provider requests during this offline audit: 0.",
    ]
    (OUT / "report.md").write_text("\n".join(md) + "\n")
    print("PENDING_EVIDENCE_RECONCILIATION|cases=8|baseline=99/112|new_promotions=0|audit_network=0")


if __name__ == "__main__":
    main()
