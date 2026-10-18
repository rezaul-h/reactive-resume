package me.rxresu.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ApiErrorTest {
    @Test
    fun mapsStableEnvelopeAndPreservesConflictData() {
        val error =
            ApiError.envelope(
                409,
                """{"defined":true,"code":"RESUME_VERSION_CONFLICT","status":409,"message":"Changed elsewhere","data":{"updatedAt":"2026-10-18T10:00:00.000Z","extra":[1,true]}}""",
            )
        assertTrue(error.defined)
        assertEquals("RESUME_VERSION_CONFLICT", error.code)
        assertEquals(409, error.status)
        assertEquals("Changed elsewhere", error.message)
        assertEquals(
            Json.parseToJsonElement(
                """{"updatedAt":"2026-10-18T10:00:00.000Z","extra":[1,true]}"""
            ),
            error.data,
        )
    }

    @Test
    fun malformedProxyResponseUsesHttpStatusAndSafeMessage() {
        val error = ApiError.envelope(502, "<html>upstream failed</html>")
        assertEquals(502, error.status)
        assertEquals("HTTP_ERROR", error.code)
        assertFalse(error.defined)
        assertNull(error.data)
        assertEquals("Request failed (HTTP 502).", error.message)
        assertEquals(403, ApiError.envelope(403, """{"status":200,"code":"FORBIDDEN"}""").status)
    }
}
