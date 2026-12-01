"""Parse optional, exact release-scoped Reader diagnostics without granting approval."""
import re
import unittest

PREFIX = "MANGAALL_READER_RELEASE|"
PATTERN = re.compile(
    r"MANGAALL_READER_RELEASE\|index=([1-9][0-9]?)\|source=(mangadex|mangadot)"
    r"\|hid=([0-9a-f]{64})\|release=([0-9a-f]{64})(?=\s|$)"
)
ATTEMPT_OUTCOMES = {
    "FIRST_PAGE_DECODED", "PREPARATION_FAILED", "UNEXPECTED_DELIVERY",
    "INVALID_PAGE_AUTHORITY", "LOADER_FAILED", "IMAGE_LIMIT",
    "BITMAP_FAILED", "UNCLASSIFIED_FAILURE",
}


def collect_release_evidence(log, indices, outcomes, restored):
    # A missing marker is legacy/no evidence. Malformed or duplicate markers
    # must not silently downgrade to a valid-looking partial correlation.
    expected = set(indices)
    matches = list(PATTERN.finditer(log))
    marker_count = log.count(PREFIX)
    if marker_count == 0:
        return dict(status="NOT_OBSERVED", rows=[])
    if marker_count != len(matches) or marker_count > len(expected):
        return dict(status="INVALID", rows=[])
    rows = {}
    for match in matches:
        raw_index, source, hid, release = match.groups()
        index = int(raw_index)
        if (index not in expected or index in rows
                or restored.get(index) != "RESTORED"
                or outcomes.get(index) not in ATTEMPT_OUTCOMES):
            return dict(status="INVALID", rows=[])
        rows[index] = dict(index=index, source=source, hidDigest=hid,
                           releaseIdDigest=release, outcome=outcomes[index])
    # A success without a corresponding exact marker is incomplete, not a
    # verified release. A pre-selection exception may have no marker.
    required = {i for i in expected if outcomes.get(i) in ATTEMPT_OUTCOMES
                and outcomes.get(i) != "UNCLASSIFIED_FAILURE"}
    status = "CORRELATED" if required <= set(rows) else "INCOMPLETE"
    return dict(status=status, rows=[rows[i] for i in sorted(rows)])


class ReleaseEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.marker = "MANGAALL_READER_RELEASE|index=1|source=mangadex|hid=" + "a"*64 + "|release=" + "b"*64
        self.outcomes = {1: "FIRST_PAGE_DECODED"}
        self.restored = {1: "RESTORED"}

    def parse(self, log, indices=(1,), outcomes=None, restored=None):
        return collect_release_evidence(log, indices,
                                        self.outcomes if outcomes is None else outcomes,
                                        self.restored if restored is None else restored)

    def test_legacy(self):
        self.assertEqual(self.parse("old")["status"], "NOT_OBSERVED")

    def test_exact_release(self):
        result = self.parse("INSTRUMENTATION_STATUS: stream=" + self.marker + "\n")
        self.assertEqual(result["status"], "CORRELATED")
        self.assertEqual(result["rows"][0]["releaseIdDigest"], "b"*64)
        self.assertEqual(result["rows"][0]["outcome"], "FIRST_PAGE_DECODED")

    def test_failure_is_not_success(self):
        result = self.parse(self.marker, outcomes={1: "PREPARATION_FAILED"})
        self.assertEqual(result["rows"][0]["outcome"], "PREPARATION_FAILED")

    def test_duplicate_rejected(self):
        self.assertEqual(self.parse(self.marker + "\n" + self.marker)["status"], "INVALID")

    def test_malformed_rejected(self):
        self.assertEqual(self.parse(self.marker + "\n" + PREFIX + "bad")["status"], "INVALID")

    def test_unknown_source(self):
        self.assertEqual(self.parse(self.marker.replace("mangadex", "other"))["status"], "INVALID")

    def test_wrong_index(self):
        self.assertEqual(self.parse(self.marker.replace("index=1", "index=2"))["status"], "INVALID")

    def test_unrestored(self):
        self.assertEqual(self.parse(self.marker, restored={1: "SQLITE_RESTORE_MISMATCH"})["status"], "INVALID")

    def test_missing_success_marker(self):
        result = self.parse(self.marker, indices=(1, 2),
                            outcomes={1: "FIRST_PAGE_DECODED", 2: "FIRST_PAGE_DECODED"},
                            restored={1: "RESTORED", 2: "RESTORED"})
        self.assertEqual(result["status"], "INCOMPLETE")

    def test_release_cannot_bind_missing_selection(self):
        self.assertEqual(self.parse(self.marker, outcomes={1: "SELECTED_OPTION_MISSING"})["status"], "INVALID")


if __name__ == "__main__":
    unittest.main()
