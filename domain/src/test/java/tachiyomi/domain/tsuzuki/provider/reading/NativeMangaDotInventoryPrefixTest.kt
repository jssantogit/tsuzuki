package tachiyomi.domain.tsuzuki.provider.reading

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.provider.ProviderId

class NativeMangaDotInventoryPrefixTest {
    private val ref = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", "mangadot:317")
    private val generation = "0123456789abcdef"
    private val cursor = ProviderCursor("m1:317:en:$generation:1")
    private val key = "mangadot:uploads:1"
    private val prefix = NativeMangaDotInventoryPrefix(generation, 42L, listOf(key))

    @Test
    fun `witness roundtrip binds exact source facet generation and position`() {
        NativeMangaDotInventoryPrefix.decode(prefix.encode()) shouldBe prefix
        prefix.matches(ref, cursor) shouldBe true
        prefix.matches(ref.copy(facetId = "pt-br"), cursor) shouldBe false
        prefix.matches(ref.copy(externalWorkId = "mangadot:318"), cursor) shouldBe false
        prefix.matches(ref, ProviderCursor("m1:317:en:$generation:2")) shouldBe false
        prefix.matches(ref, ProviderCursor("m1:317:en:ffffffffffffffff:1")) shouldBe false
        NativeMangaDotInventoryPrefix.decode("corrupt") shouldBe null
        NativeMangaDotInventoryPrefix.decode(prefix.encode() + "\n" + key) shouldBe null
    }

    @Test
    fun `only a continuous native generation can prove a complete prefix`() {
        fun extend(
            start: ProviderCursor?,
            previous: NativeMangaDotInventoryPrefix?,
            next: ProviderCursor?,
            keys: List<String>,
            observedAt: Long = 42L,
        ) = NativeMangaDotInventoryPrefix.extend(ref, start, previous, next, keys, observedAt)

        extend(null, null, cursor, listOf(key)) shouldBe prefix
        val second = "mangadot:chapters:2"
        val next = ProviderCursor("m1:317:en:$generation:2")
        extend(cursor, prefix, next, listOf(second))?.chapterKeys shouldBe listOf(key, second)
        extend(cursor, prefix, null, listOf(second))?.chapterKeys shouldBe listOf(key, second)
        extend(cursor, null, null, listOf(second)) shouldBe null
        extend(cursor, prefix, next, listOf(key)) shouldBe null
        extend(cursor, prefix, next, listOf("mangafire:2")) shouldBe null
        extend(cursor, prefix, next, listOf(second), observedAt = 43L) shouldBe null
        extend(cursor, prefix, ProviderCursor("m1:317:en:$generation:3"), listOf(second)) shouldBe null
        extend(cursor, prefix, ProviderCursor("m1:317:en:ffffffffffffffff:2"), listOf(second)) shouldBe null
    }
}
