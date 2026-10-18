package me.rxresu.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlainTextTest {
    @Test
    fun plainParagraphsRoundTrip() {
        val html = "<p>Dear team,</p><p>I'd love to join — R&amp;D, 5 &lt; 6.<br>Thanks</p>"
        assertTrue(PlainText.editable(html))
        assertEquals(
            "Dear team,\n\nI'd love to join — R&D, 5 < 6.\nThanks",
            PlainText.fromHtml(html),
        )
        assertEquals(html, PlainText.toHtml(PlainText.fromHtml(html)))
        assertTrue(PlainText.editable(""))
    }

    @Test
    fun formattingIsNeverEditedAsPlainText() {
        listOf(
                "<p>I led <strong>the</strong> launch</p>",
                "<ul><li><p>One</p></li></ul>",
                "<p>See <a href=\"https://x.dev\">x</a></p>",
                "<p>Two  spaces</p><p></p>",
                "<p style=\"text-align:center\">Centered</p>",
                "Text outside a paragraph",
            )
            .forEach { assertFalse(it, PlainText.editable(it)) }
    }
}
