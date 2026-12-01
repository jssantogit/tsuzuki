#!/usr/bin/env python3
"""Offline regression tests for the new Android inventory receipt contract."""
import unittest
from run_canonical_v2_pending_capture import (
    correlate_snapshot_http,
    verify_inventory_partition,
    verify_snapshot_diagnostics,
    verify_snapshot_http_diagnostics,
)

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
        event = dict(operationId="11111111-1111-1111-1111-111111111111",
                     operation="START", stage="TRANSPORT", failure="HOST_SERVICE")
        self.assertEqual(verify_snapshot_diagnostics(dict(
            snapshotFailures=[event], snapshotFailureOverflow=False)), ([event], False))
        for invalid in (dict(event, stage="unknown"), dict(event, failure="secret"),
                        dict(event, message="untrusted detail")):
            with self.subTest(invalid=invalid), self.assertRaises(AssertionError):
                verify_snapshot_diagnostics(dict(snapshotFailures=[invalid], snapshotFailureOverflow=False))

    def test_overflow_is_explicit_and_bounded(self):
        event = dict(operationId="11111111-1111-1111-1111-111111111111",
                     operation="NEXT", stage="PAGE", failure="RESOURCE_LIMIT")
        self.assertEqual(verify_snapshot_diagnostics(dict(
            snapshotFailures=[dict(event, operationId=f"{i:08x}-1111-1111-1111-111111111111")
                              for i in range(24)], snapshotFailureOverflow=True))[1], True)
        for events, overflow in (([event], True), ([event] * 25, True), ([], "false"), ([event, event], False)):
            with self.subTest(overflow=overflow), self.assertRaises(AssertionError):
                verify_snapshot_diagnostics(dict(snapshotFailures=events, snapshotFailureOverflow=overflow))


class SnapshotHttpDiagnosticTest(unittest.TestCase):
    def event(self, phase, status=None, failure=None, operation="22222222-2222-2222-2222-222222222222",
              context="11111111-1111-1111-1111-111111111111"):
        return dict(operationId=operation, requestContextId=context, phase=phase,
                    statusCode=status, failureFamily=failure, elapsedMs=4, timeoutMs=15000)

    def test_http_403_is_correlated_to_exact_snapshot_operation(self):
        start = self.event("STARTED")
        failed = self.event("FAILED", 403, "HTTP_STATUS")
        capture = dict(snapshotHttpDiagnostics=[start, failed], snapshotHttpDiagnosticOverflow=False)
        events, overflow = verify_snapshot_http_diagnostics(capture)
        self.assertFalse(overflow)
        snapshot = [dict(operationId=start["requestContextId"], stage="TRANSPORT", failure="HOST_SERVICE")]
        result = correlate_snapshot_http(snapshot, events)
        self.assertEqual(result[0]["httpFailureFamily"], "HTTP_STATUS")
        self.assertEqual(result[0]["httpStatus"], 403)
        self.assertTrue(result[0]["httpDiagnosticObserved"])

    def test_http_diagnostics_reject_unbounded_or_sensitive_fields(self):
        valid = self.event("STARTED")
        for invalid in (dict(valid, url="https://mangadot.net/private"),
                        dict(valid, phase="UNKNOWN"),
                        dict(valid, requestContextId="not-a-uuid")):
            with self.subTest(invalid=invalid), self.assertRaises(AssertionError):
                verify_snapshot_http_diagnostics(dict(
                    snapshotHttpDiagnostics=[invalid], snapshotHttpDiagnosticOverflow=False))

    def test_http_event_overflow_is_explicit_and_bounded(self):
        events = []
        for index in range(32):
            operation = f"{index:08x}-2222-2222-2222-222222222222"
            context = "11111111-1111-1111-1111-111111111111"
            events += [self.event("STARTED", operation=operation, context=context),
                       self.event("SUCCEEDED", 200, None, operation=operation, context=context)]
        self.assertEqual(len(verify_snapshot_http_diagnostics(dict(
            snapshotHttpDiagnostics=events, snapshotHttpDiagnosticOverflow=True))[0]), 64)
        self.assertEqual(len(verify_snapshot_http_diagnostics(dict(
            snapshotHttpDiagnostics=events, snapshotHttpDiagnosticOverflow=False))[0]), 64)
        with self.assertRaises(AssertionError):
            verify_snapshot_http_diagnostics(dict(
                snapshotHttpDiagnostics=events[:2], snapshotHttpDiagnosticOverflow=True))

    def test_truncated_trace_does_not_invent_final_outcome(self):
        redirect = self.event("SUCCEEDED", 302)
        snapshot = [dict(operationId=redirect["requestContextId"], stage="TRANSPORT", failure="HOST_SERVICE")]
        result = correlate_snapshot_http(snapshot, [self.event("STARTED"), redirect], True)[0]
        self.assertFalse(result["httpTraceComplete"])
        self.assertIsNone(result["httpStatus"])
        self.assertIsNone(result["httpOutcome"])
        refusal = self.event("FAILED", 403, "HTTP_STATUS")
        result = correlate_snapshot_http(snapshot, [self.event("STARTED"), refusal], True)[0]
        self.assertEqual(result["observedRefusalStatuses"], [403])
        self.assertIsNone(result["httpStatus"])

    def test_overflow_does_not_excuse_corrupt_hop(self):
        events = []
        for i in range(31):
            operation = f"{i:08x}-2222-2222-2222-222222222222"
            events.extend([self.event("STARTED", operation=operation),
                           self.event("SUCCEEDED", 200, operation=operation)])
        for tail in ([self.event("FAILED", 403, "HTTP_STATUS"), self.event("STARTED")],
                     [self.event("STARTED"), self.event("FAILED", 403, "HTTP_STATUS",
                                                       context="99999999-1111-1111-1111-111111111111")]):
            with self.assertRaises(AssertionError):
                verify_snapshot_http_diagnostics(dict(snapshotHttpDiagnostics=events + tail,
                                                       snapshotHttpDiagnosticOverflow=True))

    def test_successful_transport_hop_cannot_explain_transport_failure(self):
        success = self.event("SUCCEEDED", 302)
        snapshot = [dict(operationId=success["requestContextId"], stage="TRANSPORT", failure="HOST_SERVICE")]
        result = correlate_snapshot_http(snapshot, [self.event("STARTED"), success])[0]
        self.assertFalse(result["httpTraceComplete"])
        self.assertIsNone(result["httpStatus"])


if __name__ == "__main__":
    unittest.main()
