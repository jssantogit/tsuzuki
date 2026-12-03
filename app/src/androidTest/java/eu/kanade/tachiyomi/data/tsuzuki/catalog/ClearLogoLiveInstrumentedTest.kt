package eu.kanade.tachiyomi.data.tsuzuki.catalog

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.preference.PreferenceManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mihon.app.di.appGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogTitleIdentity
import java.io.File

@RunWith(AndroidJUnit4::class)
class ClearLogoLiveInstrumentedTest {

    @Test
    fun resolvesTheExactMangaIdentityAndVerifiesItsCommonsAsset() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val identity = CatalogTitleIdentity(
            format = CatalogItemFormat.MANGA,
            provider = "anilist",
            providerId = "30011",
            externalIds = mapOf("mal" to "11"),
        )

        println("CLEARLOGO_LIVE starting Wikidata and Commons resolution")
        val logo = withTimeout(60_000L) {
            context.appGraph.resolveClearLogo.execute(identity)
        }
        println("CLEARLOGO_LIVE resolved ${logo?.wikidataId} ${logo?.fileTitle}")

        assertNotNull("Naruto manga should resolve through its Wikidata identifiers", logo)
        requireNotNull(logo).let {
            assertEquals("Q26971382", it.wikidataId)
            assertEquals("Naruto logo.svg", it.fileTitle)
            println("CLEARLOGO_IDENTITY_VALIDATION passed=true wikidata=${it.wikidataId} file=${it.fileTitle}")
            assertEquals("Public domain", it.licenseName)
            println("CLEARLOGO_LICENSE_VALIDATION passed=true license=${it.licenseName}")
            val imageUri = Uri.parse(it.sourceImageUrl)
            assertEquals("https", imageUri.scheme)
            assertTrue(imageUri.host in setOf("upload.wikimedia.org", "thumb.wikimedia.org"))
            val asset = File(it.imagePath)
            assertTrue(asset.isFile)
            assertTrue(asset.canonicalPath.startsWith(context.noBackupFilesDir.canonicalPath + File.separator))
            val bitmap = BitmapFactory.decodeFile(it.imagePath)
            assertNotNull(bitmap)
            assertTrue(requireNotNull(bitmap).hasAlpha())
            bitmap?.recycle()
            assertTrue(it.sourcePage.startsWith("https://commons.wikimedia.org/wiki/"))
            assertTrue(it.attribution.orEmpty().isNotBlank())
            assertTrue(it.trademarkNotice)
            println(
                "CLEARLOGO_PROVENANCE_VALIDATION passed=true sourcePage=${it.sourcePage} attributionPresent=true trademarkNotice=true",
            )
        }

        val cached = withTimeout(10_000L) {
            context.appGraph.resolveClearLogo.execute(identity)
        }
        assertEquals("A persisted positive cache entry should survive a second lookup", logo, cached)
        assertTrue(File(requireNotNull(cached).imagePath).isFile)
        println("CLEARLOGO_INITIAL_CACHE_VALIDATION passed=true")

        val novelResult = context.appGraph.resolveClearLogo.execute(
            CatalogTitleIdentity(
                format = CatalogItemFormat.NOVEL,
                externalIds = mapOf("mal" to "11"),
            ),
        )
        assertEquals("Novel formats must remain ineligible", null, novelResult)
        println("CLEARLOGO_FORMAT_ELIGIBILITY passed=true format=NOVEL")

        val preference = context.appGraph.uiPreferences.customCatalogTitles
        preference.set(false)
        val persisted = PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .putBoolean(preference.key(), false)
            .commit()
        assertTrue("Preference write must be flushed before the process is stopped", persisted)
        println(
            "CLEARLOGO_PREFERENCE_WRITE package=${context.packageName} key=${preference.key()} " +
                "value=${preference.get()} durable=$persisted",
        )
        assertFalse(preference.get())
    }

    @Test
    fun verifiesPositiveCacheAndAppearancePreferenceAfterProcessRestart() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preference = context.appGraph.uiPreferences.customCatalogTitles
        println("CLEARLOGO_REOPEN_PHASE_STARTED package=${context.packageName}")
        try {
            val identity = CatalogTitleIdentity(
                format = CatalogItemFormat.MANGA,
                provider = "anilist",
                providerId = "30011",
                externalIds = mapOf("mal" to "11"),
            )
            val cached = withTimeout(10_000L) {
                context.appGraph.resolveClearLogo.execute(identity)
            }
            assertNotNull("The positive ClearLogo cache and asset should survive process restart", cached)
            assertEquals("Q26971382", requireNotNull(cached).wikidataId)
            assertEquals("Naruto logo.svg", cached.fileTitle)
            assertTrue(File(cached.imagePath).isFile)
            println("CLEARLOGO_REOPEN_CACHE_FIRST_LOOKUP passed=true wikidata=${cached.wikidataId}")

            val secondLookup = context.appGraph.resolveClearLogo.execute(identity)
            assertEquals(cached, secondLookup)
            println("CLEARLOGO_REOPEN_CACHE_SECOND_LOOKUP passed=true")
            println(
                "CLEARLOGO_PREFERENCE_AFTER_RESTART package=${context.packageName} key=${preference.key()} " +
                    "value=${preference.get()}",
            )
            assertFalse("Appearance preference should survive the app process restart", preference.get())
            println("CLEARLOGO_APP_REOPENED preference=false package=${context.packageName}")
        } finally {
            preference.set(true)
            val restored = PreferenceManager.getDefaultSharedPreferences(context)
                .edit()
                .putBoolean(preference.key(), true)
                .commit()
            println("CLEARLOGO_PREFERENCE_RESTORATION_COMMIT value=true durable=$restored")
            assertTrue("Appearance preference restoration must be durable", restored)
        }
        assertTrue("Appearance preference is restored for subsequent tests", preference.get())
        println("CLEARLOGO_PREFERENCE_RESTORED value=${preference.get()}")
    }
}
