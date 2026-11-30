#!/usr/bin/env python3
"""Classify source observations without turning transport failure into absence."""
import argparse
import hashlib
import json
from pathlib import Path

def classify(first, second, wire):
    assert first["hid"] == second["hid"]
    if second.get("releases"):
        return "INVENTORY_OBSERVED_REVIEW_REQUIRED"
    if first.get("releases"):
        return "INCONSISTENT_OBSERVATIONS_REVIEW_REQUIRED"
    if second["stop"] != "TERMINAL":
        if any(row.get("status") in ("HTTP403", "HTTP429") for row in wire):
            return "ACQUISITION_BLOCKED_IN_WIRE_ENVIRONMENT"
        if second.get("failure"):
            return "ANDROID_TYPED_FAILURE"
        return "INCOMPLETE_ACQUISITION"
    if first["stop"] != "TERMINAL":
        return "EMPTY_TERMINAL_NOT_REPRODUCED"
    exact = [row for row in wire if row["endpoint"] == "EXACT_EN_FILTER"]
    if len(exact) == 1 and exact[0].get("status") == "HTTP200" and exact[0].get("total") == 0:
        broader = [row for row in wire if row["endpoint"] == "LANGUAGE_SAMPLE"]
        if len(broader) == 1 and broader[0].get("status") == "HTTP200":
            if broader[0].get("total") == 0:
                return "EMPTY_UNDER_ALLOWED_RATINGS_CONFIRMED"
            if broader[0].get("total", 0) > 0:
                return "OTHER_LANGUAGE_ROWS_OBSERVED"
        return "EMPTY_REQUESTED_FACET_CONFIRMED"
    if any(row.get("total", 0) > 0 for row in exact):
        return "ANDROID_WIRE_DISAGREEMENT"
    return "EMPTY_TERMINAL_WIRE_UNCONFIRMED"

def read(path, sha=None):
    raw = path.read_bytes()
    assert 0 < len(raw) <= 4_000_000
    digest = hashlib.sha256(raw).hexdigest()
    if sha is not None:
        assert digest == sha
    return json.loads(raw), digest

def triage(initial, repeat, wire):
    old, first_sha = read(initial, "57f37d1d6750d6001f2a784e06315d0845e6e93d95321e49e09c29282d39bcde")
    new, repeat_sha = read(repeat, "c5f02fc194bb85a5ab1d5a703d13047e0a9535cc316b27904a7dbe200bc1b654")
    raw, wire_sha = read(wire)
    assert new["previousSourceSha256"] == raw["sourceSha256"] == first_sha
    assert old["packageSha256"] == new["packageSha256"]
    assert old["discovery"] == new["discovery"]
    original = {row["hid"]: row for row in old["inventories"]}
    repeated = {row["hid"]: row for row in new["inventories"]}
    assert len(original) == len(old["inventories"]) and len(repeated) == len(new["inventories"])
    assert set(repeated) == {hid for hid, row in original.items()
                             if row["stop"] != "TERMINAL" or not row["releases"]}
    assert all(row["hid"] in original for row in raw["observations"])
    results = []
    for hid, second in sorted(repeated.items()):
        first = original[hid]
        assert first["provider"] == second["provider"] and first["facet"] == second["facet"]
        observations = [row for row in raw["observations"] if row["hid"] == hid]
        results.append(dict(hid=hid, diagnosis=classify(first, second, observations),
                            firstStop=first["stop"], repeatStop=second["stop"],
                            androidFailure=second.get("failure"),
                            wire=[dict(endpoint=row["endpoint"], status=row.get("status"),
                                       total=row.get("total")) for row in observations]))
    return dict(caseId="mk30-27", initialSha256=first_sha, repeatSha256=repeat_sha, wireSha256=wire_sha,
                sources=results, chapterCanonical="NOT_EXECUTED", reader="NOT_EXECUTED",
                nextAction="ALTERNATE_SOURCE_OR_NEW_EVIDENCE", oracleStatus="UNREVIEWED")

def selftest():
    terminal = dict(hid="x", stop="TERMINAL", releases=[])
    failed = dict(hid="x", stop="SOURCE_FAILURE", releases=[], failure={"code":"HOST_ERROR"})
    en = dict(endpoint="EXACT_EN_FILTER", status="HTTP200", total=0)
    all_lang = dict(endpoint="LANGUAGE_SAMPLE", status="HTTP200", total=0)
    assert classify(terminal, terminal, [en, all_lang]) == "EMPTY_UNDER_ALLOWED_RATINGS_CONFIRMED"
    assert classify(terminal, terminal, [en, dict(all_lang,total=4)]) == "OTHER_LANGUAGE_ROWS_OBSERVED"
    assert classify(terminal, failed, [{"status":"HTTP403"}]) == "ACQUISITION_BLOCKED_IN_WIRE_ENVIRONMENT"
    assert classify(terminal, failed, []) == "ANDROID_TYPED_FAILURE"
    assert classify(terminal, terminal, [dict(en,total=4)]) == "ANDROID_WIRE_DISAGREEMENT"
    assert classify(terminal, dict(terminal,releases=[1]), []) == "INVENTORY_OBSERVED_REVIEW_REQUIRED"

if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--initial", type=Path)
    parser.add_argument("--repeat", type=Path)
    parser.add_argument("--wire", type=Path)
    args = parser.parse_args()
    selftest()
    report = triage(args.initial, args.repeat, args.wire)
    output = Path("canonical-v2-triage")
    output.mkdir(exist_ok=False)
    (output / "report.json").write_text(json.dumps(report, indent=2) + "\n")
    print("CANONICAL_V2_SOURCE_TRIAGE|" + json.dumps(report, separators=(",", ":")))
