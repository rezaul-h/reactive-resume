package me.rxresu.core

import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

const val DEFAULT_SERVER = "https://rxresu.me"
// Only this associated host can dispatch App Links, including for self-hosted servers.
const val REDIRECT_URI = "$DEFAULT_SERVER/auth/native-callback"
const val OAUTH_SCOPES = "openid profile email offline_access api:read api:write api:delete"

fun serverOrigin(input: String): String {
    val value = input.trim().let { if ("://" in it) it else "https://$it" }
    val uri = URI(value)
    require(uri.scheme == "https" && !uri.host.isNullOrEmpty() && uri.rawUserInfo == null) {
        "Enter an HTTPS server address."
    }
    return URI(
            "https",
            null,
            uri.host.lowercase(),
            if (uri.port == 443) -1 else uri.port,
            null,
            null,
            null,
        )
        .toString()
}

object Pkce {
    fun random(): String =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })

    fun challenge(verifier: String): String =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(
                MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
            )
}

@Serializable
data class Discovery(
    val origin: String,
    val issuer: String,
    val authorization: String,
    val token: String,
    val registration: String,
    val userinfo: String,
    val revocation: String? = null,
    val requireIssuer: Boolean = false,
)

@Serializable
data class PendingAuth(
    val discovery: Discovery,
    val clientId: String,
    val state: String,
    val verifier: String,
    val createdAt: Long = System.currentTimeMillis(),
)

class OAuthFailure(val error: String) : Exception(error)

fun authorizationCode(url: String, pending: PendingAuth): String {
    val uri = URI(url)
    require(
        uri.scheme == "https" &&
            uri.rawAuthority == "rxresu.me" &&
            uri.rawPath == "/auth/native-callback"
    ) {
        "Invalid callback address."
    }
    fun pairs(raw: String?) =
        raw.orEmpty()
            .split('&')
            .filter { it.isNotEmpty() }
            .map {
                val pair = it.split('=', limit = 2)
                URLDecoder.decode(pair[0], "UTF-8") to
                    URLDecoder.decode(pair.getOrElse(1) { "" }, "UTF-8")
            }
    val protocol = setOf("code", "state", "iss", "error", "error_description", "error_uri")
    require(pairs(uri.rawFragment).none { it.first in protocol }) { "Invalid callback fragment." }
    val query = pairs(uri.rawQuery)
    require(
        query.filter { it.first in protocol }.groupBy { it.first }.values.none { it.size > 1 }
    ) {
        "Repeated callback parameter."
    }
    val params = query.toMap()
    require(params["state"] == pending.state) { "Sign-in state did not match." }
    require(System.currentTimeMillis() - pending.createdAt in 0..600_000) {
        "Sign-in expired. Try again."
    }
    require(
        if (pending.discovery.requireIssuer) params["iss"] == pending.discovery.issuer
        else params["iss"] == null || params["iss"] == pending.discovery.issuer
    ) {
        "Sign-in issuer did not match."
    }
    params["error"]?.let { throw OAuthFailure(it) }
    return requireNotNull(params["code"]?.takeIf { it.isNotBlank() }) {
        "Missing authorization code."
    }
}

data class PublicResume(val origin: String, val username: String, val slug: String)

/** `scheme://authority`, lowercased, or null when [url] has neither. */
fun originOf(url: String): String? = runCatching {
    URI(url)
}
    .getOrNull()
    ?.takeIf { it.scheme != null && it.rawAuthority != null }
    ?.let { "${it.scheme}://${it.rawAuthority}".lowercase() }

/**
 * A shared resume link `{origin}/{username}/{slug}` on rxresu.me or on one of [servers] (the
 * self-hosted server the app is configured for); the resume is read from that origin.
 */
fun publicResume(url: String, servers: Collection<String> = emptyList()): PublicResume? =
    runCatching {
        val uri = URI(url)
        val origin = requireNotNull(originOf(url))
        require(origin == DEFAULT_SERVER || servers.any { originOf(it) == origin })
        val segments =
            uri.rawPath.removePrefix("/").removeSuffix("/").split('/').map {
                URLDecoder.decode(it.replace("+", "%2B"), "UTF-8")
            }
        val reserved =
            setOf(
                "auth",
                "api",
                "mcp",
                "dashboard",
                "builder",
                "agent",
                "templates",
                "uploads",
                ".well-known",
                "ats-checker",
            )
        require(segments.size == 2 && segments[0].lowercase() !in reserved)
        require(
            segments.all { s ->
                s.isNotBlank() &&
                    s != "." &&
                    s != ".." &&
                    s.none { it.isWhitespace() || it.code < 32 || it.code == 127 || it in "/\\%?#" }
            }
        )
        PublicResume(origin, segments[0], segments[1])
    }
    .getOrNull()

/** Serialized refresh; waiters reuse the winner's rotated token instead of spending it twice. */
class RefreshGate {
    private val mutex = Mutex()

    suspend fun <T> run(block: suspend () -> T): T = mutex.withLock { block() }
}
