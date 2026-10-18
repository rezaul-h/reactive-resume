package me.rxresu.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

/**
 * As the web's editor bar shows it: Saved, Saving…, "Offline · saved on this device" or "Not saved
 * · Retry".
 */
enum class SaveStatus {
    Idle,
    Saving,
    Saved,
    Offline,
    Error,
}

enum class ConflictChoice {
    KeepMine,
    UseTheirs,
    KeepBoth,
}

data class DraftState(
    val document: JsonObject? = null,
    val status: SaveStatus = SaveStatus.Idle,
    val locked: Boolean = false,
    /** The server copy when it changed after this draft was loaded; a choice is required. */
    val conflict: JsonObject? = null,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    /** Unsaved changes from an earlier visit were restored from this device. */
    val restored: Boolean = false,
    val loadError: Boolean = false,
)

/**
 * This device's copy of an opened document: the server's last known copy ([baseline]) and the local
 * one. Kept after the server confirms it too, so the document still opens offline.
 */
data class DraftRecord(
    val id: String,
    val baseline: JsonObject,
    val document: JsonObject,
    val sessionId: String,
    val copyId: String? = null,
)

/** The draft table for one account; [DraftStore] never sees another account's rows. */
class DraftPersistence(
    val read: suspend (key: String) -> DraftRecord?,
    val write: suspend (key: String, record: DraftRecord) -> Unit,
)

/** Undo coalescing as the web's draft.ts: same field within 1 s, unkeyed edits within 500 ms. */
fun shouldCoalesce(
    previousAt: Long,
    previousKey: String?,
    previousCanCoalesce: Boolean,
    at: Long,
    key: String?,
    newStep: Boolean,
): Boolean {
    if (newStep || !previousCanCoalesce || previousKey != key) return false
    return at - previousAt < if (key == null) 500 else 1000
}

/**
 * One open document's local draft: undo/redo, debounced save, the on-device copy, and the conflict
 * check. Ports apps/web/src/features/resume/builder/draft.ts plus the offline queue of the previous
 * mobile app. Runs on [scope]'s (single, main) thread; [remote] does its own I/O.
 */
