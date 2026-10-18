package me.rxresu.core.richtext

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.Assert.*
import org.junit.Test

class RichTextHtmlTest {
    @Test fun sharedWebFixtures() {
        val resource = javaClass.getResource("/richtext/fixtures.json")!!
        val fixtures = Json.parseToJsonElement(resource.readText()).jsonArray
        val failures = mutableListOf<String>()
        for (fixture in fixtures) {
            try {
                val row = fixture.jsonObject
                val name = row.getValue("name").jsonPrimitive.content
                val html = row.getValue("html").jsonPrimitive.content
                val reason = row.getValue("androidReason").jsonPrimitive.contentOrNull
                val field = RichTextHtml.fromHtml(html)
                if (reason != null) {
                    assertTrue("$name: $field", field is RichTextImport.ReadOnly)
                    assertTrue(name, (field as RichTextImport.ReadOnly).reasons.any { it.contains(reason) })
                    assertEquals(name, html, field.originalHtml)
                } else {
                    assertTrue("$name: $field", field is RichTextImport.Editable)
                    field as RichTextImport.Editable
                    assertEquals(name, row.getValue("normalized").jsonPrimitive.content, field.toHtml())
                    assertEquals("Untouched $name", html, field.htmlForSave())
                }
            } catch (failure: AssertionError) { failures += failure.message.orEmpty() }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun nativeEditReachesHtml() {
        val field = RichTextHtml.fromHtml("<p>After</p>") as RichTextImport.Editable
        field.state.addSpanStyle(SpanStyle(fontWeight = FontWeight.Bold), TextRange(0, 5))
        assertEquals("<p><strong>After</strong></p>", field.htmlForSave())
        field.state.setText("A  B")
        assertEquals("<p data-resume-whitespace=\"preserve\"><strong>A  B</strong></p>", field.htmlForSave())
    }

    @Test fun literalWhitespaceSurvivesRealEditAndReload() {
        val html = "<ol start=\"3\"><li><p data-resume-whitespace=\"preserve\"> A\tB\nC  </p></li><li>Next</li></ol>"
        val field = RichTextHtml.fromHtml(html) as RichTextImport.Editable
        val index = field.state.annotatedString.text.indexOf("Next")
        assertTrue(index >= 0)
        field.state.addSpanStyle(SpanStyle(fontWeight = FontWeight.Bold), TextRange(index, index + 4))
        val snapshot = field.snapshotForSave()
        // UI can continue editing after snapshot; worker output must retain the captured value
        // and the registered literal LF/CR spans rather than sharing mutable editor state.
        field.state.setText("Later edit")
        val saved = snapshot.htmlForSave()
        assertEquals("<ol start=\"3\"><li><p data-resume-whitespace=\"preserve\"> A\tB\nC  </p></li><li><strong>Next</strong></li></ol>", saved)
        assertTrue(RichTextHtml.fromHtml(saved) is RichTextImport.Editable)
    }

    @Test fun guardStaysLocalToField() {
        val html = "<p data-indent=\"2\">Preserve exactly</p>"
        val unsupported = RichTextHtml.fromHtml(html) as RichTextImport.ReadOnly
        assertEquals(html, unsupported.originalHtml)
        assertTrue(unsupported.reasons.any { it.contains("data-indent") })
        assertTrue(RichTextHtml.fromHtml("<p>Other field</p>") is RichTextImport.Editable)
    }

    @Test fun customMarksSurviveEditSaveAndReload() {
        val html = "<p><a href=\"https://example.com\" target=\"_self\" rel=\"author\" title=\"Work\"><mark data-color=\"#123456\" style=\"background-color: #123456; color: inherit; color: #ffffff\">Work</mark></a></p>"
        val field = RichTextHtml.fromHtml(html) as RichTextImport.Editable
        field.state.addSpanStyle(SpanStyle(fontWeight = FontWeight.Bold), TextRange(0, 4))
        val saved = field.snapshotForSave().htmlForSave()
        assertEquals("<p><a href=\"https://example.com\" rel=\"author\" target=\"_self\" title=\"Work\"><mark data-color=\"#123456\"><span style=\"color: #ffffff\"><strong>Work</strong></span></mark></a></p>", saved)
        val reloaded = RichTextHtml.fromHtml(saved) as RichTextImport.Editable
        assertEquals(saved, reloaded.htmlForSave())
        field.state.selection = TextRange(0, 4)
        field.state.removeLink()
        assertFalse(field.snapshotForSave().htmlForSave().contains("<a "))
    }
}
