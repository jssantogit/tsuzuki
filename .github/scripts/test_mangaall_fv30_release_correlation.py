import unittest
from unittest.mock import patch, MagicMock
from run_mangaall_fv30_reading import parse_evidence, report, correlated_indices, invoke

HID = "a" * 64
RELEASE = "b" * 64
INDICES = frozenset({1})
OWNERS = {1: "shikimori"}
COLLECT = (
    "MANGAALL_CANONICAL_PROCESS|phase=COLLECT|shard=0|pid=10|facet=en\n"
    "MANGAALL_CANONICAL_PERSISTENCE|phase=COLLECT|index=1|outcome=COLLECTED|catalog=shikimori\n"
    "MANGAALL_HID_INVENTORY|index=1|source=mangadex|hid=" + HID
    + "|outcome=TERMINAL_MAPPED|pages=1|observations=1|mapped=1|chapterOneReleaseDigests=" + RELEASE
)
RESTORE = (
    "MANGAALL_CANONICAL_PROCESS|phase=RESTORE|shard=0|pid=11|facet=en\n"
    "MANGAALL_CANONICAL_PERSISTENCE|phase=RESTORE|index=1|outcome=RESTORED|catalog=shikimori\n"
    "MANGAALL_CANONICAL_READER|index=1|outcome=FIRST_PAGE_DECODED|catalog=shikimori|ui=NOT_TESTED\n"
    "MANGAALL_READER_RELEASE|index=1|source=mangadex|hid=" + HID + "|release=" + RELEASE
)


class MixedReader(unittest.TestCase):
    def capture(self, collect=COLLECT, restore=RESTORE):
        c = parse_evidence(collect, 0, "COLLECT", True, OWNERS, INDICES)
        r = parse_evidence(restore, 0, "RESTORE", True, OWNERS, INDICES,
                           c["readerInventory"])
        return report(0, "ja", "corpus", "plan", c, r, True)

    def test_exact_inventory_reaches_reader_and_aggregate(self):
        doc = self.capture()
        self.assertEqual(doc["outcome"], "PASS")
        self.assertEqual(correlated_indices(doc, INDICES), {1})

    def test_wrong_release(self):
        doc = self.capture(restore=RESTORE.replace(RELEASE, "c"*64))
        self.assertEqual(doc["outcome"], "RED")
        self.assertFalse(correlated_indices(doc, INDICES))

    def test_missing_inventory(self):
        doc = self.capture(collect=COLLECT.split("MANGAALL_HID_INVENTORY")[0])
        self.assertEqual(doc["outcome"], "RED")
        self.assertFalse(correlated_indices(doc, INDICES))

    def test_legacy_receipt_never_counts_as_new_correlation(self):
        doc = self.capture()
        doc.pop("releaseCorrelationVersion")
        self.assertFalse(correlated_indices(doc, INDICES))

    def test_restart_required(self):
        doc = self.capture()
        doc["restartObserved"] = False
        self.assertFalse(correlated_indices(doc, INDICES))

    @patch("run_mangaall_fv30_reading.adb")
    def test_inventory_flag_only_in_collect(self, adb):
        adb.return_value = MagicMock(returncode=0, stdout="")
        for phase, expected in (("COLLECT", "1"), ("RESTORE", "0")):
            invoke(0, "ja", phase, "corpus", "plan", OWNERS, INDICES)
            args = adb.call_args.args
            self.assertEqual(args[args.index("mangaAllCanonicalInventoryProbe") + 1], expected)


if __name__ == "__main__":
    unittest.main()
