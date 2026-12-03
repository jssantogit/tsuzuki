package eu.kanade.tachiyomi.data.tsuzuki.instrumentation

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.App
import eu.kanade.tachiyomi.data.track.kitsu.KitsuPublicCreatorFailure
import eu.kanade.tachiyomi.network.HttpException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Kitsu1762ExactCreatorDiagnosticInstrumentedTest {
    @Test
    fun exactPublicCreatorCredits(): Unit = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        assertEquals("app.tsuzuki.dev", context.packageName)
        assertEquals("I_ACCEPT_KITSU_1762_ONCE", InstrumentationRegistry.getArguments().getString("kitsu1762OptIn"))
        val app = context.applicationContext as App
        // One application-level call to the existing public GraphQL endpoint.
        // No title search, account, alternate endpoint, pagination, retry or other provider.
        val result = try {
            val credits = app.graph.trackerManager.kitsu.publicCreatorApi.getPublicCreatorCredits("1762")
            when {
                credits == null -> "NOT_FOUND"
                credits.id != "1762" || credits.staff.pageInfo.hasNextPage -> "INCOMPLETE"
                credits.staff.nodes.isEmpty() -> "EMPTY_CREDITS"
                else -> "CREDITS_RETURNED"
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: KitsuPublicCreatorFailure) {
            "GRAPHQL_" + error.kind.name
        } catch (error: HttpException) {
            "HTTP_" + error.code
        } catch (_: Exception) {
            "OTHER_FAILURE"
        }
        instrument.sendStatus(
            1,
            Bundle().apply { putString("stream", "KITSU_1762_EXACT|status=$result|promotion=false") },
        )
        assertTrue("Kitsu exact creator diagnostic: $result", result == "CREDITS_RETURNED")
    }
}
