package tachiyomi.core.provider.runtime

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Test

class ProviderInvocationAdmissionTest {
    @Test
    fun `four language facets queue while unrelated providers retain capacity`() = runBlocking<Unit> {
        val admission = ProviderInvocationAdmission(3, 2)
        val started = mutableListOf<Int>()
        val release = CompletableDeferred<Unit>()
        val calls = (1..4).map { index ->
            launch {
                admission.withSlot("app.tsuzuki.mangaall") {
                    started += index
                    release.await()
                }
            }
        }
        yield()
        started shouldBe listOf(1, 2)
        val other = async { admission.withSlot("app.tsuzuki.other") { 42 } }
        other.await() shouldBe 42
        calls[2].cancelAndJoin()
        release.complete(Unit)
        calls.forEach { it.join() }
        started shouldBe listOf(1, 2, 4)
        admission.withSlot("app.tsuzuki.mangaall") { 7 } shouldBe 7
    }

    @Test
    fun `cancelling active invocation returns both permits`() = runBlocking<Unit> {
        val admission = ProviderInvocationAdmission(1, 1)
        val started = CompletableDeferred<Unit>()
        val active = launch {
            admission.withSlot("app.tsuzuki.mangaall") {
                started.complete(Unit)
                CompletableDeferred<Unit>().await()
            }
        }
        started.await()
        active.cancelAndJoin()
        admission.withSlot("app.tsuzuki.other") { true } shouldBe true
        admission.withSlot("app.tsuzuki.mangaall") { true } shouldBe true
    }
}
