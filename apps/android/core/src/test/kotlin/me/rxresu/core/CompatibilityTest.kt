package me.rxresu.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class CompatibilityTest {
    @Test fun decisionsAndIdentity() {
        assertEquals("android/1.1.0 (10)", AppCompatibility.header("1.1.0", 10))
        assertFalse(AppCompatibility.blocked(10, null))
        assertFalse(AppCompatibility.blocked(10, 10))
        assertTrue(AppCompatibility.blocked(10, 11))
        assertFalse(AppCompatibility.blocked(12, 11))
        assertTrue(AppCompatibility.serverTooOld(null))
        assertTrue(AppCompatibility.serverTooOld("6.0.3"))
        assertFalse(AppCompatibility.serverTooOld("6.0.4"))
        assertFalse(AppCompatibility.serverTooOld("6.1.0-beta.1"))
        val body = """{"code":"APP_UPDATE_REQUIRED","data":{"minimumBuild":20}}"""
        assertEquals(20, AppCompatibility.requiredMinimum(426, body))
        assertNull(AppCompatibility.requiredMinimum(400, body))
        assertNull(AppCompatibility.requiredMinimum(426, """{"code":"OTHER"}"""))
    }
    @Test fun sharedTransportCatches426AndOfflineRetainsOriginAnswer() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val origin = server.url("/").toString().trimEnd('/')
            server.enqueue(MockResponse().setResponseCode(426).setBody("""{"code":"APP_UPDATE_REQUIRED","data":{"minimumBuild":20}}"""))
            AuthRepository.defaultHttpClient().newCall(Request.Builder().url(server.url("/api/openapi/documents")).build()).execute().close()
            assertEquals(AppCompatibility.header(AppCompatibility.version, AppCompatibility.build), server.takeRequest().getHeader("X-Client"))
            assertEquals(20, AppCompatibility.answers.value[origin]?.minimum)
            server.enqueue(MockResponse().setResponseCode(503))
            AppCompatibility.refresh(origin)
            assertEquals(20, AppCompatibility.answers.value[origin]?.minimum)
            assertNull(AppCompatibility.answers.value["https://other.example.org"])
            server.enqueue(MockResponse().setBody("""{"minimumAppBuild":{"android":10},"serverVersion":"6.0.4"}"""))
            AppCompatibility.refresh(origin)
            assertEquals(10, AppCompatibility.answers.value[origin]?.minimum)
            assertFalse(AppCompatibility.answers.value[origin]!!.serverTooOld)
        }
    }
}
