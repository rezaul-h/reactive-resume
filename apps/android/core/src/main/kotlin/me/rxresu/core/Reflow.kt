package me.rxresu.core

import kotlinx.serialization.json.*

/**
 * The public resume as readable text. Port of web `features/resume/public/{reflow.ts,
 * resume-reflow.tsx}`: section order comes from native-core `resume.semanticTree`, the entry shapes
 * from the web's SHAPES table.
 */
data class ReflowSection(val sectionId: String, val itemIds: List<String>)

data class ReflowLink(val url: String, val label: String)

data class ReflowRole(val position: String, val period: String, val html: String)

data class ReflowEntry(
    val title: String,
    val detail: String,
    val link: ReflowLink?,
    val keywords: String,
    val phone: String,
    val html: String,
    val roles: List<ReflowRole>,
)

data class ReflowBlock(val sectionId: String, val entries: List<ReflowEntry>)

/** [kind] is `email`, `phone`, `web` or `custom`; [href] null when not a safe tap target. */
data class ReflowContact(val kind: String, val label: String, val href: String?)

private data class Shape(
    val title: List<String>,
    val subtitle: List<String>,
    val meta: List<String>,
)

private val SHAPES =
    mapOf(
        "experience" to
            Shape(listOf("position", "company"), listOf("company"), listOf("period", "location")),
        "education" to
            Shape(
                listOf("school"),
                listOf("degree", "area", "grade"),
                listOf("period", "location"),
            ),
        "projects" to Shape(listOf("name"), emptyList(), listOf("period")),
        "skills" to Shape(listOf("name"), listOf("proficiency"), emptyList()),
        "languages" to Shape(listOf("language"), listOf("fluency"), emptyList()),
        "interests" to Shape(listOf("name"), emptyList(), emptyList()),
        "awards" to Shape(listOf("title"), listOf("awarder"), listOf("date")),
        "certifications" to Shape(listOf("title"), listOf("issuer"), listOf("date")),
        "publications" to Shape(listOf("title"), listOf("publisher"), listOf("date")),
        "volunteer" to Shape(listOf("organization"), emptyList(), listOf("period", "location")),
        "references" to Shape(listOf("name"), listOf("position"), emptyList()),
        "profiles" to Shape(listOf("network"), listOf("username"), emptyList()),
        "summary" to Shape(emptyList(), emptyList(), emptyList()),
        "cover-letter" to Shape(emptyList(), emptyList(), emptyList()),
    )

private val WEB = Regex("^https?:", RegexOption.IGNORE_CASE)
private val SAFE = Regex("^(https?:|mailto:|tel:)", RegexOption.IGNORE_CASE)
private val SCHEME = Regex("^https?://", RegexOption.IGNORE_CASE)

private fun JsonElement?.trimmed(field: String) = (this.at(field).string ?: "").trim()

object Reflow {
    /** Every `section` node with its printed item ids, in tree order. */
    fun collect(
        node: JsonElement?,
        into: MutableList<ReflowSection> = mutableListOf(),
    ): List<ReflowSection> {
        val children = node.at("children") as? JsonArray ?: JsonArray(emptyList())
        val id = node.at("id").string
        if (node.at("kind").string == "section" && id != null) {
            val items = mutableListOf<String>()
            fun find(child: JsonElement) {
                val childId = child.at("id").string
                if (child.at("kind").string == "item" && childId != null) items += childId
                else (child.at("children") as? JsonArray)?.forEach(::find)
            }
            children.forEach(::find)
            into += ReflowSection(id, items)
        } else children.forEach { collect(it, into) }
        return into
    }

    private fun sectionOf(data: JsonObject, sectionId: String): Pair<String, List<JsonObject>>? {
        if (sectionId == "summary")
            return "summary" to
                listOf(
                    buildJsonObject {
                        put("id", "content")
                        put("content", data.at("summary", "content") ?: JsonPrimitive(""))
                    }
                )
        (data.at("sections", sectionId) as? JsonObject)?.let { section ->
            return sectionId to section.items()
        }
        val custom =
            (data["customSections"] as? JsonArray)?.firstOrNull { it.at("id").string == sectionId }
                ?: return null
        return (custom.at("type").string ?: "projects") to (custom as JsonObject).items()
    }

