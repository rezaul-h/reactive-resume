package me.rxresu.core

import java.io.IOException
import kotlinx.serialization.json.*

/** Stable server envelope retained intact; never infer a failure from localized message text. */
sealed class ApiError(message: String) : IOException(message) {
    data class Server(
        val defined: Boolean,
        val code: String,
        val status: Int,
        override val message: String,
        val data: JsonElement? = null,
    ) : ApiError(message)

    class Offline : ApiError("Cannot reach the server. Cached documents remain available.")

    class SessionExpired : ApiError("Session expired. Sign in again.")

    class AccountChanged : ApiError("Account changed. Reopen the document.")

    class InvalidResponse : ApiError("Server returned an unreadable response.")

    /** AI consent declined or abandoned. Nothing was sent. */
    class ConsentDeclined : ApiError("Data sharing cancelled. Nothing was sent to the AI provider.")

    /** No enabled, tested AI provider: the provider-setup flow applies. */
    class NoAiProvider : ApiError("Choose a tested AI provider before sharing data.")

    companion object {
        fun envelope(status: Int, body: String): Server {
            val value = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
            return Server(
                (value?.get("defined") as? JsonPrimitive)?.booleanOrNull ?: false,
                (value?.get("code") as? JsonPrimitive)?.contentOrNull ?: "HTTP_ERROR",
                status,
                (value?.get("message") as? JsonPrimitive)?.contentOrNull
                    ?: "Request failed (HTTP $status).",
                value?.get("data"),
            )
        }
    }
}
