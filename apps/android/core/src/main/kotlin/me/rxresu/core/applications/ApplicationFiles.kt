package me.rxresu.core.applications

import java.time.*
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.*

/** Spreadsheet-compatible CSV, preserving embedded newlines, quotes and Unicode. */
object ApplicationCsv {
    val fields =
        listOf(
            "company",
            "role",
            "status",
            "stageEnteredAt",
            "location",
            "salary",
            "source",
            "sourceUrl",
            "jobDescription",
            "postingSource",
            "notes",
            "tags",
            "contactName",
            "contactRole",
            "contactType",
            "contactEmail",
            "contactPhone",
            "archived",
        )
    private val aliases =
        mapOf(
            "employer" to "company",
            "organization" to "company",
            "title" to "role",
            "position" to "role",
            "job title" to "role",
            "stage" to "status",
            "applied date" to "stageEnteredAt",
            "stage date" to "stageEnteredAt",
            "stage entered at" to "stageEnteredAt",
            "salary range" to "salary",
            "compensation" to "salary",
            "note" to "notes",
            "url" to "sourceUrl",
            "link" to "sourceUrl",
            "job url" to "sourceUrl",
            "job posting" to "sourceUrl",
            "job description" to "jobDescription",
            "posting source" to "postingSource",
            "contact name" to "contactName",
            "contact role" to "contactRole",
            "contact type" to "contactType",
            "contact email" to "contactEmail",
            "contact phone" to "contactPhone",
        ) + fields.associateBy { it.lowercase() }

    fun autoMap(headers: List<String>) = headers.map { aliases[it.trim().lowercase()] }

