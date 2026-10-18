package me.rxresu.core.settings

import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import me.rxresu.core.*
import me.rxresu.core.generated.api.*
import me.rxresu.core.generated.model.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** One sign-in owns both transport and last-fetch snapshots. No secrets or exports are cached. */
class SettingsRepository(private val auth: AuthRepository, val owner: Session) {
    private val json = NativeApi.json
    private val http =
        apiHttpClient(auth, owner)
            .newBuilder()
            .addInterceptor { chain ->
                chain.proceed(
                    chain.request().newBuilder().header("X-Client", "android/1.1.0 (10)").build()
                )
            }
            .build()
    private val base = owner.origin + "/api/openapi"
    private val account = AuthenticationApi(base, http)
    private val ai = AIProvidersApi(base, http)
    private val integrations = IntegrationsApi(base, http)
    private val snapshots = mutableMapOf<String, Any>()
    val currentProfile = kotlinx.coroutines.flow.MutableStateFlow<GetProfile200Response?>(null)

    fun cached(page: String): Any? = snapshots[page]

    private suspend fun <T> io(block: () -> T): T =
        withContext(Dispatchers.IO) {
            checkOwner()
            try {
                block().also { checkOwner() }
            } catch (e: kotlinx.serialization.SerializationException) {
                throw ApiError.InvalidResponse()
            }
        }

    private fun checkOwner() {
        if (auth.session.value?.sessionId != owner.sessionId) throw ApiError.AccountChanged()
    }

    suspend fun load(page: String): Any = io {
        when (page) {
            "Profile",
            "Preferences" -> account.getProfile()
            "AI providers" -> ai.listAiProviders()
            "API keys" -> account.listApiKeys().apiKeys
            "Web access" -> integrations.getWebAccessStatus()
            else -> Unit
        }
    }
        .also { snapshots[page] = it }

    suspend fun profile(name: String? = null, username: String? = null, timezone: String? = null) =
        io {
            account.updateProfile(
                buildJsonObject {
                    name?.let { put("name", it) }
                    username?.let { put("username", it) }
                    timezone?.let { put("timezone", it) }
                }
            )
        }

    private fun photo(image: String?) {
        account.updateProfile(
            buildJsonObject { put("image", image?.let(::JsonPrimitive) ?: JsonNull) }
        )
    }

    suspend fun removePhoto() = io { photo(null) }

    suspend fun uploadPhoto(bytes: ByteArray, mime: String) = io {
        require(bytes.size <= 10 * 1024 * 1024) { "Choose an image up to 10 MiB." }
        require(mime.startsWith("image/")) { "Choose an image." }
        val body =
            MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(
                    "file",
                    "profile.${mime.substringAfter('/').substringBefore('+')}",
                    bytes.toRequestBody(mime.toMediaType()),
                )
                .build()
        val url =
            http.newCall(Request.Builder().url("$base/files").post(body).build()).execute().use {
                json
                    .parseToJsonElement(it.body.string())
                    .jsonObject
                    .getValue("url")
                    .jsonPrimitive
                    .content
            }
        photo(url)
    }

    suspend fun modelSuggestions(kind: String): List<String> = io {
        val catalogId =
            mapOf(
                "gemini" to "google",
                "vercel-ai-gateway" to "vercel",
                "fireworks" to "fireworks-ai",
                "ollama" to "ollama-cloud",
            )[kind] ?: kind
        if (kind == "openai-compatible") return@io emptyList()
        // Public catalog: dedicated unauthenticated client; account credentials never leave origin.
        val catalog =
            AuthRepository.defaultHttpClient()
                .newCall(Request.Builder().url("https://models.dev/api.json").build())
                .execute()
                .use {
                    require(it.isSuccessful) {
                        "Model suggestions unavailable. Enter any supported model ID."
                    }
                    json.parseToJsonElement(it.body.string()).jsonObject
                }
        val models =
            catalog[catalogId]?.jsonObject?.get("models")?.jsonObject ?: return@io emptyList()
        models.values
            .mapNotNull { item ->
                val value = item.jsonObject
                val modes = value["modalities"]?.jsonObject
                val textIn =
                    modes?.get("input")?.jsonArray?.any { it.jsonPrimitive.content == "text" } ==
                        true
                val textOut =
                    modes?.get("output")?.jsonArray?.any { it.jsonPrimitive.content == "text" } ==
                        true
                if (
                    textIn &&
                        textOut &&
                        value["status"]?.jsonPrimitive?.contentOrNull != "deprecated"
                )
                    value["id"]?.jsonPrimitive?.contentOrNull
                else null
            }
            .distinct()
            .sorted()
    }

