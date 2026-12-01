#!/usr/bin/env python3
"""Offline number-shape and candidate-identity diagnostics; never a canonical gate."""
from collections import Counter, defaultdict
from decimal import Decimal, InvalidOperation
import hashlib
import json
from pathlib import Path
import re
import sys
import unicodedata
import unittest

from audit_mangaall_pending_matrix import CASES, AIR_CAPTURE_SHA, BIBLIOGRAPHY, one, sha

EIGHT = {
    "fv30a-10": "5f6a064590c8fc1e813fbb3ce4a58cf86ae5eb430531c5919b8de1855b901104",
    "fv30a-28": "584ef075a7a62dba9acc44c6141d16827b24a78c8a3e1ede7cfe0b215c5972d6",
    "fv30c-14": "4199510a4addb3fcfe4823deb825a8effa617653b79ff614f9e0a48f2f4c8aed",
    "fv30c-26": "132ba8e2dbfb888f843bcc0afdf5b6d13ab073363f51f4231f8f56ad2a377515",
    "fv30c-29": "a507cab55c25ca730674e284229e53734c4ec7e716c127c1f3edb0ae07f484d0",
    "mk30-25": "a71171ff32dd33a0309373df15c34fde05f0b7219685d2a0b68af70c9e619db3",
    "mk30-26": "16be8e68e479eb56b89fc4f318a24c2506fe3f9f6431f95528039e6234fa5d42",
    "mk30-28": "66c354464c9bc3a46d588bc76c8fb21e3c450deb74297480c7a3e21bd80cc9e6",
}
NUMBER = re.compile(r"[0-9]{1,7}(?:\.[0-9]{1,9})?")
LABEL = re.compile(r"(?:ch\.?|chapter|cap(?:ítulo)?\.?)\s*([0-9]{1,7}(?:\.[0-9]{1,9})?)", re.I)
NESTED = re.compile(r"\b(?:season|temporada|saison|volume|vol\.?)\s*[0-9]+", re.I)


def norm(value):
    if not isinstance(value, str):
        return ""
    return "".join(c for c in unicodedata.normalize("NFKC", value).casefold() if c.isalnum())


def numeric(value):
    if type(value) not in (str, int, float):
        return None
    try:
        text = str(value)
        if not NUMBER.fullmatch(text):
            return None
        return Decimal(text)
    except InvalidOperation:
        return None


def inspect_release(row, facet):
    raw = row.get("rawNumber")
    number = numeric(raw)
    label = row.get("label") or ""
    match = LABEL.fullmatch(label.strip())
    from_label = numeric(match[1]) if match else None
    language = row.get("reportedLanguage")
    lang = "EXACT" if language == facet else "UNKNOWN" if language is None else "DIFFERENT"
    if raw is not None and number is None:
        state = "INVALID_RAW"
    elif number is not None and from_label is not None and number != from_label:
        state = "RAW_LABEL_CONFLICT"
    elif NESTED.search(label) or NESTED.search(row.get("title") or ""):
        state = "POSSIBLE_NESTED_NUMBER"
    elif number is not None:
        state = "RAW_NUMBER"
    elif from_label is not None:
        state = "LABEL_ONLY"
    else:
        state = "NO_EXACT_NUMBER"
    value = number if state == "RAW_NUMBER" else from_label if state == "LABEL_ONLY" else None
    return dict(
        releaseIdDigest=sha(row["id"].encode()),
        label=label, rawNumber=raw, languageEvidence=lang, numberEvidence=state,
        observedNumber=format(value.normalize(), "f") if value is not None else None,
        chapterOneHint=value == 1 and lang == "EXACT",
        canonicalAssignment="NOT_EXECUTED",
    )


def inspect_inventory(inv):
    rows = [inspect_release(row, inv["facet"]) for row in inv["releases"]]
    assert len({row["releaseIdDigest"] for row in rows}) == len(rows)
    numbers = defaultdict(list)
    for row in rows:
        if row["observedNumber"] is not None and row["languageEvidence"] == "EXACT":
            numbers[row["observedNumber"]].append(row["releaseIdDigest"])
    terminal = inv["stop"] == "TERMINAL"
    ones = [row for row in rows if row["chapterOneHint"]]
    if not terminal:
        state = "INCOMPLETE_INVENTORY"
    elif not rows:
        state = "TERMINAL_EMPTY_FOR_FACET"
    elif not ones:
        state = "NO_EXACT_CHAPTER_ONE_HINT"
    elif len(ones) > 1:
        state = "MULTIPLE_CHAPTER_ONE_RELEASES"
    else:
        state = "ONE_CHAPTER_ONE_HINT"
    return dict(
        hid=inv["hid"], source=inv["hid"].split(":", 1)[0], facet=inv["facet"],
        stop=inv["stop"], releaseCount=len(rows), state=state,
        numberEvidence=dict(sorted(Counter(x["numberEvidence"] for x in rows).items())),
        languageEvidence=dict(sorted(Counter(x["languageEvidence"] for x in rows).items())),
        chapterOneCandidates=ones,
        repeatedNumberGroups={k: v for k, v in sorted(numbers.items()) if len(v) > 1},
        releaseEvidence=rows, failure=inv.get("failure"), canonicalPromotion=False,
    )


