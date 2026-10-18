package me.rxresu.feature.assistant

import androidx.compose.runtime.*
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import me.rxresu.core.ApiError
import me.rxresu.core.agent.*

/** A failure the reply reported (stream `error` chunk or event), with the provider's text. */
class ReplyError(message: String, val code: String? = null) : Exception(message)

/**
 * One conversation, shared by the builder assistant and the career coach: messages stream in,
 * answers to the assistant's questions continue the reply, and only the newest message is sent (the
 * server keeps the transcript). The transcript is refetched after every run for authoritative
 * state.
 */
@Stable
class ThreadModel(
    val repo: AgentRepository,
    val threadId: String,
    private val scope: CoroutineScope,
    initialContext: JsonObject,
) {
    enum class Status {
        Loading,
        Ready,
        Submitted,
        Streaming,
    }

    var status by mutableStateOf(Status.Loading)
        private set

    var messages by mutableStateOf<List<JsonObject>>(emptyList())
        private set

    /** `{thread, messages, attachments, document}` as last fetched. */
    var detail by mutableStateOf<JsonObject?>(null)
        private set

    var loadError by mutableStateOf<Throwable?>(null)
        private set

    /** The last reply's failure; the user's message is kept. */
    var error by mutableStateOf<Throwable?>(null)
        private set

    var stopped by mutableStateOf(false)
        private set

    /** Context chips: what the next message shares (`document`, `posting`, `memory`, …). */
    var context by mutableStateOf(initialContext)

    /** Local edit decisions, ahead of the server's copy. */
    val editStatuses = mutableStateMapOf<String, String>()

    var composer: AgentComposerStore? = null
        private set

    fun connectComposer(cache: me.rxresu.core.DocumentCache, persistenceScope: CoroutineScope) {
        if (composer == null) composer = repo.composer(cache, persistenceScope, threadId)
    }

    private fun reconcile(fetched: JsonObject, baseline: List<ChatAttachment>) {
        composer?.update {
            it.acknowledged(
                fetched.messageList(),
                (fetched["attachments"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty(),
                baseline,
            )
        }
    }

    private var job: Job? = null
    private var continuations = 0

    val streaming
        get() = status == Status.Submitted || status == Status.Streaming

    val thread: JsonObject?
        get() = detail?.get("thread") as? JsonObject

    fun load(resume: Boolean = true) {
        scope.launch {
            try {
                val baseline = composer?.state?.value?.attachments.orEmpty()
                val fetched = repo.thread(threadId)
                detail = fetched
                reconcile(fetched, baseline)
                messages = fetched.messageList()
                loadError = null
                if (status == Status.Loading) status = Status.Ready
                val active = (fetched["thread"] as? JsonObject)?.get("activeRunId")
                if (resume && active is JsonPrimitive && active.isString && !streaming)
                    run(repo.resume(threadId), base = null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                loadError = e
                if (status == Status.Loading) status = Status.Ready
            }
        }
    }

    fun send(text: String, attachments: List<ChatAttachment> = emptyList()) {
        if (streaming || text.isBlank()) return
        error = null
        stopped = false
        continuations = 0
        val message = buildJsonObject {
            put("id", UUID.randomUUID().toString())
            put("role", "user")
            put(
                "parts",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("type", "text")
                            put("text", text)
                        }
                    ) +
                        attachments.map {
                            buildJsonObject {
                                put("type", "file")
                                put("url", "agent-attachment:${it.id}")
                                put("mediaType", it.mediaType)
                                put("filename", it.filename)
                            }
                        }
                ),
            )
        }
        val baselineText = composer?.state?.value?.text ?: text
        status = Status.Submitted
        scope.launch {
            try {
                composer?.prepareSend(requireNotNull(message.string("id")), baselineText)
                messages = messages + message
                run(repo.send(threadId, message, attachments.map { it.id }, context), base = null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e
                status = Status.Ready
            }
        }
    }

    /** The user's answer to `ask_user_question`; the reply continues once every call has output. */
    fun answer(toolCallId: String, answer: String) {
        if (streaming) return
        val last = messages.lastOrNull() ?: return
        val builder = UiMessageBuilder(last)
        if (!builder.answer(toolCallId, JsonPrimitive(answer))) return
        messages = messages.dropLast(1) + builder.message()
        continueIfComplete()
    }

    private fun continueIfComplete(): Boolean {
        if (!lastAssistantMessageIsCompleteWithToolCalls(messages) || continuations >= 5)
            return false
        continuations++
        val last = messages.last()
        run(repo.send(threadId, last, emptyList(), context), base = last)
        return true
    }

    /**
     * A failed continuation is sent again as it was; otherwise the last question is asked again.
     */
    fun retry() {
        if (streaming) return
        error = null
        if (continueIfComplete()) return
        val index = messages.indexOfLast { it.string("role") == "user" }
        if (index < 0) return
        val question = messages[index]
        messages = messages.take(index + 1)
        run(repo.send(threadId, question, emptyList(), context), base = null)
    }

    fun stop() {
        stopped = true
        job?.cancel()
        scope.launch { runCatching { repo.stop(threadId) } }
    }

    /** Records accept/reject decisions on a proposal set, locally first. */
    fun record(messageId: String, toolCallId: String, ids: List<String>, next: String) {
        ids.forEach { editStatuses[it] = next }
        scope.launch {
            runCatching {
                repo.setEditStatus(threadId, messageId, toolCallId, ids.associateWith { next })
            }
        }
    }

    private fun run(flow: Flow<AgentEvent>, base: JsonObject?) {
        job?.cancel()
        status = Status.Submitted
        val builder = UiMessageBuilder(base, id = "local-" + UUID.randomUUID())
        var lastPublish = 0L
        var interrupted = false
        var failed = false
        fun publish(force: Boolean) {
            val now = System.currentTimeMillis()
            if (!force && now - lastPublish < 50) return
            lastPublish = now
            val message = builder.message()
            val id = message.string("id")
            val index =
                messages.indexOfFirst { it.string("id") == id }.takeIf { it >= 0 }
                    ?: base
                        ?.let { b -> messages.indexOfLast { it.string("id") == b.string("id") } }
                        ?.takeIf { it >= 0 }
            messages =
                if (index != null) messages.toMutableList().also { it[index] = message }
                else messages + message
        }
        job = scope.launch {
            try {
                flow.collect { event ->
                    when (event) {
                        is AgentEvent.Chunk -> {
                            val previous = builder.id
                            builder.apply(event.value)
                            // A resumed reply replays its message: replace it by id, don't append.
                            if (previous != builder.id)
                                messages = messages.filterNot { it.string("id") == previous }
                            status = Status.Streaming
                            publish(force = false)
                        }
                        is AgentEvent.Failed -> {
                            failed = true
                            error = ReplyError(event.message ?: "error", event.code)
                        }
                        StreamInterrupted -> interrupted = true
                        AgentEvent.Done -> Unit
                    }
                }
                publish(force = true)
                builder.errorText?.let {
                    failed = true
                    error = ReplyError(it)
                }
            } catch (e: CancellationException) {
                if (builder.message()["parts"]?.jsonArray?.isNotEmpty() == true)
                    publish(force = true)
                status = Status.Ready
                refresh()
                throw e
            } catch (e: Exception) {
                failed = true
                error = e
            }
            status = Status.Ready
            refresh(continueAfter = !failed && !interrupted)
        }
    }

    /**
     * Authoritative transcript and run state; picks up an interrupted reply when the server still
     * has it.
     */
    private fun refresh(continueAfter: Boolean = false) {
        scope.launch {
            try {
                val baseline = composer?.state?.value?.attachments.orEmpty()
                val fetched = repo.thread(threadId)
                detail = fetched
                reconcile(fetched, baseline)
                val server = fetched.messageList()
                // Keep a local answer the server hasn't seen yet.
                if (server.isNotEmpty()) messages = server
                if (continueAfter) continueIfComplete()
            } catch (e: CancellationException) {
                throw e
            } catch (_: ApiError) {}
        }
    }
}

private fun JsonObject.messageList(): List<JsonObject> =
    (this["messages"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()

internal fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

internal fun JsonObject.parts(): List<JsonObject> =
    (this["parts"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()

/** Plain text of a message, for copy/report. */
fun JsonObject.plainText(): String =
    parts()
        .filter { it.string("type") == "text" }
        .joinToString("") { it.string("text").orEmpty() }
        .trim()

/**
 * Web sources in a message: native source parts plus search/read tool outputs (web
 * `agentWebSources`).
 */
fun JsonObject.webSources(): List<Pair<String, String>> {
    val sources = linkedMapOf<String, String>()
    fun add(url: String?, title: String?) {
        val value = url?.trim() ?: return
        if (!value.startsWith("https://") && !value.startsWith("http://")) return
        sources.putIfAbsent(value, title?.trim()?.ifBlank { null } ?: value)
    }
    for (part in parts()) {
        when (part.string("type")) {
            "source-url" -> add(part.string("url"), part.string("title"))
            "tool-search_web" ->
                if (part.string("state") == "output-available")
                    (part["output"] as? JsonArray)?.forEach { result ->
                        (result as? JsonObject)?.let { add(it.string("url"), it.string("title")) }
                    }
            "tool-read_page" ->
                if (part.string("state") == "output-available")
                    (part["output"] as? JsonObject)?.let {
                        add(it.string("resolvedUrl") ?: it.string("requestedUrl"), null)
                    }
        }
    }
    return sources.map { it.key to it.value }
}
