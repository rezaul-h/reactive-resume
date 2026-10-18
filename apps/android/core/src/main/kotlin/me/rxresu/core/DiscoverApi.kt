package me.rxresu.core

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.asRequestBody

class PublicPdf(val bytes: ByteArray, val filename: String)

/**
 * Shared resumes, the server PDF checker, templates and search extras on [origin]. With [owner]
 * (signed in to that server) calls use the account's client; without, an anonymous one, which is
 * all shared resumes need (web reads them signed out too). Password unlocks are the server's
 * `resume_access_<id>` cookie (10 minutes), kept in memory for this client only.
 */
class DiscoverApi(private val auth: AuthRepository, val owner: Session?, val origin: String) {
    constructor(auth: AuthRepository, owner: Session) : this(auth, owner, owner.origin)

    init {
        require(owner == null || originOf(owner.origin) == originOf(origin))
    }

    private val http =
        (owner?.let { apiHttpClient(auth, it) } ?: anonymousClient(origin))
            .newBuilder()
            .cookieJar(MemoryCookies())
            .build()
    private val base = "$origin/api/openapi"
    private val raw = RawApi(http, base)

    private fun seg(value: String) = java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private suspend fun <T> io(block: () -> T): T =
        withContext(Dispatchers.IO) {
            if (owner != null && auth.session.value?.sessionId != owner.sessionId)
                throw ApiError.AccountChanged()
            block()
        }

    /** The public URL people share: `{origin}/{username}/{slug}`. */
    fun url(username: String, slug: String) = "$origin/${seg(username)}/${seg(slug)}"

    /** Throws [ApiError.Server] `NEED_PASSWORD` for protected resumes, `NOT_FOUND` otherwise. */
    suspend fun get(username: String, slug: String): JsonObject = io {
        raw.send("GET", "/resumes/${seg(username)}/${seg(slug)}")
    }

    /** Throws [ApiError.Server] `INVALID_PASSWORD` on a wrong password. */
    suspend fun verify(username: String, slug: String, password: String) = io {
        raw.request(
            "POST",
            "/resumes/${seg(username)}/${seg(slug)}/password/verify",
            buildJsonObject { put("password", password) }.toString(),
        )
        Unit
    }

    /** Server-rendered PDF, as web's fallback and the old app downloaded it. */
    suspend fun pdf(username: String, slug: String, fallbackName: String): PublicPdf = io {
        val request =
            Request.Builder().url("$origin/api/resumes/${seg(username)}/${seg(slug)}/pdf").build()
        http.newCall(request).execute().use { response ->
            val name =
                Regex("filename=\"([^\"]+)\"")
                    .find(response.header("content-disposition").orEmpty())
                    ?.groupValues
                    ?.get(1) ?: "$fallbackName.pdf"
            PublicPdf(response.body.bytes(), name.replace(Regex("[/\\\\:*?\"<>|]"), "-"))
        }
    }

    /** Assistant threads (`GET /agent/threads`) for global search; newest activity first. */
    suspend fun threads(): List<JsonObject> = io {
        (raw.request("GET", "/agent/threads") as? JsonArray)
            .orEmpty()
            .filterIsInstance<JsonObject>()
    }

    /** Best effort, like web: a failed statistic never fails the download. */
    suspend fun recordDownload(username: String, slug: String) {
        runCatching {
            io { raw.request("POST", "/resumes/${seg(username)}/${seg(slug)}/statistics/download") }
        }
    }

    /** `POST /ai/content-reports`: private report to the server operator. Signed in only. */
    suspend fun report(source: String, reason: String, content: String, note: String) = io {
        if (owner == null) throw ApiError.SessionExpired()
        raw.request(
            "POST",
            "/ai/content-reports",
            buildJsonObject {
                put("source", source)
                put("reason", reason)
                put("content", content.take(20_000))
                put("note", note.take(1_000))
            }
                .toString(),
        )
        Unit
    }