def author_names(values):
    if not isinstance(values, list):
        return []
    return sorted({v if isinstance(v, str) else v.get("name", "")
                   for v in values if isinstance(v, str) or
                   (isinstance(v, dict) and isinstance(v.get("name"), str))} - {""})


# Case-scoped editorial references, not a global fuzzy name-reversal rule.
# Variants are grouped by person: matching two spellings of one person never
# counts as corroborating two creators. Composite provider labels are explicit.
CREDIT_GROUPS = {
    "fv30a-10": [
        ["Wataru Watari", "Watari Wataru"],
        ["Naomichi Io", "Io Naomichi"],
    ],
    "fv30b-17": [["Aya Nakahara", "Nakahara Aya", "中原アヤ"]],
    "fv30c-07": [
        ["Kafka Asagiri", "Asagiri Kafka", "朝霧カフカ"],
        ["Sango Harukawa", "Harukawa Sango", "Harukawa 35", "春河35"],
    ],
    "fv30c-14": [["Oh!Great", "Oogure Ito", "Oogure Ito (Oh!great)", "大暮維人"]],
}
CREDIT_REFERENCES = {
    "fv30a-10": ["https://yenpress.com/series/my-youth-romantic-comedy-is-wrong-as-i-expected-comic-manga"],
    "fv30b-17": ["https://www.viz.com/love-com",
                 "https://www.s-manga.net/items/contents.html?jdcn=08847487847487325501"],
    "fv30c-07": ["https://ci.nii.ac.jp/ncid/BD12398985",
                 "https://www.kadokawa.co.jp/product/321708000510"],
    "fv30c-14": ["https://www.kodansha.co.jp/comic/products/0000011641",
                 "https://kodansha.us/series/air-gear/"],
}
COLORED_EDITION = re.compile(r"\b(?:digital\s+colored\s+comics|colou?red\s+edition)\b|カラー版", re.I)


def credit_groups(case, bibliography):
    if case in CREDIT_GROUPS:
        return CREDIT_GROUPS[case]
    # Native and English credits are not assumed to be separate people.
    values = (bibliography.get("englishCreator") or bibliography.get("nativeCreator") or "").split("/")
    return [[v.strip()] for v in values if v.strip()]


def inspect_candidates(capture, title, bibliography, case=None):
    expected_names = {norm(title), norm(bibliography.get("nativeTitle")),
                      norm(bibliography.get("englishTitle"))} - {""}
    groups_by_person = [{norm(v) for v in g} - {""} for g in credit_groups(case, bibliography)]
    assert all(groups_by_person)
    expected_authors = set().union(*groups_by_person) if groups_by_person else set()
    groups = defaultdict(list)
    for row in capture["discovery"]["candidates"]:
        groups[row["hid"]].append(row)
    result = []
    for hid, rows in sorted(groups.items()):
        names = sorted({v for r in rows for v in [r["title"], *r["aliases"]] if isinstance(v, str)})
        authors = sorted({v for r in rows for v in author_names(r["authors"])})
        name_overlap = [v for v in names if norm(v) in expected_names]
        author_overlap = [v for v in authors if norm(v) in expected_authors]
        matched_people = sum(bool(set(map(norm, authors)) & person) for person in groups_by_person)
        result.append(dict(
            hid=hid, observations=len(rows), matchingNames=name_overlap, observedNames=names,
            editionEvidence=("COLORED_VARIANT_NAMED" if any(COLORED_EDITION.search(n) for n in names)
                             else "NO_EXPLICIT_COLORED_MARKER"),
            referenceCreatorCount=len(groups_by_person), corroboratedCreatorCount=matched_people,
            creditReferences=CREDIT_REFERENCES.get(case, []),
            observedAuthors=authors, observationsWithoutAuthors=sum(not author_names(r["authors"]) for r in rows),
            exactPublisherCreditMatches=author_overlap,
            creditEvidence=("NO_INDEPENDENT_REFERENCE" if not expected_authors else
                            "NO_PROVIDER_CREDIT" if not authors else
                            "EXACT_CREDIT_OVERLAP" if author_overlap else "NO_EXACT_CREDIT_OVERLAP"),
            identityAuthority="UNREVIEWED",
        ))
    return result