class DraftStore(
    private val remote: DraftRemote,
    private val persistence: DraftPersistence,
    private val online: () -> Boolean,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newSessionId: () -> String = { java.util.UUID.randomUUID().toString() },
) {
    private val mutableState = MutableStateFlow(DraftState())
    val state = mutableState.asStateFlow()

    private var record: DraftRecord? = null
    private val key
        get() = "${remote.kind}:${record?.id}"

    private var dirty = false
    private var resolving = false
    private var undoStack = ArrayDeque<JsonElement>()
    private var redoStack = ArrayDeque<JsonElement>()
    private var lastAt = 0L
    private var lastKey: String? = null
    private var lastCanCoalesce = false
    private var saveTimer: Job? = null
    private var persistTimer: Job? = null
    private var inflight: Job? = null
    private val diskGate = Mutex()

    /**
     * Called whenever a change stays on this device only (offline or failed), to schedule replay.
     */
    var onPending: () -> Unit = {}

    private fun publish(document: JsonObject) = mutableState.update {
        it.copy(document = document, locked = document.isLocked)
    }

    private fun history() = mutableState.update {
        it.copy(canUndo = undoStack.isNotEmpty(), canRedo = redoStack.isNotEmpty())
    }

    private fun resetHistory() {
        undoStack.clear()
        redoStack.clear()
        lastCanCoalesce = false
        lastKey = null
        history()
    }

    private suspend fun persistNow() {
        persistTimer?.cancel()
        persistTimer = null
        val current = record ?: return
        val storageKey = key
        diskGate.withLock {
            try {
                persistence.write(storageKey, current)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                // Never claim a change is safe on this device when the disk refused it.
                mutableState.update { it.copy(status = SaveStatus.Error) }
            }
        }
    }

    private fun schedulePersist() {
        // Fixed trailing window: continuous typing still reaches disk every 300 ms.
        if (persistTimer?.isActive != true)
            persistTimer = scope.launch {
                delay(300)
                // Detach first: persistNow cancels the pending timer, which must not be this one.
                persistTimer = null
                persistNow()
            }
    }

    suspend fun open(id: String) {
        val stored = persistence.read("${remote.kind}:$id")
        record = stored
        if (stored != null) {
            dirty = !remote.matches(stored.document, stored.baseline) || stored.copyId != null
            publish(stored.document)
            mutableState.update {
                it.copy(
                    status = if (online()) SaveStatus.Saving else SaveStatus.Offline,
                    restored = dirty,
                )
            }
            if (!online()) return
        }
        val server =
            try {
                remote.read(id)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                mutableState.update {
                    it.copy(
                        status =
                            if (error is ApiError.Offline) SaveStatus.Offline else SaveStatus.Error,
                        loadError = stored == null,
                    )
                }
                return
            }
        val current = record
        when {
            // No local changes: the server's copy replaces this device's.
            current == null || !dirty -> {
                record = DraftRecord(id, server, server, current?.sessionId ?: newSessionId())
                dirty = false
                publish(server)
                mutableState.update { it.copy(status = SaveStatus.Saved) }
                persistNow()
            }
            // The last write may have landed without its response reaching us.
            remote.matches(server, current.document) -> {
                record =
                    current.copy(
                        baseline = server,
                        document = remote.merge(server, current.document),
                    )
                dirty = false
                publish(record!!.document)
                mutableState.update { it.copy(status = SaveStatus.Saved, restored = false) }
                persistNow()
            }
            remote.version(server) > remote.version(current.baseline) ->
                mutableState.update {
                    it.copy(conflict = server, locked = server.isLocked, status = SaveStatus.Error)
                }
            server.isLocked ->
                mutableState.update { it.copy(locked = true, status = SaveStatus.Error) }
            else -> flush()
        }
    }

    /** Edits the document's content; locked documents stay read-only. */
    fun update(key: String? = null, newStep: Boolean = false, edit: (JsonElement) -> JsonElement) {
        val current = record ?: return
        if (state.value.locked || resolving || state.value.conflict != null) return
        val before = remote.data(current.document)
        val next = edit(before)
        if (next == before) return
        val now = clock()
        if (!shouldCoalesce(lastAt, lastKey, lastCanCoalesce, now, key, newStep)) {
            undoStack.addLast(before)
            if (undoStack.size > MAX_HISTORY) undoStack.removeFirst()
        }
        redoStack.clear()
        lastAt = now
        lastKey = key
        lastCanCoalesce = !newStep
        history()
        queue(remote.withData(current.document, next))
    }

    fun undo() = travel(undoStack, redoStack)

    fun redo() = travel(redoStack, undoStack)

    private fun travel(from: ArrayDeque<JsonElement>, to: ArrayDeque<JsonElement>) {
        val current = record ?: return
        if (state.value.locked || resolving || from.isEmpty()) return
        val next = from.removeLast()
        to.addLast(remote.data(current.document))
        if (to.size > MAX_HISTORY) to.removeFirst()
        lastCanCoalesce = false
        history()
        queue(remote.withData(current.document, next))
    }

    private fun queue(document: JsonObject) {
        val current = record ?: return
        record = current.copy(document = document)
        dirty = true
        publish(document)
        mutableState.update {
            it.copy(status = if (online()) SaveStatus.Saving else SaveStatus.Offline)
        }
        schedulePersist()
        saveTimer?.cancel()
        saveTimer = scope.launch {
            delay(remote.delayMs)
            saveTimer = null // flush cancels the pending timer, which must not be this one
            flush()
        }
    }

    fun retry() {
        scope.launch { flush() }
    }

    /** Saves now: on Retry, reconnecting, leaving the builder or going to the background. */
    suspend fun flush() {
        saveTimer?.cancel()
        persistNow()
        inflight?.let {
            it.join()
            return flush()
        }
        val active = record ?: return
        if (!dirty || state.value.conflict != null || state.value.locked) return
        if (!online()) {
            if (state.value.status != SaveStatus.Error)
                mutableState.update { it.copy(status = SaveStatus.Offline) }
            onPending()
            return
        }
        val job = scope.launch { saveLoop(active.id) }
        inflight = job
        job.join()
        inflight = null
    }

    private suspend fun saveLoop(id: String) {
        mutableState.update { it.copy(status = SaveStatus.Saving) }
        try {
            while (dirty && record?.id == id && state.value.conflict == null) {
                val submitted = record!!
                val saved =
                    remote.save(submitted.document, submitted.baseline, submitted.sessionId)
                val current = record ?: return
                // Only edits made since submission overlay the server's echo.
                val merged = remote.merge(saved, current.document)
                dirty = current.document != submitted.document
                record = current.copy(baseline = saved, document = merged)
                publish(merged)
                persistNow()
                if (!dirty)
                    mutableState.update { it.copy(status = SaveStatus.Saved, restored = false) }
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            val offline = error is ApiError.Offline
            mutableState.update {
                it.copy(status = if (offline) SaveStatus.Offline else SaveStatus.Error)
            }
            persistNow()
            onPending()
            when {
                remote.isConflict(error) ->
                    try {
                        val server = remote.read(id)
                        mutableState.update { it.copy(conflict = server, locked = server.isLocked) }
                    } catch (readError: Exception) {
                        if (readError is CancellationException) throw readError
                        // Retry fetches the conflict again; the local draft stays intact.
                    }
                isLocked(error) -> mutableState.update { it.copy(locked = true) }
            }
        }
    }

    suspend fun resolve(choice: ConflictChoice) {
        val active = record ?: return
        if (state.value.conflict == null || resolving) return
        resolving = true
        try {
            val server = remote.read(active.id)
            when (choice) {
                ConflictChoice.KeepMine -> {
                    if (server.isLocked) {
                        mutableState.update { it.copy(locked = true, conflict = server) }
                        return
                    }
                    // Rebased onto the server copy: the save stays versioned, so a newer edit from
                    // elsewhere still raises a conflict instead of being overwritten.
                    record = active.copy(baseline = server)
                    dirty = true
                    mutableState.update { it.copy(conflict = null, locked = false) }
                    resolving = false
                    // The store's own scope: the sheet that asked closes now, and its scope with
                    // it.
                    scope.launch { flush() }
                }
                ConflictChoice.UseTheirs,
                ConflictChoice.KeepBoth -> {
                    if (choice == ConflictChoice.KeepBoth)
                        remote.copy(active.document, active.copyId) { id ->
                            record = record?.copy(copyId = id)
                            persistNow()
                        }
                    record = DraftRecord(active.id, server, server, active.sessionId)
                    dirty = false
                    persistNow()
                    resetHistory()
                    publish(server)
                    mutableState.update {
                        it.copy(conflict = null, status = SaveStatus.Saved, restored = false)
                    }
                }
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            mutableState.update { it.copy(status = SaveStatus.Error) }
            throw error
        } finally {
            resolving = false
        }
    }

    /**
     * Adopts the server's copy, as after a restore: content, history and the on-device copy reset.
     */
    suspend fun replace(server: JsonObject) {
        val active = record ?: return
        record = DraftRecord(active.id, server, server, active.sessionId)
        dirty = false
        persistNow()
        resetHistory()
        publish(server)
        mutableState.update {
            it.copy(status = SaveStatus.Saved, restored = false, conflict = null)
        }
    }

    /**
     * Takes the server's settings (public link, slug, password, letter template…) changed outside
     * the draft, keeping local content. The baseline moves on only when the server's content is
     * still the baseline's, so another device's edits still surface as a conflict.
     */
    suspend fun adopt(update: JsonObject) {
        val active = record ?: return
        // Some replies leave fields out (a resume update has no applicationId); keep those.
        val server = JsonObject(active.document + update)
        record =
            active.copy(
                baseline =
                    if (remote.matches(server, active.baseline)) server
                    else
                        remote.withData(server, remote.data(active.baseline)).let {
                            // Keep the old version marker: the content the server holds is unseen.
                            JsonObject(
                                it + active.baseline.filterKeys { key -> key in VERSION_KEYS }
                            )
                        },
                document = remote.merge(server, active.document),
            )
        persistNow()
        publish(record!!.document)
    }

    /** True while this document still has changes the server hasn't confirmed. */
    val pending
        get() = dirty

    private val JsonObject.isLocked
        get() = (this["isLocked"] as? JsonPrimitive)?.booleanOrNull == true

    companion object {
        const val MAX_HISTORY = 200
        private val VERSION_KEYS = setOf("updatedAt", "revision")

        fun isLocked(error: Throwable) =
            error is ApiError.Server &&
                (error.code == "RESUME_LOCKED" || error.code == "DOCUMENT_LOCKED")
    }
}
