package me.rxresu.core.safety

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import me.rxresu.core.ApiError
import me.rxresu.core.Session
import okhttp3.Interceptor
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer

/** What an AI operation sends, for the disclosure. */
enum class AiDataKind {
    /**
     * Request plus the selected resume/letter/posting/application/career context and attachments.
     */
    Content,
    /** A provider connection test: a test prompt and the saved key. */
    ConnectionTest,
    /** A voice recording for transcription. */
    Recording,
    /** Text to read aloud. */
    Speech,
}

/** One pending consent question. The UI answers it exactly once. */
class AiConsentRequest
internal constructor(
    val sessionId: String,
    val server: String,
    val providerLabel: String,
    /** Label, provider kind and custom base origin, e.g. `Work (openai · https://…)`. */
    val destination: String,
    val kind: AiDataKind,
    /** Web access may be used: links and search terms go to this service and the sites read. */
    val webService: String?,
    /** A recurring schedule: consent covers runs while it stays on. */
    val scheduled: Boolean,
) {
    internal val decision = CompletableDeferred<Boolean>()

    fun allow() = decision.complete(true)

    fun decline() = decision.complete(false)
}

/**
 * Store-review safety: every request that transmits data to an AI provider asks first, per
 * operation. Nothing is persisted or reused; declining, cancelling or an account switch blocks the
 * request before it leaves the device. Installed once in [me.rxresu.core.apiHttpClient], so every
 * repository is covered.
 */
object AiConsent {
    private val current = MutableStateFlow<AiConsentRequest?>(null)

    /** The question the UI shows now, if any. */
    val request: StateFlow<AiConsentRequest?> = current.asStateFlow()

    private val dialogs = Any()

    internal data class Operation(
        val kind: AiDataKind,
        val providerId: String? = null,
        val threadId: String? = null,
        val test: Boolean = false,
        val web: Boolean = false,
        val scheduled: Boolean = false,
    )

    /** Which `/api/openapi` requests transmit to an AI provider. Others pass through untouched. */
    internal fun classify(method: String, path: String, body: JsonObject?): Operation? {
        val p = path.removePrefix("/api/openapi").trimEnd('/')
        val provider = body?.string("aiProviderId") ?: body?.string("providerId")
        if (method == "GET" || method == "DELETE") return null
        return when {
            p == "/ai/content-reports" -> null
            p.startsWith("/ai/") -> Operation(AiDataKind.Content, provider)
            p.startsWith("/applications/ai/") ||
                Regex("^/applications/[^/]+/ai/").containsMatchIn(p) ->
                Operation(AiDataKind.Content, provider, web = true)
            Regex("^/cover-letters/[^/]+/drafts?$").matches(p) ->
                Operation(AiDataKind.Content, provider)
            p == "/career/generate" -> Operation(AiDataKind.Content, provider)
            p == "/career/voice/speak" -> Operation(AiDataKind.Speech, provider)
            p == "/career/voice/transcribe" -> Operation(AiDataKind.Recording, provider)
            p == "/career/schedules" && method == "POST" ->
                if (body?.get("enabled")?.jsonPrimitive?.booleanOrNull == false) null
                else Operation(AiDataKind.Content, provider, web = true, scheduled = true)
            Regex("^/ai-providers/([^/]+)/tests?$").matchEntire(p) != null ->
                Operation(
                    AiDataKind.ConnectionTest,
                    Regex("^/ai-providers/([^/]+)/").find(p)?.groupValues?.get(1),
                    test = true,
                )
            method == "POST" && Regex("^/agent/threads/[^/]+/messages$").matches(p) ->
                Operation(AiDataKind.Content, threadId = p.split('/')[3], web = true)
            method == "POST" && (p == "/agent/messages/send" || p == "/agent/attachments") ->
                Operation(AiDataKind.Content, threadId = body?.string("threadId"), web = true)
            else -> null
        }
    }

