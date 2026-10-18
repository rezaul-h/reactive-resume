package me.rxresu.core

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.Interceptor
import okhttp3.Request

/** One identity/interceptor for all app HTTP clients, including pre-auth discovery and SSE. */
object AppCompatibility {
    // Raise when adopting a newer server API. Never use this value to block the app.
    const val minimumServerVersion = "6.0.4"
    @Volatile var version = "0.0.0"
    @Volatile var build = 0
    private var preferences: android.content.SharedPreferences? = null
    val answers = MutableStateFlow<Map<String, Answer>>(emptyMap())
    data class Answer(val minimum: Int?, val serverTooOld: Boolean)
    fun header(version: String, build: Int) = "android/$version ($build)"
    fun blocked(build: Int, minimum: Int?) = minimum != null && minimum > build
    fun serverTooOld(version: String?): Boolean {
        val parts = version?.substringBefore('-')?.substringBefore('+')?.split('.')?.take(3)?.mapNotNull { it.toIntOrNull() }
        val minimum = minimumServerVersion.split('.').map { it.toInt() }
        if (parts == null || parts.size != 3) return true
        for (i in 0..2) if (parts[i] != minimum[i]) return parts[i] < minimum[i]
        return version?.contains('-') == true
    }
    fun requiredMinimum(status: Int, body: String): Int? = runCatching {
        val value = Json.parseToJsonElement(body).jsonObject
        if (status != 426 || value["code"]?.jsonPrimitive?.content != "APP_UPDATE_REQUIRED") null
        else value["data"]?.jsonObject?.get("minimumBuild")?.jsonPrimitive?.intOrNull ?: (build + 1)
    }.getOrNull()
    suspend fun initialize(context: Context, version: String, build: Int) = withContext(Dispatchers.IO) {
        this@AppCompatibility.version = version
        this@AppCompatibility.build = build
        synchronized(this@AppCompatibility) {
            val prefs = context.getSharedPreferences("compatibility", Context.MODE_PRIVATE)
            preferences = prefs
            val saved = prefs.all.mapNotNull { (origin, value) ->
                runCatching {
                    val fields = Json.parseToJsonElement(value as String).jsonObject
                    origin to Answer(fields["minimum"]?.jsonPrimitive?.intOrNull, fields["old"]?.jsonPrimitive?.booleanOrNull == true)
                }.getOrNull()
            }.toMap()
            answers.update { saved + it }
            answers.value.forEach { (origin, answer) -> save(origin, answer) }
        }
    }
    @Synchronized private fun requireUpdate(origin: String, minimum: Int) {
        val previous = answers.value[origin]
        save(origin, Answer(maxOf(previous?.minimum ?: 0, minimum), previous?.serverTooOld ?: false))
    }
    @Synchronized private fun saveIfUnchanged(origin: String, previous: Answer?, answer: Answer) {
        if (answers.value[origin] == previous) save(origin, answer)
    }
    @Synchronized private fun save(origin: String, answer: Answer) {
        answers.update { it + (origin to answer) }
        preferences?.edit()?.putString(origin, buildJsonObject {
            answer.minimum?.let { put("minimum", it) }
            put("old", answer.serverTooOld)
        }.toString())?.apply()
    }
    val interceptor = Interceptor { chain ->
        val response = chain.proceed(chain.request().newBuilder().header("X-Client", header(version, build)).build())
        if (response.code == 426) {
            requiredMinimum(response.code, response.peekBody(1_048_576).string())?.let { minimum ->
                val origin = response.request.url.let { "${it.scheme}://${it.host}" + if (it.port == (if (it.scheme == "https") 443 else 80)) "" else ":${it.port}" }
                requireUpdate(origin, minimum)
            }
        }
        response
    }
    suspend fun refresh(origin: String) = withContext(Dispatchers.IO) {
        val previous = answers.value[origin]
        runCatching {
            AuthRepository.defaultHttpClient().newCall(Request.Builder().url("$origin/api/openapi/flags").header("Cache-Control", "no-cache").build()).execute().use { response ->
                if (!response.isSuccessful) return@use
                val flags = Json.parseToJsonElement(response.body.string()).jsonObject
                val minimum = flags["minimumAppBuild"]?.jsonObject?.get("android")?.jsonPrimitive?.intOrNull
                saveIfUnchanged(origin, previous, Answer(minimum ?: previous?.minimum, serverTooOld(flags["serverVersion"]?.jsonPrimitive?.contentOrNull)))
            }
        }
        Unit // Unknown/offline retains the last known per-origin answer.
    }
}
