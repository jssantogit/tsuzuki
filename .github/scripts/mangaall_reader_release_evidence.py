"""Correlate Reader selections with exact, independently captured chapter inventory."""
import re
import unittest

PREFIX = "MANGAALL_READER_RELEASE|"
PATTERN = re.compile(
    r"MANGAALL_READER_RELEASE\|index=([1-9][0-9]?)\|source=(mangadex|mangadot)"
    r"\|hid=([0-9a-f]{64})\|release=([0-9a-f]{64})(?=\s|$)"
)
INVENTORY_PREFIX = "MANGAALL_HID_INVENTORY|"
INVENTORY_PATTERN = re.compile(
    r"MANGAALL_HID_INVENTORY\|index=([1-9][0-9]?)\|source=(mangadex|mangadot)"
    r"\|hid=([0-9a-f]{64})\|outcome=([A-Z_0-9]+)\|pages=(\d+)"
    r"\|observations=(\d+)\|mapped=(\d+)\|chapterOneReleaseDigests=([0-9a-f,]*)(?=\s|$)"
)
ATTEMPT_OUTCOMES = {
    "FIRST_PAGE_DECODED", "PREPARATION_FAILED", "UNEXPECTED_DELIVERY",
    "INVALID_PAGE_AUTHORITY", "LOADER_FAILED", "IMAGE_LIMIT",
    "BITMAP_FAILED", "UNCLASSIFIED_FAILURE",
}


def collect_inventory_evidence(log, indices):
    expected = set(indices)
    matches = list(INVENTORY_PATTERN.finditer(log))
    marker_count = log.count(INVENTORY_PREFIX)
    if marker_count == 0:
        return dict(status="NOT_OBSERVED", rows=[])
    if marker_count != len(matches):
        return dict(status="INVALID", rows=[])

    rows = {}
    for match in matches:
        raw_index, source, hid, outcome, pages, observations, mapped, digest_text = match.groups()
        index = int(raw_index)
        key = (index, source, hid)
        digests = digest_text.split(",") if digest_text else []
        if (
            index not in expected
            or key in rows
            or len(digests) != len(set(digests))
            or any(re.fullmatch(r"[0-9a-f]{64}", digest) is None for digest in digests)
        ):
            return dict(status="INVALID", rows=[])
        page_count = int(pages)
        observation_count = int(observations)
        mapped_count = int(mapped)
        if page_count < 0 or observation_count < 0 or mapped_count < 0 or mapped_count > observation_count:
            return dict(status="INVALID", rows=[])
        rows[key] = dict(
            index=index,
            source=source,
            hidDigest=hid,
            outcome=outcome,
            pages=page_count,
            observations=observation_count,
            mapped=mapped_count,
            chapterOneReleaseDigests=digests,
        )
    return dict(status="VALID", rows=[rows[key] for key in sorted(rows)])


