#!/usr/bin/env python3
"""Classify MangaALL future Host grant diffs against the actual review base."""

from __future__ import annotations

import argparse
import os
import subprocess
import sys
from pathlib import Path

SIGNED_PACKAGE_PREFIXES = (
    "providers/",
    "dist/",
    "core/common/src/main/kotlin/tachiyomi/core/provider/supplychain/",
)

# Actual App Binder surfaces. Domain, AppBindings, diagnostics and Host HTTP
# wiring are not Binder code.
BINDER_PATHS = (
    "app/src/main/aidl/",
    "app/src/main/java/eu/kanade/tachiyomi/provider/runtime/ProviderHostInvocation.kt",
    "app/src/main/java/eu/kanade/tachiyomi/provider/runtime/ProviderRuntimeService.kt",
    "app/src/main/java/eu/kanade/tachiyomi/provider/runtime/ScriptProviderCapabilityExecutor.kt",
)

CODE11_CONSOLIDATION_BRANCH = "tsuzuki/mangaall-code11-host-consolidation-20261209"
CODE11_BINDER_BRANCH = "feat/mangaall-future-host-binder-code11-only-20261122"
CODE11_CONSOLIDATION_APP_ALLOWLIST = {
    "app/src/main/java/eu/kanade/tachiyomi/provider/reading/ScriptProviderReadingGateway.kt",
    "app/src/main/java/eu/kanade/tachiyomi/provider/runtime/ProviderHostInvocation.kt",
    "app/src/test/java/eu/kanade/tachiyomi/provider/runtime/MangaAllFutureHostBinderPolicyTest.kt",
    "app/src/main/java/mihon/app/di/AppBindings.kt",
    "app/src/test/java/eu/kanade/tachiyomi/provider/reading/ScriptProviderReadingGatewayTest.kt",
    "app/src/test/java/eu/kanade/tachiyomi/provider/reading/MangaAllCode11PackageIntegrationTest.kt",
    "app/src/main/java/eu/kanade/tachiyomi/data/track/kitsu/KitsuApi.kt",
    "app/src/main/java/eu/kanade/tachiyomi/data/track/kitsu/KitsuPublicCreatorApi.kt",
    "app/src/main/java/eu/kanade/tachiyomi/data/track/kitsu/KitsuRestCreatorCredits.kt",
    "app/src/main/java/eu/kanade/tachiyomi/data/tsuzuki/integration/KitsuIntegrationProvider.kt",
    "app/src/test/java/eu/kanade/tachiyomi/data/tsuzuki/integration/KitsuIntegrationProviderTest.kt",
    "app/src/test/java/eu/kanade/tachiyomi/data/track/kitsu/KitsuRestCreatorCreditsTest.kt",
    "app/src/main/java/eu/kanade/tachiyomi/ui/reader/ReaderViewModel.kt",
    "app/src/main/java/eu/kanade/tachiyomi/data/tsuzuki/diagnostics/DiagnosticCaptureState.kt",
    "app/src/main/java/eu/kanade/tachiyomi/data/tsuzuki/diagnostics/DiagnosticRecorderHealth.kt",
    "app/src/main/java/eu/kanade/tachiyomi/data/tsuzuki/diagnostics/DiagnosticRuntimeSnapshot.kt",
    "app/src/main/java/eu/kanade/tachiyomi/data/tsuzuki/diagnostics/LocalStructuredDiagnosticHistory.kt",
    "app/src/main/java/eu/kanade/tachiyomi/data/tsuzuki/diagnostics/StructuredDiagnosticRecordingPipeline.kt",
    "app/src/main/java/eu/kanade/tachiyomi/data/tsuzuki/diagnostics/StructuredDiagnosticSummary.kt",
    "app/src/main/java/eu/kanade/tachiyomi/provider/runtime/ProviderRuntimeClient.kt",
    "app/src/main/java/eu/kanade/tachiyomi/ui/tsuzuki/catalog/CatalogScreenModel.kt",
    "app/src/main/java/eu/kanade/tachiyomi/util/CrashLogUtil.kt",
    "app/src/test/java/eu/kanade/tachiyomi/data/tsuzuki/diagnostics/DiagnosticRuntimeSnapshotTest.kt",
    "app/src/test/java/eu/kanade/tachiyomi/data/tsuzuki/diagnostics/LocalStructuredDiagnosticHistoryTest.kt",
    "app/src/test/java/eu/kanade/tachiyomi/data/tsuzuki/diagnostics/StructuredDiagnosticRecordingPipelineTest.kt",
    "app/src/test/java/eu/kanade/tachiyomi/data/tsuzuki/diagnostics/StructuredDiagnosticSummaryTest.kt",
    "app/src/test/java/eu/kanade/tachiyomi/provider/reading/MangaAllDisposableSqlite.kt",
    "app/src/test/java/eu/kanade/tachiyomi/provider/reading/MangaAllSqliteReaderPolicyTest.kt",
}

