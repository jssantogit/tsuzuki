package tachiyomi.data.tsuzuki

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.data.Chapters
import tachiyomi.data.Database
import tachiyomi.data.DateColumnAdapter
import tachiyomi.data.History
import tachiyomi.data.Mangas
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.StringListColumnAdapter
import tachiyomi.data.UpdateStrategyColumnAdapter
import java.nio.file.Files

/** Candidate ledger only, with no actual publisher identity or Reader permission. */
class SupplementalCandidateSqlDelightTest {
    private lateinit var driver: SqlDriver
    private lateinit var database: Database
    private lateinit var temp: java.nio.file.Path
    private var oldNativePath: String? = null

    @BeforeEach
    fun setUp(): Unit = runBlocking<Unit> {
        oldNativePath = System.getProperty("org.sqlite.lib.path")
        temp = Files.createTempDirectory("tsuzuki-supplemental-candidate")
        val arch = when (System.getProperty("os.arch")) {
            "amd64", "x86_64" -> "x86_64"
            "aarch64" -> "aarch64"
            else -> error("Unsupported SQLite test architecture")
        }
        val native = temp.resolve("libsqlitejdbc.so")
        SupplementalCandidateSqlDelightTest::class.java
            .getResourceAsStream("/org/sqlite/native/Linux/$arch/libsqlitejdbc.so")!!
            .use { Files.copy(it, native) }
        native.toFile().setExecutable(true)
        System.setProperty("org.sqlite.lib.path", temp.toString())
        open(create = true)
        database.tsuzuki_titlesQueries.insertTsuzukiTitle("title", "Synthetic", "SOURCE_ONLY", 1L, 1L)
    }

    private suspend fun open(create: Boolean) {
        driver = JdbcSqliteDriver("jdbc:sqlite:" + temp.resolve("candidate.sqlite"))
        driver.execute(null, "PRAGMA foreign_keys = ON", 0).await()
        if (create) Database.Schema.create(driver).await()
        database = Database(
            driver = driver,
            historyAdapter = History.Adapter(last_readAdapter = DateColumnAdapter),
            mangasAdapter = Mangas.Adapter(
                genreAdapter = StringListColumnAdapter,
                update_strategyAdapter = UpdateStrategyColumnAdapter,
                memoAdapter = MemoColumnAdapter,
            ),
            chaptersAdapter = Chapters.Adapter(memoAdapter = MemoColumnAdapter),
        )
    }

    @AfterEach
    fun tearDown() {
        if (::driver.isInitialized) driver.close()
        if (oldNativePath == null) {
            System.clearProperty("org.sqlite.lib.path")
        } else {
            System.setProperty("org.sqlite.lib.path", oldNativePath)
        }
        if (::temp.isInitialized) temp.toFile().deleteRecursively()
    }

    private suspend fun insertSection(key: String, section: String, ordinal: Long) {
        database.tsuzuki_supplemental_candidatesQueries.insertSupplementalSectionCandidate(
            key, "title", "synthetic", "work", "synthetic", "edition", section, 17L, ordinal,
        )
    }

    private suspend fun insertRelease(key: String, language: String = "en") {
        database.tsuzuki_supplemental_candidatesQueries.insertSupplementalReleaseCandidate(
            "source", "hid", language, "release", key, "a".repeat(64), 66L, "plus", 4L,
        )
    }

    @Test
    fun `candidate round trip survives full database reopen without creating a chapter`(): Unit = runBlocking<Unit> {
        database.transaction {
            insertSection("section", "final", 4L)
            insertRelease("section")
            insertRelease("section", "pt-br")
        }
        driver.close()
        open(create = false)
        val queries = database.tsuzuki_supplemental_candidatesQueries
        queries.getSupplementalSectionCandidate("section").awaitAsOne().section_id shouldBe "final"
        val rows = queries.getSupplementalReleaseCandidatesBySection("section").awaitAsList()
        rows.map { it.language } shouldBe listOf("en", "pt-br")
        rows.all { it.capture_sha256 == "a".repeat(64) } shouldBe true
        database.tsuzuki_canonical_chaptersQueries.getTsuzukiCanonicalChaptersByTitle("title")
            .awaitAsList() shouldBe emptyList()
    }

    @Test
    fun `conflicting release aborts entire candidate transaction`(): Unit = runBlocking<Unit> {
        database.transaction {
            insertSection("section", "final", 4L)
            insertRelease("section")
        }
        val result = runCatching {
            database.transaction {
                insertSection("other", "other", 3L)
                insertRelease("other")
            }
        }
        result.isFailure shouldBe true
        val queries = database.tsuzuki_supplemental_candidatesQueries
        queries.getSupplementalSectionCandidate("other").awaitAsList() shouldBe emptyList()
        queries.getSupplementalReleaseCandidate("source", "hid", "en", "release")
            .awaitAsOne().section_key shouldBe "section"
    }
}
