package me.rxresu.core

import kotlinx.serialization.json.*

/** Same whitespace word count and thresholds as web features/letters/length.ts. */
object LetterLength {
    const val MIN = 180
    const val MAX = 320
    const val SCALE = 450

    enum class Range {
        Empty,
        Short,
        Comfortable,
        Long,
    }

    private val whitespace =
        Regex("[\\s\\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff]+")

    fun count(html: String): Int {
        val text =
            html
                .replace(Regex("<[^>]*>"), " ")
                .replace(Regex("&nbsp;|&#160;"), " ")
                .replace(whitespace, " ")
                .trim(' ')
        return if (text.isEmpty()) 0 else text.split(' ').size
    }

    fun range(words: Int) =
        when {
            words == 0 -> Range.Empty
            words < MIN -> Range.Short
            words <= MAX -> Range.Comfortable
            else -> Range.Long
        }
}

/** Standalone importable letter, with no account IDs or mutable sharing/link settings. */
fun letterExportDocument(letter: JsonObject): JsonObject = buildJsonObject {
    put("format", "reactive-resume-cover-letter")
    put("version", 1)
    for (key in LetterRemote.EDITABLE + listOf("style", "layout")) letter[key]?.let { put(key, it) }
}

/** Null means default/cleared, while an empty greeting or sign-off means omit. Keep both. */
fun letterUpdateFields(document: JsonObject, baseline: JsonObject): JsonObject = buildJsonObject {
    for (field in LetterRemote.EDITABLE) if (document[field] != baseline[field])
        put(field, document[field] ?: JsonNull)
    val metadata = document.at("style", "metadata")
    if (metadata != null && metadata != baseline.at("style", "metadata"))
        put(
            "metadata",
            buildJsonObject {
                for (field in listOf("typography", "design", "page")) metadata.at(field)?.let {
                    put(field, it)
                }
            },
        )
}
