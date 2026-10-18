package me.rxresu.core.search

import java.text.Normalizer

/** One row the global search can show. Port of the old app's `search/rank.ts`. */
data class Searchable<T>(
    /** What the row shows first; matches here rank highest. */
    val title: String,
    /** Secondary text and extra keywords; a match here ranks below any title match. */
    val keywords: List<String> = emptyList(),
    /** Newer first among equal scores (ms since epoch). */
    val time: Long = 0,
    val value: T,
)

private val MARKS = Regex("\\p{M}+")
private val SEPARATORS = Regex("[^\\p{L}\\p{N}]+")

private fun normalize(value: String) =
    Normalizer.normalize(value, Normalizer.Form.NFKD).replace(MARKS, "").lowercase().trim()

/** How well one field matches every term: 3 prefix, 2 word start, 1 substring, 0 no match. */
private fun fieldScore(field: String, terms: List<String>): Int {
    val text = normalize(field)
    if (text.isEmpty()) return 0
    val words = text.split(SEPARATORS)
    var worst = 3
    for (term in terms) {
        val score =
            when {
                text.startsWith(term) -> 3
                words.any { it.startsWith(term) } -> 2
                term in text -> 1
                else -> return 0
            }
        worst = minOf(worst, score)
    }
    return worst
}

/** 0 when the item does not match. Title matches score 4–6, keyword matches 1–3. */
fun scoreItem(query: String, title: String, keywords: List<String>): Int {
    val terms = normalize(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (terms.isEmpty()) return 1
    val inTitle = fieldScore(title, terms)
    if (inTitle > 0) return inTitle + 3
    // Terms may be split across the title and the keywords ("north unity").
    return fieldScore(
        (listOf(title) + keywords).filter { it.isNotBlank() }.joinToString(" "),
        terms,
    )
}

/** Matching items, best first, then newest, then by title. An empty query keeps every item. */
fun <T> rank(query: String, items: List<Searchable<T>>): List<Searchable<T>> =
    items
        .map { it to scoreItem(query, it.title, it.keywords) }
        .filter { it.second > 0 }
        .sortedWith(
            compareByDescending<Pair<Searchable<T>, Int>> { it.second }
                .thenByDescending { it.first.time }
                .thenBy { it.first.title }
        )
        .map { it.first }
