#!/usr/bin/env python3
import importlib.util
import unittest
from pathlib import Path

MODULE_PATH = Path(__file__).with_name("mangaall_future_host_grant_gate.py")
SPEC = importlib.util.spec_from_file_location("mangaall_future_host_grant_gate", MODULE_PATH)
MODULE = importlib.util.module_from_spec(SPEC)
assert SPEC.loader is not None
SPEC.loader.exec_module(MODULE)


class MangaAllFutureHostGrantGateTest(unittest.TestCase):
    def test_pull_request_uses_pr_base_not_main(self):
        self.assertEqual(
            MODULE.resolve_diff_base(
                "pull_request",
                pr_base_sha="db0aceffddad7ca83bc7f0aca2106324524f0a57",
                fallback_base="dd4a2aaeb957b0a0c1e4503818adf6edc46b1f8c",
            ),
            "db0aceffddad7ca83bc7f0aca2106324524f0a57",
        )

    def test_non_binder_app_changes_are_not_implicitly_reviewed(self):
        paths = [
            "domain/src/main/java/tachiyomi/domain/tsuzuki/provider/reading/MangaAllDeferredLookupFailure.kt",
            "app/src/main/java/mihon/app/di/AppBindings.kt",
            "app/src/main/java/eu/kanade/tachiyomi/provider/runtime/AndroidMangaFireV2MaterialSource.kt",
            "core/common/src/main/kotlin/tachiyomi/core/provider/runtime/ProviderHttpHostService.kt",
        ]
        code, message = MODULE.evaluate(paths, "pull_request", "cursor/example", "jssantogit/tsuzuki", "jssantogit/tsuzuki")
        self.assertEqual(code, 1)
        self.assertIn("Unreviewed application paths", message)
        self.assertFalse(any(MODULE.is_binder_path(path) for path in paths))

    def test_core_only_scope_is_allowed(self):
        code, message = MODULE.evaluate(
            ["core/common/src/main/kotlin/tachiyomi/core/provider/runtime/ProviderHostServices.kt"],
            "pull_request",
            "cursor/example",
            "jssantogit/tsuzuki",
            "jssantogit/tsuzuki",
        )
        self.assertEqual(code, 0)
        self.assertIn("signed_code10=UNCHANGED", message)

    def test_non_binder_app_change_cannot_use_empty_repository_identity(self):
        code, _ = MODULE.evaluate(
            ["app/src/main/java/mihon/app/di/AppBindings.kt"],
            "pull_request",
            MODULE.CODE11_CONSOLIDATION_BRANCH,
        )
        self.assertEqual(code, 1)

    def test_aidl_change_outside_code11_branch_is_rejected(self):
        code, message = MODULE.evaluate(
            ["app/src/main/aidl/eu/kanade/tachiyomi/provider/runtime/IProviderHostBridge.aidl"],
            "pull_request",
            "cursor/example",
            "jssantogit/tsuzuki",
            "jssantogit/tsuzuki",
        )
        self.assertEqual(code, 1)
        self.assertIn("App Binder code is forbidden", message)

    def test_signed_package_change_is_rejected(self):
        code, message = MODULE.evaluate(
            ["providers/mangaall/manifest.json"],
            "pull_request",
            "cursor/example",
            "jssantogit/tsuzuki",
            "jssantogit/tsuzuki",
        )
        self.assertEqual(code, 1)
        self.assertIn("Signed package", message)

    def test_reviewed_binder_branch_still_requires_negative_tests(self):
        code, message = MODULE.evaluate(
            ["app/src/main/aidl/eu/kanade/tachiyomi/provider/runtime/IProviderHostBridge.aidl"],
            "pull_request",
            MODULE.CODE11_BINDER_BRANCH,
            "jssantogit/tsuzuki",
            "jssantogit/tsuzuki",
        )
        self.assertEqual(code, 1)
        self.assertIn("negative test coverage missing", message)

        allowed = [
            "app/src/main/aidl/eu/kanade/tachiyomi/provider/runtime/IProviderHostBridge.aidl",
            *MODULE.CODE11_BINDER_REQUIRED,
        ]
        code, message = MODULE.evaluate(
            allowed,
            "pull_request",
            MODULE.CODE11_BINDER_BRANCH,
            "jssantogit/tsuzuki",
            "jssantogit/tsuzuki",
        )
        self.assertEqual(code, 0)
        self.assertIn("SEPARATELY_GATED", message)


if __name__ == "__main__":
    unittest.main()
