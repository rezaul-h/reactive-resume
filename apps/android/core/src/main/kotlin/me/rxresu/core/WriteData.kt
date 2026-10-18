package me.rxresu.core

import java.util.UUID
import kotlinx.serialization.json.*

/** Resume Write operations preserve unknown fields and address array members by stable ID. */
object WriteData {
    val types =
        listOf(
            "profiles",
            "experience",
            "education",
            "projects",
            "skills",
            "languages",
            "interests",
            "awards",
            "certifications",
            "publications",
            "volunteer",
            "references",
        )
    val fields =
        mapOf(
            "profiles" to listOf("network", "username", "website", "icon", "iconColor"),
            "experience" to
                listOf(
                    "position",
                    "company",
                    "location",
                    "period",
                    "website",
                    "description",
                    "roles",
                ),
            "education" to
                listOf(
                    "school",
                    "degree",
                    "area",
                    "grade",
                    "location",
                    "period",
                    "website",
                    "description",
                ),
            "projects" to listOf("name", "period", "website", "description"),
            "skills" to listOf("name", "proficiency", "keywords", "level", "icon", "iconColor"),
            "languages" to listOf("language", "fluency", "level"),
            "interests" to listOf("name", "keywords", "icon", "iconColor"),
            "awards" to listOf("title", "awarder", "date", "website", "description"),
            "certifications" to listOf("title", "issuer", "date", "website", "description"),
            "publications" to listOf("title", "publisher", "date", "website", "description"),
            "volunteer" to listOf("organization", "location", "period", "website", "description"),
            "references" to listOf("name", "position", "phone", "website", "description"),
            "summary" to listOf("content"),
            "cover-letter" to listOf("recipient", "content"),
            "role" to listOf("position", "period", "description"),
        )
    val primary =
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

    fun id() = UUID.randomUUID().toString()

    fun dates() = buildJsonObject {
        put("start", JsonNull)
        put("end", JsonNull)
        put("present", false)
    }

    fun entry(type: String): JsonObject = buildJsonObject {
        put("id", id())
        if (type != "role") put("hidden", false)
        fields.getValue(type).forEach { key ->
            put(
                key,
                when (key) {
                    "website" ->
                        buildJsonObject {
                            put("url", "")
                            put("label", "")
                            put("inlineLink", false)
                        }
                    "keywords",
                    "roles" -> JsonArray(emptyList())
                    "level" -> JsonPrimitive(0)
                    else -> JsonPrimitive("")
                },
            )
            if (key == "period" || key == "date") put("dates", dates())
        }
    }

    fun get(data: JsonElement, path: List<String>): JsonElement? {
        if (path.isEmpty()) return data
        val next =
            when (data) {
                is JsonObject -> data[path.first()]
                is JsonArray ->
                    data.firstOrNull { (it as? JsonObject)?.writeText("id") == path.first() }
                        ?: path.first().toIntOrNull()?.let { data.getOrNull(it) }
                else -> null
            } ?: return null
        return get(next, path.drop(1))
    }

    /** No resurrection if an external update deleted an addressed item. */
    fun edit(
        data: JsonElement,
        path: List<String>,
        change: (JsonElement) -> JsonElement,
    ): JsonElement {
        if (path.isEmpty()) return change(data)
        val key = path.first()
        return when (data) {
            is JsonObject ->
                JsonObject(data + (key to edit(data[key] ?: JsonNull, path.drop(1), change)))
            is JsonArray -> {
                val selected =
                    data
                        .indexOfFirst { (it as? JsonObject)?.writeText("id") == key }
                        .takeIf { it >= 0 } ?: key.toIntOrNull()
                JsonArray(
                    data.mapIndexed { index, value ->
                        if (index == selected) edit(value, path.drop(1), change) else value
                    }
                )
            }
            else -> data
        }
    }

    fun set(data: JsonElement, path: List<String>, value: JsonElement) = edit(data, path) { value }

    fun sectionPath(id: String) =
        when (id) {
            "summary" -> listOf("summary")
            in types -> listOf("sections", id)
            else -> listOf("customSections", id)
        }

    fun section(data: JsonElement, id: String) = get(data, sectionPath(id)) as? JsonObject

    fun type(data: JsonElement, id: String) =
        if (id == "summary" || id in types) id else section(data, id)?.writeText("type").orEmpty()

    data class Row(val id: String, val page: Int, val column: String)

