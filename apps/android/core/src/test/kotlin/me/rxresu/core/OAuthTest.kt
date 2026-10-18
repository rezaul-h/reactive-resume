package me.rxresu.core

import org.junit.Assert.*
import org.junit.Test

class OAuthTest {
    private val discovery =
        Discovery(
            DEFAULT_SERVER,
            "$DEFAULT_SERVER/api/auth",
            "$DEFAULT_SERVER/authorize",
            "$DEFAULT_SERVER/token",
            "$DEFAULT_SERVER/register",
            "$DEFAULT_SERVER/userinfo",
            requireIssuer = true,
        )
    private val pending = PendingAuth(discovery, "client", "known-state", "verifier")
    private val callback =
        "$REDIRECT_URI?state=known-state&iss=https%3A%2F%2Frxresu.me%2Fapi%2Fauth"

    @Test
    fun pkceMatchesRfc7636VectorAndUsesUnpredictableState() {
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            Pkce.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
        )
        val state = Pkce.random()
        assertEquals(43, state.length)
        assertTrue(state.matches(Regex("[A-Za-z0-9_-]+")))
        assertNotEquals(state, Pkce.random())
    }

    @Test
    fun callbackAcceptsOnlyBoundCodeFromQuery() {
        assertEquals("valid-code", authorizationCode("$callback&code=valid-code", pending))
        for (url in
            listOf(
                "$callback&code=x&state=other",
                "$callback&code=x#iss=wrong",
                "$REDIRECT_URI?state=known-state&code=x",
                "$callback&code=x&iss=other",
                "$callback&code=x&code=y",
                callback.replace("known-state", "other") + "&code=x",
                callback.replace("rxresu.me/auth", "evil.example/auth") + "&code=x",
            )) {
            assertThrows(IllegalArgumentException::class.java) { authorizationCode(url, pending) }
        }
        assertEquals(
            "access_denied",
            assertThrows(OAuthFailure::class.java) {
                    authorizationCode("$callback&error=access_denied", pending)
                }
                .error,
        )
        assertThrows(IllegalArgumentException::class.java) {
            authorizationCode("$callback&code=x", pending.copy(createdAt = 0))
        }
    }

    @Test
    fun publicLinksExcludeAuthAndTraversal() {
        assertEquals(
            PublicResume(DEFAULT_SERVER, "someuser", "someslug"),
            publicResume("https://rxresu.me/someuser/someslug"),
        )
        // A self-hosted server is accepted only when it is the configured one.
        assertEquals(
            PublicResume("http://cv.example:8080", "a", "b"),
            publicResume("http://CV.example:8080/a/b", listOf("http://cv.example:8080")),
        )
        assertNull(publicResume("http://cv.example:8080/a/b", listOf("https://cv.example")))
        for (url in
            listOf(
                REDIRECT_URI,
                "https://rxresu.me/api/flags",
                "https://evil.example/a/b",
                "https://rxresu.me/a/%2F",
                "https://rxresu.me/a/%2e%2e",
            )) assertNull(publicResume(url))
    }
}
