package me.rxresu.core.agent

import kotlinx.serialization.json.*

/** One server-sent event. Comments and keepalives never become events. */
data class SseEvent(val event: String, val data: String)

/**
 * Incremental SSE framing (WHATWG event-stream rules): text may arrive split anywhere, including
 * inside a line or between `\r` and `\n`.
 */
class SseParser(private val onEvent: (SseEvent) -> Unit) {
    private val line = StringBuilder()
    private val data = StringBuilder()
    private var hasData = false
    private var event = ""
    private var afterCr = false
    private var sawField = false
    internal val isEmpty: Boolean
        get() = !sawField && line.isEmpty()

    fun feed(text: String) {
        for (char in text) {
            if (afterCr) {
                afterCr = false
                if (char == '\n') continue
            }
            when (char) {
                '\r' -> {
                    afterCr = true
                    endLine()
                }
                '\n' -> endLine()
                else -> line.append(char)
            }
        }
    }

    private fun endLine() {
        val text = line.toString()
        line.clear()
        if (text.isEmpty()) {
            if (hasData) onEvent(SseEvent(event.ifEmpty { "message" }, data.toString()))
            data.clear()
            hasData = false
            event = ""
            return
        }
        if (text.startsWith(':')) return
        sawField = true
        val colon = text.indexOf(':')
        val field = if (colon < 0) text else text.substring(0, colon)
        val value =
            if (colon < 0) ""
            else text.substring(colon + 1).let { if (it.startsWith(' ')) it.drop(1) else it }
        when (field) {
            "event" -> event = value
            "data" -> {
                if (hasData) data.append('\n')
                data.append(value)
                hasData = true
            }
        }
    }
}

/** What the agent stream delivers after both framing layers are removed. */
sealed interface AgentEvent {
    /** One AI SDK UI-message chunk, dispatched by its `type`; unknown fields are kept. */
    data class Chunk(val value: JsonObject) : AgentEvent

    /** The server's terminal `done` event (or the inner `[DONE]`). */
    data object Done : AgentEvent

    /** The server's terminal `error` event: an API error envelope, when it sent one. */
    data class Failed(val code: String?, val message: String?) : AgentEvent
}

/**
 * Two layers: outer oRPC SSE (`message` / `done` / `error`) whose `message` data is a JSON string
 * of inner AI SDK SSE bytes, themselves `data: {json}` frames ending with `data: [DONE]`.
 */
class AgentStreamParser(private val onEvent: (AgentEvent) -> Unit) {
    private var finished = false
    private val inner = SseParser { frame ->
        if (finished) return@SseParser
        val text = frame.data.trim()
        if (text == "[DONE]") {
            finish(AgentEvent.Done)
            return@SseParser
        }
        val value = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject
        // Malformed frames are dropped, like the web.
        if (value != null && value["type"] is JsonPrimitive) onEvent(AgentEvent.Chunk(value))
    }
    private val outer = SseParser { frame ->
        if (finished) return@SseParser
        when (frame.event) {
            "message" -> {
                val payload =
                    runCatching { Json.parseToJsonElement(frame.data) }.getOrNull()
                        as? JsonPrimitive
                if (payload?.isString == true) inner.feed(payload.content)
            }
            "done" -> finish(AgentEvent.Done)
            "error" -> {
                val body = runCatching { Json.parseToJsonElement(frame.data) }.getOrNull()
                val envelope = body as? JsonObject
                finish(
                    AgentEvent.Failed(
                        envelope?.string("code"),
                        envelope?.string("message") ?: (body as? JsonPrimitive)?.contentOrNull,
                    )
                )
            }
        }
    }

    val isFinished
        get() = finished

    fun feed(text: String) = outer.feed(text)

    /** Empty EOF is valid only when resuming an inactive run, never after partial data. */
    fun endOfInput(allowEmptyResume: Boolean = false) {
        if (!finished)
            finish(if (allowEmptyResume && outer.isEmpty) AgentEvent.Done else StreamInterrupted)
    }

    private fun finish(event: AgentEvent) {
        finished = true
        onEvent(event)
    }
}

internal fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

/**
 * Builds one assistant UI message from chunks, mirroring the AI SDK's `processUIMessageStream`
 * (text/reasoning by id, tools by toolCallId, sources/files/data parts, metadata). Unknown chunk
 * types are ignored; unknown fields on known parts are preserved.
 */
class UiMessageBuilder(base: JsonObject? = null, id: String = "") {
    var id: String = base?.string("id") ?: id
        private set

