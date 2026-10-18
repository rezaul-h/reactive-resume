package me.rxresu.core

import kotlinx.serialization.json.*

/** The value at [path] (object keys and array indexes), or null. */
fun JsonElement?.at(vararg path: String): JsonElement? = at(path.asList())

fun JsonElement?.at(path: List<String>): JsonElement? =
    path.fold(this as JsonElement?) { node, token ->
        when (node) {
            is JsonObject -> node[token]
            is JsonArray -> token.toIntOrNull()?.let { node.getOrNull(it) }
            else -> null
        }
    }

/** A copy with [path] replaced by [transform] of its old value; missing objects are created. */
fun JsonElement.edit(path: List<String>, transform: (JsonElement?) -> JsonElement): JsonElement {
    if (path.isEmpty()) return transform(this)
    val head = path.first()
    val rest = path.drop(1)
    return when (this) {
        is JsonArray -> {
            val index = head.toIntOrNull() ?: return this
            if (index !in indices) return this
            JsonArray(toMutableList().also { it[index] = it[index].edit(rest, transform) })
        }
        is JsonObject ->
            JsonObject(
                this + (head to (this[head] ?: JsonObject(emptyMap())).edit(rest, transform))
            )
        else -> JsonObject(mapOf(head to JsonObject(emptyMap()).edit(rest, transform)))
    }
}

fun JsonElement.with(path: List<String>, value: JsonElement) = edit(path) { value }

fun JsonElement.with(vararg path: String, value: JsonElement) = with(path.asList(), value)

fun JsonElement.with(vararg path: String, value: String) = with(path.asList(), JsonPrimitive(value))

fun JsonElement.with(vararg path: String, value: Number) = with(path.asList(), JsonPrimitive(value))

fun JsonElement.with(vararg path: String, value: Boolean) =
    with(path.asList(), JsonPrimitive(value))

/** RFC 6901 pointer tokens: `/sections/experience/items/0` → `[sections, experience, items, 0]`. */
fun pointerTokens(pointer: String): List<String> =
    pointer.split("/").drop(1).map { it.replace("~1", "/").replace("~0", "~") }

val JsonElement?.string: String?
    get() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

val JsonElement?.number: Double?
    get() = (this as? JsonPrimitive)?.doubleOrNull

val JsonElement?.bool: Boolean?
    get() = (this as? JsonPrimitive)?.booleanOrNull

val JsonElement?.strings: List<String>
    get() = (this as? JsonArray)?.mapNotNull { it.string }.orEmpty()

fun List<String>.toJson() = JsonArray(map(::JsonPrimitive))
