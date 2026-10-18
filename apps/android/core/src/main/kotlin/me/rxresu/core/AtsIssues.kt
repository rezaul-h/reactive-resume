package me.rxresu.core

import kotlinx.serialization.json.*

/** The groups Check lists its rules in, in the web's order. */
val ATS_CATEGORIES = listOf("contact", "dates", "layout", "headings", "writing")

private val CATEGORY_OF =
    mapOf(
        "MISSING_NAME" to "contact",
        "MISSING_EMAIL" to "contact",
        "MALFORMED_EMAIL" to "contact",
        "MISSING_PHONE" to "contact",
        "MISSING_LOCATION" to "contact",
        "MALFORMED_URL" to "contact",
        "PICTURE_PRESENT" to "contact",
        "EMPTY_PERIOD" to "dates",
        "UNPARSEABLE_PERIOD" to "dates",
        "UNPARSEABLE_DATE" to "dates",
        "REVERSED_PERIOD" to "dates",
        "FUTURE_DATED_PERIOD" to "dates",
        "SECTION_MISSING_FROM_LAYOUT" to "layout",
        "NO_VISIBLE_EXPERIENCE" to "headings",
        "MISSING_EXPERIENCE_DESCRIPTION" to "writing",
        "NON_STANDARD_SECTION_TITLE" to "headings",
        "MULTI_COLUMN_PROSE_SECTION" to "layout",
        "PROSE_SECTION_IN_SIDEBAR" to "layout",
        "TWO_COLUMN_LAYOUT" to "layout",
        "SMALL_BODY_FONT" to "layout",
        "TIGHT_LINE_HEIGHT" to "layout",
        "TIGHT_PAGE_MARGINS" to "layout",
    )

/** Where a finding sits: the header (basics, picture), a section, or one entry of a section. */
data class IssueTarget(val sectionId: String?, val itemId: String? = null) {
    val header
        get() = sectionId == null
}

/**
 * One open `ats.lint` finding as Check shows it (apps/web/…/check/issues.ts): its number, what
 * fixes it in one step ([apply], with undo) or which field to edit ([basicsField] in Write,
 * otherwise a section Write can't edit yet).
 */
class AtsIssue(
    val key: String,
    val number: Int,
    val code: String,
    val category: String,
    val params: JsonObject,
    val target: IssueTarget?,
    /** Applies the one-step fix to resume data; null when the fix is editing the field. */
    val apply: ((JsonElement) -> JsonElement)?,
    /** "Keep" instead of "Ignore": the issue follows from a design choice. */
    val keep: Boolean,
    /** The Basics field (name, email, phone, location, website) Write edits; null for sections. */
    val basicsField: String?,
) {
    fun param(name: String) = params[name]?.jsonPrimitive?.contentOrNull.orEmpty()
}

class AtsReport(json: JsonObject) {
    val findings = json["findings"]?.jsonArray.orEmpty().map { it.jsonObject }
    val ignoredCount = json["ignored"]?.jsonArray?.size ?: 0
    val score = json["score"]?.jsonPrimitive?.int ?: 0
    val totalRules = json["totalRules"]?.jsonPrimitive?.int ?: 0
    val passedRules = json["passedRules"]?.jsonPrimitive?.int ?: 0
    /** category → (passed, total), only categories with rules that apply. */
    val categories: List<Triple<String, Int, Int>> = ATS_CATEGORIES.mapNotNull { category ->
        val entry =
            json["categories"]?.jsonObject?.get(category)?.jsonObject ?: return@mapNotNull null
        val total = entry["total"]?.jsonPrimitive?.int ?: 0
        if (total == 0) null else Triple(category, entry["passed"]?.jsonPrimitive?.int ?: 0, total)
    }
}

private val HAS_SCHEME = Regex("^[a-z][a-z\\d+.-]*:", RegexOption.IGNORE_CASE)

private fun sectionIdOf(tokens: List<String>, data: JsonElement): String? =
    when (tokens.getOrNull(0)) {
        "summary" -> "summary"
        "sections" -> tokens.getOrNull(1)
        "customSections" -> data.at("customSections", tokens.getOrNull(1) ?: "", "id").string
        else -> null
    }

private fun itemIdOf(tokens: List<String>, data: JsonElement): String? {
    val items = tokens.indexOf("items")
    if (items == -1 || items + 1 >= tokens.size) return null
    return data.at(tokens.subList(0, items + 2) + "id").string
}

fun issueTarget(pointer: String, data: JsonElement): IssueTarget? {
    val tokens = pointerTokens(pointer)
    if (tokens.firstOrNull() == "basics" || tokens.firstOrNull() == "picture")
        return IssueTarget(null)
    val section = sectionIdOf(tokens, data) ?: return null
    return IssueTarget(section, itemIdOf(tokens, data))
}

private fun pages(data: JsonElement) =
    data.at("metadata", "layout", "pages") as? JsonArray ?: JsonArray(emptyList())

private fun withPages(data: JsonElement, pages: List<JsonElement>) =
    data.with(listOf("metadata", "layout", "pages"), JsonArray(pages))

private fun page(main: List<String>, sidebar: List<String>, fullWidth: Boolean) = buildJsonObject {
    put("fullWidth", fullWidth)
    put("main", main.toJson())
    put("sidebar", sidebar.toJson())
}