def inspect_capture(root, case, expected, title):
    raw = one(root, "capture.json")
    assert sha(raw) == expected
    cap = json.loads(raw)
    assert cap["caseId"] == case
    assert cap["discovery"]["provider"] == "app.tsuzuki.mangaall"
    assert len({r["hid"] for r in cap["inventories"]}) == len(cap["inventories"])
    return dict(
        caseId=case, captureSha256=expected,
        candidates=inspect_candidates(cap, title, BIBLIOGRAPHY.get(case, {}), case),
        inventories=[inspect_inventory(i) for i in cap["inventories"]],
        discoveryStop=cap["discovery"]["stop"], canonicalPromotion=False,
    )


def main():
    matrix = json.loads(Path("report.json").read_bytes())
    assert matrix["baseline"] == 99 and matrix["eligible"] == 112
    assert matrix["auditNetworkRequests"] == matrix["newCanonicalPromotions"] == 0
    cases = {x["caseId"]: x for x in matrix["cases"]}
    assert len(cases) == 13
    snapshots = []
    for case, digest in sorted(EIGHT.items()):
        snapshots.append(inspect_capture(Path("inputs/eight/inputs/captures") / case,
                                         case, digest, cases[case]["title"]))
    for case, digest in sorted(CASES.items()):
        snapshots.append(inspect_capture(Path("inputs/editorial") / case,
                                         case, digest, cases[case]["title"]))
    snapshots.append(inspect_capture("inputs/air-gear", "fv30c-14", AIR_CAPTURE_SHA,
                                     cases["fv30c-14"]["title"]))
    # Old and newer Air Gear snapshots are distinct observations, not additive editions.
    assert len(snapshots) == 13 and len({r["caseId"] for r in snapshots}) == 12
    latest = {s["caseId"]: s for s in snapshots}
    # The original Yahari discovery was empty; later alias replay recovered
    # two observations of one HID. Preserve both captures, never sum them.
    alias_doc = json.loads(one("inputs/eight/inputs/aliases", "report.json"))
    assert alias_doc["providerRequests"] == alias_doc["promotions"] == 0
    yahari = next(x for x in alias_doc["cases"] if x["caseId"] == "fv30a-10")
    assert yahari["candidates"] == 2 and len(yahari["inventories"]) == 1
    alias_candidates = inspect_candidates(
        dict(discovery=dict(candidates=yahari["candidateDiagnostics"])),
        cases["fv30a-10"]["title"], BIBLIOGRAPHY["fv30a-10"], "fv30a-10")
    assert len(alias_candidates) == 1 and alias_candidates[0]["observations"] == 2
    assert alias_candidates[0]["corroboratedCreatorCount"] == 2
    assert yahari["inventories"][0]["releases"] == 0
    later_alias = dict(caseId="fv30a-10", provenanceRun=46627218606,
                       candidates=alias_candidates, inventories=yahari["inventories"],
                       discoveryStop=yahari["discoveryStop"], canonicalPromotion=False)
    print("PENDING_LATER_ALIAS|" + json.dumps(later_alias, ensure_ascii=False, separators=(",", ":")))
    for case, s in sorted(latest.items()):
        print("PENDING_NUMBERING|" + json.dumps(dict(
            caseId=case, candidates=s["candidates"],
            inventories=[{k: v for k, v in i.items() if k not in {"releaseEvidence", "repeatedNumberGroups"}}
                         | {"repeatedNumberCount": len(i["repeatedNumberGroups"])} for i in s["inventories"]]
        ), ensure_ascii=False, separators=(",", ":")))
    result = dict(baseline=99, eligible=112, snapshots=snapshots,
                  latestCases=len(latest), laterAliasEvidence=later_alias, excludedCases=["mk30-27"],
                  providerRequests=0, readerRequests=0, canonicalPromotions=0)
    Path("numbering-report.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n")
    print("PENDING_NUMBERING_SUMMARY|snapshots=13|cases=12|provider_requests=0|promotions=0")