    fun parse(input: String): List<List<String>> {
        val text = input.removePrefix("\uFEFF")
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val field = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (quoted) {
                if (c == '"') {
                    if (text.getOrNull(i + 1) == '"') {
                        field.append(c)
                        i++
                    } else quoted = false
                } else field.append(c)
            } else
                when (c) {
                    '"' -> quoted = true
                    ',' -> {
                        row.add(field.toString())
                        field.clear()
                    }
                    '\r',
                    '\n' -> {
                        if (c == '\r' && text.getOrNull(i + 1) == '\n') i++
                        row.add(field.toString())
                        rows.add(row)
                        row = mutableListOf()
                        field.clear()
                    }
                    else -> field.append(c)
                }
            i++
        }
        require(!quoted) { "Unclosed quoted CSV field." }
        if (field.isNotEmpty() || row.isNotEmpty()) {
            row.add(field.toString())
            rows.add(row)
        }
        return rows.filter { r -> r.any { it.isNotBlank() } }
    }

    data class Mapping(
        val rows: List<JsonObject>,
        val skipped: List<List<String>>,
        val errors: List<String>,
        val contactsSkipped: Int,
    )

    fun map(
        table: List<List<String>>,
        mapping: List<String?> = autoMap(table.firstOrNull().orEmpty()),
    ): Mapping {
        val rows = mutableListOf<JsonObject>()
        val skipped = mutableListOf<List<String>>()
        val errors = mutableListOf<String>()
        var contactsSkipped = 0
        val own =
            table
                .firstOrNull()
                .orEmpty()
                .containsAll(listOf("Stage History", "Timeline", "Created At", "Updated At"))
        table.drop(1).forEachIndexed { index, row ->
            val rowErrors = mutableListOf<String>()
            val record = linkedMapOf<String, JsonElement>()
            mapping.forEachIndexed { column, key ->
                var value = row.getOrNull(column).orEmpty()
                if (own && value.startsWith("\u0027") && formula(value.drop(1)))
                    value = value.drop(1)
                value = value.trim()
                if (key != null && value.isNotEmpty()) {
                    when (key) {
                        "tags" ->
                            record[key] =
                                runCatching {
                                    Json.parseToJsonElement(value).jsonArray.also { tags ->
                                        require(tags.all { it is JsonPrimitive && it.isString })
                                    }
                                }
                                    .getOrElse {
                                        JsonArray(
                                            value
                                                .split(Regex("[;,|]"))
                                                .map { JsonPrimitive(it.trim()) }
                                                .filter { it.content.isNotBlank() }
                                        )
                                    }
                        "status" -> {
                            val stage =
                                if (value.lowercase() == "rejected") "closed" else value.lowercase()
                            record[key] = JsonPrimitive(stage)
                            if (stage !in Stages.all)
                                rowErrors.add("Row ${index + 2}: invalid stage")
                        }
                        "stageEnteredAt" -> {
                            if (
                                runCatching { LocalDate.parse(value).toString() == value }
                                    .getOrDefault(false)
                            )
                                record[key] = JsonPrimitive(value)
                            else rowErrors.add("Row ${index + 2}: invalid stage date")
                        }
                        "postingSource" -> runCatching {
                                val source = Json.parseToJsonElement(value).jsonObject
                                require(
                                    source.text("method") in
                                        listOf("paste", "builtin", "firecrawl", "tavily", "exa") &&
                                        source.text("format") in listOf("text", "markdown") &&
                                        source["truncated"]?.jsonPrimitive?.booleanOrNull != null &&
                                        source.text("completeness") in
                                            listOf("unknown", "incomplete")
                                )
                                record[key] = source
                            }
                                .onFailure {
                                    rowErrors.add("Row ${index + 2}: invalid posting source")
                                }
                        "jobDescription" -> record[key] = JsonPrimitive(value.take(20_000))
                        else -> record[key] = JsonPrimitive(value)
                    }
                }
            }
            if (record["company"] == null || record["role"] == null) {
                skipped.add(row)
                return@forEachIndexed
            }
            if (rowErrors.isNotEmpty()) {
                errors.addAll(rowErrors)
                return@forEachIndexed
            }
            val contact = buildJsonObject {
                listOf("name", "role", "type", "email", "phone").forEach { field ->
                    put(
                        field,
                        record.remove("contact" + field.replaceFirstChar { it.uppercase() })
                            ?: JsonPrimitive(""),
                    )
                }
            }
            if (contact.values.any { it.jsonPrimitive.content.isNotBlank() }) {
                if (
                    contact.text("name").isBlank() ||
                        (contact.text("email").isNotBlank() &&
                            !contact.text("email").matches(Regex("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")))
                )
                    contactsSkipped++
                else record["contacts"] = JsonArray(listOf(contact))
            }
            if (record.remove("archived")?.jsonPrimitive?.content?.lowercase() == "true")
                record["status"] = JsonPrimitive("closed")
            rows.add(JsonObject(record))
        }
        return Mapping(rows, skipped, errors, contactsSkipped)
    }

    private fun formula(value: String) =
        value.startsWith("\t") ||
            value.startsWith("\r") ||
            value.startsWith("\n") ||
            value.trimStart { it.isWhitespace() || it.isISOControl() }.firstOrNull() in
                listOf('=', '+', '-', '@', '＝', '＋', '－', '＠')

    private fun cell(value: String): String {
        val safe = if (formula(value)) "\u0027$value" else value
        return "\"${safe.replace("\"", "\"\"")}\""
    }

    fun rows(headers: List<String>, rows: List<List<String>>) =
        (listOf(headers) + rows).joinToString("\r\n", postfix = "\r\n") {
            it.joinToString(",", transform = ::cell)
        }

    fun export(apps: List<Application>): String {
        val headers =
            listOf(
                "Company",
                "Role",
                "Stage",
                "Stage Date",
                "Application Date",
                "Location",
                "Salary",
                "Source",
                "URL",
                "Job Description",
                "Posting Source",
                "Tags",
                "Contacts",
                "Notes",
                "Closed Reason",
                "Stage History",
                "Timeline",
                "Created At",
                "Updated At",
            )
        return "\uFEFF" +
            rows(
                headers,
                apps.map { a ->
                    listOf(
                        a.company,
                        a.role,
                        a.status,
                        a.stageEntries()
                            .lastOrNull { it.text("stage") == a.status }
                            ?.text("at")
                            ?.take(10)
                            .orEmpty(),
                        a.text("appliedAt").take(10),
                        a.text("location"),
                        a.text("salary"),
                        a.text("source"),
                        a.text("sourceUrl"),
                        a.text("jobDescription"),
                        a.data["postingSource"]
                            ?.takeUnless { it == JsonNull }
                            ?.toString()
                            .orEmpty(),
                        if (a.tags.isEmpty()) ""
                        else JsonArray(a.tags.map(::JsonPrimitive)).toString(),
                        a.contacts.joinToString("\n") { contact ->
                            val details =
                                listOf(contact.text("role"), contact.text("type"))
                                    .filter(String::isNotBlank)
                                    .joinToString(", ")
                            contact.text("name") + if (details.isBlank()) "" else " ($details)"
                        },
                        a.text("notes"),
                        a.text("closedReason"),
                        a.stageEntries().joinToString(" → ") {
                            "${it.text("stage")} (${it.text("at").take(10)})"
                        },
                        a.activity
                            .sortedBy { it.text("at") }
                            .joinToString("\n") { entry ->
                                val description =
                                    entry.text("text").ifBlank {
                                        entry.text("stage").ifBlank {
                                            entry.text("kind") +
                                                " interview (" +
                                                entry.text("at") +
                                                ")"
                                        }
                                    }
                                "${entry.text("at").take(10)}: $description"
                            },
                        a.text("createdAt"),
                        a.text("updatedAt"),
                    )
                },
            )
    }
}

