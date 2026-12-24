# Smoke19 corrective candidate
Based on Smoke18 236fceb, Host consolidated db0acef; no main merge.

- Startup crash: optional graph members resolved before Android context was registered with legacy DI. Context comes first; no automatic provider enrollment/install on application startup.
- Official enrollment is not redirected to a staging URL. Existing repository sequence/trust and installed artifacts remain intact.
- Preserve reviewed package-version bounds instead of treating a previously unreviewed version as reviewed by changing negative assertions. No extra access grants. The new experimental session-material implementation remains on its original branch, not connected in this candidate.
- Reader never substitutes a stored native chapter identifier by a canonical chapter number; stale mapping is a terminal failure pending identity revalidation.
- Preserve the reviewed App path boundaries of the offline Host research gate; an App change is not approved merely because it is not Binder. Keep actual review-base selection.
- Cursor provider code20 did not include the previously verified WEBTOON and WebComics corrections. A separate unreleased source candidate is being reconciled; the production index and signed staging artifacts are not modified.
