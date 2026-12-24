#!/usr/bin/env python3
"""Fail a minified release if R8 removed a WebView @JavascriptInterface method."""

from __future__ import annotations

import argparse
import re
import sys
import zipfile
from pathlib import Path

INTERFACE_METHOD = re.compile(
    r"@JavascriptInterface\s+(?:@[A-Za-z0-9_.]+(?:\([^)]*\))?\s+)*"
    r"(?:(?:public|internal|private|protected|override|suspend)\s+)*"
    r"fun\s+([A-Za-z_][A-Za-z0-9_]*)\s*\(",
    re.MULTILINE,
)
REQUIRED_CLASSES = (
    "eu.kanade.tachiyomi.provider.runtime.MangaFireV2KeyBridge",
    "eu.kanade.tachiyomi.network.interceptor.CloudflareChallengeBridge",
)
REQUIRED_METHODS = {
    "eu.kanade.tachiyomi.provider.runtime.MangaFireV2KeyBridge": "postMessage",
    "eu.kanade.tachiyomi.network.interceptor.CloudflareChallengeBridge": "interactiveDetected",
}


def javascript_interface_methods(roots: list[Path]) -> set[str]:
    methods: set[str] = set()
    for root in roots:
        if not root.exists():
            continue
        for path in root.rglob("*"):
            if path.suffix not in {".kt", ".java"}:
                continue
            methods.update(INTERFACE_METHOD.findall(path.read_text(encoding="utf-8")))
    return methods


def removed_members(usage_text: str) -> list[tuple[str, str]]:
    removed: list[tuple[str, str]] = []
    current = ""
    for raw in usage_text.splitlines():
        if not raw.strip():
            continue
        if not raw.startswith((" ", "\t")):
            current = raw.rstrip(":").strip()
            continue
        member = raw.strip()
        match = re.search(r"\b([A-Za-z_][A-Za-z0-9_]*)\s*\(", member)
        if current and match:
            removed.append((current, match.group(1)))
    return removed


def mapping_keeps_method(mapping_text: str, class_name: str, method: str) -> bool:
    in_class = False
    class_header = f"{class_name} ->"
    method_pattern = re.compile(rf"\b{re.escape(method)}\s*\(")
    for raw in mapping_text.splitlines():
        stripped = raw.strip()
        if not stripped or stripped.startswith("#"):
            # R8 writes a sourceFile comment between the class header and members.
            continue
        if not raw.startswith((" ", "\t")):
            in_class = raw.startswith(class_header)
            continue
        if in_class and method_pattern.search(raw):
            return True
    return False


def dex_bytes(apk: Path) -> bytes:
    chunks: list[bytes] = []
    with zipfile.ZipFile(apk) as archive:
        for name in archive.namelist():
            if name.endswith(".dex"):
                chunks.append(archive.read(name))
    if not chunks:
        raise ValueError(f"APK contains no dex files: {apk}")
    return b"".join(chunks)


def verify(
    usage: Path,
    mapping: Path,
    apk: Path,
    source_roots: list[Path],
) -> list[str]:
    errors: list[str] = []
    methods = javascript_interface_methods(source_roots)
    if not methods:
        errors.append("No @JavascriptInterface methods were found in the supplied sources")
    if not usage.is_file():
        errors.append(f"Missing R8 usage.txt: {usage}")
        return errors
    if not mapping.is_file():
        errors.append(f"Missing R8 mapping.txt: {mapping}")
        return errors
    if not apk.is_file():
        errors.append(f"Missing release APK: {apk}")
        return errors

    usage_text = usage.read_text(encoding="utf-8", errors="replace")
    mapping_text = mapping.read_text(encoding="utf-8", errors="replace")
    for class_name, method in removed_members(usage_text):
        if method in methods and class_name.startswith(("eu.kanade.", "tachiyomi.", "mihon.")):
            errors.append(
                f"R8 usage.txt removed @JavascriptInterface method {class_name}.{method}",
            )

    dex = dex_bytes(apk)
    for class_name, method in REQUIRED_METHODS.items():
        descriptor = "L" + class_name.replace(".", "/") + ";"
        if descriptor.encode("ascii") not in dex and class_name.encode("ascii") not in dex:
            errors.append(f"Release dex is missing bridge class {class_name}")
        if method.encode("ascii") not in dex:
            errors.append(f"Release dex is missing bridge method {method}")
        if not mapping_keeps_method(mapping_text, class_name, method):
            errors.append(f"R8 mapping.txt does not keep {class_name}.{method}")
        if class_name not in mapping_text:
            errors.append(f"R8 mapping.txt is missing {class_name}")
    for class_name in REQUIRED_CLASSES:
        if class_name not in mapping_text:
            errors.append(f"R8 mapping.txt is missing required class {class_name}")
    return errors


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--usage", required=True, type=Path)
    parser.add_argument("--mapping", required=True, type=Path)
    parser.add_argument("--apk", required=True, type=Path)
    parser.add_argument(
        "--sources",
        nargs="+",
        type=Path,
        default=[Path("app/src/main"), Path("core/common/src/main")],
    )
    args = parser.parse_args()
    errors = verify(args.usage, args.mapping, args.apk, args.sources)
    if errors:
        for error in errors:
            print(f"::error::{error}")
        return 1
    print("JAVASCRIPT_INTERFACE_KEEP|status=PASSED")
    return 0


if __name__ == "__main__":
    sys.exit(main())
