package me.rxresu.feature.applications.ai

import androidx.compose.runtime.*
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import me.rxresu.core.agent.AgentRepository
import me.rxresu.core.applications.text

/**
 * One application's career workspace (web `useWorkspace` + `useGenerate`): the live workspace
 * state, what the coach saved for it, Knowledge it can cite, and the provider AI uses. Workspace
 * saves are optimistic and sent one at a time with the values they replace (`expected`).
 */
@Stable
class AiWorkspace(
    val repo: AgentRepository,
    val applicationId: String,
    private val scope: CoroutineScope,
) {
    var loaded by mutableStateOf(false)
        private set

    var loadError by mutableStateOf<Throwable?>(null)
        private set

    var workspace by mutableStateOf(EMPTY)
        private set

    var saved by mutableStateOf<List<JsonObject>>(emptyList())
        private set

    var facts by mutableStateOf<List<JsonObject>>(emptyList())
        private set

    var stories by mutableStateOf<List<JsonObject>>(emptyList())
        private set

    /** Managed, else first enabled and tested. Null: provider setup applies. */
    var provider by mutableStateOf<JsonObject?>(null)
        private set

    /** The `task` a generate call is running for, if any. */
    var generating by mutableStateOf<String?>(null)
        private set

    /** Last failure of a save or generate, for the tab to show. */
    var error by mutableStateOf<Throwable?>(null)

    /** Practise opens ready to speak (web `?speak=true`, from Prepare's "Practise"). */
    var speakNext by mutableStateOf(false)

    private val writes = Mutex()

    fun load() {
        scope.launch {
            try {
                val base = "applicationId=$applicationId"
                val w = async {
                    repo.call("GET", "/career/workspace/$applicationId") as? JsonObject
                }
                val s = async { repo.call("GET", "/career/saved?$base").array() }
                val f = async { repo.call("GET", "/career/facts?$base").array() }
                val t = async { repo.call("GET", "/career/stories?$base").array() }
                val p = async { runCatching { repo.usableProvider() }.getOrNull() }
                workspace = w.await()?.let { JsonObject(EMPTY + it) } ?: EMPTY
                saved = s.await()
                facts = f.await()
                stories = t.await()
                provider = p.await()
                loadError = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                loadError = e
            } finally {
                loaded = true
            }
        }
    }

    private suspend fun reloadSaved() {
        saved = repo.call("GET", "/career/saved?applicationId=$applicationId").array()
    }

    suspend fun reloadFacts() {
        facts = repo.call("GET", "/career/facts?applicationId=$applicationId").array()
    }

    /** Optimistic workspace write of whole keys. Failure refetches the authoritative copy. */
    fun save(patch: Map<String, JsonElement>) {
        val previous = workspace
        workspace = JsonObject(previous + patch)
        scope.launch {
            writes.withLock {
                try {
                    repo.call(
                        "PATCH",
                        "/career/workspace/$applicationId",
                        JsonObject(
                            patch +
                                ("expected" to
                                    JsonObject(
                                        patch.keys.associateWith { previous[it] ?: JsonNull }
                                    ))
                        ),
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = e
                    runCatching {
                        (repo.call("GET", "/career/workspace/$applicationId") as? JsonObject)?.let {
                            workspace = JsonObject(EMPTY + it)
                        }
                    }
                }
            }
        }
    }

    /** `career.generate`: `{item, answer}`. Saved items reload when an item came back. */
    suspend fun generate(task: JsonObject): JsonObject? {
        if (generating != null) return null
        generating = task.text("task")
        error = null
        return try {
            val result =
                repo.call(
                    "POST",
                    "/career/generate",
                    buildJsonObject {
                        put("applicationId", applicationId)
                        put("locale", Locale.getDefault().toLanguageTag())
                        put("task", task)
                    },
                ) as? JsonObject
            if (result?.get("item") is JsonObject) reloadSaved()
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e
            null
        } finally {
            generating = null
        }
    }

    fun run(task: JsonObject, then: (JsonObject?) -> Unit = {}) {
        scope.launch { then(generate(task)) }
    }

    /** Saves a Knowledge fact; `private` keeps it to this application. Returns its id. */
    suspend fun saveFact(
        text: String,
        category: String,
        private: Boolean,
        sourceKind: String,
        sourceId: String = UUID.randomUUID().toString(),
    ): String? =
        try {
            val fact =
                repo.call(
                    "POST",
                    "/career/facts",
                    buildJsonObject {
                        put(
                            "applicationId",
                            if (private) JsonPrimitive(applicationId) else JsonNull,
                        )
                        put("text", text.take(2000))
                        put("category", category)
                        putJsonObject("source") {
                            put("kind", sourceKind)
                            put("id", sourceId.take(255))
                            put("quote", text.take(4000))
                        }
                    },
                ) as? JsonObject
            reloadFacts()
            fact?.text("id")?.ifBlank { null }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e
            null
        }

    fun forgetFact(id: String) {
        scope.launch {
            runCatching { repo.call("DELETE", "/career/facts/$id") }
            runCatching { reloadFacts() }
        }
    }

    fun deleteSaved(id: String) {
        saved = saved.filterNot { it.text("id") == id }
        scope.launch {
            try {
                repo.call("DELETE", "/career/saved/$id")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e
                runCatching { reloadSaved() }
            }
        }
    }

    /** Applies chosen changes of a reply proposal (stage, follow-up, offer) on the server. */
    suspend fun applyReply(id: String, changes: List<Int>): Boolean =
        try {
            repo.call(
                "POST",
                "/career/saved/$id/apply",
                buildJsonObject { put("changes", JsonArray(changes.map(::JsonPrimitive))) },
            )
            reloadSaved()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e
            false
        }

    /** Marks the application applied, keeping the versions sent and these answers. */
    suspend fun submit(answers: JsonArray): Boolean = writes.withLock {
        try {
            repo.call(
                "POST",
                "/career/workspace/$applicationId/submit",
                buildJsonObject {
                    put("answers", answers)
                    put("expectedAnswers", workspace["answers"] ?: JsonArray(emptyList()))
                },
            )
            workspace = JsonObject(workspace + ("answers" to answers))
            reloadSaved()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e
            false
        }
    }

    /** The newest saved item of one kind (saved items arrive newest first). */
    fun latest(
        kind: String,
        interviewId: String? = null,
        anyInterview: Boolean = interviewId == null,
    ): JsonObject? = saved.firstOrNull {
        it.data().text("kind") == kind && (anyInterview || it.text("interviewId") == interviewId)
    }

    fun ticks(key: String): List<String> =
        (workspace["ticks"] as? JsonObject)
            ?.get(key)
            ?.let { (it as? JsonArray)?.mapNotNull { v -> (v as? JsonPrimitive)?.contentOrNull } }
            .orEmpty()

    fun tick(key: String, row: String, on: Boolean) {
        val all = (workspace["ticks"] as? JsonObject) ?: JsonObject(emptyMap())
        val rows = ticks(key)
        val next = if (on) (rows + row).distinct() else rows - row
        save(mapOf("ticks" to JsonObject(all + (key to JsonArray(next.map(::JsonPrimitive))))))
    }

    companion object {
        val EMPTY = buildJsonObject {
            put("answers", JsonArray(emptyList()))
            put("checklist", JsonArray(emptyList()))
            put("questions", JsonArray(emptyList()))
            put("evidence", JsonObject(emptyMap()))
            put("ticks", JsonObject(emptyMap()))
            put("message", "")
        }
    }
}

internal fun JsonElement?.array(): List<JsonObject> =
    (this as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()

internal fun JsonObject.data(): JsonObject = this["data"] as? JsonObject ?: JsonObject(emptyMap())

internal fun JsonObject.list(key: String): List<JsonObject> = this[key].array()

internal fun JsonObject.texts(key: String): List<String> =
    (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
