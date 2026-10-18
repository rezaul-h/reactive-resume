package me.rxresu.core

import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

@Serializable
data class Account(
    val id: String,
    val name: String,
    val email: String = "",
    val picture: String? = null,
)

@Serializable data class Tokens(val access: String, val refresh: String?, val expiresAt: Long)

@Serializable
data class Session(
    val origin: String,
    val account: Account,
    val tokens: Tokens,
    val sessionId: String = java.util.UUID.randomUUID().toString(),
) {
    val storageKey: String
        get() =
            "account." +
                MessageDigest.getInstance("SHA-256")
                    .digest("$origin\u0000${account.id}".toByteArray())
                    .joinToString("") { "%02x".format(it) }
}

data class Server(val discovery: Discovery, val allowGuest: Boolean)

class AuthRepository(
    private val storage: AuthStorage,
    private val http: OkHttpClient = defaultHttpClient(),
) {
    private val json = Json { ignoreUnknownKeys = true }

    companion object {
        fun defaultHttpClient(): OkHttpClient =
            OkHttpClient.Builder()
                .callTimeout(15, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
    }

    private val gate = RefreshGate()

    private class RefreshFlight(val sessionId: String, val access: String) {
        val result = CompletableDeferred<String?>()
    }

    private val flightLock = Any()
    private var refreshFlight: RefreshFlight? = null
    private val mutableSession = MutableStateFlow<Session?>(null)
    val session = mutableSession.asStateFlow()

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private suspend fun request(request: Request): JsonObject =
        withContext(Dispatchers.IO) {
            http.newCall(request).execute().use { response ->
                val body = runCatching {
                    json.parseToJsonElement(response.body.string()).jsonObject
                }
                    .getOrElse { throw IOException("Server returned an unreadable response.") }
                if (!response.isSuccessful)
                    throw OAuthFailure(body.text("error") ?: "HTTP ${response.code}")
                body
            }
        }

    private suspend fun get(url: String) =
        request(Request.Builder().url(url).header("Accept", "application/json").build())

    suspend fun server(input: String): Server {
        val origin = serverOrigin(input)
        val data = get("$origin/.well-known/oauth-authorization-server")
        fun endpoint(key: String): String {
            val value = requireNotNull(data.text(key)) { "Server does not support app sign-in." }
            require(serverOrigin(value) == origin) {
                "Server metadata points to a different server."
            }
            return value
        }
        require(
            data["scopes_supported"]?.jsonArray?.any {
                it.jsonPrimitive.content == "offline_access"
            } == true
        ) {
            "Server must support offline_access."
        }
        val discovery =
            Discovery(
                origin,
                endpoint("issuer"),
                endpoint("authorization_endpoint"),
                endpoint("token_endpoint"),
                endpoint("registration_endpoint"),
                endpoint("userinfo_endpoint"),
                data.text("revocation_endpoint")?.let { endpoint("revocation_endpoint") },
                data["authorization_response_iss_parameter_supported"]
                    ?.jsonPrimitive
                    ?.booleanOrNull == true,
            )
        val flags = get("$origin/api/openapi/flags")
        storage.put("server", origin)
        return Server(discovery, flags["allowGuestLogin"]?.jsonPrimitive?.booleanOrNull == true)
    }

    suspend fun lastServer(): String = storage.get("server") ?: DEFAULT_SERVER

    suspend fun restore() = gate.run {
        val active = storage.get("active") ?: return@run
        // A refresh interrupted by process death may already have consumed its token.
        if (storage.get("spent.$active") != null) {
            storage.put(active, null)
            storage.put("active", null)
            return@run
        }
        mutableSession.value = storage.get(active)?.let { json.decodeFromString<Session>(it) }
    }

    private suspend fun client(discovery: Discovery): String {
        val key = "client.${discovery.origin}"
        storage.get(key)?.let {
            return it
        }
        val body = buildJsonObject {
            put("client_name", "Reactive Resume for Android")
            put("redirect_uris", buildJsonArray { add(REDIRECT_URI) })
            put("token_endpoint_auth_method", "none")
            put(
                "grant_types",
                buildJsonArray {
                    add("authorization_code")
                    add("refresh_token")
                },
            )
            put("response_types", buildJsonArray { add("code") })
            put("application_type", "native")
            put("scope", OAUTH_SCOPES)
        }
        val response =
            request(
                Request.Builder()
                    .url(discovery.registration)
                    .post(body.toString().toRequestBody("application/json".toMediaType()))
                    .build()
            )
        val id = requireNotNull(response.text("client_id")) { "Client registration failed." }
        storage.put(key, id)
        return id
    }

    suspend fun begin(server: Server): String = gate.run {
        val d = server.discovery
        val pending = PendingAuth(d, client(d), Pkce.random(), Pkce.random())
        storage.put("pending", json.encodeToString(pending))
        d.authorization
            .toHttpUrl()
            .newBuilder()
            .apply {
                addQueryParameter("client_id", pending.clientId)
                addQueryParameter("redirect_uri", REDIRECT_URI)
                addQueryParameter("response_type", "code")
                addQueryParameter("scope", OAUTH_SCOPES)
                addQueryParameter("resource", d.origin)
                addQueryParameter("state", pending.state)
                addQueryParameter("code_challenge", Pkce.challenge(pending.verifier))
                addQueryParameter("code_challenge_method", "S256")
            }
            .build()
            .toString()
    }

    suspend fun cancel() = gate.run { storage.put("pending", null) }

    private suspend fun token(d: Discovery, params: Map<String, String>): Tokens {
        try {
            val body =
                FormBody.Builder()
                    .apply {
                        params.forEach { (k, v) -> add(k, v) }
                        add("resource", d.origin)
                    }
                    .build()
            val response = request(Request.Builder().url(d.token).post(body).build())
            require(response.text("token_type")?.equals("Bearer", ignoreCase = true) == true) {
                "Unsupported token type."
            }
            return Tokens(
                requireNotNull(response.text("access_token")),
                response.text("refresh_token"),
                System.currentTimeMillis() +
                    (response["expires_in"]?.jsonPrimitive?.longOrNull ?: 3600) * 1000,
            )
        } catch (e: OAuthFailure) {
            if (e.error == "invalid_client") storage.put("client.${d.origin}", null)
            throw e
        }
    }

    suspend fun complete(url: String) = gate.run {
        val pending =
            storage.get("pending")?.let { json.decodeFromString<PendingAuth>(it) }
                ?: error("No sign-in is waiting. Please try again.")
        val code =
            try {
                authorizationCode(url, pending)
            } catch (e: OAuthFailure) {
                if (e.error == "invalid_client")
                    storage.put("client.${pending.discovery.origin}", null)
                storage.put("pending", null)
                throw e
            }
        storage.put("pending", null) // Consume once before exchanging; no code replay after crash.
        val tokens =
            token(
                pending.discovery,
                mapOf(
                    "grant_type" to "authorization_code",
                    "client_id" to pending.clientId,
                    "code" to code,
                    "code_verifier" to pending.verifier,
                    "redirect_uri" to REDIRECT_URI,
                ),
            )
        require(tokens.refresh != null) { "Server did not grant offline access. Sign in again." }
        val info =
            request(
                Request.Builder()
                    .url(pending.discovery.userinfo)
                    .header("Authorization", "Bearer ${tokens.access}")
                    .build()
            )
        val account =
            Account(
                requireNotNull(info.text("sub")),
                info.text("name") ?: info.text("preferred_username") ?: "",
                info.text("email") ?: "",
                info.text("picture"),
            )
        persist(Session(pending.discovery.origin, account, tokens))
    }

    private suspend fun persist(value: Session) {
        storage.put(value.storageKey, json.encodeToString(value))
        storage.put("active", value.storageKey)
        storage.put("spent.${value.storageKey}", null)
        mutableSession.value = value
    }

    private suspend fun forget(current: Session) {
        mutableSession.value = null
        storage.put("spent.${current.storageKey}", "signed-out")
        storage.put("active", null)
        storage.put(current.storageKey, null)
        storage.put("spent.${current.storageKey}", null)
    }

    suspend fun signOut() = gate.run {
        storage.put("pending", null)
        val current = mutableSession.value ?: return@run
        // Forget locally even when offline or revocation fails.
        forget(current)
        runCatching {
            val d = server(current.origin).discovery
            val refresh = current.tokens.refresh ?: return@runCatching
            val endpoint = d.revocation ?: return@runCatching
            val id = storage.get("client.${current.origin}") ?: return@runCatching
            request(
                Request.Builder()
                    .url(endpoint)
                    .post(
                        FormBody.Builder()
                            .add("token", refresh)
                            .add("token_type_hint", "refresh_token")
                            .add("client_id", id)
                            .build()
                    )
                    .build()
            )
        }
        Unit
    }

    suspend fun accessToken(): String? {
        val current = mutableSession.value ?: return null
        return if (current.tokens.expiresAt - 30_000 > System.currentTimeMillis())
            current.tokens.access
        else refresh(current)
    }

    private suspend fun refresh(used: Session): String? {
        val (flight, owner) =
            synchronized(flightLock) {
                val existing = refreshFlight
                if (
                    existing != null &&
                        existing.sessionId == used.sessionId &&
                        existing.access == used.tokens.access
                ) {
                    existing to false
                } else {
                    RefreshFlight(used.sessionId, used.tokens.access).also { refreshFlight = it } to
                        true
                }
            }
        if (!owner) return flight.result.await()
        try {
            val result = refreshLocked(used)
            flight.result.complete(result)
            return result
        } catch (error: Throwable) {
            flight.result.completeExceptionally(error)
            throw error
        } finally {
            synchronized(flightLock) { if (refreshFlight === flight) refreshFlight = null }
        }
    }

    private suspend fun refreshLocked(used: Session): String? = gate.run {
        val current = mutableSession.value ?: return@run null
        if (current.sessionId != used.sessionId) return@run null
        if (current.tokens.access != used.tokens.access) return@run current.tokens.access
        val d =
            server(current.origin)
                .discovery // Failure before spending a token preserves credentials.
        val id = storage.get("client.${current.origin}") ?: return@run forget(current).let { null }
        val refreshToken = current.tokens.refresh ?: return@run forget(current).let { null }
        storage.put("spent.${current.storageKey}", "true")
        try {
            val next =
                token(
                    d,
                    mapOf(
                        "grant_type" to "refresh_token",
                        "client_id" to id,
                        "refresh_token" to refreshToken,
                    ),
                )
            require(next.refresh != null) { "Refresh token was not rotated." }
            persist(current.copy(tokens = next))
            next.access
        } catch (e: Exception) {
            mutableSession.value = null
            withContext(NonCancellable) { forget(current) }
            throw e
        }
    }

    /** Only same-origin API calls. Exactly one refresh/retry; never redirect a bearer token. */
    suspend fun authenticatedGet(path: String): String =
        withContext(Dispatchers.IO) {
            require(path.startsWith("/api/") && !path.contains('\\'))
            val initial = mutableSession.value ?: error("Sign in required.")
            val access = accessToken() ?: error("Sign in required.")
            val used =
                mutableSession.value
                    ?.takeIf { it.sessionId == initial.sessionId }
                    ?.let {
                        // Bind recovery to the token actually sent, even if another caller has
                        // rotated it.
                        it.copy(tokens = it.tokens.copy(access = access))
                    } ?: error("Account changed.")
            fun call(token: String) =
                http
                    .newCall(
                        Request.Builder()
                            .url(initial.origin + path)
                            .header("Authorization", "Bearer $token")
                            .build()
                    )
                    .execute()
            call(access).use { first ->
                if (first.code != 401) {
                    if (!first.isSuccessful) throw IOException("HTTP ${first.code}")
                    return@withContext first.body.string()
                }
            }
            val retry = refresh(used) ?: error("Sign in required.")
            call(retry).use { second ->
                if (second.code == 401)
                    gate.run {
                        mutableSession.value
                            ?.takeIf { it.sessionId == used.sessionId && it.tokens.access == retry }
                            ?.let { forget(it) }
                    }
                if (!second.isSuccessful) throw IOException("HTTP ${second.code}")
                second.body.string()
            }
        }
}
