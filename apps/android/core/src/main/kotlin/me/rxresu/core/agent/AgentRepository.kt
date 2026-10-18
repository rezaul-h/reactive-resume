package me.rxresu.core.agent

import java.io.InputStreamReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import me.rxresu.core.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** The network ended without a terminal event: the reply may continue on the server. */
data object StreamInterrupted : AgentEvent

/**
 * Agent threads shared by the builder assistant, the career coach and `/agent`. Raw JSON
 * throughout: message parts and tool payloads are open-ended and must round-trip intact.
 */
class AgentRepository(private val auth: AuthRepository, val owner: Session) {
    val http: OkHttpClient =
        apiHttpClient(auth, owner)
            .newBuilder()
            .addInterceptor { chain ->
                chain.proceed(
                    chain.request().newBuilder().header("X-Client", "android/1.1.0 (10)").build()
                )
            }
            .build()
    private val base = owner.origin + "/api/openapi"
    val raw = RawApi(http, base)

    private fun requireOwner() {
        if (auth.session.value?.sessionId != owner.sessionId) throw ApiError.AccountChanged()
    }

    /** Off-main JSON call bound to this sign-in. */
    suspend fun call(method: String, path: String, body: JsonElement? = null): JsonElement? =
        withContext(Dispatchers.IO) {
            requireOwner()
            raw.request(method, path, body?.toString()).also { requireOwner() }
        }

    suspend fun providers(): List<JsonObject> =
        call("GET", "/ai-providers")?.jsonArray?.mapNotNull { it as? JsonObject }.orEmpty()

    /** The provider replies use: managed first, else the first enabled and tested one. */
    suspend fun usableProvider(): JsonObject? =
        providers().let { list ->
            list.firstOrNull { it.bool("managed") }
                ?: list.firstOrNull { it.bool("enabled") && it.string("testStatus") == "success" }
        }

    suspend fun threads(): List<JsonObject> =
        call("GET", "/agent/threads")?.jsonArray?.mapNotNull { it as? JsonObject }.orEmpty()

    /** `{thread, messages, attachments, document, …}`. */
    suspend fun thread(id: String): JsonObject =
        call("GET", "/agent/threads/$id") as? JsonObject ?: throw ApiError.InvalidResponse()

    /** `scope` document (one of resumeId/coverLetterId), application (applicationId) or career. */
    suspend fun start(
        scope: String,
        resumeId: String? = null,
        coverLetterId: String? = null,
        applicationId: String? = null,
        aiProviderId: String? = null,
    ): JsonObject =
        call(
            "POST",
            "/agent/threads",
            buildJsonObject {
                put("scope", scope)
                resumeId?.let { put("resumeId", it) }
                coverLetterId?.let { put("coverLetterId", it) }
                applicationId?.let { put("applicationId", it) }
                aiProviderId?.let { put("aiProviderId", it) }
            },
        )
            as? JsonObject ?: throw ApiError.InvalidResponse()

    suspend fun update(id: String, title: String? = null, aiProviderId: String? = null) {
        call(
            "PATCH",
            "/agent/threads/$id",
            buildJsonObject {
                title?.let { put("title", it) }
                aiProviderId?.let { put("aiProviderId", it) }
            },
        )
    }

    suspend fun delete(id: String) {
        call("DELETE", "/agent/threads/$id")
    }

    suspend fun stop(threadId: String) {
        call("DELETE", "/agent/threads/$threadId/run")
    }

    suspend fun setEditStatus(
        threadId: String,
        messageId: String,
        toolCallId: String,
        edits: Map<String, String>,
    ) {
        call(
            "PATCH",
            "/agent/threads/$threadId/messages/$messageId/edits",
            buildJsonObject {
                put("toolCallId", toolCallId)
                put(
                    "edits",
                    JsonArray(
                        edits.map { (id, status) ->
                            buildJsonObject {
                                put("id", id)
                                put("status", status)
                            }
                        }
                    ),
                )
            },
        )
    }

    /** Base64 upload (25 MiB maximum before encoding). Returns `{id, filename, mediaType, …}`. */
    suspend fun attach(
        threadId: String,
        filename: String,
        mediaType: String,
        bytes: ByteArray,
    ): JsonObject =
        call(
            "POST",
            "/agent/attachments",
            buildJsonObject {
                put("threadId", threadId)
                put("filename", filename)
                put("mediaType", mediaType)
                put("data", java.util.Base64.getEncoder().encodeToString(bytes))
            },
        )
            as? JsonObject ?: throw ApiError.InvalidResponse()

    suspend fun detach(id: String) {
        call("DELETE", "/agent/attachments/$id")
    }

    /** Sends the newest message (the server keeps the transcript) and streams the reply. */
    fun send(
        threadId: String,
        message: JsonObject,
        attachmentIds: List<String>,
        context: JsonObject,
    ): Flow<AgentEvent> =
        stream(
            "POST",
            "/agent/threads/$threadId/messages",
            buildJsonObject {
                put("message", message)
                if (attachmentIds.isNotEmpty())
                    put("attachmentIds", JsonArray(attachmentIds.map(::JsonPrimitive)))
                put("context", context)
            },
        )

    /** Picks up a reply still streaming. Empty without Redis or an active run. */
    fun resume(threadId: String): Flow<AgentEvent> =
        stream("GET", "/agent/threads/$threadId/stream", null)

    /**
     * Private report to the server operator (`source`: assistant, writing, letter, career,
     * public-resume, …).
     */
    suspend fun report(source: String, reason: String, content: String, note: String) {
        call(
            "POST",
            "/ai/content-reports",
            buildJsonObject {
                put("source", source)
                put("reason", reason)
                put("content", content.take(20_000))
                put("note", note.take(1_000))
            },
        )
    }

    private fun stream(method: String, path: String, body: JsonObject?): Flow<AgentEvent> =
        callbackFlow {
            requireOwner()
            val request =
                Request.Builder()
                    .url(base + path)
                    .header("Accept", "text/event-stream")
                    .method(
                        method,
                        body?.toString()?.toRequestBody("application/json".toMediaType()),
                    )
                    .build()
            val call = http.newCall(request)
            launch(Dispatchers.IO) {
                try {
                    call.execute().use { response ->
                        requireOwner()
                        val reader = InputStreamReader(response.body.byteStream(), Charsets.UTF_8)
                        val parser = AgentStreamParser { trySendBlocking(it) }
                        val buffer = CharArray(4096)
                        while (!parser.isFinished) {
                            val count = reader.read(buffer)
                            if (count < 0) break
                            parser.feed(String(buffer, 0, count))
                        }
                        if (!parser.isFinished) trySendBlocking(StreamInterrupted)
                    }
                    close()
                } catch (error: ApiError) {
                    close(error)
                } catch (error: java.io.IOException) {
                    if (call.isCanceled()) close()
                    else trySendBlocking(StreamInterrupted).also { close() }
                }
            }
            awaitClose { call.cancel() }
        }
        .flowOn(Dispatchers.IO)
}

internal fun JsonObject.bool(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull == true
