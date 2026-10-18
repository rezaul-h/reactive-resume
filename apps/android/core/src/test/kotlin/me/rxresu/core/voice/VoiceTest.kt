package me.rxresu.core.voice

import kotlinx.serialization.json.jsonPrimitive
import me.rxresu.core.safety.formFields
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceTest {
    // Same cases as apps/web/src/features/career/workspace/recorder.test.ts.
    @Test
    fun writesNumbersAsDigits() {
        assertEquals(
            "I led a six person team. We interviewed 18 customers. Activation went from 54% to 71% over 12 weeks.",
            writeNumbersAsDigits(
                "I led a six person team. We interviewed eighteen customers. Activation went from fifty four to seventy one percent over twelve weeks."
            ),
        )
        assertEquals(
            "25% of 120 users",
            writeNumbersAsDigits("Twenty-five per cent of one hundred and twenty users"),
        )
        assertEquals(
            "No one said nineteen ninety, someone said 2026.",
            writeNumbersAsDigits(
                "No one said nineteen ninety, someone said two thousand twenty six."
            ),
        )
    }

    @Test
    fun acceptsOnlyServerAudioWithinLimit() {
        assertEquals("audio/mp4", acceptAudioType("audio/x-m4a", 1000))
        assertEquals("audio/wav", acceptAudioType("audio/x-wav", 1000))
        assertNull(acceptAudioType("audio/mp4", 0))
        assertNull(acceptAudioType("audio/mp4", MAX_AUDIO_BYTES + 1L))
        assertNull(acceptAudioType("audio/flac", 1000))
    }

    // The consent gate names the provider the form chose, not the default one.
    @Test
    fun consentReadsMultipartProvider() {
        val form =
            MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("providerId", "p2")
                .addFormDataPart(
                    "audio",
                    "a.m4a",
                    byteArrayOf(1, 2).toRequestBody("audio/mp4".toMediaType()),
                )
                .build()
        val fields = formFields(form)
        assertEquals("p2", fields["providerId"]?.jsonPrimitive?.content)
        assertNull(fields["audio"])
    }
}
