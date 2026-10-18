package me.rxresu.feature.documents

import android.content.res.Resources
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import me.rxresu.R
import me.rxresu.core.*

data class DocumentsState(
    val documents: List<Document> = emptyList(),
    val loaded: Boolean = false,
    val refreshing: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
    val offline: Boolean = false,
)

data class LibraryNotice(val message: String, val undo: List<Document> = emptyList())

class DocumentsModel(
    val repository: DocumentsRepository,
    private val scope: CoroutineScope,
    private val resources: Resources,
) {
    private val mutableState = MutableStateFlow(DocumentsState())
    val state = mutableState.asStateFlow()
    private val noticesChannel = Channel<LibraryNotice>(Channel.BUFFERED)
    val notices = noticesChannel.receiveAsFlow()

    init {
        scope.launch {
            try {
                apply(repository.cached())
            } catch (_: ApiError) {}
            refreshNow()
        }
    }

    private fun apply(snapshot: LibrarySnapshot) {
        mutableState.value =
            state.value.copy(documents = snapshot.documents, loaded = snapshot.loaded)
    }

    private suspend fun failure(error: Exception) {
        if (error is CancellationException) throw error
        val text =
            when (error) {
                is ApiError.Offline ->
                    resources.getString(
                        if (state.value.loaded) R.string.doc_error_offline
                        else R.string.doc_error_offline_first
                    )
                is ApiError.SessionExpired -> resources.getString(R.string.doc_error_session)
                is ApiError.AccountChanged -> resources.getString(R.string.doc_error_account)
                is ApiError.InvalidResponse -> resources.getString(R.string.doc_error_response)
                is ApiError.Server -> error.message
                is IllegalArgumentException ->
                    error.message ?: resources.getString(R.string.doc_error_values)
                else -> resources.getString(R.string.doc_error_request)
            }
        mutableState.value = state.value.copy(error = text, offline = error is ApiError.Offline)
        if (state.value.loaded) noticesChannel.send(LibraryNotice(text))
    }

    private suspend fun refreshNow() {
        mutableState.value = state.value.copy(refreshing = true, error = null)
        try {
            apply(repository.refresh())
            mutableState.value = state.value.copy(offline = false)
        } catch (error: Exception) {
            failure(error)
        } finally {
            mutableState.value = state.value.copy(refreshing = false)
        }
    }

    fun refresh() {
        if (!state.value.refreshing && !state.value.busy) scope.launch { refreshNow() }
    }

    fun run(block: suspend () -> Unit) {
        if (state.value.busy) return
        mutableState.value = state.value.copy(busy = true)
        scope.launch {
            try {
                block()
            } catch (error: Exception) {
                failure(error)
            } finally {
                refreshNow()
                mutableState.value = state.value.copy(busy = false)
            }
        }
    }

    suspend fun notify(text: String, undo: List<Document> = emptyList()) {
        noticesChannel.send(LibraryNotice(text, undo))
    }

    fun batch(items: List<Document>, action: String, tags: List<String>? = null) = run {
        val shared =
            items.firstOrNull()?.tags.orEmpty().filter { tag -> items.all { tag in it.tags } }
        var done = 0
        val trashed = mutableListOf<Document>()
        var firstError: Exception? = null
        for (doc in items) {
            val applicable =
                when (action) {
                    "lock",
                    "unlock",
                    "restore" -> true
                    "public",
                    "private" -> doc.type == "resume" && !doc.isLocked
                    else -> !doc.isLocked
                }
            if (!applicable) continue
            try {
                when (action) {
                    "lock",
                    "unlock" -> repository.lock(doc, action == "lock")
                    "public",
                    "private" -> repository.sharing(doc, action == "public")
                    "trash" -> {
                        repository.trash(doc)
                        trashed.add(doc)
                    }
                    "restore" -> repository.restore(doc)
                    "tags" -> {
                        val next = tags.orEmpty()
                        val removed = shared - next.toSet()
                        val added = next - shared.toSet()
                        repository.tags(doc, (doc.tags - removed.toSet() + added).distinct())
                    }
                }
                done++
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (firstError == null) firstError = error
            }
        }
        notify(
            resources.getString(R.string.doc_batch_updated, done, items.size),
            trashed,
        )
        firstError?.let { failure(it) }
    }
}
