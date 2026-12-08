package eu.kanade.presentation.tsuzuki.components

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight

/** Presentation only: mark literal, case-insensitive matches in the actual displayed title. */
internal fun defaultSkinSearchHighlight(title: String, query: String) = buildAnnotatedString {
    append(title)
    val term = query.trim()
    if (term.isNotEmpty()) {
        var offset = 0
        while (offset <= title.length - term.length) {
            val start = title.indexOf(term, startIndex = offset, ignoreCase = true)
            if (start < 0) break
            val end = start + term.length
            addStyle(SpanStyle(fontWeight = FontWeight.Bold), start = start, end = end)
            offset = end
        }
    }
}
