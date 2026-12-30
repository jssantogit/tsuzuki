package eu.kanade.tachiyomi.ui.tsuzuki.detail

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

class TitleRefreshQueueTest {
    @Test
    fun `navigation drops only the observer and a forced repair waits for the first flight`(): Unit = runBlocking {
        val queue = TitleRefreshQueue(this)
        val release = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val calls = mutableListOf<String>()
        val first = queue.start("a", false) { publish ->
            calls += "start"
            publish()
            started.complete(Unit)
            release.await()
            calls += "finish"
            Result.success(Unit)
        }
        val screen = launch(start = CoroutineStart.UNDISPATCHED) { first.observe {} }
        started.await()
        screen.cancelAndJoin()
        first.result.isActive shouldBe true
        queue.start("a", false) { error("duplicate") } shouldBe first
        val forced = queue.start("a", true) {
            calls += "repair"
            Result.success(Unit)
        }
        queue.start("a", true) { error("duplicate repair") } shouldBe forced
        queue.start("b", false) { Result.success(Unit) }.result.await().isSuccess shouldBe true
        calls shouldBe listOf("start")
        release.complete(Unit)
        forced.result.await().isSuccess shouldBe true
        calls shouldBe listOf("start", "finish", "repair")
        queue.start("a", false) { Result.success(Unit) }.result.await().isSuccess shouldBe true
    }
}
