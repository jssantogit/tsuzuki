#!/usr/bin/env python3
from __future__ import annotations

import importlib.util
import tempfile
import unittest
import zipfile
from pathlib import Path

MODULE_PATH = Path(__file__).with_name("verify_javascript_interface_keep.py")
SPEC = importlib.util.spec_from_file_location("verify_javascript_interface_keep", MODULE_PATH)
MODULE = importlib.util.module_from_spec(SPEC)
assert SPEC.loader is not None
SPEC.loader.exec_module(MODULE)


def write_apk(path: Path, payload: bytes) -> None:
    with zipfile.ZipFile(path, "w") as archive:
        archive.writestr("classes.dex", payload)


class JavascriptInterfaceKeepTest(unittest.TestCase):
    def test_discovers_annotated_bridge_methods(self):
        with tempfile.TemporaryDirectory() as raw:
            root = Path(raw)
            source = root / "Bridge.kt"
            source.write_text(
                """
                class Bridge {
                    @JavascriptInterface
                    fun postMessage(payload: String?) {}
                    @Keep
                    @JavascriptInterface
                    fun interactiveDetected() {}
                }
                """.strip()
                + "\n",
                encoding="utf-8",
            )
            self.assertEqual(
                MODULE.javascript_interface_methods([root]),
                {"postMessage", "interactiveDetected"},
            )

    def test_usage_removal_of_javascript_interface_method_fails(self):
        with tempfile.TemporaryDirectory() as raw:
            root = Path(raw)
            sources = root / "src"
            sources.mkdir()
            (sources / "Bridge.kt").write_text(
                "@JavascriptInterface\nfun postMessage(payload: String?) {}\n",
                encoding="utf-8",
            )
            usage = root / "usage.txt"
            usage.write_text(
                "eu.kanade.tachiyomi.provider.runtime.AndroidMangaFireV2MaterialSource$1:\n"
                "    public final void postMessage(java.lang.String)\n",
                encoding="utf-8",
            )
            mapping = root / "mapping.txt"
            mapping.write_text(
                "eu.kanade.tachiyomi.provider.runtime.MangaFireV2KeyBridge -> "
                "eu.kanade.tachiyomi.provider.runtime.MangaFireV2KeyBridge:\n"
                '# {"id":"sourceFile","fileName":"AndroidMangaFireV2MaterialSource.kt"}\n'
                "    void postMessage(java.lang.String) -> postMessage\n"
                "eu.kanade.tachiyomi.network.interceptor.CloudflareChallengeBridge -> "
                "eu.kanade.tachiyomi.network.interceptor.CloudflareChallengeBridge:\n"
                '# {"id":"sourceFile","fileName":"CloudflareInterceptor.kt"}\n'
                "    void interactiveDetected() -> interactiveDetected\n",
                encoding="utf-8",
            )
            apk = root / "app.apk"
            write_apk(
                apk,
                b"Leu/kanade/tachiyomi/provider/runtime/MangaFireV2KeyBridge;"
                b"postMessage"
                b"Leu/kanade/tachiyomi/network/interceptor/CloudflareChallengeBridge;"
                b"interactiveDetected",
            )
            errors = MODULE.verify(usage, mapping, apk, [sources])
            self.assertTrue(any("postMessage" in error for error in errors))

    def test_kept_bridge_methods_pass(self):
        with tempfile.TemporaryDirectory() as raw:
            root = Path(raw)
            sources = root / "src"
            sources.mkdir()
            (sources / "Bridge.kt").write_text(
                "@JavascriptInterface\nfun postMessage(payload: String?) {}\n"
                "@JavascriptInterface\nfun interactiveDetected() {}\n",
                encoding="utf-8",
            )
            usage = root / "usage.txt"
            usage.write_text("unused.Class:\n    void unused()\n", encoding="utf-8")
            mapping = root / "mapping.txt"
            mapping.write_text(
                "eu.kanade.tachiyomi.provider.runtime.MangaFireV2KeyBridge -> "
                "eu.kanade.tachiyomi.provider.runtime.MangaFireV2KeyBridge:\n"
                '# {"id":"sourceFile","fileName":"AndroidMangaFireV2MaterialSource.kt"}\n'
                "    void postMessage(java.lang.String) -> postMessage\n"
                "eu.kanade.tachiyomi.network.interceptor.CloudflareChallengeBridge -> "
                "eu.kanade.tachiyomi.network.interceptor.CloudflareChallengeBridge:\n"
                '# {"id":"sourceFile","fileName":"CloudflareInterceptor.kt"}\n'
                "    void interactiveDetected() -> interactiveDetected\n",
                encoding="utf-8",
            )
            apk = root / "app.apk"
            write_apk(
                apk,
                b"Leu/kanade/tachiyomi/provider/runtime/MangaFireV2KeyBridge;"
                b"postMessage"
                b"Leu/kanade/tachiyomi/network/interceptor/CloudflareChallengeBridge;"
                b"interactiveDetected",
            )
            self.assertEqual(MODULE.verify(usage, mapping, apk, [sources]), [])
            self.assertTrue(
                MODULE.mapping_keeps_method(
                    mapping.read_text(encoding="utf-8"),
                    "eu.kanade.tachiyomi.provider.runtime.MangaFireV2KeyBridge",
                    "postMessage",
                ),
            )

    def test_missing_dex_method_fails(self):
        with tempfile.TemporaryDirectory() as raw:
            root = Path(raw)
            sources = root / "src"
            sources.mkdir()
            (sources / "Bridge.kt").write_text(
                "@JavascriptInterface\nfun postMessage(payload: String?) {}\n",
                encoding="utf-8",
            )
            usage = root / "usage.txt"
            usage.write_text("", encoding="utf-8")
            mapping = root / "mapping.txt"
            mapping.write_text(
                "eu.kanade.tachiyomi.provider.runtime.MangaFireV2KeyBridge -> "
                "eu.kanade.tachiyomi.provider.runtime.MangaFireV2KeyBridge:\n"
                '# {"id":"sourceFile","fileName":"AndroidMangaFireV2MaterialSource.kt"}\n'
                "    void postMessage(java.lang.String) -> postMessage\n"
                "eu.kanade.tachiyomi.network.interceptor.CloudflareChallengeBridge -> "
                "eu.kanade.tachiyomi.network.interceptor.CloudflareChallengeBridge:\n"
                '# {"id":"sourceFile","fileName":"CloudflareInterceptor.kt"}\n'
                "    void interactiveDetected() -> interactiveDetected\n",
                encoding="utf-8",
            )
            apk = root / "app.apk"
            write_apk(apk, b"Leu/kanade/tachiyomi/provider/runtime/MangaFireV2KeyBridge;")
            errors = MODULE.verify(usage, mapping, apk, [sources])
            self.assertTrue(any("postMessage" in error for error in errors))


if __name__ == "__main__":
    unittest.main()
