package eu.kanade.tachiyomi.ui.webview

import java.net.URI

/**
 * User-initiated, official web reading. Not a native Reader delivery capability.
 * No provider-supplied headers, session export, protected media interception
 * or general-purpose script-controlled browser access.
 */
internal enum class OfficialReaderSite(val origin: String, val displayName: String) {
    KAGANE("https://kagane.moe", "Kagane"),
    ;

    private val series = Regex("[A-Za-z0-9_-]{1,265}")
    private val book = Regex("[A-Za-z0-9_-]{1,64}")

    fun allowsNavigation(raw: String): Boolean {
        val url = runCatching { URI(raw) }.getOrNull() ?: return false
        return url.scheme == "https" && url.port in setOf(-1, 443) &&
            url.host == origin.removePrefix("https://") &&
            url.rawUserInfo == null && !url.isOpaque
    }

    fun allowsEntry(raw: String): Boolean {
        if (!allowsNavigation(raw) || raw.length > 2048 ||
            raw.any { it.isWhitespace() || it == '\\' || it.isISOControl() } ||
            '%' in raw || '?' in raw || '#' in raw
        ) {
            return false
        }
        // Validate the original path too: URL parsers may normalize dot segments.
        if (!raw.startsWith("$origin/")) return false
        val parts = raw.removePrefix("$origin/").split('/')
        if (parts == listOf("")) return true
        if (parts.size != 2 && parts.size != 4) return false
        if (parts[0] != "series" || !series.matches(parts[1])) return false
        return parts.size == 2 || (parts[2] == "reader" && book.matches(parts[3]))
    }

    companion object {
        fun fromIntentValue(value: String?): OfficialReaderSite? = entries.firstOrNull { it.name == value }
    }
}