def collect_release_evidence(log, indices, outcomes, restored, inventory=None):
    expected = set(indices)
    matches = list(PATTERN.finditer(log))
    marker_count = log.count(PREFIX)
    attempted = {
        index for index in expected
        if outcomes.get(index) in ATTEMPT_OUTCOMES
        and outcomes.get(index) != "UNCLASSIFIED_FAILURE"
    }
    if marker_count == 0:
        return dict(status="INCOMPLETE" if attempted else "NOT_OBSERVED", rows=[])
    if marker_count != len(matches) or marker_count > len(expected):
        return dict(status="INVALID", rows=[])
    if inventory is None or inventory.get("status") == "NOT_OBSERVED":
        return dict(status="INCOMPLETE", rows=[])
    if inventory.get("status") != "VALID":
        return dict(status="INVALID", rows=[])

    inventory_rows = inventory.get("rows", [])
    rows = {}
    mismatch = False
    incomplete = False
    for match in matches:
        raw_index, source, hid, release = match.groups()
        index = int(raw_index)
        if (
            index not in expected
            or index in rows
            or restored.get(index) != "RESTORED"
            or outcomes.get(index) not in ATTEMPT_OUTCOMES
        ):
            return dict(status="INVALID", rows=[])

        candidates = [
            row for row in inventory_rows
            if row["index"] == index and row["source"] == source and row["hidDigest"] == hid
        ]
        if len(candidates) == 0:
            rows[index] = dict(
                index=index, source=source, hidDigest=hid, releaseIdDigest=release,
                outcome=outcomes[index], inventoryMatch="NO_MATCHING_SOURCE_HID",
            )
            mismatch = True
            continue
        if len(candidates) > 1:
            return dict(status="INVALID", rows=[])

        candidate = candidates[0]
        if candidate["outcome"] != "TERMINAL_MAPPED":
            rows[index] = dict(
                index=index, source=source, hidDigest=hid, releaseIdDigest=release,
                outcome=outcomes[index], inventoryMatch="INVENTORY_NOT_TERMINAL_MAPPED",
            )
            incomplete = True
            continue
        if release not in candidate["chapterOneReleaseDigests"]:
            rows[index] = dict(
                index=index, source=source, hidDigest=hid, releaseIdDigest=release,
                outcome=outcomes[index], inventoryMatch="RELEASE_NOT_IN_CHAPTER_ONE_INVENTORY",
            )
            mismatch = True
            continue
        rows[index] = dict(
            index=index, source=source, hidDigest=hid, releaseIdDigest=release,
            outcome=outcomes[index], inventoryMatch="EXACT",
        )

    if mismatch:
        status = "MISMATCH"
    elif incomplete or not attempted <= set(rows):
        status = "INCOMPLETE"
    else:
        status = "CORRELATED"
    return dict(status=status, rows=[rows[index] for index in sorted(rows)])


class ReleaseEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.hid = "a" * 64
        self.release = "b" * 64
        self.inventory_log = (
            "MANGAALL_HID_INVENTORY|index=1|source=mangadex|hid=" + self.hid
            + "|outcome=TERMINAL_MAPPED|pages=1|observations=4|mapped=4"
            + "|chapterOneReleaseDigests=" + self.release
        )
        self.reader_log = (
            "MANGAALL_READER_RELEASE|index=1|source=mangadex|hid=" + self.hid
            + "|release=" + self.release
        )
        self.outcomes = {1: "FIRST_PAGE_DECODED"}
        self.restored = {1: "RESTORED"}
        self.inventory = collect_inventory_evidence(self.inventory_log, {1})

    def test_exact_release_requires_matching_inventory(self):
        result = collect_release_evidence(
            self.reader_log, {1}, self.outcomes, self.restored, self.inventory
        )
        self.assertEqual(result["status"], "CORRELATED")
        self.assertEqual(result["rows"][0]["inventoryMatch"], "EXACT")

    def test_reader_marker_without_inventory_is_incomplete(self):
        result = collect_release_evidence(
            self.reader_log, {1}, self.outcomes, self.restored,
            dict(status="NOT_OBSERVED", rows=[]),
        )
        self.assertEqual(result["status"], "INCOMPLETE")

    def test_legacy_receipt_without_reader_marker_is_not_observed(self):
        result = collect_release_evidence(
            "", {1}, {1: "SELECTED_OPTION_MISSING"}, self.restored, self.inventory
        )
        self.assertEqual(result["status"], "NOT_OBSERVED")

    def test_attempt_without_reader_marker_is_incomplete(self):
        result = collect_release_evidence(
            "", {1}, self.outcomes, self.restored, self.inventory
        )
        self.assertEqual(result["status"], "INCOMPLETE")

    def test_release_not_present_in_chapter_one_inventory_is_mismatch(self):
        wrong = self.reader_log.replace(self.release, "c" * 64)
        result = collect_release_evidence(wrong, {1}, self.outcomes, self.restored, self.inventory)
        self.assertEqual(result["status"], "MISMATCH")
        self.assertEqual(result["rows"][0]["inventoryMatch"], "RELEASE_NOT_IN_CHAPTER_ONE_INVENTORY")

    def test_hid_not_present_in_inventory_is_mismatch(self):
        wrong = self.reader_log.replace(self.hid, "d" * 64)
        result = collect_release_evidence(wrong, {1}, self.outcomes, self.restored, self.inventory)
        self.assertEqual(result["status"], "MISMATCH")
        self.assertEqual(result["rows"][0]["inventoryMatch"], "NO_MATCHING_SOURCE_HID")

    def test_source_not_present_in_inventory_is_mismatch(self):
        wrong = self.reader_log.replace("source=mangadex", "source=mangadot")
        result = collect_release_evidence(wrong, {1}, self.outcomes, self.restored, self.inventory)
        self.assertEqual(result["status"], "MISMATCH")
        self.assertEqual(result["rows"][0]["inventoryMatch"], "NO_MATCHING_SOURCE_HID")

    def test_inventory_parser_rejects_out_of_scope_index(self):
        wrong = self.inventory_log.replace("index=1", "index=2")
        inventory = collect_inventory_evidence(wrong, {1})
        self.assertEqual(inventory["status"], "INVALID")

    def test_inventory_parser_rejects_mapped_count_above_observations(self):
        wrong = self.inventory_log.replace("observations=4|mapped=4", "observations=2|mapped=4")
        inventory = collect_inventory_evidence(wrong, {1})
        self.assertEqual(inventory["status"], "INVALID")

    def test_nonterminal_inventory_is_incomplete(self):
        log = self.inventory_log.replace("TERMINAL_MAPPED", "MAPPING_INCOMPLETE")
        inventory = collect_inventory_evidence(log, {1})
        result = collect_release_evidence(self.reader_log, {1}, self.outcomes, self.restored, inventory)
        self.assertEqual(result["status"], "INCOMPLETE")

    def test_inventory_parser_rejects_duplicate_source_hid(self):
        inventory = collect_inventory_evidence(
            self.inventory_log + "\n" + self.inventory_log, {1}
        )
        self.assertEqual(inventory["status"], "INVALID")

    def test_inventory_parser_rejects_duplicate_release_digest(self):
        duplicate = self.inventory_log + "," + self.release
        inventory = collect_inventory_evidence(duplicate, {1})
        self.assertEqual(inventory["status"], "INVALID")

    def test_inventory_parser_rejects_malformed_digest(self):
        malformed = self.inventory_log.replace(self.release, "bad")
        inventory = collect_inventory_evidence(malformed, {1})
        self.assertEqual(inventory["status"], "INVALID")

    def test_reader_parser_rejects_duplicate_marker(self):
        result = collect_release_evidence(
            self.reader_log + "\n" + self.reader_log, {1}, self.outcomes, self.restored, self.inventory
        )
        self.assertEqual(result["status"], "INVALID")

    def test_reader_parser_rejects_unrestored_or_out_of_scope_markers(self):
        unrestored = collect_release_evidence(
            self.reader_log, {1}, self.outcomes, {1: "NOT_RESTORED"}, self.inventory
        )
        out_of_scope = collect_release_evidence(
            self.reader_log.replace("index=1", "index=2"),
            {1}, self.outcomes, self.restored, self.inventory,
        )
        self.assertEqual(unrestored["status"], "INVALID")
        self.assertEqual(out_of_scope["status"], "INVALID")

    def test_failure_outcome_can_still_be_correlated_to_exact_release(self):
        result = collect_release_evidence(
            self.reader_log, {1}, {1: "PREPARATION_FAILED"}, self.restored, self.inventory
        )
        self.assertEqual(result["status"], "CORRELATED")
        self.assertEqual(result["rows"][0]["outcome"], "PREPARATION_FAILED")


if __name__ == "__main__":
    unittest.main()
