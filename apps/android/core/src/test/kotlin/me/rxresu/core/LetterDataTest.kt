package me.rxresu.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class LetterDataTest {
    @Test
    fun wordCountAndRangesMatchWeb() {
        assertEquals(0, LetterLength.count("<p> &nbsp; &#160; </p>"))
        assertEquals(
            4,
            LetterLength.count("<p>First <strong>second</strong></p><p>third&nbsp;fourth</p>"),
        )
        assertEquals(LetterLength.Range.Empty, LetterLength.range(0))
        assertEquals(LetterLength.Range.Short, LetterLength.range(179))
        assertEquals(LetterLength.Range.Comfortable, LetterLength.range(180))
        assertEquals(LetterLength.Range.Comfortable, LetterLength.range(320))
        assertEquals(LetterLength.Range.Long, LetterLength.range(321))
        // Same known limitation as web: no whitespace means one word.
        assertEquals(1, LetterLength.count("你好世界"))
        assertEquals(3, LetterLength.count("first\u00a0second\u202fthird"))
    }

    @Test
    fun nullableFramingAndDateAreExplicitClears() {
        val before = buildJsonObject {
            put("greeting", "Hello")
            put("signOff", "Bye")
            put("letterDate", "2026-10-18")
        }
        val now = buildJsonObject {
            put("greeting", JsonNull)
            put("signOff", "")
            put("letterDate", JsonNull)
        }
        val fields = letterUpdateFields(now, before)
        assertEquals(JsonNull, fields["greeting"])
        assertEquals(JsonPrimitive(""), fields["signOff"])
        assertEquals(JsonNull, fields["letterDate"])
        assertFalse(letterUpdateFields(now, now).containsKey("greeting"))
    }

    @Test
    fun exportedLetterKeepsImportableContentAndDropsAccountLinks() {
        val letter = buildJsonObject {
            put("id", "private-id")
            put("sourceResumeId", "private-resume")
            put("name", "Cover letter")
            put("greeting", JsonNull)
            put("signOff", "")
            put("layout", "structured")
            put("content", "<p>Body</p>")
            put("style", buildJsonObject { put("unknown", "preserved") })
        }
        val export = letterExportDocument(letter)
        assertEquals(JsonPrimitive("reactive-resume-cover-letter"), export["format"])
        assertEquals(JsonPrimitive(1), export["version"])
        assertEquals(letter["style"], export["style"])
        assertEquals(JsonNull, export["greeting"])
        assertEquals(JsonPrimitive(""), export["signOff"])
        assertFalse(export.containsKey("id"))
        assertFalse(export.containsKey("sourceResumeId"))
    }
}
