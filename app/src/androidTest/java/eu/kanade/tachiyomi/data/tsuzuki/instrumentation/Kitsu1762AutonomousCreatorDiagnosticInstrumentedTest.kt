package eu.kanade.tachiyomi.data.tsuzuki.instrumentation

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.App
import eu.kanade.tachiyomi.data.track.kitsu.KitsuPublicCreatorFailure
import eu.kanade.tachiyomi.data.track.kitsu.KitsuPublicCreatorFailureKind
import eu.kanade.tachiyomi.data.track.kitsu.KitsuPublicMangaCredits
import eu.kanade.tachiyomi.data.track.kitsu.requireExactKitsuPublicCreatorWork
import eu.kanade.tachiyomi.data.track.kitsu.shouldRetryKitsuPublicCreatorFailure
import eu.kanade.tachiyomi.data.track.kitsu.shouldRetryKitsuPublicCreatorHttpStatus
import eu.kanade.tachiyomi.network.HttpException
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Kitsu1762AutonomousCreatorDiagnosticInstrumentedTest {
    @Test
    fun exactPublicCreatorCreditsWithBoundedAutonomousRetry(): Unit = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        assertEquals("app.tsuzuki.dev", context.packageName)
        val app = context.applicationContext as App

        var attempts = 0
        var status = "NOT_RUN"
        var credits: KitsuPublicMangaCredits? = null
        while (attempts < 3) {
            attempts++
            var retryable = false
            try {
                val response = app.graph.trackerManager.kitsu.publicCreatorApi.getPublicCreatorCredits("1762")
                credits = response
                status = when {
                    response == null -> "NOT_FOUND"
                    else -> {
                        requireExactKitsuPublicCreatorWork("1762", "Log Horizon", response)
                        val roles = response.staff.nodes.map { it.role.lowercase() }
                        val hasStory = roles.any { "story" in it }
                        val hasArt = roles.any { "art" in it }
                        when {
                            response.staff.nodes.isEmpty() -> "EMPTY_CREDITS"
                            !hasStory || !hasArt -> "CREDITS_PARTIAL"
                            else -> "CREDITS_RETURNED"
                        }
                    }
                }
                break
            } catch (error: CancellationException) {
                throw error
            } catch (error: KitsuPublicCreatorFailure) {
                status = "GRAPHQL_${error.kind.name}"
                retryable = shouldRetryKitsuPublicCreatorFailure(error.kind)
            } catch (error: HttpException) {
                status = "HTTP_${error.code}"
                retryable = shouldRetryKitsuPublicCreatorHttpStatus(error.code)
            } catch (_: IOException) {
                status = "IO_FAILURE"
                retryable = true
            } catch (_: Exception) {
                status = "OTHER_FAILURE"
            }
            if (!retryable || attempts >= 3) break
            delay(if (attempts == 1) 2_000L else 8_000L)
        }

        val title = credits?.titles?.preferred?.let(::safe) ?: "NONE"
        val subtype = credits?.subtype?.let(::safe) ?: "NONE"
        val creators = credits?.staff?.nodes
            ?.joinToString(";") { "${it.role}:${it.person.name}" }
            ?.let(::safe) ?: "NONE"
        val receipt = listOf(
            "KITSU_1762_AUTONOMOUS",
            "status=$status",
            "attempts=$attempts",
            "title=$title",
            "subtype=$subtype",
            "creators=$creators",
            "promotion=false",
        ).joinToString("|")
        instrument.sendStatus(1, Bundle().apply { putString("stream", receipt) })
        assertEquals("Kitsu 1762 must return exact Log Horizon manga credits", "CREDITS_RETURNED", status)
    }

    private fun safe(value: String): String = value
        .replace('|', '/')
        .replace('\n', ' ')
        .replace('\r', ' ')
        .take(1200)
}
