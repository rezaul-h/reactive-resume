package me.rxresu.core

import androidx.room.withTransaction
import java.io.File
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import me.rxresu.core.generated.api.*
import me.rxresu.core.generated.model.*

data class LibrarySnapshot(val documents: List<Document>, val loaded: Boolean)

data class JobChoice(val id: String, val company: String, val role: String)

data class CreatedDocument(val id: String, val type: String)

/** All operations use the generated client and one immutable account/sign-in binding. */
class DocumentsRepository(
    private val auth: AuthRepository,
    val owner: Session,
    private val cache: DocumentCache,
) {
    private val json = NativeApi.json
    private val http = apiHttpClient(auth, owner)
    private val base = owner.origin + "/api/openapi"
    private val documents = DocumentsApi(base, http)
    private val resumes = ResumesApi(base, http)
    private val letters = CoverLettersApi(base, http)
    private val gate = Mutex()
    private var username: String? = null

    private fun requireOwner() {
        if (auth.session.value?.sessionId != owner.sessionId) throw ApiError.AccountChanged()
    }

    private suspend fun <T> io(block: () -> T): T =
        withContext(Dispatchers.IO) {
            requireOwner()
            try {
                block().also { requireOwner() }
            } catch (e: ApiError) {
                throw e
            } catch (_: kotlinx.serialization.SerializationException) {
                throw ApiError.InvalidResponse()
            }
        }

    suspend fun cached(): LibrarySnapshot =
        cache.use(owner) { db ->
            requireOwner()
            LibrarySnapshot(db.documents().all(), db.documents().snapshot() != null)
        }

    suspend fun refresh(): LibrarySnapshot = gate.withLock {
        val old = cached().documents.associateBy { it.key }
        val rows = io {
            (documents.listDocuments(trashed = false) + documents.listDocuments(trashed = true))
                .map { item ->
                    val key = "${item.type.value}:${item.id}"
                    val previous = old[key]
                    val template =
                        if (
                            item.type == ListDocuments200ResponseInner.Type.RESUME &&
                                item.trashedAt == null
                        ) {
                            if (
                                previous?.updatedAt == item.updatedAt.toInstant().toEpochMilli() &&
                                    previous.template != null
                            )
                                previous.template
                            else
                                resumes
                                    .getResume(item.id)
                                    .data["metadata"]
                                    ?.jsonObject
                                    ?.get("template")
                                    ?.jsonPrimitive
                                    ?.contentOrNull
                        } else previous?.template
                    Document(
                        key,
                        item.id,
                        item.type.value,
                        item.name,
                        item.tags,
                        item.isLocked,
                        item.isPublic,
                        item.slug,
                        item.trashedAt?.toInstant()?.toEpochMilli(),
                        item.createdAt.toInstant().toEpochMilli(),
                        item.updatedAt.toInstant().toEpochMilli(),
                        item.application?.id,
                        item.application?.company,
                        item.application?.role,
                        template,
                    )
                }
        }
        cache.use(owner) { db ->
            requireOwner()
            db.withTransaction {
                db.documents().clear()
                db.documents().insert(rows)
                db.documents().stamp(DocumentSnapshot(refreshedAt = System.currentTimeMillis()))
            }
        }
        LibrarySnapshot(rows, true)
    }

    suspend fun rename(doc: Document, name: String) = io {
        documents.renameDocument(
            RenameDocumentRequest(
                RenameDocumentRequest.Type.valueOf(doc.type.uppercase()),
                doc.id,
                name,
            )
        )
    }

    suspend fun tags(doc: Document, tags: List<String>) = io {
        documents.setDocumentTags(
            SetDocumentTagsRequest(
                SetDocumentTagsRequest.Type.valueOf(doc.type.uppercase()),
                doc.id,
                tags,
            )
        )
    }

    suspend fun lock(doc: Document, locked: Boolean) = io {
        documents.lockDocument(
            LockDocumentRequest(
                LockDocumentRequest.Type.valueOf(doc.type.uppercase()),
                doc.id,
                locked,
            )
        )
    }

    suspend fun sharing(doc: Document, public: Boolean) = io {
        resumes.updateResume(doc.id, UpdateResumeRequest(isPublic = public))
        Unit
    }

    private fun ref(doc: Document) =
        TrashDocumentRequest(TrashDocumentRequest.Type.valueOf(doc.type.uppercase()), doc.id)

    suspend fun trash(doc: Document) = io { documents.trashDocument(ref(doc)) }

    suspend fun restore(doc: Document) = io { documents.restoreDocument(ref(doc)) }

    suspend fun purge(doc: Document) = io { documents.purgeDocument(ref(doc)) }

    suspend fun duplicate(doc: Document): CreatedDocument = io {
        if (doc.type == "resume")
            CreatedDocument(
                resumes.duplicateResume(
                    doc.id,
                    DuplicateResumeRequest(name = "${doc.name} (copy)", tags = doc.tags),
                ),
                "resume",
            )
        else CreatedDocument(letters.duplicateCoverLetter(doc.id).id, "letter")
    }

    suspend fun create(sample: Boolean = false): CreatedDocument = io {
        CreatedDocument(
            resumes.createResume(
                CreateResumeRequest(
                    name = if (sample) "Sample resume" else "Untitled resume",
                    tags = emptyList(),
                    autoName = !sample,
                    withSampleData = sample,
                )
            ),
            "resume",
        )
    }

    suspend fun createLetter(): CreatedDocument {
        val resume =
            cached()
                .documents
                .filter { it.type == "resume" && it.trashedAt == null }
                .maxByOrNull { it.updatedAt }
        return io {
            CreatedDocument(
                letters
                    .createCoverLetter(
                        CreateCoverLetterRequest("Untitled letter", resumeId = resume?.id)
                    )
                    .id,
                "letter",
            )
        }
    }

    suspend fun jobs(): List<JobChoice> = io {
        ApplicationsApi(base, http)
            .listApplications()
            .filter { it.status.value != "closed" }
            .map { JobChoice(it.id, it.company, it.role) }
    }

    suspend fun copyForJob(doc: Document, job: JobChoice?, name: String): CreatedDocument = io {
        CreatedDocument(
            documents.copyResumeForJob(CopyResumeForJobRequest(doc.id, job?.id, name)),
            "resume",
        )
    }

    suspend fun link(doc: Document, applicationId: String?) = io {
        documents.linkDocumentApplication(
            LinkDocumentApplicationRequest(
                LinkDocumentApplicationRequest.Type.valueOf(doc.type.uppercase()),
                doc.id,
                applicationId,
            )
        )
    }

    suspend fun publicUrl(doc: Document): String? = io {
        if (doc.type != "resume" || !doc.isPublic || doc.slug == null) null
        else {
            val user =
                username
                    ?: AuthenticationApi(base, http).getProfile().username.also { username = it }
            val url =
                okhttp3.HttpUrl.Builder()
                    .scheme(java.net.URI(owner.origin).scheme)
                    .host(java.net.URI(owner.origin).host)
                    .apply {
                        val port = java.net.URI(owner.origin).port
                        if (port != -1) port(port)
                    }
                    .addPathSegment(user)
                    .addPathSegment(doc.slug)
                    .build()
            url.toString()
        }
    }

    suspend fun hasAi(): Boolean = io {
        AIProvidersApi(base, http).listAiProviders().any {
            it.enabled && it.testStatus == "success"
        }
    }

    /**
     * JSON imports remain server-validated. PDF/Word explicitly require consent before sending to
     * AI.
     */
    suspend fun importFile(file: File, allowAi: Boolean): CreatedDocument = io {
        val extension = file.extension.lowercase()
        if (extension == "pdf" || extension == "docx") {
            require(allowAi) { "PDF and Word import needs an AI connection and your consent." }
            val part =
                ParseResumePdfRequestFile(
                    file.name,
                    Base64.getEncoder().encodeToString(file.readBytes()),
                )
            val ai = AIApi(base, http)
            val data =
                if (extension == "pdf") ai.parseResumePdf(ParseResumePdfRequest(part))
                else
                    ai.parseResumeDocx(
                        ParseResumeDocxRequest(
                            part,
                            ParseResumeDocxRequest.MediaType
                                .APPLICATION_SLASH_VND_PERIOD_OPENXMLFORMATS_OFFICEDOCUMENT_PERIOD_WORDPROCESSINGML_PERIOD_DOCUMENT,
                        )
                    )
            CreatedDocument(resumes.importResume(ImportResumeRequest(data)), "resume")
        } else {
            var parsed = Json.parseToJsonElement(file.readText()).jsonObject
            if (
                parsed["data"] is JsonObject &&
                    parsed["sections"] == null &&
                    parsed["metadata"] == null
            )
                parsed = parsed.getValue("data").jsonObject
            if (parsed["format"]?.jsonPrimitive?.contentOrNull == "reactive-resume-cover-letter") {
                CreatedDocument(
                    letters.importCoverLetter(ImportCoverLetterRequest(parsed)).id,
                    "letter",
                )
            } else {
                val format =
                    when {
                        parsed["sections"] == null && parsed["metadata"] == null ->
                            ResumesApi.FormatImportResumeFile.JSON_RESUME
                        parsed["metadata"]?.jsonObject?.get("layout") is JsonArray ->
                            ResumesApi.FormatImportResumeFile.REACTIVE_RESUME_V4
                        parsed["metadata"]?.jsonObject?.get("page") == null ->
                            ResumesApi.FormatImportResumeFile.REACTIVE_RESUME_V4
                        else -> ResumesApi.FormatImportResumeFile.REACTIVE_RESUME
                    }
                // Normalize account-export wrappers before passing the file to the generated
                // multipart operation.
                val normalized =
                    File(file.parentFile, "normalized-${java.util.UUID.randomUUID()}.json")
                try {
                    normalized.writeText(parsed.toString())
                    CreatedDocument(resumes.importResumeFile(normalized, format), "resume")
                } finally {
                    normalized.delete()
                }
            }
        }
    }
}
