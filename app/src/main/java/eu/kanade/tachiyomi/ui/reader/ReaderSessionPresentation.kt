package eu.kanade.tachiyomi.ui.reader

import eu.kanade.presentation.tsuzuki.detail.resolveChapterJump
import eu.kanade.tachiyomi.provider.torrent.ProviderTorrentAcquisitionException
import eu.kanade.tachiyomi.ui.tsuzuki.detail.CanonicalChapterDetailItem
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapter
import tachiyomi.domain.tsuzuki.provider.reading.ProviderChapterReadingOption
import tachiyomi.domain.tsuzuki.provider.torrent.TorrentAcquisitionFailure
import java.io.IOException
import java.util.Locale

enum class ReaderSessionTool {
    CHAPTERS,
    PREVIOUS,
    NEXT,
    BRIGHTNESS,
    FIT,
    CROP,
    SOURCE,
    KEEP_SCREEN_ON,
    VISUAL_PROTECTION,
}

/** Additional page comfort only. No preference, authentication or security dependencies. */
enum class ReaderVisualProtection(val tintArgb: Int?) {
    OFF(null),
    WARM(0x26F4B86A),
    COOL(0x204E91B9),
    SOFT(0x228A927C),
}

data class ReaderSessionPresentation(
    val card: ReaderSessionTool? = null,
    val protection: ReaderVisualProtection = ReaderVisualProtection.OFF,
) {
    fun open(tool: ReaderSessionTool): ReaderSessionPresentation = copy(
        card = tool.takeUnless {
            it == ReaderSessionTool.PREVIOUS || it == ReaderSessionTool.NEXT ||
                it == ReaderSessionTool.KEEP_SCREEN_ON
        },
    )
    fun dismiss(): ReaderSessionPresentation = copy(card = null)
    fun withProtection(mode: ReaderVisualProtection): ReaderSessionPresentation = copy(protection = mode)
}

fun availableReaderTools(canonical: Boolean, fit: Boolean): List<ReaderSessionTool> =
    ReaderSessionTool.entries.filter {
        (canonical || (it != ReaderSessionTool.CHAPTERS && it != ReaderSessionTool.SOURCE)) &&
            (fit || it != ReaderSessionTool.FIT)
    }

internal data class ReaderToolbarTools(
    val primary: List<ReaderSessionTool>,
    val secondary: List<ReaderSessionTool>,
)

/** Protection stays in the top chrome; all other supported actions remain reachable. */
internal fun readerToolbarTools(canonical: Boolean, fit: Boolean): ReaderToolbarTools {
    val tools = availableReaderTools(canonical, fit).filterNot { it == ReaderSessionTool.VISUAL_PROTECTION }
    val primary = setOf(ReaderSessionTool.CHAPTERS, ReaderSessionTool.PREVIOUS, ReaderSessionTool.NEXT)
    return ReaderToolbarTools(tools.filter { it in primary }, tools.filterNot { it in primary })
}

/** Display-only conversion: never rewrite provider language/facet keys. */
internal fun readerLanguageLabel(raw: String?, displayLocale: Locale): String? {
    val code = raw?.trim()?.takeIf(String::isNotBlank) ?: return null
    val tag = code.replace('_', '-')
    if (!tag.matches(Regex("[A-Za-z]{2,3}(?:-[A-Za-z0-9]{2,8})*"))) return code
    val locale = Locale.forLanguageTag(tag)
    val name = locale.getDisplayName(displayLocale)
    return name.takeIf { locale.language.isNotBlank() && it.isNotBlank() && !it.equals(tag, ignoreCase = true) }
        ?.replaceFirstChar { it.uppercase(displayLocale) }
        ?: code
}

internal fun readerProviderSourceName(id: String?): String? = when (id) {
    "mangadex" -> "MangaDex"
    "mangadot" -> "MangaDot"
    "mangafire" -> "MangaFire"
    "mangaball" -> "MangaBall"
    "atsumaru" -> "Atsumaru"
    "onisaga" -> "OniSaga"
    "webcomics" -> "Webcomics"
    "kagane" -> "Kagane"
    "webtoon" -> "Webtoon"
    else -> null
}

internal fun readerProviderOptionLabel(option: ProviderChapterReadingOption, locale: Locale): String? =
    readerProviderSourceName(option.contentSourceId)?.let { name ->
        listOfNotNull(
            name,
            readerLanguageLabel(option.facetId, locale),
            option.scanlationGroup?.trim()?.takeIf(String::isNotBlank),
        ).joinToString(" · ")
    }

data class ReaderPageProgress(val current: Int, val total: Int)

/** Reader state is already one-based; unknown/out-of-range values have no count. */
fun readerPageProgress(current: Int, total: Int): ReaderPageProgress? =
    ReaderPageProgress(current, total).takeIf { total > 0 && current in 1..total }

/** Only the active chapter's own identity may supply its display number. */
internal fun readerHeaderChapterNumber(
    canonical: Boolean,
    canonicalChapter: CanonicalChapter?,
    legacyNumber: Float?,
): String? = if (canonical) {
    canonicalChapter?.displayNumber?.trim()?.takeIf(String::isNotBlank)
} else {
    legacyNumber?.takeIf { it.isFinite() && it >= 0f }?.toString()?.removeSuffix(".0")
}

/** Repository structured ordering is authoritative. This adapter neither sorts nor numbers. */
fun readerCanonicalChapters(chapters: List<CanonicalChapter>): List<CanonicalChapter> = chapters.toList()

fun resolveReaderChapterJump(chapters: List<CanonicalChapter>, input: String): CanonicalChapter? =
    resolveChapterJump(
        chapters.map {
            CanonicalChapterDetailItem(chapter = it, progress = null, downloaded = false)
        },
        input,
    )
        ?.chapter

fun readerChapterPosition(chapters: List<CanonicalChapter>, currentId: String?): Int =
    chapters.indexOfFirst { it.id == currentId }.coerceAtLeast(0)

enum class ReaderRecovery { SOURCE_UNAVAILABLE, P2P_REQUIRED, EDITION_CONFIRMATION_REQUIRED }

fun shouldOfferReaderEditionPicker(recovery: ReaderRecovery?): Boolean =
    recovery == ReaderRecovery.EDITION_CONFIRMATION_REQUIRED

/** Only known content failures qualify; unexpected programming errors retain fatal handling. */
fun classifyReaderRecovery(error: Throwable): ReaderRecovery? = when (error) {
    is ProviderTorrentAcquisitionException -> if (error.reason == TorrentAcquisitionFailure.P2P_CONSENT_REQUIRED) {
        ReaderRecovery.P2P_REQUIRED
    } else {
        ReaderRecovery.SOURCE_UNAVAILABLE
    }
    is IOException -> ReaderRecovery.SOURCE_UNAVAILABLE
    else -> null
}