    suspend fun saveProvider(
        id: String?,
        kind: String,
        label: String,
        model: String,
        url: String,
        key: String,
    ): String = io {
        val saved =
            if (id == null)
                ai.createAiProvider(
                    CreateAiProviderRequest(
                        label.ifBlank { kind },
                        CreateAiProviderRequest.Provider.entries.first { it.value == kind },
                        model,
                        key,
                        baseURL = url.takeIf { it.isNotBlank() },
                    )
                )
            else
                ai.updateAiProvider(
                    id,
                    updateAiProviderRequest =
                        UpdateAiProviderRequest(
                            label = label,
                            model = model,
                            baseURL = url,
                            apiKey = key.takeIf { it.isNotBlank() },
                        ),
                )
        saved.id
    }

    suspend fun testProvider(id: String) = io { ai.testAiProvider(id) }

    suspend fun defaultProvider(id: String) = io { ai.setDefaultAiProvider(id) }

    suspend fun enableProvider(id: String, enabled: Boolean) = io {
        ai.updateAiProvider(
            id,
            updateAiProviderRequest = UpdateAiProviderRequest(enabled = enabled),
        )
    }

    suspend fun deleteProvider(id: String) = io { ai.deleteAiProvider(id) }

    suspend fun deleteKey(id: String) = io { account.deleteApiKey(id) }

    suspend fun saveWeb(kind: String, key: String) = io {
        integrations.saveWebAccessKey(
            SaveWebAccessKeyRequest(
                SaveWebAccessKeyRequest.Provider.entries.first { it.value == kind },
                key,
            )
        )
    }

    suspend fun deleteWeb() = io { integrations.deleteWebAccessKey() }

    suspend fun testWeb() = io { integrations.testWebAccessConnection() }

    /**
     * Keep historical/unknown JSON intact. Typed export models cannot represent every tool union.
     */
    suspend fun export(output: () -> OutputStream) = io {
        val data =
            http.newCall(Request.Builder().url("$base/auth/account/export").build()).execute().use {
                json.parseToJsonElement(it.body.string()).jsonObject
            }
        checkOwner()
        ZipOutputStream(output()).use { zip ->
            fun entry(path: String, value: JsonElement) {
                zip.putNextEntry(ZipEntry(path))
                zip.write((value.toString() + "\n").toByteArray())
                zip.closeEntry()
            }
            entry(
                "account.json",
                buildJsonObject {
                    put("exportedAt", data.getValue("exportedAt"))
                    put("user", data.getValue("user"))
                },
            )
            for (key in listOf("applications", "career", "aiContentReports")) entry(
                if (key == "aiContentReports") "ai-content-reports.json" else "$key.json",
                data.getValue(key),
            )
            for ((key, directory) in listOf("resumes" to "resumes", "coverLetters" to "letters")) {
                for (item in data.getValue(key).jsonArray) {
                    val record = item.jsonObject
                    val id =
                        record
                            .getValue("id")
                            .jsonPrimitive
                            .content
                            .replace(Regex("[^A-Za-z0-9-]"), "_")
                    val name =
                        record
                            .getValue("name")
                            .jsonPrimitive
                            .content
                            .lowercase()
                            .replace(Regex("[^a-z0-9]+"), "-")
                            .trim('-')
                            .take(80)
                            .ifEmpty { "document" }
                    val exported =
                        if (key == "coverLetters")
                            JsonObject(
                                record +
                                    mapOf(
                                        "format" to JsonPrimitive("reactive-resume-cover-letter"),
                                        "version" to JsonPrimitive(1),
                                    )
                            )
                        else item
                    entry("$directory/$name-$id.json", exported)
                }
            }
        }
    }
}