/** The one-step fixes, as the web applies them. */
private fun fixFor(finding: JsonObject): ((JsonElement) -> JsonElement)? {
    val code = finding["code"]?.jsonPrimitive?.content
    val pointer = pointerTokens(finding["pointer"]?.jsonPrimitive?.content.orEmpty())
    val params = finding["params"]?.jsonObject ?: JsonObject(emptyMap())
    val value = params["value"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val section = params["section"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val minimum = params["minimum"] ?: JsonPrimitive(0)
    return when (code) {
        "MALFORMED_URL" ->
            if (HAS_SCHEME.containsMatchIn(value)) null
            else { data -> data.with(pointer, JsonPrimitive("https://$value")) }
        "PICTURE_PRESENT" -> { data ->
            data.with("picture", "hidden", value = true)
        }
        "SECTION_MISSING_FROM_LAYOUT" -> { data ->
            val all = pages(data)
            val first = all.firstOrNull()?.jsonObject
            if (first == null) withPages(data, listOf(page(listOf(section), emptyList(), false)))
            else
                withPages(
                    data,
                    listOf(
                        JsonObject(first + ("main" to (first["main"].strings + section).toJson()))
                    ) + all.drop(1),
                )
        }
        "NON_STANDARD_SECTION_TITLE" -> { data ->
            data.with(pointer, JsonPrimitive(""))
        }
        "MULTI_COLUMN_PROSE_SECTION" -> { data ->
            data.with(pointer, JsonPrimitive(1))
        }
        "PROSE_SECTION_IN_SIDEBAR" -> { data ->
            withPages(
                data,
                pages(data).map { element ->
                    val page = element.jsonObject
                    val sidebar = page["sidebar"].strings
                    if (section !in sidebar) page
                    else
                        JsonObject(
                            page +
                                mapOf(
                                    "sidebar" to (sidebar - section).toJson(),
                                    "main" to (page["main"].strings + section).toJson(),
                                )
                        )
                },
            )
        }
        "TWO_COLUMN_LAYOUT" -> { data ->
            withPages(
                data,
                pages(data).map { element ->
                    val page = element.jsonObject
                    val sidebar = page["sidebar"].strings
                    if (page["fullWidth"].bool == true || sidebar.isEmpty()) page
                    else page(page["main"].strings + sidebar, emptyList(), true)
                },
            )
        }
        "SMALL_BODY_FONT",
        "TIGHT_LINE_HEIGHT",
        "TIGHT_PAGE_MARGINS" -> { data ->
            data.with(pointer, minimum)
        }
        else -> null
    }
}

private val BASICS_FIELDS = setOf("name", "headline", "email", "phone", "location", "website")

/** The open findings as numbered issues, in the report's order (most severe first). */
fun buildIssues(report: AtsReport, data: JsonElement): List<AtsIssue> =
    report.findings.mapIndexed { index, finding ->
        val code = finding["code"]?.jsonPrimitive?.content.orEmpty()
        val pointer = finding["pointer"]?.jsonPrimitive?.content.orEmpty()
        val tokens = pointerTokens(pointer)
        val target = issueTarget(pointer, data)
        AtsIssue(
            key = finding["key"]?.jsonPrimitive?.content.orEmpty(),
            number = index + 1,
            code = code,
            category = CATEGORY_OF[code] ?: "layout",
            params = finding["params"]?.jsonObject ?: JsonObject(emptyMap()),
            target = target,
            apply = fixFor(finding),
            keep = code == "TWO_COLUMN_LAYOUT",
            basicsField =
                tokens.getOrNull(1)?.takeIf {
                    tokens.firstOrNull() == "basics" && it in BASICS_FIELDS
                },
        )
    }

/** `metadata.check`, created on first use, with [transform] applied. */
fun JsonElement.editCheck(field: String, transform: (List<String>) -> List<String>): JsonElement =
    edit(listOf("metadata", "check")) { check ->
        val current = check as? JsonObject ?: JsonObject(emptyMap())
        JsonObject(
            mapOf("ignored" to JsonArray(emptyList()), "hiddenTerms" to JsonArray(emptyList())) +
                current +
                (field to transform(current[field].strings).toJson())
        )
    }

/** The primary field each section's entries are titled by (web `describeEntry`). */
val ENTRY_TITLE_FIELDS =
    mapOf(
        "profiles" to "network",
        "experience" to "company",
        "education" to "school",
        "projects" to "name",
        "skills" to "name",
        "languages" to "language",
        "interests" to "name",
        "awards" to "title",
        "certifications" to "title",
        "publications" to "title",
        "volunteer" to "organization",
        "references" to "name",
    )

/** A section's type: built-in sections are their own type; custom ones carry it. */
fun sectionType(data: JsonElement, sectionId: String): String? =
    when {
        sectionId == "summary" -> "summary"
        data.at("sections", sectionId) != null -> sectionId
        else ->
            (data.at("customSections") as? JsonArray)
                ?.firstOrNull { it.at("id").string == sectionId }
                ?.at("type")
                .string
    }

/** The section object (summary, built-in or custom) for [sectionId]. */
fun sectionObject(data: JsonElement, sectionId: String): JsonElement? =
    when {
        sectionId == "summary" -> data.at("summary")
        data.at("sections", sectionId) != null -> data.at("sections", sectionId)
        else ->
            (data.at("customSections") as? JsonArray)?.firstOrNull {
                it.at("id").string == sectionId
            }
    }

/** The title the author gave an entry, or null. */
fun entryTitle(data: JsonElement, target: IssueTarget?): String? {
    val section = target?.sectionId ?: return null
    val item = target.itemId ?: return null
    val type = sectionType(data, section) ?: return null
    val entry =
        (sectionObject(data, section)?.at("items") as? JsonArray)?.firstOrNull {
            it.at("id").string == item
        }
    return entry?.at(ENTRY_TITLE_FIELDS[type] ?: "name").string?.takeIf { it.isNotBlank() }
}
