package tachiyomi.data.tsuzuki.kitsu.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class KitsuTitles(
    val en: String? = null,
    @SerialName("en_jp") val enJp: String? = null,
    @SerialName("ja_jp") val jaJp: String? = null,
    @SerialName("en_us") val enUs: String? = null,
    @SerialName("en_gb") val enGb: String? = null,
    @SerialName("ko_kr") val koKr: String? = null,
    @SerialName("zh_cn") val zhCn: String? = null,
    @SerialName("zh_tw") val zhTw: String? = null,
    @SerialName("pt_br") val ptBr: String? = null,
    @SerialName("pt_pt") val ptPt: String? = null,
    @SerialName("es_es") val esEs: String? = null,
    @SerialName("es_la") val esLa: String? = null,
)
