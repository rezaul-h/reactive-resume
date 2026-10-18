package me.rxresu.core.applications

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import me.rxresu.core.*
import me.rxresu.core.generated.api.ApplicationsApi
import me.rxresu.core.generated.api.DocumentsApi
import me.rxresu.core.generated.model.*

/** Generated API + account-owned Room snapshot. No requests survive a sign-in switch. */
class ApplicationsRepository(
    private val auth: AuthRepository,
    val owner: Session,
    private val cache: DocumentCache,
) {
    private val json = NativeApi.json
    private val http =
        apiHttpClient(auth, owner)
            .newBuilder()
            .addInterceptor { chain ->
                chain.proceed(
                    chain.request().newBuilder().header("X-Client", "android/1.1.0 (10)").build()
                )
            }
            .build()
    private val api = ApplicationsApi(owner.origin + "/api/openapi", http)
    private val documents = DocumentsApi(owner.origin + "/api/openapi", http)
    private val gate = Mutex()

    private fun requireOwner() {
        if (auth.session.value?.sessionId != owner.sessionId) throw ApiError.AccountChanged()
    }

    private suspend fun <T> io(block: () -> T): T =
        withContext(Dispatchers.IO) {
            requireOwner()
            try {
                block().also { requireOwner() }
            } catch (_: kotlinx.serialization.SerializationException) {
                throw ApiError.InvalidResponse()
            }
        }

    private fun application(value: ListApplications200ResponseInner) =
        Application(json.encodeToJsonElement(value).jsonObject)

    suspend fun cached(): List<Application>? =
        cache.use(owner) { db ->
            requireOwner()
            db.applications().get()?.let {
                json.parseToJsonElement(it.payload).jsonArray.map { row ->
                    Application(row.jsonObject)
                }
            }
        }

    suspend fun refresh(): List<Application> = gate.withLock {
        val rows = io { api.listApplications().map(::application) }
        cache.use(owner) { db ->
            requireOwner()
            db.applications()
                .put(
                    ApplicationSnapshot(
                        payload = JsonArray(rows.map { it.data }).toString(),
                        refreshedAt = System.currentTimeMillis(),
                    )
                )
        }
        rows
    }

    suspend fun noteDraft(id: String): ApplicationNoteDraft? =
        cache.use(owner) { db ->
            requireOwner()
            db.applications().noteDraft(id)
        }

    suspend fun saveNoteDraft(id: String, value: String, baseline: String) =
        cache.use(owner) { db ->
            requireOwner()
            db.applications().noteDraft(ApplicationNoteDraft(id, value, baseline))
        }

    suspend fun clearNoteDraft(id: String) =
        cache.use(owner) { db ->
            requireOwner()
            db.applications().clearNoteDraft(id)
        }

    suspend fun create(body: JsonObject): String = io {
        api.createApplication(json.decodeFromJsonElement<CreateApplicationRequest>(body))
    }

    suspend fun update(id: String, body: JsonObject) = io {
        application(api.patchApplication(id, body))
    }

    suspend fun bulk(
        ids: List<String>,
        stage: String? = null,
        tags: List<String>? = null,
        reason: String? = null,
    ) = io {
        require(ids.size in 1..200) { "Select up to 200 applications." }
        api.patchApplications(
                buildJsonObject {
                    put("ids", JsonArray(ids.map(::JsonPrimitive)))
                    stage?.let { put("status", it) }
                    tags?.let { put("addTags", JsonArray(it.map(::JsonPrimitive))) }
                    reason?.let { put("closedReason", it) }
                }
            )
            .updated
    }

    suspend fun delete(ids: List<String>) = io {
        require(ids.size in 1..200)
        api.bulkDeleteApplications(DeleteApplicationsRequest(ids)).deleted
    }

    suspend fun import(rows: List<JsonObject>) = io {
        require(rows.size in 1..500)
        api.importApplications(
                json.decodeFromJsonElement<ImportApplicationsRequest>(
                    buildJsonObject { put("items", JsonArray(rows)) }
                )
            )
            .imported
    }

    suspend fun posting(input: String): JsonObject = io {
        json
            .encodeToJsonElement(
                api.aiParseApplicationPosting(AiParseApplicationPostingRequest(input))
            )
            .jsonObject
    }

    suspend fun note(id: String, body: JsonObject) = io {
        application(
            api.addApplicationNote(id, json.decodeFromJsonElement<AddApplicationNoteRequest>(body))
        )
    }

    suspend fun interview(id: String, entryId: String?, body: JsonObject) = io {
        application(
            if (entryId == null)
                api.addApplicationInterview(
                    id,
                    json.decodeFromJsonElement<AddApplicationInterviewRequest>(body),
                )
            else
                api.updateApplicationInterview(
                    id,
                    entryId,
                    json.decodeFromJsonElement<UpdateApplicationInterviewRequest>(body),
                )
        )
    }

    suspend fun timeline(id: String, entryId: String, body: JsonObject) = io {
        application(
            api.updateApplicationTimelineEntry(
                id,
                entryId,
                json.decodeFromJsonElement<UpdateApplicationTimelineEntryRequest>(body),
            )
        )
    }

    suspend fun deleteEntry(id: String, entryId: String) = io {
        application(api.deleteApplicationTimelineEntry(id, entryId))
    }

    suspend fun documents(): List<JsonObject> = io {
        documents.listDocuments(trashed = false).map { json.encodeToJsonElement(it).jsonObject }
    }

    suspend fun attach(id: String, kind: String, file: java.io.File) = io {
        application(
            api.attachApplicationDocument(
                id,
                ApplicationsApi.KindAttachApplicationDocument.entries.first { it.value == kind },
                file,
            )
        )
    }

    suspend fun detach(id: String, kind: String) = io {
        application(
            api.removeApplicationDocument(
                id,
                ApplicationsApi.KindRemoveApplicationDocument.entries.first { it.value == kind },
            )
        )
    }
}
