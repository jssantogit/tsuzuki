# Replay corpus V2

Historical receipt 99/112 is a reading gate, not a bibliographic or editorial oracle. The staging job verifies the historical artifact and derives case IDs from frozen locks. All 112 cases start NOT_REPLAYABLE because the existing summaries do not contain complete normalized observations. Only the 13 pending cases are eligible for initial acquisition; no approved title is reexecuted by this job.

Capture bytes and reviewed expectations are separate. A SHA-256 pins the exact input. A reviewed expected relation needs an independent reference; candidate outcomes lacking review stay UNREVIEWED, and missing/partial facts stay NOT_REPLAYABLE. Synthetic fixtures must never count toward actual coverage. The evaluator returns bibliographic hypothesis metrics only, not chapter or Reader approvals. A faithful V1 comparison requires captured original search/detail contracts; existing aggregate receipts cannot substitute. A future Android capture instrument and separate chapter/edition oracle must provide those inputs before we claim comparative accuracy.

No live requests in this workflow. No production wiring, SQLite mutation, source package change, or approval promotion.
