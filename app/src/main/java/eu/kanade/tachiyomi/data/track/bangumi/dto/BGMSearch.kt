package eu.kanade.tachiyomi.data.track.bangumi.dto

import eu.kanade.tachiyomi.data.track.model.TrackSearch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.time.LocalDate

@Serializable
data class BGMSearchResult(
    val total: Int,
    val limit: Int,
    val offset: Int,
    val data: List<BGMSubject> = emptyList(),
)

@Serializable
// Incomplete DTO with only our needed attributes
data class BGMSubject(
    val id: Long,
    @SerialName("name_cn")
    val nameCn: String,
    val name: String,
    val summary: String?,
    val date: String?, // YYYY-MM-DD
    val images: BGMSubjectImages?,
    val volumes: Long = 0,
    val eps: Long = 0,
    val rating: BGMSubjectRating?,
    val tags: List<BGMSubjectTag> = emptyList(),
    val platform: String?,
    val infobox: List<BGMSubjectInfobox> = emptyList(),
) {
    fun toTrackSearch(trackerId: Long): TrackSearch = TrackSearch.create(trackerId).apply {
        remote_id = this@BGMSubject.id
        title = nameCn.ifBlank { name }
        alternate_titles = listOf(nameCn, name)
            .filter(String::isNotBlank)
            .distinct()
        cover_url = images?.common.orEmpty()
        summary = if (nameCn.isNotBlank()) {
            "作品原名：$name" + this@BGMSubject.summary?.let { "\n${it.trim()}" }.orEmpty()
        } else {
            this@BGMSubject.summary?.trim().orEmpty()
        }
        score = rating?.score ?: -1.0
        score_votes = rating?.total
        tags = this@BGMSubject.tags.map { it.name }
        tracking_url = "https://bangumi.tv/subject/${this@BGMSubject.id}"
        total_chapters = eps
        total_volumes = volumes
        publishing_type = if (platform == null || platform == "漫画") "Manga" else ""
        start_date = date ?: ""
        // Bangumi date is the release date (发售日); the work's serialization
        // start (开始) is separately published. Never promote a sale date to a work start.
        catalog_start_date = serializationStartDate().orEmpty()
        authors = infobox.filter { it.key == "作者" }
            .mapNotNull { (it.value as? JsonPrimitive)?.contentOrNull?.trim() }
            .filter { it.isNotBlank() && it.length <= 128 }
            .distinct()
    }

    private fun serializationStartDate(): String? {
        val fields = infobox.filter { it.key in setOf("开始", "開始", "连载开始", "連載開始") }
        if (fields.isEmpty()) return null
        val values = fields.map { field ->
            val value = (field.value as? JsonPrimitive)?.contentOrNull ?: return null
            val match = Regex("^([0-9]{4}-[0-9]{2}-[0-9]{2})(?:\\s|$)").find(value.trim()) ?: return null
            val candidate = match.groupValues[1]
            runCatching { LocalDate.parse(candidate) }.getOrNull()?.toString() ?: return null
        }
        return values.distinct().singleOrNull()
    }
}

@Serializable
data class BGMSubjectInfobox(
    val key: String,
    val value: JsonElement,
)

@Serializable
// Incomplete DTO with only our needed attributes
data class BGMSubjectImages(
    val common: String?,
)

@Serializable
// Incomplete DTO with only our needed attributes
data class BGMSubjectRating(
    val score: Double?,
    val total: Int? = null,
)

@Serializable
data class BGMSubjectTag(
    val name: String,
    val count: Int? = null,
)
