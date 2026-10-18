package me.rxresu.core

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Test

class AuthRepositoryTest {
    private class MemoryStorage : AuthStorage {
        val values = ConcurrentHashMap<String, String>()

        override suspend fun get(name: String) = values[name]

        override suspend fun put(name: String, value: String?) {
            if (value == null) values.remove(name) else values[name] = value
        }
    }

    private fun response(body: String) =
        MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    private fun metadata(origin: String) =
        """{"issuer":"$origin/api/auth","authorization_endpoint":"$origin/authorize","token_endpoint":"$origin/token","registration_endpoint":"$origin/register","userinfo_endpoint":"$origin/userinfo","revocation_endpoint":"$origin/revoke","scopes_supported":["offline_access"]}"""

    private fun fixture(
        onForget: suspend (Session) -> Unit = {},
        block: suspend (MockWebServer, AuthRepository, MemoryStorage, String) -> Unit,
    ) = runBlocking {
        val cert = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverCert = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val clientCert =
            HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        val web =
            MockWebServer().apply {
                useHttps(serverCert.sslSocketFactory(), false)
                start()
            }
        try {
            val storage = MemoryStorage()
            val http =
                AuthRepository.defaultHttpClient()
                    .newBuilder()
                    .sslSocketFactory(clientCert.sslSocketFactory(), clientCert.trustManager)
                    .build()
            block(
                web,
                AuthRepository(storage, http, onForget),
                storage,
                web.url("/").toString().removeSuffix("/"),
            )
        } finally {
            web.shutdown()
        }
    }

    @Test
    fun invalidClientForgetsPersistentRegistrationAndNextSignInRegistersAgain() =
        fixture { web, auth, store, origin ->
            web.enqueue(response(metadata(origin)))
            web.enqueue(response("""{"allowGuestLogin":true}"""))
            val server = auth.server(origin)
            store.put("client.$origin", "stale-client")
            auth.begin(server)
            val pending = Json.decodeFromString<PendingAuth>(store.get("pending")!!)
            web.enqueue(response("""{"error":"invalid_client"}""").setResponseCode(401))
            try {
                auth.complete("$REDIRECT_URI?state=${pending.state}&code=code")
                fail("Expected invalid_client")
            } catch (e: OAuthFailure) {
                assertEquals("invalid_client", e.error)
            }
            assertNull(store.get("client.$origin"))
            web.enqueue(response("""{"client_id":"replacement"}"""))
            assertTrue(auth.begin(server).contains("client_id=replacement"))
            assertEquals("replacement", store.get("client.$origin"))
        }

    @Test
    fun concurrentExpiryRefreshesOnceAndPersistsRotatedToken() =
        fixture { web, auth, store, origin ->
            val old =
                Session(origin, Account("user", "Test"), Tokens("old-access", "old-refresh", 0))
            store.put(old.storageKey, Json.encodeToString(old))
            store.put("active", old.storageKey)
            store.put("client.$origin", "client")
            auth.restore()
            web.enqueue(response(metadata(origin)))
            web.enqueue(response("""{"allowGuestLogin":false}"""))
            web.enqueue(
                response(
                        """{"access_token":"new-access","refresh_token":"new-refresh","token_type":"Bearer","expires_in":3600}"""
                    )
                    .setBodyDelay(100, TimeUnit.MILLISECONDS)
            )
            val results = coroutineScope {
                (1..20).map { async(Dispatchers.Default) { auth.accessToken() } }.awaitAll()
            }
            assertTrue(results.all { it == "new-access" })
            assertEquals(3, web.requestCount)
            val saved = Json.decodeFromString<Session>(store.get(old.storageKey)!!)
            assertEquals("new-refresh", saved.tokens.refresh)
            assertNull(store.get("spent.${old.storageKey}"))
        }

    @Test
    fun interruptedRefreshCannotRestoreSpentCredentials() = fixture { _, auth, store, origin ->
        val old = Session(origin, Account("user", "Test"), Tokens("old", "spent", 0))
        store.put(old.storageKey, Json.encodeToString(old))
        store.put("active", old.storageKey)
        store.put("spent.${old.storageKey}", "true")
        auth.restore()
        assertNull(auth.session.value)
        assertNull(store.get("active"))
    }

