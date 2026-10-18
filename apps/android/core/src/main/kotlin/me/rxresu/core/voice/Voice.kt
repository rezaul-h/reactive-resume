package me.rxresu.core.voice

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import me.rxresu.core.ApiError
import me.rxresu.core.agent.AgentRepository
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Answers stop at 2 minutes (web `MAX_SECONDS`). */
const val MAX_SECONDS = 120

/** The server refuses recordings over 2 MiB. */
const val MAX_AUDIO_BYTES = 2 * 1024 * 1024

/** Types `/career/voice/transcribe` accepts. */
private val AUDIO_TYPES =
    setOf("audio/webm", "audio/mp4", "audio/mpeg", "audio/mp3", "audio/wav", "audio/ogg")

/**
 * Speech models per provider kind (`@reactive-resume/ai/types` `AI_VOICE_MODELS`); the server
 * refuses any other model. Keep in step with the web.
 */
object VoiceModels {
    private val all: Map<String, Pair<List<String>, List<String>>> =
        mapOf(
            "openai" to
                (listOf("gpt-4o-mini-transcribe", "gpt-4o-transcribe", "whisper-1") to
                    listOf("gpt-4o-mini-tts", "tts-1")),
            "gemini" to
                (listOf("gemini-3.5-transcribe") to
                    listOf(
                        "gemini-3.8-flash-tts",
                        "gemini-3.8-flash-lite-tts",
                        "gemini-2.5-flash-preview-tts",
                    )),
            "mistral" to (listOf("voxtral-mini-latest") to listOf("voxtral-mini-tts-latest")),
            "xai" to (listOf("grok-voice-transcribe-2.0") to listOf("grok-tts")),
            "groq" to (listOf("whisper-large-v3-turbo", "whisper-large-v3") to emptyList()),
            "vercel-ai-gateway" to
                (listOf(
                    "openai/gpt-4o-mini-transcribe",
                    "google/gemini-3.5-transcribe",
                    "openai/whisper-1",
                ) to listOf("openai/tts-1", "google/gemini-3.8-flash-tts")),
        )

    fun transcription(provider: String): List<String> = all[provider]?.first.orEmpty()

    fun speech(provider: String): List<String> = all[provider]?.second.orEmpty()
}

/** Audio ready to upload. Lives in memory only for this screen; never logged. */
class AudioClip(
    val bytes: ByteArray,
    val mediaType: String,
    val filename: String,
    val seconds: Int?,
)

/**
 * The type transcription accepts for a chosen file (`audio/x-m4a` → `audio/mp4`), or null when the
 * file is empty, over 2 MiB or another format (web `acceptAudioFile`).
 */
fun acceptAudioType(mediaType: String?, size: Long): String? {
    val type =
        when (mediaType) {
            "audio/x-m4a",
            "audio/m4a",
            "audio/aac" -> "audio/mp4"
            "audio/x-wav" -> "audio/wav"
            else -> mediaType
        }
    return type?.takeIf { size in 1..MAX_AUDIO_BYTES.toLong() && it in AUDIO_TYPES }
}

/**
 * Records one answer from the microphone: AAC in an MPEG-4 container (`audio/mp4`, `.m4a`), mono,
 * 64 kbit/s, the same type Safari's MediaRecorder sends the server. The recorder enforces the
 * 2-minute and 2 MiB limits itself. Caller must hold RECORD_AUDIO and keep the app in the
 * foreground.
 */
class AnswerRecorder(private val context: Context, private val onLimit: () -> Unit) {
    private val file = File(context.cacheDir, "practice-answer.m4a")
    private var recorder: MediaRecorder? = null
    private var limited = false

