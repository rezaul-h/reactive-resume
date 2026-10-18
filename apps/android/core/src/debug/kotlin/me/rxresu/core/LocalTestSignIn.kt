package me.rxresu.core

import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rxresu.core.generated.api.AuthenticationApi

/** Only compiled into debug. Never use personal accounts for local test data. */
suspend fun AuthRepository.signInForLocalTest(input: String, apiKey: String) =
    withContext(Dispatchers.IO) {
        val uri = URI(input.trim())
        require(
            uri.rawUserInfo == null &&
                uri.host != null &&
                uri.rawQuery == null &&
                uri.rawFragment == null
        )
        require(
            uri.scheme == "https" ||
                (uri.scheme == "http" && uri.host in setOf("localhost", "127.0.0.1", "10.0.2.2"))
        )
        val origin = URI(uri.scheme, null, uri.host, uri.port, null, null, null).toString()
        require(apiKey.isNotBlank())
        NativeApi.json
        val http =
            AuthRepository.defaultHttpClient()
                .newBuilder()
                .addInterceptor { chain ->
                    val response =
                        chain.proceed(
                            chain.request().newBuilder().header("x-api-key", apiKey.trim()).build()
                        )
                    if (!response.isSuccessful) {
                        response.close()
                        throw ApiError.SessionExpired()
                    }
                    response
                }
                .build()
        val profile = AuthenticationApi("$origin/api/openapi", http).getProfile()
        session.value?.let { signOut() }
        persist(
            Session(
                origin,
                Account(profile.id, profile.name, profile.email, profile.image),
                Tokens(apiKey.trim(), null, Long.MAX_VALUE, apiKey = true),
            )
        )
    }
