package me.rxresu.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class WriteDataTest {
    private val resume =
        Json.parseToJsonElement(
            """{
      "summary":{"content":"<p>Summary</p>","hidden":false},
      "sections":{"experience":{"items":[{"id":"job-a","company":"Acme","extra":"retain"},{"id":"job-b","company":"Beta"}]},"skills":{"items":[{"id":"skill-a","name":"Kotlin"}]}},
      "customSections":[],
      "metadata":{"layout":{"pages":[{"fullWidth":false,"main":["summary","experience"],"sidebar":["skills"]}]}}
    }"""
        )

    @Test
    fun movingAcrossColumnsChangesPrintOrderWithoutLosingContent() {
        val moved =
            WriteData.moveSection(resume, "experience", WriteData.Row("skills", 0, "sidebar"), true)
        assertEquals(
            listOf("summary", "skills", "experience"),
            WriteData.outline(moved).map { it.id },
        )
        assertEquals(
            listOf("summary"),
            WriteData.get(moved, listOf("metadata", "layout", "pages", "0", "main"))!!
                .jsonArray
                .map { it.jsonPrimitive.content },
        )
        assertEquals(
            WriteData.section(resume, "experience"),
            WriteData.section(moved, "experience"),
        )
    }

    @Test
    fun stableItemEditSurvivesReorderingAndDoesNotResurrectDeletedItems() {
        val items = listOf("sections", "experience", "items")
        var edited = WriteData.edit(resume, items) { WriteData.moveItem(it, "job-a", 1) }
        edited = WriteData.set(edited, items + listOf("job-a", "company"), JsonPrimitive("Updated"))
        assertEquals(
            "Beta",
            WriteData.get(edited, items + listOf("0", "company"))!!.jsonPrimitive.content,
        )
        assertEquals(
            "Updated",
            WriteData.get(edited, items + listOf("1", "company"))!!.jsonPrimitive.content,
        )
        assertEquals(
            "retain",
            WriteData.get(edited, items + listOf("job-a", "extra"))!!.jsonPrimitive.content,
        )
        val deleted =
            WriteData.edit(edited, items) {
                JsonArray(it.jsonArray.filter { it.jsonObject.writeText("id") != "job-a" })
            }
        assertEquals(
            deleted,
            WriteData.set(deleted, items + listOf("job-a", "company"), JsonPrimitive("Stale")),
        )
    }

    @Test
    fun newCustomSectionHasOneDraftAndPrintPlacement() {
        val (added, id) = WriteData.add(resume, "experience", true, "Research")
        assertEquals("Research", WriteData.section(added, id)!!.writeText("title"))
        assertEquals("experience", WriteData.type(added, id))
        val item = WriteData.section(added, id)!!.getValue("items").jsonArray.single().jsonObject
        assertEquals("", item.writeText("company"))
        assertEquals(JsonNull, item.getValue("dates").jsonObject["start"])
        assertEquals(
            listOf("summary", "experience", id),
            WriteData.get(added, listOf("metadata", "layout", "pages", "0", "main"))!!
                .jsonArray
                .map { it.jsonPrimitive.content },
        )
    }
}
