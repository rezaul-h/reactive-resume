package me.rxresu.core.stylesheet

import org.junit.Assert.*
import org.junit.Test

class StylesheetEditingTest {
    @Test fun formattingKeepsStringsCommentsAndSelectorWhitespace() {
        val source = "/* keep ;{} */\nsection item[title=\"a;b}\"]{color:var(--ink, rgb(1, 2, 3));font-family:'A; B';}"
        assertEquals("/* keep ;{} */\nsection item[title=\"a;b}\"]{\n\tcolor:var(--ink, rgb(1, 2, 3));\n\tfont-family:'A; B';\n}\n", StylesheetEditing.format(source))
        assertNull(StylesheetEditing.format("section{color:'unfinished}"))
    }

    @Test fun completionAndTargetsUseSemanticContract() {
        assertEquals(listOf("font-size: "), StylesheetEditing.completions("section { font-si", 17))
        assertTrue(StylesheetEditing.completions("section { text-align: ce", 23).contains("center"))
        assertEquals("item[id=\"a\\\"\\\\\\a b\"]", StylesheetEditing.selector("item", "a\"\\\nb"))
    }
}
