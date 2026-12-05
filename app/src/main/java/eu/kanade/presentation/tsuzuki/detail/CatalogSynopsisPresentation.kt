package eu.kanade.presentation.tsuzuki.detail

private val synopsisSourcePrefix = Regex(
    """(?i)^\s*(?:source|fonte)\s*:\s*[^\r\n]{1,100}\s*$|^\s*from\s+[^:\r\n]{1,60}:\s*""",
)
private val synopsisSourceSuffix = Regex("""(?i)\s*\((?:source|fonte)\s*:\s*[^()\r\n]+\)\s*$""")
private val synopsisOfficialLinks = Regex(
    """(?i)^(?:official\s+(?:english|portuguese|spanish|translation|release|links?)|links?\s+oficiais?)\s*:""",
)
private val synopsisEditorialNote = Regex(
    """(?i)^(?:notes?|notas?)\s*:\s*""" +
        """(?:won|winner|nominated|awards?|published|licensed|serialization|vencedor|premiado|indicado)\b""",
)

/** Display prose only. Raw provider metadata and attribution are retained outside this projection. */
internal fun cleanCatalogSynopsis(raw: String?): String? {
    val text = raw?.replace("\r\n", "\n")?.replace('\r', '\n')?.trim()?.takeIf(String::isNotEmpty)
        ?: return null
    val paragraphs = text.split(Regex("""\n\s*\n"""))
    val result = mutableListOf<String>()
    for (paragraph in paragraphs) {
        val lines = paragraph.lines().toMutableList()
        if (result.isEmpty()) {
            while (lines.isNotEmpty() && synopsisSourcePrefix.matches(lines.first())) {
                lines.removeAt(0)
            }
            if (lines.isNotEmpty()) {
                lines[0] = lines.first().replaceFirst(synopsisSourcePrefix, "")
            }
        }
        val kept = mutableListOf<String>()
        var editorialTail = false
        for (line in lines) {
            val trimmed = line.trim()
            if (synopsisOfficialLinks.containsMatchIn(trimmed) || synopsisEditorialNote.containsMatchIn(trimmed)) {
                editorialTail = true
                break
            }
            val prose = trimmed.replace(synopsisSourceSuffix, "").trimEnd()
            if (prose.isNotBlank()) kept += prose
        }
        if (kept.isNotEmpty()) result += kept.joinToString("\n")
        if (editorialTail) break
    }
    return result.joinToString("\n\n").trim().takeIf(String::isNotBlank)
}