    private fun JsonObject.items() =
        (this["items"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

    /** Sections in print order, each with the entries it prints; empty ones left out. */
    fun blocks(data: JsonObject, order: List<ReflowSection>): List<ReflowBlock> =
        order.mapNotNull { (sectionId, itemIds) ->
            val (type, items) = sectionOf(data, sectionId) ?: return@mapNotNull null
            val entries =
                if (itemIds.isNotEmpty())
                    itemIds.mapNotNull { id -> items.find { it.at("id").string == id } }
                else items.filter { it.at("hidden").bool != true }
            if (entries.isEmpty()) null else ReflowBlock(sectionId, entries.map { entry(type, it) })
        }

    fun entry(type: String, entry: JsonObject): ReflowEntry {
        val shape = SHAPES[type] ?: SHAPES.getValue("projects")
        val roles =
            (entry["roles"] as? JsonArray).orEmpty().filter { it.trimmed("position").isNotEmpty() }
        val repeatedPosition =
            type == "experience" &&
                roles.any { it.trimmed("position") == entry.trimmed("position") }
        val title =
            shape.title
                .filter { !repeatedPosition || it != "position" }
                .map { entry.trimmed(it) }
                .firstOrNull { it.isNotEmpty() }
                .orEmpty()
        val subtitle =
            ((if (type == "experience" && entry.trimmed("position").isNotEmpty()) listOf("company")
                else emptyList()) + shape.subtitle.filter { it != "company" })
                .map { entry.trimmed(it) }
                .filter { it.isNotEmpty() && it != title }
        val meta = shape.meta.map { entry.trimmed(it) }.filter { it.isNotEmpty() }
        val url = entry.at("url").string ?: entry.at("website", "url").string
        val label = entry.at("website", "label").string
        return ReflowEntry(
            title = title,
            detail = (subtitle + meta).joinToString(" · "),
            link =
                url?.takeIf { WEB.containsMatchIn(it) }
                    ?.let {
                        ReflowLink(
                            it,
                            label?.takeIf { l -> l.isNotEmpty() } ?: it.replace(SCHEME, ""),
                        )
                    },
            keywords = entry.at("keywords").strings.filter { it.isNotEmpty() }.joinToString(", "),
            phone = if (type == "references") entry.trimmed("phone") else "",
            html = entry.trimmed("content").ifEmpty { entry.trimmed("description") },
            roles =
                roles.map {
                    ReflowRole(
                        it.trimmed("position"),
                        it.trimmed("period"),
                        it.trimmed("description"),
                    )
                },
        )
    }

    fun contacts(basics: JsonElement?): List<ReflowContact> = buildList {
        val email = basics.at("email").string.orEmpty()
        val phone = basics.at("phone").string.orEmpty()
        val site = basics.at("website", "url").string.orEmpty()
        if (email.isNotEmpty()) add(ReflowContact("email", email, "mailto:$email"))
        if (phone.isNotEmpty())
            add(ReflowContact("phone", phone, "tel:" + phone.replace(Regex("\\s+"), "")))
        if (WEB.containsMatchIn(site))
            add(
                ReflowContact(
                    "web",
                    basics.at("website", "label").string?.takeIf { it.isNotEmpty() }
                        ?: site.replace(SCHEME, ""),
                    site,
                )
            )
        (basics.at("customFields") as? JsonArray).orEmpty().forEach { field ->
            val text = field.at("text").string.orEmpty()
            val link = field.at("link").string.orEmpty()
            if (text.isNotEmpty())
                add(ReflowContact("custom", text, link.takeIf { SAFE.containsMatchIn(it) }))
        }
    }
}
