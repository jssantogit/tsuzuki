package eu.kanade.tachiyomi.data.track.hikka.dto

import eu.kanade.tachiyomi.data.track.hikka.HikkaApi
import eu.kanade.tachiyomi.data.track.hikka.stringToNumber
import eu.kanade.tachiyomi.data.track.hikka.toTrackStatus
import eu.kanade.tachiyomi.data.track.model.TrackSearch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

@Serializable
data class HKManga(
    @SerialName("data_type")
    val dataType: String,
    @SerialName("title_original")
    val titleOriginal: String,
    @SerialName("media_type")
    val mediaType: String?,
    @SerialName("title_ua")
    val titleUa: String? = null,
    @SerialName("title_en")
    val titleEn: String? = null,
    val chapters: Int? = null,
    val volumes: Int? = null,
    @SerialName("translated_ua")
    val translatedUa: Boolean,
    val status: String,
    val image: String,
    val year: Int? = null,
    @SerialName("native_scored_by")
    val nativeScoredBy: Int = 0,
    @SerialName("native_score")
    val nativeScore: Double = 0.0,
    @SerialName("scored_by")
    val scoredBy: Int,
    val score: Double,
    @SerialName("mal_id")
    val malId: Int? = null,
    val slug: String,
    @SerialName("start_date")
    val startDate: Long? = null,
    val read: List<HKRead>? = emptyList(),
) {
    fun toTrack(trackerId: Long): TrackSearch {
        return TrackSearch.create(trackerId).apply {
            remote_id = stringToNumber(this@HKManga.slug)
            title = this@HKManga.titleUa ?: this@HKManga.titleEn ?: this@HKManga.titleOriginal
            alternate_titles = listOfNotNull(
                this@HKManga.titleOriginal,
                this@HKManga.titleEn,
                this@HKManga.titleUa,
            )
                .filter(String::isNotBlank)
                .distinct()
            total_chapters = this@HKManga.chapters?.toLong() ?: 0
            total_volumes = this@HKManga.volumes?.toLong() ?: 0
            cover_url = this@HKManga.image
            score = this@HKManga.nativeScore.takeIf { it > 0.0 } ?: -1.0
            score_votes = this@HKManga.nativeScoredBy.takeIf { it > 0 }
            tracking_url = "${HikkaApi.BASE_URL}/manga/${this@HKManga.slug}"
            publishing_status = this@HKManga.status
            publishing_type = this@HKManga.mediaType?.replace("_", " ").orEmpty()

            startDate?.takeIf { it != 0L }?.let {
                // The API timestamp describes a publication date, not a local event.
                // Converting UTC midnight in a negative offset creates a false previous-day work date.
                val outputDf = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                start_date = try {
                    outputDf.format(it * 1000)
                } catch (_: Exception) {
                    ""
                }
            } ?: run {
                start_date = year?.toString().orEmpty()
            }

            val userProgress = read?.firstOrNull()
            if (userProgress != null) {
                status = toTrackStatus(userProgress.status)
                last_chapter_read = userProgress.chapters.toDouble()
                score = userProgress.score.toDouble()
                started_reading_date = (userProgress.startDate ?: 0L) * 1000
                finished_reading_date = (userProgress.endDate ?: 0L) * 1000
            }
        }
    }
}
