package com.intuition.szfiles.core.search

import com.intuition.szfiles.core.feature.SearchFilters

/**
 * Turns the words of a search query into filters: "pdf from wechat last week", "微信 上周 pdf", "photos de juin".
 * The search screen calls [QueryInterpreters.current] on every keystroke to select the matching chips and to draw
 * the understood words in the accent colour. Search sources apply the same interpretation themselves, so the UI
 * only needs it for display.
 */
interface QueryInterpreter {
    fun interpret(text: String): InterpretedQuery
}

/**
 * @property rest the query without the words that became filters (what is matched against names and content).
 * @property filters the filters those words mean.
 * @property extensions file extensions the words named ("pdf", "docx"), narrower than [SearchFilters.types].
 * @property spans which characters of the original text became which filter, for highlighting and for removing
 *   the words when the person removes a chip.
 */
data class InterpretedQuery(
    val text: String,
    val rest: String,
    val filters: SearchFilters,
    val extensions: Set<String> = emptySet(),
    val spans: List<FilterSpan> = emptyList(),
)

/** Characters [start] until [end] (exclusive) of the query mean the filter [chip]. */
data class FilterSpan(val start: Int, val end: Int, val chip: Chip, val label: String) {
    enum class Chip { TYPE, DATE, SIZE, LOCATION, APP, STARRED }
}

/** Set by the index feature at start-up; null until then (or when no index is installed). */
object QueryInterpreters {
    @Volatile
    var current: QueryInterpreter? = null
}
