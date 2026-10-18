package me.rxresu.core

import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AtsIssuesTest {
    private val data =
        Json.parseToJsonElement(
            """
            {"basics":{"name":"","website":{"url":"ada.dev"}},"picture":{"hidden":false,"url":"/p.jpg"},
             "sections":{"experience":{"title":"Work","items":[{"id":"e1","company":"Acme","period":"2020"}]},
                         "skills":{"title":"","items":[]}},
             "customSections":[{"id":"c9","type":"projects","title":"Side","items":[{"id":"p1","name":"Lamp"}]}],
             "metadata":{"layout":{"pages":[{"fullWidth":false,"main":["experience"],"sidebar":["skills","c9"]}]},
                         "typography":{"body":{"fontSize":8}}}}
            """
        )

    private fun report(vararg findings: String) =
        AtsReport(
            Json.parseToJsonElement("""{"findings":[${findings.joinToString()}]}""").jsonObject
        )

    @Test
    fun mapsFindingsToFieldsAndEntries() {
        val issues =
            buildIssues(
                report(
                    """{"code":"MISSING_NAME","pointer":"/basics/name","key":"a"}""",
                    """{"code":"MALFORMED_URL","pointer":"/basics/website/url","key":"b","params":{"value":"ada.dev"}}""",
                    """{"code":"EMPTY_PERIOD","pointer":"/customSections/0/items/0/period","key":"c"}""",
                    """{"code":"UNPARSEABLE_PERIOD","pointer":"/sections/experience/items/0/period","key":"d"}""",
                ),
                data,
            )
        assertEquals(listOf(1, 2, 3, 4), issues.map { it.number })
        assertEquals(listOf("name", "website", null, null), issues.map { it.basicsField })
        assertEquals(IssueTarget("c9", "p1"), issues[2].target)
        assertEquals("Lamp", entryTitle(data, issues[2].target))
        assertEquals("Acme", entryTitle(data, issues[3].target))
        assertEquals("dates", issues[3].category)
        assertNull(issues[0].apply)
        // A link without a scheme is fixed in one step.
        assertEquals(
            "https://ada.dev",
            issues[1].apply!!(data).at("basics", "website", "url").string,
        )
    }

    @Test
    fun appliesLayoutAndValueFixes() {
        val issues =
            buildIssues(
                report(
                    """{"code":"TWO_COLUMN_LAYOUT","pointer":"/metadata/layout/pages","key":"t"}""",
                    """{"code":"SMALL_BODY_FONT","pointer":"/metadata/typography/body/fontSize","key":"s","params":{"minimum":9}}""",
                    """{"code":"SECTION_MISSING_FROM_LAYOUT","pointer":"/sections/awards","key":"m","params":{"section":"awards"}}""",
                    """{"code":"PROSE_SECTION_IN_SIDEBAR","pointer":"/customSections/0","key":"p","params":{"section":"c9"}}""",
                ),
                data,
            )
        val oneColumn = issues[0].apply!!(data).at("metadata", "layout", "pages", "0")!!
        assertEquals(listOf("experience", "skills", "c9"), oneColumn.at("main").strings)
        assertEquals(true, oneColumn.at("fullWidth").bool)
        assertEquals(true, issues[0].keep)
        assertEquals(
            9.0,
            issues[1].apply!!(data).at("metadata", "typography", "body", "fontSize").number,
        )
        assertEquals(
            listOf("experience", "awards"),
            issues[2].apply!!(data).at("metadata", "layout", "pages", "0", "main").strings,
        )
        val moved = issues[3].apply!!(data).at("metadata", "layout", "pages", "0")!!
        assertEquals(listOf("skills"), moved.at("sidebar").strings)
        assertEquals(listOf("experience", "c9"), moved.at("main").strings)
    }

    @Test
    fun ignoringCreatesTheCheckState() {
        val ignored = data.editCheck("ignored") { it + "a" }
        assertEquals(listOf("a"), ignored.at("metadata", "check", "ignored").strings)
        assertEquals(emptyList<String>(), ignored.at("metadata", "check", "hiddenTerms").strings)
        assertEquals(
            emptyList<String>(),
            ignored.editCheck("ignored") { emptyList() }.at("metadata", "check", "ignored").strings,
        )
    }
}