CODE11_BINDER_REQUIRED = (
    ".github/workflows/mangaall-future-host-binder-offline.yml",
    "app/src/main/aidl/eu/kanade/tachiyomi/provider/runtime/IProviderHostBridge.aidl",
    "app/src/test/java/eu/kanade/tachiyomi/provider/runtime/MangaAllFutureHostBinderPolicyTest.kt",
    "app/src/androidTest/java/eu/kanade/tachiyomi/provider/runtime/MangaAllFutureBinderSnapshotInstrumentedTest.kt",
)


def is_signed_package_path(path: str) -> bool:
    return path.startswith(SIGNED_PACKAGE_PREFIXES)


def is_binder_path(path: str) -> bool:
    return path.startswith("app/src/main/aidl/") or path in BINDER_PATHS[1:]


def resolve_diff_base(
    event_name: str,
    pr_base_sha: str = "",
    push_before_sha: str = "",
    fallback_base: str = "",
) -> str:
    if event_name == "pull_request" and pr_base_sha.strip():
        return pr_base_sha.strip()
    if push_before_sha.strip() and set(push_before_sha.strip()) != {"0"}:
        return push_before_sha.strip()
    if fallback_base.strip():
        return fallback_base.strip()
    raise ValueError("Unable to resolve a review base for the MangaALL Host grant gate")


def changed_paths(base: str, head: str = "HEAD") -> list[str]:
    output = subprocess.check_output(
        ["git", "diff", "--name-only", base, head],
        text=True,
    )
    return [line.strip() for line in output.splitlines() if line.strip()]


def evaluate(
    paths: list[str],
    event_name: str,
    head_ref: str = "",
    head_repo: str = "",
    repository: str = "",
) -> tuple[int, str]:
    signed = [path for path in paths if is_signed_package_path(path)]
    if signed:
        return 1, "Signed package or unrelated privileged source changed"

    binder = [path for path in paths if is_binder_path(path)]
    app_paths = {path for path in paths if path.startswith("app/")}
    same_repo_pr = event_name == "pull_request" and bool(repository) and head_repo == repository
    if not app_paths:
        return 0, "MANGAALL_FUTURE_GRANT|signed_code10=UNCHANGED|network=OFFLINE"

    if same_repo_pr and head_ref == CODE11_CONSOLIDATION_BRANCH:
        extra = app_paths - CODE11_CONSOLIDATION_APP_ALLOWLIST
        if extra:
            return 1, "Unreviewed application paths: " + ", ".join(sorted(extra))
        return 0, "MANGAALL_FUTURE_GRANT|signed_code10=UNCHANGED|binder=UNCHANGED|HOST_API=2"

    if not binder:
        return 1, "Unreviewed application paths: " + ", ".join(sorted(app_paths))

    if not (
        same_repo_pr and head_ref == CODE11_BINDER_BRANCH
    ):
        return 1, "App Binder code is forbidden outside the reviewed code11 branch"

    extra = app_paths - set(CODE11_BINDER_REQUIRED) - set(BINDER_PATHS[1:])
    if extra:
        return 1, "Unreviewed application paths: " + ", ".join(sorted(extra))
    missing = [path for path in CODE11_BINDER_REQUIRED if path not in paths]
    if missing:
        return 1, "Future Android Binder gate or negative test coverage missing"
    return 0, "MANGAALL_FUTURE_GRANT|signed_code10=UNCHANGED|app_binder=SEPARATELY_GATED|network=OFFLINE"


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--event-name", default=os.environ.get("GITHUB_EVENT_NAME", ""))
    parser.add_argument("--pr-base-sha", default=os.environ.get("GITHUB_PR_BASE_SHA", ""))
    parser.add_argument("--push-before-sha", default=os.environ.get("GITHUB_PUSH_BEFORE_SHA", ""))
    parser.add_argument("--head-ref", default=os.environ.get("GITHUB_HEAD_REF", ""))
    parser.add_argument("--head-repo", default=os.environ.get("GITHUB_HEAD_REPO", ""))
    parser.add_argument("--repository", default=os.environ.get("GITHUB_REPOSITORY", ""))
    parser.add_argument("--paths-file", default="")
    args = parser.parse_args(argv)

    if args.paths_file:
        paths = [
            line.strip()
            for line in Path(args.paths_file).read_text().splitlines()
            if line.strip()
        ]
        base = "paths-file"
    else:
        fallback = ""
        try:
            fallback = subprocess.check_output(
                ["git", "merge-base", "origin/main", "HEAD"],
                text=True,
            ).strip()
        except subprocess.CalledProcessError:
            fallback = ""
        base = resolve_diff_base(
            args.event_name,
            args.pr_base_sha,
            args.push_before_sha,
            fallback,
        )
        paths = changed_paths(base)

    Path("/tmp/mangaall-future-host-changed.txt").write_text("\n".join(paths) + ("\n" if paths else ""))
    print(f"MANGAALL_FUTURE_GRANT|base={base}|changed={len(paths)}")
    for path in paths:
        print(path)

    code, message = evaluate(
        paths,
        args.event_name,
        args.head_ref,
        args.head_repo,
        args.repository,
    )
    if code != 0:
        print(f"::error::{message}")
        binder = [path for path in paths if is_binder_path(path)]
        signed = [path for path in paths if is_signed_package_path(path)]
        for path in signed + binder:
            print(path)
        return code
    print(message)
    return 0


if __name__ == "__main__":
    sys.exit(main())