    private val parts: MutableList<JsonObject> =
        base?.get("parts")?.jsonArray?.mapNotNull { it as? JsonObject }?.toMutableList()
            ?: mutableListOf()
    private var metadata: JsonObject? = base?.get("metadata") as? JsonObject
    private val activeText = mutableMapOf<String, Int>()
    private val activeReasoning = mutableMapOf<String, Int>()
    private val partialInput = mutableMapOf<String, StringBuilder>()

    /** An error chunk's text, if the reply reported one. */
    var errorText: String? = null
        private set

    var finishReason: String? = null
        private set

    fun message(): JsonObject = buildJsonObject {
        put("id", id)
        put("role", "assistant")
        put("parts", JsonArray(parts.toList()))
        metadata?.let { put("metadata", it) }
    }

    fun apply(chunk: JsonObject) {
        val type = chunk.string("type") ?: return
        when (type) {
            "start" -> {
                chunk.string("messageId")?.let { id = it }
                mergeMetadata(chunk["messageMetadata"])
            }
            "finish" -> {
                chunk.string("finishReason")?.let { finishReason = it }
                mergeMetadata(chunk["messageMetadata"])
            }
            "message-metadata" -> mergeMetadata(chunk["messageMetadata"])
            "error" -> errorText = chunk.string("errorText") ?: "error"
            "start-step" -> parts += buildJsonObject { put("type", "step-start") }
            "text-start" -> {
                activeText[chunk.string("id").orEmpty()] = parts.size
                parts += buildJsonObject {
                    put("type", "text")
                    put("text", "")
                    put("state", "streaming")
                    chunk["providerMetadata"]?.let { put("providerMetadata", it) }
                }
            }
            "text-delta" ->
                activeText[chunk.string("id").orEmpty()]?.let { index ->
                    val part = parts[index]
                    parts[index] =
                        part.with(
                            "text",
                            JsonPrimitive(
                                part.string("text").orEmpty() + chunk.string("delta").orEmpty()
                            ),
                        )
                }
            "text-end" ->
                activeText.remove(chunk.string("id").orEmpty())?.let { index ->
                    parts[index] = parts[index].with("state", JsonPrimitive("done"))
                }
            "reasoning-start" -> {
                activeReasoning[chunk.string("id").orEmpty()] = parts.size
                parts += buildJsonObject {
                    put("type", "reasoning")
                    put("text", "")
                    put("state", "streaming")
                }
            }
            "reasoning-delta" ->
                activeReasoning[chunk.string("id").orEmpty()]?.let { index ->
                    val part = parts[index]
                    parts[index] =
                        part.with(
                            "text",
                            JsonPrimitive(
                                part.string("text").orEmpty() + chunk.string("delta").orEmpty()
                            ),
                        )
                }
            "reasoning-end" ->
                activeReasoning.remove(chunk.string("id").orEmpty())?.let { index ->
                    parts[index] = parts[index].with("state", JsonPrimitive("done"))
                }
            "file",
            "reasoning-file" -> parts += buildJsonObject {
                    put("type", type)
                    chunk["mediaType"]?.let { put("mediaType", it) }
                    chunk["url"]?.let { put("url", it) }
                }
            "source-url",
            "source-document" -> parts += JsonObject(chunk.filterKeys { it != "providerMetadata" })
            "tool-input-start" -> {
                val callId = chunk.string("toolCallId") ?: return
                partialInput[callId] = StringBuilder()
                tool(chunk, callId, "input-streaming", input = null)
            }
            "tool-input-delta" -> {
                val callId = chunk.string("toolCallId") ?: return
                partialInput[callId]?.append(chunk.string("inputTextDelta").orEmpty())
                // Partial JSON isn't parsed: cards show their working state until the input is
                // complete.
            }
            "tool-input-available" -> {
                val callId = chunk.string("toolCallId") ?: return
                partialInput.remove(callId)
                tool(chunk, callId, "input-available", input = chunk["input"])
            }
            "tool-input-error" -> {
                val callId = chunk.string("toolCallId") ?: return
                tool(
                    chunk,
                    callId,
                    "output-error",
                    input = chunk["input"],
                    error = chunk["errorText"],
                )
            }
            "tool-output-available" -> {
                val index = toolIndex(chunk.string("toolCallId")) ?: return
                parts[index] =
                    JsonObject(
                        parts[index] +
                            mapOf(
                                "state" to JsonPrimitive("output-available"),
                                "output" to (chunk["output"] ?: JsonNull),
                            ) +
                            listOfNotNull(chunk["preliminary"]?.let { "preliminary" to it })
                    )
            }
            "tool-output-error" -> {
                val index = toolIndex(chunk.string("toolCallId")) ?: return
                parts[index] =
                    JsonObject(
                        parts[index] +
                            mapOf(
                                "state" to JsonPrimitive("output-error"),
                                "errorText" to (chunk["errorText"] ?: JsonNull),
                            )
                    )
            }
            "tool-output-denied" -> {
                val index = toolIndex(chunk.string("toolCallId")) ?: return
                parts[index] = parts[index].with("state", JsonPrimitive("output-denied"))
            }
            "reset-step" -> {
                val start = parts.indexOfLast { it.string("type") == "step-start" } + 1
                while (parts.size > start) parts.removeAt(parts.lastIndex)
                activeText.clear()
                activeReasoning.clear()
                partialInput.clear()
            }
            else ->
                if (
                    type.startsWith("data-") &&
                        chunk["transient"]?.jsonPrimitive?.booleanOrNull != true
                ) {
                    val part = buildJsonObject {
                        put("type", type)
                        chunk["id"]?.let { put("id", it) }
                        put("data", chunk["data"] ?: JsonNull)
                    }
                    val existing =
                        chunk.string("id")?.let { dataId ->
                            parts.indexOfFirst {
                                it.string("type") == type && it.string("id") == dataId
                            }
                        } ?: -1
                    if (existing >= 0) parts[existing] = part else parts += part
                }
        }
    }

