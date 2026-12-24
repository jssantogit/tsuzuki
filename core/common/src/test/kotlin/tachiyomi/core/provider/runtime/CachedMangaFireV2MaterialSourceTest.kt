package tachiyomi.core.provider.runtime

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

class CachedMangaFireV2MaterialSourceTest {
    private val first = MangaFireV2SessionMaterial("one", ByteArray(32) { 1 }, ByteArray(32) { 2 })
    private val second = MangaFireV2SessionMaterial("two", ByteArray(32) { 3 }, ByteArray(32) { 4 })

    @Test
    fun `current caches a successful snapshot until the validity window expires`(): Unit = runBlocking {
        var loads = 0
        var now = 1_000L
        val source = CachedMangaFireV2MaterialSource(
            loader = {
                loads++
                first
            },
            clockMs = { now },
            validityWindowMs = 500L,
        )
        source.current().shouldNotBeNull()
        source.current().shouldNotBeNull()
        loads shouldBe 1
        now = 1_500L
        source.current().shouldNotBeNull()
        loads shouldBe 2
    }

    @Test
    fun `retired key recovery reloads material and reuses a concurrent refresh`(): Unit = runBlocking {
        var loads = 0
        val source = CachedMangaFireV2MaterialSource(
            loader = {
                loads++
                if (loads == 1) first else second
            },
            validityWindowMs = 60_000L,
        )
        source.current()
        loads shouldBe 1
        val refreshed = source.refreshAfterRetirement()
        refreshed.shouldNotBeNull()
        loads shouldBe 2
        source.current()
        loads shouldBe 2
    }

    @Test
    fun `unavailable material is not cached and a cancelled waiter does not abort the shared load`(): Unit = runBlocking {
        var loads = 0
        val missing = CachedMangaFireV2MaterialSource(
            loader = {
                loads++
                null
            },
        )
        missing.current().shouldBeNull()
        missing.current().shouldBeNull()
        loads shouldBe 2

        var sharedLoads = 0
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val shared = CachedMangaFireV2MaterialSource(
            loader = {
                sharedLoads++
                started.complete(Unit)
                release.await()
                first
            },
        )
        val inFlight = async { shared.current() }
        started.await()
        inFlight.cancelAndJoin()
        release.complete(Unit)
        shared.current().shouldNotBeNull()
        sharedLoads shouldBe 1
    }

    @Test
    fun `concurrent current calls share one fetch`(): Unit = runBlocking {
        var loads = 0
        val source = CachedMangaFireV2MaterialSource(
            loader = {
                loads++
                delay(50)
                first
            },
        )
        val firstCall = async { source.current() }
        val secondCall = async { source.current() }
        firstCall.await().shouldNotBeNull()
        secondCall.await().shouldNotBeNull()
        loads shouldBe 1
    }
}
