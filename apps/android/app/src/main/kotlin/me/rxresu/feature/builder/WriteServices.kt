package me.rxresu.feature.builder

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import me.rxresu.core.AuthRepository
import me.rxresu.core.NativeCoreEngine
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

/** Uses the same account-bound transport as drafts; native-core owns date interpretation. */
class WriteServices(
    private val engine: NativeCoreEngine,
    private val origin: String,
    private val http: OkHttpClient,
) {
    suspend fun picture(url: String): ByteArray =
        withContext(Dispatchers.IO) {
            val base = java.net.URI(origin)
            val target = base.resolve(url)
            val private =
                target.scheme == base.scheme &&
                    target.authority == base.authority &&
                    target.path.startsWith("/uploads/")
            val address =
                if (private)
                    "$origin/api${target.rawPath}" + (target.rawQuery?.let { "?$it" } ?: "")
                else target.toString()
            val client = if (private) http else AuthRepository.defaultHttpClient()
            client.newCall(Request.Builder().url(address).build()).execute().use { response ->
                require(response.isSuccessful) { "Could not load picture" }
                val source = requireNotNull(response.body).source()
                val buffer = okio.Buffer()
                var total = 0L
                while (true) {
                    val count = source.read(buffer, 8192)
                    if (count == -1L) break
                    total += count
                    require(total <= 12_000_000) { "Picture exceeds size limit" }
                }
                buffer.readByteArray()
            }
        }

    suspend fun call(method: String, input: JsonObject): JsonElement =
        Json.parseToJsonElement(engine.call(method, input.toString()).json ?: "null")

    suspend fun readDate(value: String, locale: String): String? {
        if (value.isBlank()) return null
        val read =
            call(
                "dates.read",
                buildJsonObject {
                    put("value", value.trim())
                    put("locale", locale)
                },
            )
                as? JsonObject
                ?: error(
                    "Use a month and year, like Mar 2022, or just a year. Last valid date is kept."
                )
        val endpoint = read.getValue("endpoint").jsonObject
        val year = endpoint.getValue("year").jsonPrimitive.content
        val month = endpoint["month"]?.jsonPrimitive?.intOrNull
        return year + (month?.let { "-" + it.toString().padStart(2, '0') } ?: "")
    }

    suspend fun formatDates(dates: JsonObject, options: JsonObject) =
        call(
                "dates.format",
                buildJsonObject {
                    put("dates", dates)
                    put("options", options)
                },
            )
            .jsonPrimitive
            .content

    suspend fun upload(bytes: ByteArray, mime: String): String =
        withContext(Dispatchers.IO) {
            require(bytes.size <= 10 * 1024 * 1024) { "Choose an image up to 10 MiB." }
            require(mime.startsWith("image/")) { "Choose an image." }
            val body =
                MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart(
                        "file",
                        "resume-picture",
                        bytes.toRequestBody(mime.toMediaType()),
                    )
                    .build()
            http
                .newCall(Request.Builder().url("$origin/api/openapi/files").post(body).build())
                .execute()
                .use {
                    Json.parseToJsonElement(requireNotNull(it.body).string())
                        .jsonObject
                        .getValue("url")
                        .jsonPrimitive
                        .content
                }
        }

    suspend fun deletePicture(url: String) =
        withContext(Dispatchers.IO) {
            val parsed = java.net.URI(origin).resolve(url)
            if (
                parsed.scheme != java.net.URI(origin).scheme ||
                    parsed.authority != java.net.URI(origin).authority ||
                    !parsed.path.startsWith("/uploads/")
            )
                return@withContext
            val body = buildJsonObject {
                put("filename", parsed.path.substringAfterLast('/'))
            }
                .toString()
                .toRequestBody("application/json".toMediaType())
            http
                .newCall(Request.Builder().url("$origin/api/openapi/files").delete(body).build())
                .execute()
                .close()
        }
}
