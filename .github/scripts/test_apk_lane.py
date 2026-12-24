import importlib.util
import re
import unittest
from pathlib import Path

MODULE_PATH = Path(__file__).with_name("apk_lane.py")
SPEC = importlib.util.spec_from_file_location("apk_lane", MODULE_PATH)
MODULE = importlib.util.module_from_spec(SPEC)
assert SPEC.loader is not None
SPEC.loader.exec_module(MODULE)
resolve_lane = MODULE.resolve_lane
ROOT = MODULE_PATH.resolve().parents[2]


class ApkLaneTest(unittest.TestCase):
    def test_bootstrap_and_main_use_release(self):
        for branch in ("main", "tsuzuki/bootstrap"):
            lane = resolve_lane(branch)
            self.assertEqual(lane["lane"], "release")
            self.assertEqual(lane["flags"], "-Penable-updater")
            self.assertNotIn("include-telemetry", lane["flags"])

    def test_issue_155_device_smoke_uses_signed_updatable_release_not_dev_c(self):
        lane = resolve_lane("feat/issue-155-independent-chapter-inventory")
        self.assertEqual(lane["lane"], "release")
        self.assertEqual(lane["task"], "assembleRelease")
        self.assertEqual(lane["flags"], "-Penable-updater")
        self.assertEqual(
            lane["apk"],
            "app/build/outputs/apk/release/app-arm64-v8a-release.apk",
        )
        self.assertNotEqual(lane["lane"], "dev-c")

    def test_default_skin_branches_use_signed_release_lane(self):
        for branch in (
            "design/default-skin-consolidation",
            "tsuzuki/default-skin-apk-device-acceptance",
            "tsuzuki/default-skin-final-verify-4",
            "tsuzuki/default-skin-1.0-signed-smoke-20261201",
            "tsuzuki/default-skin-fourth-audit-20261201",
            "tsuzuki/home-collections-ui-refinement-20261204",
            "tsuzuki/default-amoled-refinement-20261206",
            "tsuzuki/owned-visual-presets-20261206",
            "tsuzuki/ui-consolidation-main-20261208",
            "tsuzuki/mangaall-code11-host-consolidation-20261209",
            "tsuzuki/mangaall-expansion-diagnostics-20261210",
        ):
            lane = resolve_lane(branch)
            self.assertEqual(lane["lane"], "release")
            self.assertEqual(lane["task"], "assembleRelease")
            self.assertEqual(
                lane["apk"],
                "app/build/outputs/apk/release/app-arm64-v8a-release.apk",
            )
            self.assertEqual(lane["flags"], "-Penable-updater")

    def test_catalog_rating_diagnostics_branch_uses_signed_release_lane(self):
        lane = resolve_lane("tsuzuki/catalog-rating-diagnostics-20261206")
        self.assertEqual(lane["lane"], "release")
        self.assertEqual(lane["task"], "assembleRelease")
        self.assertEqual(lane["apk"], "app/build/outputs/apk/release/app-arm64-v8a-release.apk")
        self.assertEqual(lane["flags"], "-Penable-updater")

    def test_runtime_v2_dev_branches_use_isolated_variants(self):
        self.assertEqual(resolve_lane("tsuzuki/runtime-v2-dev-a")["task"], "assembleDeva")
        self.assertEqual(resolve_lane("tsuzuki/runtime-v2-dev-b-fix")["task"], "assembleDevb")
        self.assertEqual(resolve_lane("tsuzuki/runtime-v2-dev-c")["task"], "assembleDevc")

    def test_provider_platform_branches_use_signed_release_lane(self):
        lane = resolve_lane("tsuzuki/provider-platform-wave6")
        self.assertEqual(lane["lane"], "release")
        self.assertEqual(lane["task"], "assembleRelease")
        self.assertEqual(
            lane["apk"],
            "app/build/outputs/apk/release/app-arm64-v8a-release.apk",
        )
        self.assertEqual(lane["flags"], "-Penable-updater")

    def test_runtime_v2_integration_and_torrent_use_release(self):
        self.assertEqual(resolve_lane("tsuzuki/runtime-v2-integration")["task"], "assembleRelease")
        self.assertEqual(resolve_lane("tsuzuki/runtime-v2-torrent-jni")["task"], "assembleRelease")

    def test_legacy_dev_branch_patterns_remain_supported(self):
        self.assertEqual(resolve_lane("tsuzuki/unified-library-dev-a-foo")["lane"], "dev-a")
        self.assertEqual(resolve_lane("tsuzuki/mvp-v2-canonical")["lane"], "dev-b")
        self.assertEqual(resolve_lane("tsuzuki/mvp-v3-sync")["lane"], "dev-c")

    def test_diagnostic_chapter_inventory_uses_release(self):
        diagnostic = resolve_lane("tsuzuki/diagnostic-chapter-inventory")
        self.assertEqual(diagnostic["lane"], "release")
        self.assertEqual(diagnostic["task"], "assembleRelease")
        self.assertEqual(diagnostic["apk"], "app/build/outputs/apk/release/app-arm64-v8a-release.apk")

    def test_mangafire_diagnostic_v2_uses_signed_release_lane(self):
        diagnostic = resolve_lane("tsuzuki/fix-mangafire-binding")
        self.assertEqual(diagnostic["lane"], "release")
        self.assertEqual(diagnostic["task"], "assembleRelease")
        self.assertEqual(diagnostic["apk"], "app/build/outputs/apk/release/app-arm64-v8a-release.apk")

    def test_cover_rendering_fix_uses_signed_release_lane(self):
        cover_fix = resolve_lane("tsuzuki/fix-cover-rendering")
        self.assertEqual(cover_fix["lane"], "release")
        self.assertEqual(cover_fix["task"], "assembleRelease")
        self.assertEqual(
            cover_fix["apk"],
            "app/build/outputs/apk/release/app-arm64-v8a-release.apk",
        )

    def test_generic_addon_branch_uses_isolated_signed_preview(self):
        preview = resolve_lane("tsuzuki/generic-addon-compatibility")
        self.assertEqual(preview["lane"], "generic")
        self.assertEqual(preview["task"], "assembleGeneric")
        self.assertEqual(
            preview["apk"],
            "app/build/outputs/apk/generic/app-arm64-v8a-generic.apk",
        )
        self.assertEqual(preview["mapping"], "app/build/outputs/mapping/generic")
        self.assertEqual(preview["flags"], "")

    def test_fast_reading_discovery_builds_isolated_generic_preview(self):
        preview = resolve_lane("tsuzuki/fast-reading-discovery")
        self.assertEqual(preview["lane"], "generic")
        self.assertEqual(preview["task"], "assembleGeneric")
        self.assertEqual(
            preview["apk"],
            "app/build/outputs/apk/generic/app-arm64-v8a-generic.apk",
        )
        self.assertEqual(preview["mapping"], "app/build/outputs/mapping/generic")
        self.assertEqual(preview["flags"], "")

    def test_unsupported_branch_is_rejected(self):
        with self.assertRaises(ValueError):
            resolve_lane("tsuzuki/random-experiment")