    fun outline(data: JsonElement, added: Set<String> = emptySet()): List<Row> {
        val candidates =
            listOf("summary") +
                types +
                ((get(data, listOf("customSections")) as? JsonArray)?.map {
                    it.jsonObject.writeText("id")
                } ?: emptyList())
        fun inUse(id: String): Boolean {
            val value = section(data, id) ?: return false
            return id in added ||
                id !in types && id != "summary" ||
                if (id == "summary") value.writeText("content").isNotBlank()
                else (value["items"] as? JsonArray)?.isNotEmpty() == true
        }
        val rows = mutableListOf<Row>()
        val placed = mutableSetOf<String>()
        val pages =
            get(data, listOf("metadata", "layout", "pages")) as? JsonArray ?: JsonArray(emptyList())
        pages.forEachIndexed { index, page ->
            listOf("main", "sidebar").forEach { column ->
                (page.jsonObject[column] as? JsonArray)?.forEach {
                    val id = it.jsonPrimitive.content
                    if (placed.add(id) && inUse(id)) rows += Row(id, index, column)
                }
            }
        }
        candidates
            .filter { it !in placed && inUse(it) }
            .forEach { rows += Row(it, (pages.size - 1).coerceAtLeast(0), "main") }
        return rows
    }

    fun place(data: JsonElement, id: String): JsonElement {
        val path = listOf("metadata", "layout", "pages")
        val pages = get(data, path) as? JsonArray ?: JsonArray(emptyList())
        if (
            pages.any { page ->
                listOf("main", "sidebar").any { column ->
                    (page.jsonObject[column] as? JsonArray)?.contains(JsonPrimitive(id)) == true
                }
            }
        )
            return data
        val list = pages.toMutableList()
        if (list.isEmpty())
            list += buildJsonObject {
                put("fullWidth", false)
                put("main", JsonArray(emptyList()))
                put("sidebar", JsonArray(emptyList()))
            }
        val last = list.last().jsonObject
        list[list.lastIndex] =
            JsonObject(
                last +
                    ("main" to
                        JsonArray((last["main"] as? JsonArray).orEmpty() + JsonPrimitive(id)))
            )
        return set(data, path, JsonArray(list))
    }

    fun moveSection(data: JsonElement, id: String, target: Row, down: Boolean): JsonElement {
        if (id == target.id) return data
        val path = listOf("metadata", "layout", "pages")
        val placed = place(place(data, target.id), id)
        val pages =
            (get(placed, path) as JsonArray)
                .map { page ->
                    JsonObject(
                        page.jsonObject.mapValues { (key, value) ->
                            if (key in listOf("main", "sidebar"))
                                JsonArray(value.jsonArray.filter { it.jsonPrimitive.content != id })
                            else value
                        }
                    )
                }
                .toMutableList()
        val page = pages.getOrNull(target.page) ?: return data
        val column = page.getValue(target.column).jsonArray.toMutableList()
        val index = column.indexOf(JsonPrimitive(target.id))
        column.add(if (index < 0) column.size else index + if (down) 1 else 0, JsonPrimitive(id))
        pages[target.page] = JsonObject(page + (target.column to JsonArray(column)))
        return set(placed, path, JsonArray(pages))
    }

    fun add(
        data: JsonElement,
        type: String,
        custom: Boolean,
        title: String,
    ): Pair<JsonElement, String> {
        val item = entry(type)
        val id = if (custom) id() else type
        var next = data
        if (custom) {
            val section = buildJsonObject {
                put("id", id)
                put("type", type)
                put("title", title)
                put("icon", "")
                put("columns", 1)
                put("hidden", false)
                put("showHeading", true)
                put("keepTogether", false)
                put("startOnNewPage", false)
                put("items", JsonArray(listOf(item)))
            }
            next =
                edit(next, listOf("customSections")) {
                    JsonArray((it as? JsonArray).orEmpty() + section)
                }
        } else {
            next = set(next, sectionPath(id) + "hidden", JsonPrimitive(false))
            if (type != "summary")
                next = edit(next, sectionPath(id) + "items") { JsonArray(it.jsonArray + item) }
        }
        return place(next, id) to id
    }

    fun moveItem(array: JsonElement, id: String, delta: Int): JsonElement {
        val items = (array as? JsonArray)?.toMutableList() ?: return array
        val index = items.indexOfFirst { it.jsonObject.writeText("id") == id }
        val target = index + delta
        if (index < 0 || target !in items.indices) return array
        items.add(target, items.removeAt(index))
        return JsonArray(items)
    }
}

fun JsonObject.writeText(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

fun JsonObject.flag(key: String, default: Boolean = false) =
    (this[key] as? JsonPrimitive)?.booleanOrNull ?: default
