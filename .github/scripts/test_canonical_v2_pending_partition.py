#!/usr/bin/env python3
"""Offline regression tests for the new Android inventory receipt contract."""
import unittest
from run_canonical_v2_pending_capture import verify_inventory_partition, verify_snapshot_diagnostics

A, B, C = "mangadex:00000000-0000-0000-0000-000000000001", "mangadot:2", "mangadot:3"


def capture(attempted=(), skipped=(), receipts=(), planned=(A, B, C)):
    return dict(
        discovery=dict(candidates=[dict(hid=h, title="Work", aliases=[]) for h in (A, B, C)],
                       queries=["Work"], queryReceipts=list(receipts)),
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

    def test_silent_omission_from_plan_rejected(self):
        with self.assertRaises(AssertionError):
            verify_inventory_partition(capture([inventory(A)], planned=(A,)))

    def test_fabricated_overflow_rejected(self):
        case = capture([inventory(A)], planned=(A,))
        case["overflowSources"] = ["mangadot"]
        with self.assertRaises(AssertionError):
            verify_inventory_partition(case)

    def test_actual_overflow_and_unrelated_title_excluded(self):
        case = capture([inventory(A)], planned=(A,))
        case["discovery"]["candidates"] += [
            dict(hid="mangadot:4", title="ＷＯＲＫ", aliases=[]),
            dict(hid="mangadot:5", title="Other", aliases=["Work!"]),
            dict(hid="mangadex:00000000-0000-0000-0000-000000000002", title="Unrelated", aliases=[]),
        ]
        case["overflowSources"] = ["mangadot"]
        self.assertEqual(verify_inventory_partition(case), ([A], []))



class SnapshotDiagnosticTest(unittest.TestCase):
    def test_stage_and_category_are_closed_enums(self):
        event = dict(operation="START", stage="TRANSPORT", failure="HOST_SERVICE")
        self.assertEqual(verify_snapshot_diagnostics(dict(
            snapshotFailures=[event], snapshotFailureOverflow=False)), ([event], False))
        for invalid in (dict(event, stage="unknown"), dict(event, failure="secret"),
                        dict(event, message="untrusted detail")):
            with self.subTest(invalid=invalid), self.assertRaises(AssertionError):
                verify_snapshot_diagnostics(dict(snapshotFailures=[invalid], snapshotFailureOverflow=False))

    def test_overflow_is_explicit_and_bounded(self):
        event = dict(operation="NEXT", stage="PAGE", failure="RESOURCE_LIMIT")
        self.assertEqual(verify_snapshot_diagnostics(dict(
            snapshotFailures=[event] * 24, snapshotFailureOverflow=True)), ([event] * 24, True))
        for events, overflow in (([event], True), ([event] * 25, True), ([], "false")):
            with self.subTest(overflow=overflow), self.assertRaises(AssertionError):
                verify_snapshot_diagnostics(dict(snapshotFailures=events, snapshotFailureOverflow=overflow))

if __name__ == "__main__":
    unittest.main()