    @Test
    fun rejectedRetrySignsOutAfterExactlyOneRefresh() = fixture { web, auth, store, origin ->
        val old =
            Session(
                origin,
                Account("user", "Test"),
                Tokens("old", "refresh", System.currentTimeMillis() + 3600_000),
            )
        store.put(old.storageKey, Json.encodeToString(old))
        store.put("active", old.storageKey)
        store.put("client.$origin", "client")
        auth.restore()
        web.enqueue(
            response("""{"defined":false,"code":"UNAUTHORIZED","status":401,"message":"Sign in"}""")
                .setResponseCode(401)
        )
        web.enqueue(response(metadata(origin)))
        web.enqueue(response("""{"allowGuestLogin":false}"""))
        web.enqueue(
            response(
                """{"access_token":"new","refresh_token":"rotated","token_type":"Bearer","expires_in":3600}"""
            )
        )
        web.enqueue(
            response("""{"defined":false,"code":"UNAUTHORIZED","status":401,"message":"Sign in"}""")
                .setResponseCode(401)
        )
        try {
            auth.authenticatedGet("/api/openapi/example")
            fail("Expected rejection")
        } catch (_: ApiError.SessionExpired) {}
        assertNull(auth.session.value)
        assertNull(store.get("active"))
        assertEquals(5, web.requestCount)
    }

    @Test
    fun authentication401RefreshesAndRetriesThroughOkHttp() = fixture { web, auth, store, origin ->
        val old = Session(origin, Account("user", "Test"), Tokens("old", "refresh", Long.MAX_VALUE))
        store.put(old.storageKey, Json.encodeToString(old))
        store.put("active", old.storageKey)
        store.put("client.$origin", "client")
        auth.restore()
        web.enqueue(response("""{"code":"UNAUTHORIZED","status":401}""").setResponseCode(401))
        web.enqueue(response(metadata(origin)))
        web.enqueue(response("""{"allowGuestLogin":false}"""))
        web.enqueue(
            response(
                """{"access_token":"new","refresh_token":"rotated","token_type":"Bearer","expires_in":3600}"""
            )
        )
        web.enqueue(response("""{"ok":true}"""))
        assertEquals("""{"ok":true}""", auth.authenticatedGet("/api/openapi/example"))
        assertEquals("Bearer old", web.takeRequest().getHeader("Authorization"))
        repeat(3) { web.takeRequest() }
        assertEquals("Bearer new", web.takeRequest().getHeader("Authorization"))
        assertEquals("new", auth.session.value?.tokens?.access)
        assertEquals(5, web.requestCount)
    }

    @Test
    fun documentPassword401DoesNotRefreshOrDiscardSession() = fixture { web, auth, store, origin ->
        val old = Session(origin, Account("user", "Test"), Tokens("old", "refresh", Long.MAX_VALUE))
        store.put(old.storageKey, Json.encodeToString(old))
        store.put("active", old.storageKey)
        auth.restore()
        web.enqueue(
            response(
                    """{"defined":true,"code":"NEED_PASSWORD","status":401,"message":"Password required"}"""
                )
                .setResponseCode(401)
        )
        try {
            auth.authenticatedGet("/api/openapi/example")
            fail("Expected password error")
        } catch (error: ApiError.Server) {
            assertEquals("NEED_PASSWORD", error.code)
        }
        assertEquals(old, auth.session.value)
        assertEquals(1, web.requestCount)
    }

    @Test
    fun concurrentRefreshFailureSharesOneAttemptAndPreservesUnspentTokens() =
        fixture { web, auth, store, origin ->
            val old = Session(origin, Account("user", "Test"), Tokens("old", "unspent", 0))
            store.put(old.storageKey, Json.encodeToString(old))
            store.put("active", old.storageKey)
            auth.restore()
            val releaseResponse = CountDownLatch(1)
            web.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        check(releaseResponse.await(10, TimeUnit.SECONDS))
                        return response("{}").setResponseCode(503)
                    }
                }
            val results = coroutineScope {
                // All callers enter refresh before the server is allowed to answer.
                val callers =
                    (1..20).map {
                        async(start = CoroutineStart.UNDISPATCHED) {
                            runCatching { auth.accessToken() }
                        }
                    }
                releaseResponse.countDown()
                callers.awaitAll()
            }
            assertTrue(results.all { it.isFailure })
            assertEquals(1, web.requestCount)
            assertEquals(old, auth.session.value)
            assertNull(store.get("spent.${old.storageKey}"))
        }

    @Test
    fun failedRefreshExpiresSessionButKeepsLocalDrafts() {
        val forgotten = mutableListOf<Session>()
        fixture(onForget = { forgotten += it }) { web, auth, store, origin ->
            val old = Session(origin, Account("user", "Test"), Tokens("old", "refresh", 0))
            store.put(old.storageKey, Json.encodeToString(old))
            store.put("active", old.storageKey)
            store.put("client.$origin", "client")
            auth.restore()
            web.enqueue(response(metadata(origin)))
            web.enqueue(response("""{"allowGuestLogin":false}"""))
            web.enqueue(response("""{"error":"server_error"}""").setResponseCode(500))
            assertTrue(runCatching { auth.accessToken() }.isFailure)
            assertNull(auth.session.value)
            assertTrue(forgotten.isEmpty())
        }
    }
}