object ApplicationIcs {
    private fun escape(value: String) =
        value
            .replace("\\", "\\\\")
            .replace(";", "\\;")
            .replace(",", "\\,")
            .replace("\r\n", "\\n")
            .replace("\n", "\\n")

    private fun stamp(value: Instant) =
        DateTimeFormatter.ofPattern("yyyyMMdd\u0027T\u0027HHmmss\u0027Z\u0027")
            .withZone(ZoneOffset.UTC)
            .format(value)

    // RFC 5545 folding counts UTF-8 octets without splitting a Unicode code point.
    private fun fold(value: String): String {
        val out = StringBuilder()
        var bytes = 0
        value.codePoints().forEach { point ->
            val s = String(Character.toChars(point))
            val count = s.toByteArray(Charsets.UTF_8).size
            if (bytes + count > 75) {
                out.append("\r\n ")
                bytes = 1
            }
            out.append(s)
            bytes += count
        }
        return out.toString()
    }

    fun export(apps: List<Application>, now: Instant = Instant.now()): String {
        val lines =
            mutableListOf(
                "BEGIN:VCALENDAR",
                "VERSION:2.0",
                "PRODID:-//Reactive Resume//Applications//EN",
                "CALSCALE:GREGORIAN",
            )
        apps.forEach { app ->
            val events =
                app.events() +
                    listOfNotNull(
                        instant(app.text("followUpAt"))?.let {
                            buildJsonObject {
                                put("id", app.id + "-follow-up")
                                put("at", it.toString())
                                put("kind", "Follow up")
                                put("durationMinutes", 15)
                                put("notes", app.text("followUpNote"))
                            }
                        }
                    )
            events.forEach event@{ event ->
                val at = instant(event.text("at")) ?: return@event
                lines +=
                    listOf(
                        "BEGIN:VEVENT",
                        "UID:${escape(event.text("id"))}@reactive-resume",
                        "DTSTAMP:${stamp(now)}",
                        "DTSTART:${stamp(at)}",
                        "DTEND:${stamp(at.plusSeconds((event.text("durationMinutes").toLongOrNull() ?: 60) * 60))}",
                        "SUMMARY:${escape("${app.company} · ${app.role} · ${event.text("kind")}")}",
                        "LOCATION:${escape(event.text("location"))}",
                        "DESCRIPTION:${escape(event.text("notes"))}",
                        "END:VEVENT",
                    )
            }
        }
        lines.add("END:VCALENDAR")
        return lines.joinToString("\r\n", postfix = "\r\n", transform = ::fold)
    }
}
