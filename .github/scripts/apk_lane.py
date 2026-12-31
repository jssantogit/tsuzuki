#!/usr/bin/env python3
from __future__ import annotations

import argparse
import fnmatch

RELEASE = {
    "lane": "release",
    "task": "assembleRelease",
    "apk": "app/build/outputs/apk/release/app-arm64-v8a-release.apk",
    "mapping": "app/build/outputs/mapping/release",
    "flags": "-Penable-updater",
}
DEV_A = {
    "lane": "dev-a",
    "task": "assembleDeva",
    "apk": "app/build/outputs/apk/deva/app-arm64-v8a-deva.apk",
    "mapping": "app/build/outputs/mapping/deva",
    "flags": "",
}
DEV_B = {
    "lane": "dev-b",
    "task": "assembleDevb",
    "apk": "app/build/outputs/apk/devb/app-arm64-v8a-devb.apk",
    "mapping": "app/build/outputs/mapping/devb",
    "flags": "",
}
DEV_C = {
    "lane": "dev-c",
    "task": "assembleDevc",
    "apk": "app/build/outputs/apk/devc/app-arm64-v8a-devc.apk",
    "mapping": "app/build/outputs/mapping/devc",
    "flags": "",
}

GENERIC = {
    "lane": "generic",
    "task": "assembleGeneric",
    "apk": "app/build/outputs/apk/generic/app-arm64-v8a-generic.apk",
    "mapping": "app/build/outputs/mapping/generic",
    "flags": "",
}

RULES = (
    (("tsuzuki/generic-addon-compatibility", "tsuzuki/fast-reading-discovery"), GENERIC),
    (
        (
            "main",
            "fix/smoke18-startup-only-20261224",
            "fix/mangaall-code21-reader-20261230",
            "fix/mangafire-inventory-check-20261230",
            "fix/reader-refresh-reconciliation-20261230",
            "fix/catalog-merge-fire-reader-20261230",
            "fix/fire-persist-inventory-20261231",
            "fix/smoke40-bibliography-inventory-20261231",
            "design/default-skin-consolidation",
            "tsuzuki/bootstrap",
            "feat/issue-155-independent-chapter-inventory",
            "tsuzuki/default-skin-*",
            "tsuzuki/diagnostic-chapter-inventory",
            "tsuzuki/fix-mangafire-binding",
            "tsuzuki/fix-cover-rendering",
            "tsuzuki/home-collections-ui-refinement-20261204",
            "tsuzuki/catalog-rating-diagnostics-20261206",
            "tsuzuki/default-amoled-refinement-20261206",
            "tsuzuki/owned-visual-presets-20261206",
            "tsuzuki/ui-consolidation-main-20261208",
            "tsuzuki/mangaall-code11-host-consolidation-20261209",
            "tsuzuki/mangaall-expansion-diagnostics-20261210",
            "tsuzuki/runtime-v2-integration*",
            "tsuzuki/runtime-v2-torrent*",
            "tsuzuki/provider-platform-*",
        ),
        RELEASE,
    ),
    (("tsuzuki/mvp-v1-*", "tsuzuki/unified-library-dev-a*", "tsuzuki/runtime-v2-dev-a*"), DEV_A),
    (("tsuzuki/mvp-v2-*", "tsuzuki/unified-library-dev-b*", "tsuzuki/runtime-v2-dev-b*"), DEV_B),
    (("tsuzuki/mvp-v3-*", "tsuzuki/unified-library-dev-c*", "tsuzuki/runtime-v2-dev-c*"), DEV_C),
)


def resolve_lane(branch: str) -> dict[str, str]:
    for patterns, lane in RULES:
        if any(fnmatch.fnmatchcase(branch, pattern) for pattern in patterns):
            return dict(lane)
    raise ValueError(f"No APK lane is defined for branch '{branch}'.")


def emit_outputs(result: dict[str, str]) -> None:
    for key in ("lane", "task", "apk", "mapping", "flags"):
        print(f"{key}={result[key]}")


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("branch")
    args = parser.parse_args()

    try:
        result = resolve_lane(args.branch)
    except ValueError as error:
        parser.error(str(error))
    emit_outputs(result)


if __name__ == "__main__":
    main()
