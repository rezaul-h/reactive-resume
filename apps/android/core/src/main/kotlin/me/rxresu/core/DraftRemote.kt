package me.rxresu.core

import java.time.OffsetDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import me.rxresu.core.generated.api.CoverLettersApi
import me.rxresu.core.generated.api.ResumesApi
import me.rxresu.core.generated.model.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** How one document type is read, saved, versioned and copied. Documents are the API's JSON. */
abstract class DraftRemote(val kind: String, val delayMs: Long) {
    abstract suspend fun read(id: String): JsonObject

    abstract suspend fun save(
        document: JsonObject,
        baseline: JsonObject,
        sessionId: String,
        force: Boolean,
    ): JsonObject

    /** Saves [document] as a new document ("Keep both"); [remember] makes a retry idempotent. */
    abstract suspend fun copy(
        document: JsonObject,
        copyId: String?,
        remember: suspend (String) -> Unit,
    )

    abstract fun version(document: JsonObject): Long

    /** The authored content: what undo/redo restores and what a save sends. */
    abstract fun data(document: JsonObject): JsonElement

    open fun withData(document: JsonObject, data: JsonElement): JsonObject =
        JsonObject(document + fields(data))

    protected abstract fun fields(data: JsonElement): Map<String, JsonElement>

    abstract fun isConflict(error: Throwable): Boolean

    fun matches(left: JsonObject, right: JsonObject) = data(left) == data(right)

    /**
     * The server's saved copy with the local content: edits made since submission survive, and the
     * server's normalized echo of the content never replaces what is on screen.
     */
    fun merge(saved: JsonObject, current: JsonObject): JsonObject = withData(saved, data(current))
}

private val json
    get() = NativeApi.json

private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

/**
 * Documents travel as the server's raw JSON: decoding into generated models and back drops fields
 * the renderer needs (letter style metadata), so reads and saves bypass them. Requests still use
 * the generated request models.
 */
class RawApi(private val http: OkHttpClient, private val base: String) {
    fun send(method: String, path: String, body: String? = null): JsonObject =
        request(method, path, body) as? JsonObject ?: throw ApiError.InvalidResponse()

    /**
     * Any JSON reply (object, array, value), or null for an empty body. Blocking: call off-main.
     */
    fun request(method: String, path: String, body: String? = null): JsonElement? {
        val request =
            Request.Builder()
                .url(base + path)
                .header("Accept", "application/json")
                .method(
                    method,
                    (body ?: if (method in BODY_METHODS) "{}" else null)?.toRequestBody(
                        "application/json".toMediaType()
                    ),
                )
                .build()
        return http.newCall(request).execute().use { response ->
            val text = response.body.string()
            if (text.isBlank()) null
            else
                runCatching { Json.parseToJsonElement(text) }
                    .getOrElse { throw ApiError.InvalidResponse() }
        }
    }

    private companion object {
        val BODY_METHODS = setOf("POST", "PUT", "PATCH")
    }
}

class ResumeRemote(private val api: ResumesApi, private val raw: RawApi) :
    DraftRemote("resume", 500) {
    override suspend fun read(id: String) = io { raw.send("GET", "/resumes/$id") }

    override suspend fun save(
        document: JsonObject,
        baseline: JsonObject,
        sessionId: String,
        force: Boolean,
    ): JsonObject = io {
        val request =
            UpdateResumeRequest(
                data = document["data"]?.jsonObject,
                sessionId = sessionId,
                expectedUpdatedAt =
                    if (force) null else OffsetDateTime.parse(baseline.text("updatedAt")),
            )
        val saved = raw.send("PUT", "/resumes/${document.text("id")}", json.encodeToString(request))
        // The update response has no applicationId; keep the one we had.
        JsonObject(document + saved)
    }

    override suspend fun copy(
        document: JsonObject,
        copyId: String?,
        remember: suspend (String) -> Unit,
    ) {
        val id =
            copyId
                ?: io {
                    api.importResume(ImportResumeRequest(document.getValue("data").jsonObject))
                }
        remember(id)
        io {
            api.updateResume(
                id,
                UpdateResumeRequest(
                    name = "${document.text("name")} (mine)".take(100),
                    tags = document["tags"]?.jsonArray?.map { it.jsonPrimitive.content },
                ),
            )
        }
    }

    override fun version(document: JsonObject) =
        OffsetDateTime.parse(document.text("updatedAt")).toInstant().toEpochMilli()

    override fun data(document: JsonObject): JsonElement = document["data"] ?: JsonNull

    override fun fields(data: JsonElement) = mapOf("data" to data)

    override fun isConflict(error: Throwable) =
        error is ApiError.Server && error.code == "RESUME_VERSION_CONFLICT"
}