    /** Records the user's answer to a client-side tool (ask_user_question). */
    fun answer(toolCallId: String, output: JsonElement): Boolean {
        val index = toolIndex(toolCallId) ?: return false
        parts[index] =
            JsonObject(
                parts[index] +
                    mapOf("state" to JsonPrimitive("output-available"), "output" to output)
            )
        return true
    }

    private fun toolIndex(callId: String?): Int? = callId?.let { id ->
        parts.indexOfLast { it.isTool() && it.string("toolCallId") == id }.takeIf { it >= 0 }
    }

    private fun tool(
        chunk: JsonObject,
        callId: String,
        state: String,
        input: JsonElement?,
        error: JsonElement? = null,
    ) {
        val dynamic = chunk["dynamic"]?.jsonPrimitive?.booleanOrNull == true
        val name = chunk.string("toolName").orEmpty()
        val fields = buildMap {
            put("state", JsonPrimitive(state))
            put("input", input ?: JsonNull)
            error?.let { put("errorText", it) }
            chunk["providerExecuted"]?.let { put("providerExecuted", it) }
            chunk["title"]?.let { put("title", it) }
        }
        val index = toolIndex(callId)
        if (index != null) {
            parts[index] = JsonObject(parts[index] + fields)
            return
        }
        parts += buildJsonObject {
            if (dynamic) {
                put("type", "dynamic-tool")
                put("toolName", name)
            } else put("type", "tool-$name")
            put("toolCallId", callId)
            fields.forEach { (key, value) -> put(key, value) }
        }
    }

    private fun mergeMetadata(value: JsonElement?) {
        val next = value as? JsonObject ?: return
        metadata = JsonObject((metadata ?: JsonObject(emptyMap())) + next)
    }
}

private fun JsonObject.with(key: String, value: JsonElement) = JsonObject(this + (key to value))

fun JsonObject.isTool(): Boolean =
    string("type")?.let { it.startsWith("tool-") || it == "dynamic-tool" } == true

/** The tool's name: `tool-<name>` or a dynamic tool's `toolName`. */
fun JsonObject.toolName(): String? =
    string("type")?.let {
        if (it == "dynamic-tool") string("toolName") else it.removePrefix("tool-")
    }

/**
 * The AI SDK's `lastAssistantMessageIsCompleteWithToolCalls`: the last step of the last assistant
 * message called tools, and every one of them has an output (so the reply continues).
 */
fun lastAssistantMessageIsCompleteWithToolCalls(messages: List<JsonObject>): Boolean {
    val last = messages.lastOrNull() ?: return false
    if (last.string("role") != "assistant") return false
    val parts = last["parts"]?.jsonArray?.mapNotNull { it as? JsonObject } ?: return false
    val stepStart = parts.indexOfLast { it.string("type") == "step-start" }
    val tools =
        parts.drop(stepStart + 1).filter {
            it.isTool() && it["providerExecuted"]?.jsonPrimitive?.booleanOrNull != true
        }
    return tools.isNotEmpty() &&
        tools.all {
            it.string("state") in setOf("output-available", "output-error", "output-denied")
        }
}
