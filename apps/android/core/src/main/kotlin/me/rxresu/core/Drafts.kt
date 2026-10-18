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
    private val raw = RawApi(http, base)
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
            remove = { key -> cache.use(owner) { it.drafts().delete(key) } },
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
            val remote = remote(row.kind)
            if (remote.matches(record.document, record.baseline)) {
                persistence.remove(row.key)
                continue
            }
            try {
                remote.save(record.document, record.baseline, record.sessionId, false)
                persistence.remove(row.key)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (error is ApiError.Offline) reachable = false
            }
        }
        return reachable
    }

    suspend fun pendingCount(): Int = cache.use(owner) { it.drafts().all().size }
}
