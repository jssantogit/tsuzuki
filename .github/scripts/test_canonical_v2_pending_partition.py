#!/usr/bin/env python3
"""Offline regression tests for the new Android inventory receipt contract."""
import unittest
from run_canonical_v2_pending_capture import verify_inventory_partition

A, B, C = "mangadex:a", "mangadot:2", "mangadot:3"


def capture(attempted=(), skipped=(), receipts=(), planned=(A, B, C)):
    return dict(
        discovery=dict(candidates=[dict(hid=h) for h in (A, B, C)], queryReceipts=list(receipts)),
        overflowSources=[],
        plannedInventoryHids=list(planned),
        skippedInventoryHids=list(skipped),
        inventories=list(attempted),
    )


def inventory(hid, failure=None):
    return dict(hid=hid, stop="SOURCE_FAILURE" if failure else "TERMINAL", failure=failure)


class InventoryPartitionTest(unittest.TestCase):
    def test_complete_batch(self):
        self.assertEqual(verify_inventory_partition(capture([inventory(h) for h in (A, B, C)])),
                         ([A, B, C], []))

    def test_lookup_refusal(self):
        self.assertEqual(verify_inventory_partition(capture(
            skipped=(A, B, C), receipts=[dict(sourceFailureCode="CHALLENGE_BLOCKED")])),
            ([A, B, C], [A, B, C]))

    def test_partial_batch(self):
        self.assertEqual(verify_inventory_partition(capture(
            [inventory(A), inventory(B, dict(httpStatus=429))], [C])),
            ([A, B, C], [C]))

    def test_ordinary_failure_cannot_justify_skip(self):
        with self.assertRaises(AssertionError):
            verify_inventory_partition(capture([inventory(A, dict(code="HOST_ERROR"))], [B, C]))

    def test_attempt_after_refusal_is_rejected(self):
        with self.assertRaises(AssertionError):
            verify_inventory_partition(capture([
                inventory(A, dict(code="PERMISSION_DENIED")), inventory(B), inventory(C)]))

    def test_missing_and_duplicate_hids_rejected(self):
        for attempted, skipped in (([inventory(A)], [C]), ([inventory(A), inventory(A)], [B, C])):
            with self.subTest(attempted=attempted, skipped=skipped):
                with self.assertRaises(AssertionError):
                    verify_inventory_partition(capture(attempted, skipped))

    def test_lookup_refusal_cannot_have_attempts(self):
        with self.assertRaises(AssertionError):
            verify_inventory_partition(capture([inventory(A)], [B, C],
                                               [dict(failureCode="AUTH_REQUIRED")]))


if __name__ == "__main__":
    unittest.main()
