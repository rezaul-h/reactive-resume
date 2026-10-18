package me.rxresu.core

import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl

private data class SentCredential(val session: Session)

/** Each client belongs to one sign-in, not merely one host. Never redirect credentials. */
fun apiHttpClient(
    auth: AuthRepository,
    owner: Session,
    base: OkHttpClient = AuthRepository.defaultHttpClient(),
): OkHttpClient {
    val origin = owner.origin.toHttpUrl()
    fun requireOwner(): Session =
        auth.session.value?.takeIf { it.sessionId == owner.sessionId }
            ?: throw ApiError.AccountChanged()
    return base
        .newBuilder()
        // Per-request read timeouts instead (AiConsent.gate): AI work and streams outlast 15 s, and
        // a consent dialog must not count against the request.
        .callTimeout(0, java.util.concurrent.TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor { chain ->
            val url = chain.request().url
            if (
                url.scheme != origin.scheme ||
                    url.host != origin.host ||
                    url.port != origin.port ||
                    !url.encodedPath.startsWith("/api/")
            )
                throw ApiError.AccountChanged()
            try {
                requireOwner()
                val token = runBlocking { auth.accessToken() } ?: throw ApiError.SessionExpired()
                val current =
                    requireOwner().let { it.copy(tokens = it.tokens.copy(access = token)) }
                val request =
                    chain
                        .request()
                        .newBuilder()
                        .removeHeader("Authorization")
                        .removeHeader("x-api-key")
                        .header(
                            if (current.tokens.apiKey) "x-api-key" else "Authorization",
                            if (current.tokens.apiKey) token else "Bearer $token",
                        )
                        .header("Accept-Language", Locale.getDefault().toLanguageTag())
                        .tag(SentCredential::class.java, SentCredential(current))
                        .build()
                val response = chain.proceed(request)
                try {
                    requireOwner()
                } catch (error: ApiError) {
                    response.close()
                    throw error
                }
                if (!response.isSuccessful) {
                    val error =
                        ApiError.envelope(response.code, response.peekBody(1_048_576).string())
                    response.close()
                    if (error.status == 401 && error.code == "UNAUTHORIZED") {
                        runBlocking {
                            auth.reject(
                                response.request.tag(SentCredential::class.java)?.session ?: current
                            )
                        }
                        throw ApiError.SessionExpired()
                    }
                    throw error
                }
                response
            } catch (error: ApiError) {
                throw error
            } catch (_: IOException) {
                throw ApiError.Offline()
            }
        }
        .authenticator { _, response ->
            val sent =
                response.request.tag(SentCredential::class.java)?.session
                    ?: return@authenticator null
            if (
                response.priorResponse != null ||
                    sent.tokens.apiKey ||
                    response.request.body?.isOneShot() == true
            )
                return@authenticator null
            val error = ApiError.envelope(response.code, response.peekBody(1_048_576).string())
            if (error.code != "UNAUTHORIZED") return@authenticator null
            requireOwner()
            val next =
                try {
                    runBlocking { auth.recover(sent) }
                } catch (_: Exception) {
                    if (auth.session.value == null) throw ApiError.SessionExpired()
                    throw ApiError.Offline()
                } ?: throw ApiError.SessionExpired()
            val current = requireOwner().let { it.copy(tokens = it.tokens.copy(access = next)) }
            response.request
                .newBuilder()
                .header("Authorization", "Bearer $next")
                .tag(SentCredential::class.java, SentCredential(current))
                .build()
        }
        .build()
        .let { plain ->
            // Store-review safety: AI transmissions ask first, per operation, for every repository.
            plain
                .newBuilder()
                .apply {
                    interceptors()
                        .add(
                            0,
                            me.rxresu.core.safety.AiConsent.gate(
                                owner,
                                { auth.session.value },
                                plain,
                            ),
                        )
                }
                .build()
        }
}

/** Omit optional default-null fields while retaining required explicit nulls (e.g. unlink). */
object NativeApi {
    init {
        me.rxresu.core.generated.infrastructure.Serializer.kotlinxSerializationJsonConfiguration = {
            encodeDefaults = false
        }
    }

    val json
        get() = me.rxresu.core.generated.infrastructure.Serializer.kotlinxSerializationJson
}