/** A letter's editable fields sit on the letter itself. */
class LetterRemote(private val api: CoverLettersApi, private val raw: RawApi) :
    DraftRemote("letter", 800) {
    override suspend fun read(id: String) = io { raw.send("GET", "/cover-letters/$id") }

    override suspend fun save(
        document: JsonObject,
        baseline: JsonObject,
        sessionId: String,
        force: Boolean,
    ): JsonObject = io {
        fun changed(field: String) =
            document[field]
                .takeIf { it != baseline[field] }
                ?.let { (it as? JsonPrimitive)?.contentOrNull }
        val request =
            UpdateCoverLetterRequest(
                expectedRevision = baseline.getValue("revision").jsonPrimitive.int,
                name = changed("name"),
                recipient = changed("recipient"),
                content = changed("content"),
                greeting = changed("greeting"),
                signOff = changed("signOff"),
                recipientName = changed("recipientName"),
                recipientCompany = changed("recipientCompany"),
                letterDate = changed("letterDate"),
                sessionId = sessionId,
            )
        // The letter's own design (Design → Type, Color, Page) travels as raw JSON, like reads.
        val metadata = document.at("style", "metadata")
        val body =
            if (metadata == null || metadata == baseline.at("style", "metadata"))
                json.encodeToJsonElement(request)
            else
                JsonObject(
                    json.encodeToJsonElement(request).jsonObject +
                        ("metadata" to
                            JsonObject(
                                listOf("typography", "design", "page").associateWith {
                                    metadata.at(it) ?: JsonNull
                                }
                            ))
                )
        raw.send("PUT", "/cover-letters/${document.text("id")}", body.toString())
    }

    override suspend fun copy(
        document: JsonObject,
        copyId: String?,
        remember: suspend (String) -> Unit,
    ) {
        if (copyId != null) return
        val copy = buildJsonObject {
            put("format", "reactive-resume-cover-letter")
            put("version", 1)
            put("name", "${document.text("name")} (mine)".take(100))
            for (field in
                listOf(
                    "recipient",
                    "content",
                    "greeting",
                    "signOff",
                    "style",
                    "layout",
                    "recipientName",
                    "recipientCompany",
                    "letterDate",
                )) document[field]?.takeIf { it !is JsonNull }?.let { put(field, it) }
        }
        remember(io { api.importCoverLetter(ImportCoverLetterRequest(copy)).id })
    }

    override fun version(document: JsonObject) = document.getValue("revision").jsonPrimitive.long

    override fun data(document: JsonObject): JsonElement =
        JsonObject(
            EDITABLE.associateWith { document[it] ?: JsonNull } +
                ("metadata" to (document.at("style", "metadata") ?: JsonNull))
        )

    override fun fields(data: JsonElement) = data.jsonObject - "metadata"

    override fun withData(document: JsonObject, data: JsonElement): JsonObject {
        val fields = JsonObject(document + fields(data))
        val metadata = data.jsonObject["metadata"]?.takeIf { it !is JsonNull } ?: return fields
        return fields.with(listOf("style", "metadata"), metadata).jsonObject
    }

    override fun isConflict(error: Throwable) =
        error is ApiError.Server && error.code == "CONFLICT" && error.status == 409

    companion object {
        val EDITABLE =
            listOf(
                "name",
                "recipient",
                "content",
                "greeting",
                "signOff",
                "recipientName",
                "recipientCompany",
                "letterDate",
            )
    }
}

internal fun JsonObject.text(field: String): String = getValue(field).jsonPrimitive.content
