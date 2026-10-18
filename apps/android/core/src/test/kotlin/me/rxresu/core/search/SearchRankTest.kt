package me.rxresu.core.search

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchRankTest {
    private fun item(title: String, vararg keywords: String, time: Long = 0) =
        Searchable(title, keywords.toList(), time, title)

    @Test
    fun ranksTitlePrefixThenWordStartThenKeywordsAndDropsMisses() {
        val items =
            listOf(
                item("Backend résumé", time = 1),
                item("Résumé for North", "Unity", time = 2),
                item("Old resume", time = 3),
                item("Cover letter", "resume"),
                item("Applications"),
            )
        // Accents fold; title prefix beats word start; newer wins a tie; keyword-only last.
        assertEquals(
            listOf("Résumé for North", "Old resume", "Backend résumé", "Cover letter"),
            rank("resume", items).map { it.value },
        )
        // Terms split across title and keywords still match.
        assertEquals(listOf("Résumé for North"), rank("north unity", items).map { it.value })
        // Empty query keeps everything, newest first.
        assertEquals("Old resume", rank(" ", items).first().value)
    }
}
