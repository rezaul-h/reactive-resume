package me.rxresu.core.safety

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import me.rxresu.core.ApiError
import me.rxresu.core.AuthRepository
import me.rxresu.core.RawApi
import me.rxresu.core.Session
import me.rxresu.core.apiHttpClient

/** Where a report comes from (server enum `source`). */
enum class ReportSource(val wire: String) {
    Assistant("assistant"),
    Writing("writing"),
    Letter("letter"),
    Career("career"),
    Import("import"),
    PublicResume("public-resume"),
    Other("other"),
}

/** Why it's reported (server enum `reason`). */
enum class ReportReason(val wire: String) {
    Hate("hate"),
    Sexual("sexual"),
    Violence("violence"),
    Dangerous("dangerous"),
    Other("other"),
}

/**
 * Private reports to the server operator (`POST /ai/content-reports`), bound to one sign-in.
 * Returns only after the server stored the report; reports are exported with and deleted with the
 * account on the server. Content is never logged.
 */
class ContentReports(private val auth: AuthRepository, private val owner: Session) {
    private val raw = RawApi(apiHttpClient(auth, owner), owner.origin + "/api/openapi")

    val server: String
        get() = owner.origin

    /** The report's id. Content is capped at 20 000 and the note at 1 000 characters. */
    suspend fun report(
        source: ReportSource,
        reason: ReportReason,
        content: String,
        note: String = "",
    ): String =
        withContext(Dispatchers.IO) {
            if (auth.session.value?.sessionId != owner.sessionId) throw ApiError.AccountChanged()
            val reply =
                raw.send(
                    "POST",
                    "/ai/content-reports",
                    buildJsonObject {
                        put("source", source.wire)
                        put("reason", reason.wire)
                        put("content", content.take(20_000))
                        put("note", note.take(1_000))
                    }
                        .toString(),
                )
            (reply["id"] as? JsonPrimitive)?.contentOrNull ?: throw ApiError.InvalidResponse()
        }
}

private val Context.blockedStore by preferencesDataStore(name = "blocked_authors")

/**
 * Shared-resume authors the user blocked, on this device only, scoped by server + account
 * ([Session.storageKey]). Usernames compare case-insensitively. Not a server-side ban; a changed
 * public username is a new address. Cleared when the account is forgotten (sign-out).
 */
class BlockedAuthors(context: Context) {
    private val store = context.applicationContext.blockedStore

    private fun key(session: Session) = stringSetPreferencesKey(session.storageKey)

    fun blocked(session: Session): Flow<Set<String>> = store.data.map { it[key(session)].orEmpty() }

    suspend fun isBlocked(session: Session, username: String): Boolean =
        username.lowercase() in blocked(session).first()

    suspend fun block(session: Session, username: String) {
        store.edit { it[key(session)] = it[key(session)].orEmpty() + username.lowercase() }
    }

    suspend fun unblock(session: Session, username: String) {
        store.edit { it[key(session)] = it[key(session)].orEmpty() - username.lowercase() }
    }

    suspend fun forget(session: Session) {
        store.edit { it.remove(key(session)) }
    }
}