class Tests(unittest.TestCase):
    def row(self, **kw):
        return dict(id="mangadex:test", label="Ch. 1", rawNumber=None,
                    reportedLanguage="en", **{}) | kw

    def test_label_only(self):
        r = inspect_release(self.row(), "en")
        self.assertEqual(r["numberEvidence"], "LABEL_ONLY")
        self.assertTrue(r["chapterOneHint"])

    def test_raw_exact(self):
        self.assertEqual(inspect_release(self.row(rawNumber=1.0), "en")["numberEvidence"], "RAW_NUMBER")

    def test_conflict(self):
        r = inspect_release(self.row(rawNumber=2), "en")
        self.assertEqual(r["numberEvidence"], "RAW_LABEL_CONFLICT")
        self.assertFalse(r["chapterOneHint"])

    def test_nested(self):
        r = inspect_release(self.row(title="Season 2"), "en")
        self.assertEqual(r["numberEvidence"], "POSSIBLE_NESTED_NUMBER")
        self.assertFalse(r["chapterOneHint"])

    def test_unnumbered(self):
        self.assertFalse(inspect_release(self.row(label="Prologue"), "en")["chapterOneHint"])

    def test_fractional(self):
        self.assertFalse(inspect_release(self.row(label="Ch. 1.5"), "en")["chapterOneHint"])

    def test_unknown_language(self):
        self.assertFalse(inspect_release(self.row(reportedLanguage=None), "en")["chapterOneHint"])

    def test_wrong_language(self):
        self.assertFalse(inspect_release(self.row(reportedLanguage="pt-br"), "en")["chapterOneHint"])

    def test_invalid_raw(self):
        self.assertEqual(inspect_release(self.row(rawNumber=True), "en")["numberEvidence"], "INVALID_RAW")

    def test_incomplete_is_not_empty(self):
        inv = dict(hid="mangadex:test", facet="en", stop="SOURCE_FAILURE", releases=[])
        self.assertEqual(inspect_inventory(inv)["state"], "INCOMPLETE_INVENTORY")

    def test_terminal_empty_is_facet_only(self):
        inv = dict(hid="mangadex:test", facet="en", stop="TERMINAL", releases=[])
        self.assertEqual(inspect_inventory(inv)["state"], "TERMINAL_EMPTY_FOR_FACET")

    def test_same_number_distinct_releases(self):
        inv = dict(hid="mangadex:test", facet="en", stop="TERMINAL",
                   releases=[self.row(), self.row(id="mangadex:second")])
        report = inspect_inventory(inv)
        self.assertEqual(report["state"], "MULTIPLE_CHAPTER_ONE_RELEASES")
        self.assertEqual(len(report["repeatedNumberGroups"]["1"]), 2)
        self.assertFalse(report["canonicalPromotion"])

    def test_duplicate_release_rejected(self):
        inv = dict(hid="mangadex:test", facet="en", stop="TERMINAL",
                   releases=[self.row(), self.row()])
        with self.assertRaises(AssertionError):
            inspect_inventory(inv)

    def test_publisher_credit_variants_count_people_not_spellings(self):
        cap = dict(discovery=dict(candidates=[dict(hid="mangadex:test",
            title="Bungo Stray Dogs", aliases=[], authors=["Asagiri Kafka", "Kafka Asagiri", "Harukawa 35"])]))
        r = inspect_candidates(cap, "Bungo Stray Dogs", {}, "fv30c-07")[0]
        self.assertEqual(r["corroboratedCreatorCount"], 2)
        self.assertEqual(r["referenceCreatorCount"], 2)
        self.assertEqual(r["identityAuthority"], "UNREVIEWED")

    def test_color_marker_does_not_approve_an_edition(self):
        cap = dict(discovery=dict(candidates=[dict(hid="mangadex:test",
            title="Lovely Complex", aliases=["Lovely Complex - Digital Colored Comics"], authors=["Nakahara Aya"])]))
        r = inspect_candidates(cap, "Lovely Complex", {}, "fv30b-17")[0]
        self.assertEqual(r["editionEvidence"], "COLORED_VARIANT_NAMED")
        self.assertEqual(r["corroboratedCreatorCount"], 1)
        self.assertEqual(r["identityAuthority"], "UNREVIEWED")

    def test_same_hid_different_observations(self):
        candidate = dict(hid="mangadex:test", title="Work", aliases=[], authors=["Author"])
        cap = dict(discovery=dict(candidates=[candidate, candidate | {"authors": []}]))
        r = inspect_candidates(cap, "Work", dict(englishCreator="Author"))
        self.assertEqual(len(r), 1)
        self.assertEqual(r[0]["observations"], 2)
        self.assertEqual(r[0]["observationsWithoutAuthors"], 1)
        self.assertEqual(r[0]["creditEvidence"], "EXACT_CREDIT_OVERLAP")
        self.assertEqual(r[0]["identityAuthority"], "UNREVIEWED")


if __name__ == "__main__":
    if sys.argv[1:] == ["--selftest"]:
        unittest.main(argv=[sys.argv[0]])
    elif not sys.argv[1:]:
        main()
    else:
        raise SystemExit("unexpected arguments")
