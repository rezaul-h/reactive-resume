package me.rxresu.core

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import me.rxresu.core.generated.api.CoverLettersApi
import me.rxresu.core.generated.api.ResumesApi

/** One account's drafts: its remotes, its on-device table and the replay of queued writes. */
class Drafts(auth: AuthRepository, val owner: Session, private val cache: DocumentCache) {
    val http = apiHttpClient(auth, owner)
    private val base = owner.origin + "/api/openapi"
    val raw = RawApi(http, base)
    val resumes = ResumeRemote(ResumesApi(base, http), raw)
    val letters = LetterRemote(CoverLettersApi(base, http), raw)

    fun remote(kind: String): DraftRemote = if (kind == "resume") resumes else letters

    val persistence =
        DraftPersistence(
            read = { key -> cache.use(owner) { it.drafts().get(key) }?.record() },
            write = { key, record ->
                cache.use(owner) {
                    it.drafts()
                        .put(
                            DraftRow(
                                key,
                                key.substringBefore(':'),
                                record.id,
                                record.baseline.toString(),
                                record.document.toString(),
                                record.sessionId,
                                record.copyId,
                                System.currentTimeMillis(),
                            )
                        )
                }
            },
        )

    private fun DraftRow.record() = runCatching {
        DraftRecord(
            id,
            Json.parseToJsonElement(baseline).jsonObject,
            Json.parseToJsonElement(document).jsonObject,
            sessionId,
            copyId,
        )
    }
        .getOrNull()

    /** True when [row] has changes the server hasn't confirmed; clean rows only keep it offline. */
    private fun pending(row: DraftRow, record: DraftRecord) =
        record.copyId != null || !remote(row.kind).matches(record.document, record.baseline)

    /**
     * Sends every queued draft except the open one ([skip], which its store saves itself).
     * Conflicts, locked documents and rejected writes stay queued until the document is opened.
     * False when the server couldn't be reached, so the caller retries later.
     */
    suspend fun replay(skip: String?): Boolean {
        var reachable = true
        for (row in cache.use(owner) { it.drafts().all() }) {
            if (row.key == skip) continue
            val record = row.record() ?: continue
            if (!pending(row, record)) continue
            val remote = remote(row.kind)
            try {
                // A pending "Keep both" copy is dropped once the content matches, as opening it does.
                val saved =
                    if (remote.matches(record.document, record.baseline)) record.baseline
                    else remote.save(record.document, record.baseline, record.sessionId)
                persistence.write(row.key, DraftRecord(record.id, saved, saved, record.sessionId))
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (error is ApiError.Offline) reachable = false
            }
        }
        return reachable
    }

    suspend fun pendingCount(): Int =
        cache.use(owner) { it.drafts().all() }.count { row -> row.record()?.let { pending(row, it) } == true }
}
