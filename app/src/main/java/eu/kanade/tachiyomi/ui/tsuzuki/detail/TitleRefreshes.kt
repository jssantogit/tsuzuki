package eu.kanade.tachiyomi.ui.tsuzuki.detail

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import tachiyomi.domain.tsuzuki.chapter.evidence.RefreshChapterEvidence
import kotlin.coroutines.EmptyCoroutineContext

/** Only the observer belongs to a screen. The worker owns no screen or UI callbacks. */
internal object TitleRefreshes {
    private val jobs = TitleRefreshQueue(CoroutineScope(SupervisorJob() + Dispatchers.Default))

    fun start(
        refresh: RefreshChapterEvidence,
        title: String,
        force: Boolean,
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
    ) = jobs.start(title, force, dispatcher) { publish ->
        refresh.executeProgressively(title, force, publish)
    }
}

internal class TitleRefreshQueue(private val scope: CoroutineScope) {
    internal class Flight(
        val force: Boolean,
        val result: Deferred<Result<Unit>>,
        private val progress: MutableStateFlow<Long>,
    ) {
        suspend fun observe(onStage: suspend () -> Unit): Result<Unit> = coroutineScope {
            val observer = launch(start = CoroutineStart.UNDISPATCHED) {
                progress.collect { if (it > 0) onStage() }
            }
            try {
                result.await()
            } finally {
                observer.cancel()
            }
        }
    }

    private val running = mutableMapOf<String, Flight>()

    fun start(
        title: String,
        force: Boolean,
        dispatcher: CoroutineDispatcher? = null,
        work: suspend (suspend () -> Unit) -> Result<Unit>,
    ): Flight = synchronized(running) {
        val previous = running[title]?.takeUnless { it.result.isCompleted }
        if (previous != null && (!force || previous.force)) return@synchronized previous
        val progress = MutableStateFlow(0L)
        val result = scope.async(dispatcher ?: EmptyCoroutineContext, start = CoroutineStart.LAZY) {
            // A forced repair must outlive a normal refresh that may only replay cached rows.
            previous?.result?.join()
            work { progress.value++ }
        }
        val flight = Flight(force, result, progress)
        running[title] = flight
        result.invokeOnCompletion {
            synchronized(running) {
                if (running[title] === flight) running.remove(title)
            }
        }
        result.start()
        flight
    }
}