    /**
     * `POST /pdf-checks`: the server reads the PDF in memory and stores nothing. Only after the
     * person agrees to send the file (the checker runs on the device first).
     */
    suspend fun checkPdf(file: File, posting: String): JsonObject = io {
        val body =
            MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(
                    "file",
                    file.name,
                    file.asRequestBody("application/pdf".toMediaType()),
                )
                .apply {
                    if (posting.isNotBlank())
                        addFormDataPart("jobDescription", posting.trim().take(20_000))
                }
                .build()
        val request = Request.Builder().url("$base/pdf-checks").post(body).build()
        http.newCall(request).execute().use { response ->
            runCatching { Json.parseToJsonElement(response.body.string()).jsonObject }
                .getOrElse { throw ApiError.InvalidResponse() }
        }
    }

    /** A public static asset (`/templates/pdf/<id>.pdf`): no credentials, so a plain client. */
    suspend fun asset(path: String, target: File): File = io {
        try {
            // The shared client carries X-Client like every other server request.
            AuthRepository.defaultHttpClient()
                .newCall(Request.Builder().url(origin + path).build())
                .execute()
                .use { response ->
                    if (!response.isSuccessful) throw ApiError.InvalidResponse()
                    target.apply { writeBytes(response.body.bytes()) }
                }
        } catch (error: ApiError) {
            throw error
        } catch (_: java.io.IOException) {
            throw ApiError.Offline()
        }
    }

    /** Text-layer import without AI, the same reading the check did. */
    suspend fun importPdf(file: File): CreatedDocument = io {
        val body =
            MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(
                    "file",
                    file.name,
                    file.asRequestBody("application/pdf".toMediaType()),
                )
                .addFormDataPart("format", "PDF")
                .build()
        val request = Request.Builder().url("$base/resumes/file-imports").post(body).build()
        val text = http.newCall(request).execute().use { it.body.string() }
        val id =
            runCatching { Json.parseToJsonElement(text) }
                .getOrNull()
                .let { it.string ?: it.at("id").string } ?: throw ApiError.InvalidResponse()
        CreatedDocument(id, "resume")
    }

    /** A new resume with [template] applied, for the template gallery's "Use this template". */
    suspend fun createWithTemplate(name: String, template: String): CreatedDocument = io {
        val id =
            raw.request(
                    "POST",
                    "/resumes",
                    buildJsonObject {
                        put("name", name)
                        put("tags", JsonArray(emptyList()))
                        put("autoName", true)
                    }
                        .toString(),
                )
                .let { it.string ?: it.at("id").string } ?: throw ApiError.InvalidResponse()
        val resume = raw.send("GET", "/resumes/$id")
        val data = resume.getValue("data").with("metadata", "template", value = template)
        raw.send(
            "PUT",
            "/resumes/$id",
            buildJsonObject {
                put("data", data)
                resume["updatedAt"]?.let { put("expectedUpdatedAt", it) }
            }
                .toString(),
        )
        CreatedDocument(id, "resume")
    }
}

private class MemoryCookies : CookieJar {
    private val cookies = mutableListOf<Cookie>()

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        this.cookies.removeAll { old -> cookies.any { it.name == old.name } }
        this.cookies += cookies
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        this.cookies.removeAll { it.expiresAt < System.currentTimeMillis() }
        return this.cookies.filter { it.matches(url) }
    }
}

/**
 * No credentials: requests stay on [origin]'s `/api/`, and failures map to [ApiError] like the
 * signed-in client's.
 */
private fun anonymousClient(origin: String): OkHttpClient {
    val allowed = origin.toHttpUrl()
    return AuthRepository.defaultHttpClient()
        .newBuilder()
        .addInterceptor { chain ->
            val url = chain.request().url
            if (
                url.scheme != allowed.scheme ||
                    url.host != allowed.host ||
                    url.port != allowed.port ||
                    !url.encodedPath.startsWith("/api/")
            )
                throw ApiError.AccountChanged()
            val response =
                try {
                    chain.proceed(
                        chain
                            .request()
                            .newBuilder()
                            .header(
                                "Accept-Language",
                                java.util.Locale.getDefault().toLanguageTag(),
                            )
                            .build()
                    )
                } catch (_: java.io.IOException) {
                    throw ApiError.Offline()
                }
            if (!response.isSuccessful) {
                val error = ApiError.envelope(response.code, response.peekBody(1_048_576).string())
                response.close()
                throw error
            }
            response
        }
        .build()
}
