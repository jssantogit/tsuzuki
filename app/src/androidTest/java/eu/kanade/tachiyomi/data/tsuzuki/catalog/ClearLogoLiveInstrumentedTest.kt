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
import org.junit.Assert.assertNull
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

        val bleachIdentity = CatalogTitleIdentity(
            format = CatalogItemFormat.MANGA,
            provider = "mal",
            providerId = "12",
        )
        val bleachLogo = withTimeout(60_000L) {
            context.appGraph.resolveClearLogo.execute(bleachIdentity)
        }
        println("CLEARLOGO_LIVE resolved " + bleachLogo?.wikidataId + " " + bleachLogo?.fileTitle)
        assertNotNull("Bleach manga should resolve through its exact MAL identity and Commons fallback", bleachLogo)
        requireNotNull(bleachLogo).let {
            assertEquals("Q12685666", it.wikidataId)
            assertEquals("Bleach (manga) Logo.png", it.fileTitle)
            val bitmap = BitmapFactory.decodeFile(it.imagePath)
            assertNotNull(bitmap)
            requireNotNull(bitmap).let { decoded ->
                val aspectRatio = decoded.width.toFloat() / decoded.height.toFloat()
                assertTrue(
                    "Bleach logo should be cropped to its visible artwork, ratio=" + aspectRatio,
                    aspectRatio > 3f,
                )
                assertTrue(decoded.hasAlpha())
                decoded.recycle()
                println("CLEARLOGO_CROP_VALIDATION passed=true title=Bleach ratio=" + aspectRatio)
            }
            assertTrue(it.sourcePage.contains("Bleach"))
        }

        val chainsawLogo = withTimeout(60_000L) {
            context.appGraph.resolveClearLogo.execute(
                CatalogTitleIdentity(
                    format = CatalogItemFormat.MANGA,
                    provider = "mal",
                    providerId = "116778",
                ),
            )
        }
        println("CLEARLOGO_LIVE resolved " + chainsawLogo?.wikidataId + " " + chainsawLogo?.fileTitle)
        assertNotNull("Chainsaw Man has a clean international Latin wordmark", chainsawLogo)
        assertEquals("Chainsaw Man logo.png", chainsawLogo?.fileTitle)
        println("CLEARLOGO_VARIANT_VALIDATION passed=true title=Chainsaw Man file=Chainsaw Man logo.png")

        val deathNoteLogo = withTimeout(60_000L) {
            context.appGraph.resolveClearLogo.execute(
                CatalogTitleIdentity(
                    format = CatalogItemFormat.MANGA,
                    provider = "mal",
                    providerId = "1535",
                ),
            )
        }
        println("CLEARLOGO_LIVE resolved " + deathNoteLogo?.wikidataId + " " + deathNoteLogo?.fileTitle)
        assertNotNull("Death Note has a clean international wordmark", deathNoteLogo)
        assertEquals("Death Note logo v2.svg", deathNoteLogo?.fileTitle)
        assertEquals("Public domain", deathNoteLogo?.licenseName)
        println("CLEARLOGO_VARIANT_VALIDATION passed=true title=Death Note file=" + deathNoteLogo?.fileTitle)

        val jujutsuLogo = withTimeout(60_000L) {
            context.appGraph.resolveClearLogo.execute(
                CatalogTitleIdentity(
                    format = CatalogItemFormat.MANGA,
                    provider = "mal",
                    providerId = "113138",
                ),
            )
        }
        println("CLEARLOGO_LIVE resolved " + jujutsuLogo?.wikidataId + " " + jujutsuLogo?.fileTitle)
        assertNotNull("Jujutsu Kaisen has a clean international wordmark", jujutsuLogo)
        assertFalse("The Japanese wordmark must not be selected", jujutsuLogo?.fileTitle?.contains("(Japanese)") == true)
        assertFalse(
            "The selected title must not contain Japanese scripts",
            jujutsuLogo?.fileTitle.orEmpty().any { character ->
                Character.UnicodeScript.of(character.code) in setOf(
                    Character.UnicodeScript.HAN,
                    Character.UnicodeScript.HIRAGANA,
                    Character.UnicodeScript.KATAKANA,
                )
            },
        )
        println("CLEARLOGO_VARIANT_VALIDATION passed=true title=Jujutsu Kaisen file=" + jujutsuLogo?.fileTitle)

        val onePieceLogo = withTimeout(60_000L) {
            context.appGraph.resolveClearLogo.execute(
                CatalogTitleIdentity(
                    format = CatalogItemFormat.MANGA,
                    provider = "mal",
                    providerId = "13",
                ),
            )
        }
        println("CLEARLOGO_LIVE resolved " + onePieceLogo?.wikidataId + " " + onePieceLogo?.fileTitle)
        assertNotNull("One Piece manga should resolve a readable Commons logo", onePieceLogo)
        requireNotNull(onePieceLogo).let {
            assertTrue(it.fileTitle.contains("One Piece", ignoreCase = true))
            assertFalse(
                "One Piece must not select a Japanese-script logo",
                it.fileTitle.any { character ->
                    Character.UnicodeScript.of(character.code) in setOf(
                        Character.UnicodeScript.HAN,
                        Character.UnicodeScript.HIRAGANA,
                        Character.UnicodeScript.KATAKANA,
                    )
                },
            )
            assertEquals("Public domain", it.licenseName)
            assertTrue(it.sourcePage.startsWith("https://commons.wikimedia.org/wiki/"))
            val bitmap = BitmapFactory.decodeFile(it.imagePath)
            assertNotNull(bitmap)
            requireNotNull(bitmap).let { decoded ->
                assertTrue(decoded.hasAlpha())
                decoded.recycle()
            }
            println("CLEARLOGO_VARIANT_VALIDATION passed=true title=One Piece file=" + it.fileTitle)
        }

        val hunterLogo = withTimeout(60_000L) {
            context.appGraph.resolveClearLogo.execute(
                CatalogTitleIdentity(
                    format = CatalogItemFormat.MANGA,
                    provider = "mal",
                    providerId = "26",
                ),
            )
        }
        println("CLEARLOGO_LIVE resolved " + hunterLogo?.wikidataId + " " + hunterLogo?.fileTitle)
        assertNull(
            "Hunter x Hunter must fall back to text while Commons only offers logos containing Japanese script or an anime-specific variant",
            hunterLogo,
        )
        println("CLEARLOGO_VARIANT_VALIDATION passed=true title=Hunter x Hunter result=no-readable-variant")

        val attackOnTitanLogo = withTimeout(60_000L) {
            context.appGraph.resolveClearLogo.execute(
                CatalogTitleIdentity(
                    format = CatalogItemFormat.MANGA,
                    provider = "mal",
                    providerId = "23390",
                ),
            )
        }
        println("CLEARLOGO_LIVE resolved " + attackOnTitanLogo?.wikidataId + " " + attackOnTitanLogo?.fileTitle)
        assertNotNull("Attack on Titan manga should resolve its international readable logo", attackOnTitanLogo)
        requireNotNull(attackOnTitanLogo).let {
            assertTrue(it.fileTitle.contains("Attack on Titan", ignoreCase = true))
            assertTrue(
                "Attack on Titan should prefer the international anglophone logo",
                it.fileTitle.contains("international anglophone", ignoreCase = true),
            )
            assertFalse(
                "Attack on Titan must not select a Japanese-script logo",
                it.fileTitle.any { character ->
                    Character.UnicodeScript.of(character.code) in setOf(
                        Character.UnicodeScript.HAN,
                        Character.UnicodeScript.HIRAGANA,
                        Character.UnicodeScript.KATAKANA,
                    )
                },
            )
            assertEquals("Public domain", it.licenseName)
            assertTrue(it.sourcePage.startsWith("https://commons.wikimedia.org/wiki/"))
            val bitmap = BitmapFactory.decodeFile(it.imagePath)
            assertNotNull(bitmap)
            requireNotNull(bitmap).let { decoded ->
                assertTrue(decoded.hasAlpha())
                decoded.recycle()
            }
            println("CLEARLOGO_VARIANT_VALIDATION passed=true title=Attack on Titan file=" + it.fileTitle)
        }

        val mashleLogo = withTimeout(60_000L) {
            context.appGraph.resolveClearLogo.execute(
                CatalogTitleIdentity(
                    format = CatalogItemFormat.MANGA,
                    provider = "mal",
                    providerId = "124085",
                ),
            )
        }
        println("CLEARLOGO_LIVE resolved " + mashleLogo?.wikidataId + " " + mashleLogo?.fileTitle)
        assertNotNull("Mashle manga should resolve through its exact MAL identity", mashleLogo)
        requireNotNull(mashleLogo).let {
            assertEquals("Q96106641", it.wikidataId)
            assertEquals("Mashle manga logo.svg", it.fileTitle)
            assertEquals("Public domain", it.licenseName)
            assertTrue(it.trademarkNotice)
            assertTrue(it.sourcePage.startsWith("https://commons.wikimedia.org/wiki/"))
            assertTrue(it.attribution.orEmpty().isNotBlank())
            val bitmap = BitmapFactory.decodeFile(it.imagePath)
            assertNotNull(bitmap)
            requireNotNull(bitmap).let { decoded ->
                assertTrue(decoded.hasAlpha())
                decoded.recycle()
            }
        }

        val spyFamilyLogo = withTimeout(60_000L) {
            context.appGraph.resolveClearLogo.execute(
                CatalogTitleIdentity(
                    format = CatalogItemFormat.MANGA,
                    provider = "mal",
                    providerId = "119161",
                ),
            )
        }
        println("CLEARLOGO_LIVE resolved " + spyFamilyLogo?.wikidataId + " " + spyFamilyLogo?.fileTitle)
        if (spyFamilyLogo == null) {
            // The only exact manga logo currently indexed by Commons contains katakana furigana.
            // Keep the title text visible instead of accepting the Japanese-script artwork.
            println("CLEARLOGO_VARIANT_VALIDATION passed=true title=Spy x Family result=no-readable-variant")
        } else {
            requireNotNull(spyFamilyLogo).let {
                assertEquals("Q65231576", it.wikidataId)
                assertTrue(
                    "Spy x Family must not select a Japanese-script logo",
                    it.fileTitle.none { character ->
                        Character.UnicodeScript.of(character.code) in setOf(
                            Character.UnicodeScript.HAN,
                            Character.UnicodeScript.HIRAGANA,
                            Character.UnicodeScript.KATAKANA,
                        )
                    },
                )
                assertEquals("Public domain", it.licenseName)
                assertTrue(it.trademarkNotice)
                assertTrue(it.sourcePage.startsWith("https://commons.wikimedia.org/wiki/"))
                assertTrue(it.attribution.orEmpty().isNotBlank())
                val bitmap = BitmapFactory.decodeFile(it.imagePath)
                assertNotNull(bitmap)
                requireNotNull(bitmap).let { decoded ->
                    assertTrue(decoded.hasAlpha())
                    decoded.recycle()
                }
            }
        }

        val myHeroLogo = withTimeout(60_000L) {
            context.appGraph.resolveClearLogo.execute(
                CatalogTitleIdentity(
                    format = CatalogItemFormat.MANGA,
                    provider = "mal",
                    providerId = "75989",
                ),
            )
        }
        println("CLEARLOGO_LIVE resolved " + myHeroLogo?.wikidataId + " " + myHeroLogo?.fileTitle)
        if (myHeroLogo == null) {
            // The only exact manga logo currently indexed carries Japanese hiragana/kanji.
            // Do not use it as a fallback; the normal textual title remains visible.
            println("CLEARLOGO_VARIANT_VALIDATION passed=true title=My Hero Academia result=no-readable-variant")
        } else {
            requireNotNull(myHeroLogo).let {
                assertEquals("Q18047903", it.wikidataId)
                assertTrue(
                    "My Hero Academia must not select a Japanese-script logo",
                    it.fileTitle.none { character ->
                        Character.UnicodeScript.of(character.code) in setOf(
                            Character.UnicodeScript.HAN,
                            Character.UnicodeScript.HIRAGANA,
                            Character.UnicodeScript.KATAKANA,
                        )
                    },
                )
                assertEquals("Public domain", it.licenseName)
                assertTrue(it.trademarkNotice)
                assertTrue(it.sourcePage.startsWith("https://commons.wikimedia.org/wiki/"))
                assertTrue(it.attribution.orEmpty().isNotBlank())
                val bitmap = BitmapFactory.decodeFile(it.imagePath)
                assertNotNull(bitmap)
                requireNotNull(bitmap).let { decoded ->
                    assertTrue(decoded.hasAlpha())
                    decoded.recycle()
                }
            }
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