class AppVersionPolicyTest(unittest.TestCase):
    def test_initial_public_version_is_independent_of_android_counter(self):
        gradle = (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")
        self.assertEqual(
            ["1.0"],
            re.findall(r'^\s*versionName\s*=\s*"([^"]+)"\s*$', gradle, re.MULTILINE),
            "Keep the public version at 1.0 until explicit stability approval",
        )
        codes = re.findall(r"^\s*versionCode\s*=\s*(\d+)\s*$", gradle, re.MULTILINE)
        self.assertEqual(len(codes), 1)
        self.assertGreaterEqual(int(codes[0]), 31, "Preserve the first public release's update counter")
        self.assertEqual(
            ["app.tsuzuki"],
            re.findall(r'^\s*applicationId\s*=\s*"([^"]+)"\s*$', gradle, re.MULTILINE),
        )

    def test_release_apk_workflow_pins_signer_and_checks_manifest_and_abi(self):
        workflow = (ROOT / ".github/workflows/apk.yml").read_text(encoding="utf-8")
        self.assertIn(
            "578c48213dc08e54761444eb581bb586cec6a3c9c0760149c5831e795fb18f92",
            workflow,
        )
        self.assertIn('verify --verbose --print-certs "$apk"', workflow)
        self.assertIn('dump badging "$apk"', workflow)
        self.assertIn("assert actual.groups() == expected", workflow)
        self.assertIn('assert abis == ["arm64-v8a"]', workflow)
        self.assertIn("verify_javascript_interface_keep.py", workflow)

    def test_about_does_not_declare_stability_from_the_release_variant(self):
        about = (
            ROOT / "app/src/main/java/eu/kanade/presentation/more/settings/screen/about/AboutScreen.kt"
        ).read_text(encoding="utf-8")
        self.assertIn('"v${BuildConfig.VERSION_NAME}"', about)
        self.assertNotIn('"Stable"', about)


if __name__ == "__main__":
    unittest.main()