    internal fun gate(owner: Session, current: () -> Session?, plain: OkHttpClient) =
        Interceptor { chain ->
            val request = chain.request()
            val body =
                request.body
                    ?.takeIf { !it.isOneShot() }
                    ?.let { content ->
                        if (content is MultipartBody) formFields(content)
                        else {
                            val buffer = Buffer()
                            content.writeTo(buffer)
                            runCatching {
                                Json.parseToJsonElement(buffer.readUtf8()) as? JsonObject
                            }
                                .getOrNull()
                        }
                    }
            val operation = classify(request.method, request.url.encodedPath, body)
            val streaming = request.header("Accept") == "text/event-stream"
            val timed =
                chain.withReadTimeout(
                    if (operation != null || streaming) 300 else 15,
                    TimeUnit.SECONDS,
                )
            if (operation != null) ask(owner, current, plain, operation, chain)
            timed.proceed(request)
        }

    private fun ask(
        owner: Session,
        session: () -> Session?,
        plain: OkHttpClient,
        operation: Operation,
        chain: Interceptor.Chain,
    ) {
        fun stillOwner() {
            if (chain.call().isCanceled()) throw ApiError.ConsentDeclined()
            if (session()?.sessionId != owner.sessionId) throw ApiError.AccountChanged()
        }
        stillOwner()
        val base = owner.origin + "/api/openapi"
        fun get(path: String): JsonElement? =
            plain
                .newBuilder()
                .callTimeout(15, TimeUnit.SECONDS)
                .build()
                .newCall(
                    Request.Builder().url(base + path).header("Accept", "application/json").build()
                )
                .execute()
                .use { response: Response ->
                    runCatching { Json.parseToJsonElement(response.body.string()) }.getOrNull()
                }
        val providers = get("/ai-providers")?.jsonArray?.mapNotNull { it as? JsonObject }.orEmpty()
        var id = operation.providerId
        if (operation.threadId != null)
            id =
                (get("/agent/threads/${operation.threadId}") as? JsonObject)
                    ?.get("thread")
                    ?.jsonObject
                    ?.string("aiProviderId") ?: id
        fun JsonObject.flag(key: String) = this[key]?.jsonPrimitive?.booleanOrNull == true
        val usable = providers.filter { it.flag("enabled") && it.string("testStatus") == "success" }
        val provider =
            providers.firstOrNull { it.flag("managed") }
                ?: if (id != null)
                    providers.firstOrNull {
                        it.string("id") == id && (operation.test || it in usable)
                    }
                else usable.firstOrNull()
        provider ?: throw ApiError.NoAiProvider()
        val label = provider.string("label").orEmpty()
        val origin =
            provider
                .string("baseURL")
                ?.takeIf { it.isNotBlank() }
                ?.let { url ->
                    runCatching { java.net.URI(url).let { "${it.scheme}://${it.authority}" } }
                        .getOrNull()
                }
        val destination = buildString {
            append(label)
            append(" (")
            append(provider.string("provider").orEmpty())
            origin?.let { append(" · ").append(it) }
            append(")")
        }
        val webService =
            if (operation.web)
                (get("/integrations/web-access") as? JsonObject)?.string("provider")
                    ?: provider.string("provider")
            else null
        stillOwner()
        val question =
            AiConsentRequest(
                owner.sessionId,
                owner.origin,
                label,
                destination,
                operation.kind,
                webService,
                operation.scheduled,
            )
        // One dialog at a time; each operation asks separately.
        val allowed =
            synchronized(dialogs) {
                stillOwner()
                current.value = question
                try {
                    runBlocking {
                        var answer: Boolean? = null
                        while (answer == null) {
                            answer = withTimeoutOrNull(500) { question.decision.await() }
                            if (answer == null) stillOwner()
                        }
                        answer
                    }
                } finally {
                    question.decline()
                    current.compareAndSet(question, null)
                }
            }
        stillOwner()
        if (!allowed) throw ApiError.ConsentDeclined()
    }
}

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

/** A multipart form's text fields (voice transcription names its provider there); files skipped. */
internal fun formFields(form: MultipartBody): JsonObject = buildJsonObject {
    for (part in form.parts) {
        val disposition = part.headers?.get("Content-Disposition") ?: continue
        if ("filename=" in disposition) continue
        val name = Regex("""name="([^"]*)"""").find(disposition)?.groupValues?.get(1) ?: continue
        val buffer = Buffer()
        part.body.writeTo(buffer)
        put(name, buffer.readUtf8())
    }
}