    fun start() {
        file.delete()
        limited = false
        val next =
            if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context)
            else @Suppress("DEPRECATION") MediaRecorder()
        try {
            next.setAudioSource(MediaRecorder.AudioSource.MIC)
            next.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            next.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            next.setAudioChannels(1)
            next.setAudioSamplingRate(44_100)
            next.setAudioEncodingBitRate(64_000)
            next.setMaxDuration(MAX_SECONDS * 1000)
            next.setMaxFileSize(MAX_AUDIO_BYTES.toLong())
            next.setOutputFile(file.absolutePath)
            next.setOnInfoListener { _, what, _ ->
                if (
                    what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED ||
                        what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED
                ) {
                    limited = true
                    onLimit()
                }
            }
            next.prepare()
            next.start()
            recorder = next
        } catch (e: Exception) {
            next.release()
            file.delete()
            throw e
        }
    }

    /** Microphone level 0..1 for the meter. */
    fun level(): Float {
        val amplitude = runCatching { recorder?.maxAmplitude ?: 0 }.getOrDefault(0)
        return (amplitude / 32767f).coerceIn(0f, 1f)
    }

    /** Ends the recording; the audio, or null when it was too short, empty or over 2 MiB. */
    suspend fun stop(seconds: Int): AudioClip? {
        val ended = finish()
        return withContext(Dispatchers.IO) {
            try {
                if (!ended) return@withContext null
                acceptAudioType("audio/mp4", file.length()) ?: return@withContext null
                AudioClip(file.readBytes(), "audio/mp4", file.name, seconds)
            } finally {
                file.delete()
            }
        }
    }

    /** Throws the recording away. */
    fun cancel() {
        finish()
        file.delete()
    }

    /** True when the file holds a finished recording. Stopping too soon has no valid data. */
    private fun finish(): Boolean {
        val current = recorder ?: return false
        recorder = null
        // At a limit the recorder has already stopped itself and stop() throws; otherwise a throw
        // means it stopped too soon to hold valid audio.
        val ok = runCatching { current.stop() }.isSuccess || limited
        current.release()
        return ok
    }
}

/** A server transcript; corrections are saved back to it before feedback. */
data class Transcript(val id: String, val text: String)

/** Spoken audio from the server, played from a temporary file. */
class SpokenAudio(val bytes: ByteArray, val mediaType: String)

/**
 * The career voice endpoints, bound to one sign-in. Transcribe and speak pass the AI consent gate
 * in the shared HTTP client: nothing leaves the device until the user allows it.
 */
class VoiceApi(private val repo: AgentRepository) {
    private val base = repo.owner.origin + "/api/openapi"

    suspend fun transcribe(
        providerId: String,
        model: String,
        applicationId: String?,
        clip: AudioClip,
    ): Transcript =
        withContext(Dispatchers.IO) {
            val form =
                MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart("providerId", providerId)
                    .addFormDataPart("model", model)
                    .apply { applicationId?.let { addFormDataPart("applicationId", it) } }
                    .addFormDataPart(
                        "audio",
                        clip.filename,
                        clip.bytes.toRequestBody(clip.mediaType.toMediaType()),
                    )
                    .build()
            val request =
                Request.Builder()
                    .url("$base/career/voice/transcribe")
                    .header("Accept", "application/json")
                    .post(form)
                    .build()
            val json =
                repo.http.newCall(request).execute().use { response ->
                    runCatching { Json.parseToJsonElement(response.body.string()).jsonObject }
                        .getOrNull()
                }
            val id = json?.get("id")?.jsonPrimitive?.contentOrNull
            val text = json?.get("text")?.jsonPrimitive?.contentOrNull
            if (id == null || text == null) throw ApiError.InvalidResponse()
            Transcript(id, text)
        }

    suspend fun saveTranscript(id: String, text: String) {
        repo.call(
            "PUT",
            "/career/voice/transcripts/$id",
            buildJsonObject { put("text", text.take(40_000)) },
        )
    }

    suspend fun speak(providerId: String, model: String, text: String): SpokenAudio {
        val json =
            repo.call(
                "POST",
                "/career/voice/speak",
                buildJsonObject {
                    put("providerId", providerId)
                    put("model", model)
                    put("text", text.trim().take(2000))
                },
            ) as? JsonObject ?: throw ApiError.InvalidResponse()
        val audio = json["audio"]?.jsonPrimitive?.contentOrNull
        val type = json["mediaType"]?.jsonPrimitive?.contentOrNull
        if (audio == null || type == null) throw ApiError.InvalidResponse()
        return SpokenAudio(java.util.Base64.getDecoder().decode(audio), type)
    }
}
