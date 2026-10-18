package me.rxresu.core.agent

import androidx.room.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

/** Metadata only: picker streams are closed after upload; no app-owned attachment temp files. */
@Serializable
data class ChatAttachment(val id: String, val filename: String, val mediaType: String)

@Serializable
data class ComposerSubmission(val id: String, val text: String)

@Serializable
data class AgentComposerDraft(
    val text: String = "",
    val attachments: List<ChatAttachment> = emptyList(),
    val pending: ComposerSubmission? = null,
) {
    fun acknowledged(
        messages: List<JsonObject>,
        uploaded: List<JsonObject>,
        baseline: List<ChatAttachment>,
    ): AgentComposerDraft {
        val sent =
            pending?.let { submission ->
                messages.any { it.string("id") == submission.id && it.string("role") == "user" }
            } == true
        val baselineIds = baseline.map { it.id }.toSet()
        val currentIds = attachments.map { it.id }.toSet()
        val serverIds = uploaded.mapNotNull { it.string("id") }.toSet()
        val newer = attachments.filter { it.id !in baselineIds && it.id !in serverIds }
        return copy(
            text = if (sent && text == pending?.text) "" else text,
            pending = if (sent) null else pending,
            // Recover server uploads even if the process died before their metadata was saved.
            attachments =
                uploaded.filter {
                    (it["messageId"] == null || it["messageId"] == JsonNull) &&
                        (it.string("id") !in baselineIds || it.string("id") in currentIds)
                }.mapNotNull { value ->
                    value.string("id")?.let {
                        ChatAttachment(
                            it,
                            value.string("filename") ?: "Attachment",
                            value.string("mediaType") ?: "application/octet-stream",
                        )
                    }
                } + newer,
        )
    }
}

@Entity(tableName = "agent_composer_drafts")
data class AgentComposerRow(@PrimaryKey val threadId: String, val value: String)

@Dao
interface AgentComposersDao {
    @Query("SELECT * FROM agent_composer_drafts WHERE threadId = :id")
    suspend fun get(id: String): AgentComposerRow?

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(row: AgentComposerRow)

    @Query("DELETE FROM agent_composer_drafts WHERE threadId = :id") suspend fun delete(id: String)
}

/** Serialized off-main persistence outlives screen navigation, but never outlives account ownership. */
class AgentComposerStore(
    private val scope: CoroutineScope,
    private val read: suspend () -> AgentComposerDraft?,
    private val write: suspend (AgentComposerDraft) -> Unit,
) {
    private val gate = Any()
    private var writing: Deferred<Result<Unit>>? = null
    private val mutable = MutableStateFlow(AgentComposerDraft())
    val state = mutable.asStateFlow()
    private val mutableReady = MutableStateFlow(false)
    val ready = mutableReady.asStateFlow()
    private val mutableError = MutableStateFlow<Throwable?>(null)
    val error = mutableError.asStateFlow()
    private val loading = scope.launch {
        try {
            mutable.value = read() ?: AgentComposerDraft()
            mutableReady.value = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            mutableError.value = e
        }
    }

    fun update(transform: (AgentComposerDraft) -> AgentComposerDraft): Deferred<Result<Unit>> {
        if (!mutableReady.value)
            return scope.async {
                loading.join()
                if (!mutableReady.value)
                    Result.failure(mutableError.value ?: IllegalStateException("Composer draft could not be loaded."))
                else update(transform).await()
            }
        return synchronized(gate) {
            // Publish typing immediately; disk latency must never delay controlled text input.
            val next = transform(mutable.value)
            mutable.value = next
            val previous = writing
            scope.async(start = CoroutineStart.LAZY) {
                previous?.join()
                try {
                    write(next)
                    mutableError.value = null
                    Result.success(Unit)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    mutableError.value = e
                    Result.failure(e)
                }
            }.also {
                writing = it
                it.start()
            }
        }
    }

    suspend fun prepareSend(id: String, text: String) {
        update { it.copy(pending = ComposerSubmission(id, text)) }.await().getOrThrow()
    }
}
