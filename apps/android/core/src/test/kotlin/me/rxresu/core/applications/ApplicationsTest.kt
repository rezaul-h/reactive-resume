package me.rxresu.core.applications

import java.time.Instant
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ApplicationsTest {
    @Test
    fun csvQuotesAliasesAndTags() {
        val table =
            ApplicationCsv.parse(
                "\uFEFFEmployer,Job Title,Stage,Tags,Notes\r\n\"Acme, Inc\",Engineer,rejected,\"[\"\"remote\"\",\"\"a,b\"\"]\",\"Line 1\nLine \"\"2\"\"\"\r\n"
            )
        val result = ApplicationCsv.map(table)
        assertEquals(emptyList<String>(), result.errors)
        assertEquals("Acme, Inc", result.rows.single().text("company"))
        assertEquals("closed", result.rows.single().text("status"))
        assertEquals(listOf("remote", "a,b"), result.rows.single().strings("tags"))
        assertEquals("Line 1\nLine \"2\"", result.rows.single().text("notes"))
    }

    @Test
    fun invalidDatesStagesAndMissingRequiredFields() {
        val result =
            ApplicationCsv.map(
                ApplicationCsv.parse(
                    "Company,Role,Stage,Stage Date\nA,B,interview,2026-02-30\nC,D,wrong,2026-01-01\n,Missing,wrong,not-a-date"
                )
            )
        assertEquals(2, result.errors.size)
        assertEquals(1, result.skipped.size)
        assertTrue(result.rows.isEmpty())
    }

    @Test
    fun explicitMappingAndBadContactDoNotDiscardApplication() {
        val result =
            ApplicationCsv.map(
                listOf(listOf("One", "Two", "Email"), listOf("A", "B", "bad")),
                listOf("company", "role", "contactEmail"),
            )
        assertEquals(1, result.rows.size)
        assertEquals(1, result.contactsSkipped)
        assertTrue(result.rows.single().objects("contacts").isEmpty())
    }

    @Test
    fun exportGuardsFormulaAndOwnImportRestoresIt() {
        val app =
            Application(
                buildJsonObject {
                    put("company", "  =SUM(1,2)")
                    put("role", "Engineer")
                    put("status", "saved")
                    put("appliedAt", "2026-10-18T00:00:00Z")
                    put("createdAt", "2026-10-18T00:00:00Z")
                    put("updatedAt", "2026-10-18T00:00:00Z")
                }
            )
        val exported = ApplicationCsv.export(listOf(app))
        assertTrue(exported.contains("\u0027  =SUM(1,2)"))
        assertEquals(
            "=SUM(1,2)",
            ApplicationCsv.map(ApplicationCsv.parse(exported)).rows.single().text("company"),
        )
    }

    @Test
    fun stagesAndNextStepUseCurrentStageAndLiveInterviews() {
        assertEquals("applied", Stages.next("saved"))
        assertNull(Stages.next("offer"))
        assertNull(Stages.next("closed"))
        val now = Instant.parse("2026-10-18T12:00:00Z")
        fun app(stage: String, extra: JsonObject = buildJsonObject {}) =
            Application(
                buildJsonObject {
                    put("status", stage)
                    put("appliedAt", "2026-10-01T12:00:00Z")
                    extra.forEach { (key, value) -> put(key, value) }
                }
            )
        assertEquals("closed", nextStep(app("closed"), now).kind)
        assertEquals("not-applied", nextStep(app("saved"), now).kind)
        assertEquals("no-reply", nextStep(app("applied"), now).kind)
        val activity =
            Json.parseToJsonElement(
                """[{"type":"stage","stage":"applied","at":"2026-10-17T12:00:00Z"},{"id":"i","type":"interview","at":"2026-10-18T11:30:00Z","durationMinutes":60,"kind":"technical"}]"""
            )
        assertEquals(
            "interview",
            nextStep(
                    app(
                        "applied",
                        buildJsonObject {
                            put("activity", activity)
                            put("followUpAt", "2026-10-17T12:00:00Z")
                        },
                    ),
                    now,
                )
                .kind,
        )
        assertEquals(
            "waiting",
            nextStep(
                    app(
                        "applied",
                        buildJsonObject {
                            put("activity", JsonArray(listOf(activity.jsonArray[0])))
                        },
                    ),
                    now,
                )
                .kind,
        )
    }

    @Test
    fun icsEscapesAndFoldsUtf8() {
        val app =
            Application(
                Json.parseToJsonElement(
                        """{"id":"a","company":"Acme; Co","role":"Engineer","activity":[{"id":"i","type":"interview","at":"2026-10-18T12:00:00Z","kind":"technical","durationMinutes":60,"notes":"你好你好你好你好你好你好你好你好你好你好你好你好你好你好你好你好你好你好你好你好"}]}"""
                    )
                    .jsonObject
            )
        val ics = ApplicationIcs.export(listOf(app), Instant.parse("2026-10-18T00:00:00Z"))
        assertTrue(ics.contains("Acme\\; Co"))
        assertTrue(ics.contains("DTEND:20261018T130000Z"))
        assertTrue(ics.split("\r\n").all { it.toByteArray(Charsets.UTF_8).size <= 75 })
    }
}
