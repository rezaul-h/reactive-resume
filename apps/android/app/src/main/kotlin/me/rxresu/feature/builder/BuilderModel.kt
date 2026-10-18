package me.rxresu.feature.builder

import android.content.res.Resources
import android.graphics.pdf.PdfRenderer
import android.net.ConnectivityManager
import android.net.Network
import android.os.ParcelFileDescriptor
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.createBitmap
import java.io.File
import java.time.LocalDate
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import me.rxresu.App
import me.rxresu.R
import me.rxresu.core.*

/** Rendered pages, drawn once at a fixed width and scaled for zoom. */
class PdfPages(val bitmaps: List<ImageBitmap>, val pdf: ByteArray)

data class PreviewState(
    val pages: PdfPages? = null,
    val rendering: Boolean = false,
    /** Why the latest render failed; the previous pages stay on screen. */
    val error: String? = null,
    val lostCharacters: List<String>? = null,
    val pageMap: JsonObject? = null,
)

enum class ExportFormat(val extension: String, val mime: String) {
    Pdf("pdf", "application/pdf"),
    Docx("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    Odt("odt", "application/vnd.oasis.opendocument.text"),
    Json("json", "application/json"),
    Markdown("md", "text/markdown"),
}

class ExportFile(val bytes: ByteArray, val name: String, val format: ExportFormat)

/**
 * One open document: its draft store, the live preview and exports. Lives across configuration
 * changes (held by MainViewModel) and closes when the builder leaves the back stack.
 */
class BuilderModel(
    private val app: App,
    session: Session,
    val id: String,
    val kind: String,
    private val resources: Resources,
    private val pageWidthPx: Int,
) {
    val writeFocus = MutableStateFlow<String?>(null)
    val letterChanging = MutableStateFlow(false)

    /** Schema path, e.g. sections.experience.items.<id>.company (indices also accepted). */
    fun focusWriteField(path: String) {
        writeFocus.value = path
    }

    val writeServices =
        WriteServices(app.renderer.engine, session.origin, apiHttpClient(app.auth, session))
    private val richTextJobs = mutableMapOf<List<String>, Job>()
    private val dateJobs = mutableMapOf<List<String>, Job>()
    private val dateLock = Mutex()
    private val writeTasks = mutableSetOf<Job>()

    private suspend fun awaitWriteEdits() {
        richTextJobs.values.toList().joinAll()
        dateJobs.values.toList().joinAll()
        writeTasks.toList().filter { it != currentCoroutineContext()[Job] }.joinAll()
    }

    fun undo() {
        if (letterChanging.value) return
        scope.launch {
            awaitWriteEdits()
            store.undo()
        }
    }

    fun redo() {
        if (letterChanging.value) return
        scope.launch {
            awaitWriteEdits()
            store.redo()
        }
    }

    fun launchWriteTask(block: suspend CoroutineScope.() -> Unit): Job =
        scope.launch(block = block).also { job ->
            writeTasks += job
            job.invokeOnCompletion { writeTasks -= job }
        }

    fun saveDate(
        path: List<String>,
        part: String,
        value: JsonElement,
        options: JsonObject,
        single: Boolean,
        result: (Result<JsonObject>) -> Unit,
    ) {
        val key = path + part
        dateJobs.remove(key)?.cancel()
        dateJobs[key] = scope.launch {
            try {
                val parsed =
                    if (part == "start" || part == "end")
                        writeServices
                            .readDate(value.jsonPrimitive.content, options.writeText("locale"))
                            ?.let(::JsonPrimitive) ?: JsonNull
                    else value
                dateLock.withLock {
                    val data = store.state.value.document?.get("data") ?: return@withLock
                    val before =
                        WriteData.get(data, path + "dates") as? JsonObject ?: WriteData.dates()
                    val updated =
                        if (part == "structured") JsonObject(before.filterKeys { it != "raw" })
                        else if (part == "raw") JsonObject(before + ("raw" to value))
                        else
                            JsonObject(
                                before.filterKeys { it != "raw" } +
                                    (part to parsed) +
                                    if (part == "present" && parsed.jsonPrimitive.boolean)
                                        mapOf("end" to JsonNull)
                                    else emptyMap()
                            )
                    val formatted = writeServices.formatDates(updated, options)
                    store.update((path + "dates").joinToString(".")) { current ->
                        if (
                            WriteData.get(current, path + "dates") !=
                                WriteData.get(data, path + "dates")
                        )
                            current
                        else
                            WriteData.edit(current, path) {
                                JsonObject(
                                    it.jsonObject +
                                        ("dates" to updated) +
                                        ((if (single) "date" else "period") to
                                            JsonPrimitive(formatted))
                                )
                            }
                    }
                    result(Result.success(updated))
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                result(Result.failure(error))
            }
        }
    }

    /** Work survives closing a Write sheet; final pending edit is included before draft flush. */
    fun saveRichText(
        path: List<String>,
        snapshot: me.rxresu.core.richtext.RichTextImport.Editable,
        result: (Result<String>) -> Unit,
    ) {
        // Read the store synchronously. Compose's incoming HTML can lag our previous save by
        // one frame; using that prop would discard the final keystroke during fast typing.
        val document = store.state.value.document ?: return
        val data = if (kind == "resume") document["data"] ?: return else document
        val baseline = (WriteData.get(data, path) as? JsonPrimitive)?.content ?: return
        richTextJobs.remove(path)?.cancel()
        richTextJobs[path] = scope.launch {
            try {
                val html = withContext(Dispatchers.Default) { snapshot.htmlForSave() }
                val currentDocument = store.state.value.document ?: return@launch
                val current =
                    if (kind == "resume") currentDocument["data"] ?: return@launch
                    else currentDocument
                if ((WriteData.get(current, path) as? JsonPrimitive)?.content != baseline)
                    return@launch
                result(Result.success(html))
                store.update(path.joinToString(".")) {
                    WriteData.set(it, path, JsonPrimitive(html))
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                result(Result.failure(error))
            }
        }
    }

    val origin = session.origin
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val drafts = Drafts(app.auth, session, app.documentCache)
    private val images = ImageAccess(session.origin, drafts.http)
    val store = DraftStore(drafts.remote(kind), drafts.persistence, app::online, scope)
    private val mutablePreview = MutableStateFlow(PreviewState())
    val preview = mutablePreview.asStateFlow()
    private val mutableOnline = MutableStateFlow(app.online())
    val online = mutableOnline.asStateFlow()
    private val renderTimes = mutableListOf<Long>()

    /**
     * Phones pause the preview while a panel covers it, as the web does; tablets always show it.
     */
    val previewVisible = MutableStateFlow(true)

    /** Check → Show on page: the section or entry outlined on the page. */
    val pin = MutableStateFlow<me.rxresu.core.IssueTarget?>(null)

    /** History: a version shown on the page, read-only, instead of the draft. */
    val versionPreview = MutableStateFlow<JsonObject?>(null)

    /**
     * The open assistant's proposed edits. While pending they show on the page (never saved): the
     * old text struck through, the new highlighted, as on the web.
     */
    val assistantProposals = MutableStateFlow<List<JsonObject>>(emptyList())

    /** The signed-in account's API, for Share, History and Check (blocking: call through [api]). */
    val raw
        get() = drafts.raw

    suspend fun <T> api(block: RawApi.() -> T): T =
        withContext(Dispatchers.IO) { drafts.raw.block() }

    /** A native-core method's JSON result. */
    suspend fun core(method: String, input: JsonObject): JsonElement =
        Json.parseToJsonElement(app.engine.call(method, input.toString()).json ?: "null")

    /** Saves what's pending; false when changes stay on this device (offline, conflict, locked). */
    suspend fun savePending(): Boolean {
        awaitWriteEdits()
        store.flush()
        return !store.pending
    }

    private val path = if (kind == "resume") "/resumes/$id" else "/cover-letters/$id"
    val versionsPath =
        if (kind == "resume") "/resumes/$id/versions" else "/cover-letters/$id/versions"

    /** Public link, address and visitor downloads: saved at once, outside the draft. */
    suspend fun updateResume(fields: JsonObject) {
        if (!savePending()) throw UnsavedChanges()
        store.adopt(api { send("PUT", path, fields.toString()) })
    }

    /** Reads the document's settings again after a change the reply doesn't carry (password). */
    suspend fun refreshSettings() {
        store.adopt(api { send("GET", path) })
    }

    /** Letter links and design: flush first, then adopt the server's updated sender/style copy. */
    suspend fun updateLetterDesign(fields: JsonObject) {
        if (letterChanging.value) throw UnsavedChanges()
        letterChanging.value = true
        try {
            if (!savePending()) throw UnsavedChanges()
            val revision = store.state.value.document?.get("revision") ?: return
            store.replace(
                api {
                    send(
                        "PUT",
                        path,
                        JsonObject(fields + ("expectedRevision" to revision)).toString(),
                    )
                }
            )
        } finally {
            letterChanging.value = false
        }
    }

    /** Restores a version; the server keeps the current state as "Before restore" first. */
    suspend fun restoreVersion(versionId: String) {
        if (!savePending()) throw UnsavedChanges()
        val restored = api { send("POST", "$versionsPath/$versionId/restore") }
        store.replace(JsonObject((store.state.value.document ?: JsonObject(emptyMap())) + restored))
        versionPreview.value = null
    }

    /** A version as the page shows it: the document with the version's content. */
    suspend fun loadVersion(versionId: String): JsonObject {
        val version = api { send("GET", "$versionsPath/$versionId") }
        val document = store.state.value.document ?: JsonObject(emptyMap())
        val data = version["data"] ?: JsonObject(emptyMap())
        return if (kind == "resume") JsonObject(document + ("data" to data))
        else JsonObject(document + data.jsonObject)
    }

    /** The current draft as a PDF (Check's parser view reads its text). */
    suspend fun renderPdf(): ByteArray {
        val document = store.state.value.document ?: error("Not loaded")
        return app.renderer
            .render(if (kind == "resume") "pdf" else "letter", renderInput(document), images)
            .pdf
    }

    class UnsavedChanges : Exception("Changes aren't saved yet")

    /** The account's username, for public links; fetched once. */
    private var username: String? = null

    suspend fun username(): String =
        username
            ?: api { send("GET", "/auth/profile") }
                .at("username")
                .string
                .orEmpty()
                .also { username = it }

    private val network =
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scope.launch {
                    mutableOnline.value = true
                    // Changes made offline are sent as soon as the connection comes back.
                    store.flush()
                }
            }

            override fun onLost(network: Network) {
                scope.launch { mutableOnline.value = app.online() }
            }
        }

    init {
        app.openDraft = "$kind:$id"
        store.onPending = app::scheduleReplay
        app.getSystemService(ConnectivityManager::class.java)
            .registerDefaultNetworkCallback(network)
        scope.launch { store.open(id) }
        scope.launch { previewLoop() }
        // The network can stay up while the server is unreachable; no callback fires then.
        scope.launch {
            while (true) {
                delay(SERVER_RETRY_MS)
                if (store.state.value.status == SaveStatus.Offline && app.online()) store.flush()
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun previewLoop() {
        var first = true
        combine(
                store.state.mapNotNull { it.document },
                versionPreview,
                previewVisible,
                assistantProposals,
            ) { document, version, visible, proposals ->
                if (!visible) null
                else if (version != null) renderInput(version)
                else renderInput(markProposals(document, proposals))
            }
            .filterNotNull()
            .distinctUntilChanged()
            .collectLatest { input ->
                // Wait for a pause in typing; the first render starts at once. A newer edit cancels
                // this wait (or discards a render already running on the core's thread).
                if (!first) delay(PREVIEW_DEBOUNCE_MS)
                first = false
                mutablePreview.update { it.copy(rendering = true) }
                try {
                    val rendered =
                        app.renderer.render(
                            if (kind == "resume") "pdf" else "letter",
                            input,
                            images,
                        )
                    val pages = rasterize(rendered.pdf)
                    record(rendered.millis)
                    mutablePreview.update {
                        PreviewState(pages, false, null, rendered.lostCharacters, rendered.pageMap)
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    // The engine's message only (no document content).
                    android.util.Log.w(
                        NativeCoreEngine.PERF,
                        "preview failed: ${error.message?.replace("\n", " ")?.take(600)}",
                    )
                    mutablePreview.update {
                        it.copy(
                            rendering = false,
                            error =
                                if (error.message?.startsWith("Fonts could not be loaded") == true)
                                    resources.getString(R.string.builder_preview_fonts)
                                else resources.getString(R.string.builder_preview_failed),
                        )
                    }
                }
            }
    }

    /** The page as it would read with the pending proposals (web `markProposals`); preview only. */
    private suspend fun markProposals(document: JsonObject, proposals: List<JsonObject>): JsonObject {
        if (proposals.isEmpty()) return document
        return runCatching {
                val resume = kind == "resume"
                var value: JsonElement =
                    if (resume) document.getValue("data") else document["content"] ?: JsonPrimitive("")
                val states =
                    core(
                            if (resume) "proposals.state" else "proposals.stateIn",
                            buildJsonObject {
                                put(if (resume) "data" else "value", value)
                                put("proposals", JsonArray(proposals))
                            },
                        )
                        .jsonArray
                proposals.forEachIndexed { index, proposal ->
                    if (states.getOrNull(index)?.jsonPrimitive?.content != "pending") return@forEachIndexed
                    if (proposal["status"]?.jsonPrimitive?.contentOrNull == "rejected") return@forEachIndexed
                    val before = proposal["before"]?.jsonPrimitive?.contentOrNull ?: return@forEachIndexed
                    val after = proposal["after"]?.jsonPrimitive?.contentOrNull ?: return@forEachIndexed
                    val marked = JsonObject(proposal + ("after" to JsonPrimitive(markChange(before, after))))
                    val result =
                        core(
                                if (resume) "proposals.apply" else "proposals.applyTo",
                                buildJsonObject {
                                    put(if (resume) "data" else "value", value)
                                    put("proposal", marked)
                                },
                            )
                            .jsonObject
                    if (resume) {
                        if (result["applied"]?.jsonPrimitive?.booleanOrNull == true)
                            value = result.getValue("data")
                    } else (result["value"] as? JsonPrimitive)?.takeIf { it.isString }?.let { value = it }
                }
                JsonObject(document + ((if (resume) "data" else "content") to value))
            }
            .getOrDefault(document)
    }

    private fun record(millis: Long) {
        renderTimes += millis
        val sorted = renderTimes.sorted()
        android.util.Log.i(
            NativeCoreEngine.PERF,
            "preview n=${sorted.size} p50=${sorted[sorted.size / 2]} p95=${sorted[(sorted.size * 95 / 100).coerceAtMost(sorted.size - 1)]} ms",
        )
    }

    suspend fun letterFraming(document: JsonObject): JsonObject =
        core("letter.framing", renderInput(document)).jsonObject

    private fun renderInput(document: JsonObject) = renderInput(kind, document, resources)

    private suspend fun rasterize(pdf: ByteArray) =
        rasterize(app.cacheDir, pdf, (pageWidthPx * 1.5f).toInt().coerceIn(600, 1800))

    fun retryPreview() {
        val document = store.state.value.document ?: return
        scope.launch {
            mutablePreview.update { it.copy(error = null) }
            runCatching {
                val rendered =
                    app.renderer.render(
                        if (kind == "resume") "pdf" else "letter",
                        renderInput(document),
                        images,
                    )
                mutablePreview.value =
                    PreviewState(
                        rasterize(rendered.pdf),
                        false,
                        null,
                        rendered.lostCharacters,
                        rendered.pageMap,
                    )
            }
                .onFailure { error ->
                    if (error is CancellationException) throw error
                    mutablePreview.update {
                        it.copy(error = resources.getString(R.string.builder_preview_failed))
                    }
                }
        }
    }

    /** Include the final rich-text snapshot, including when the export panel opens immediately. */
    suspend fun export(format: ExportFormat): ExportFile {
        awaitWriteEdits()
        return exportDocument(store.state.value.document ?: error("Not loaded"), kind, format)
    }

    /** The web's pair is two independent PDFs, never a concatenated PDF or archive. */
    suspend fun exportLetterPair(): List<ExportFile> {
        awaitWriteEdits()
        val letter = store.state.value.document ?: error("Not loaded")
        val resumeId = letter["sourceResumeId"].string ?: error("Choose a resume first")
        val resume = api { send("GET", "/resumes/$resumeId") }
        return listOf(
            exportDocument(resume, "resume", ExportFormat.Pdf),
            exportDocument(letter, "letter", ExportFormat.Pdf),
        )
    }

    suspend fun companionLetterId(): String? {
        val resume = store.state.value.document ?: return null
        if (resume["applicationId"].string.isNullOrBlank()) return null
        val applications = api { send("GET", "/applications") }.jsonArray.map { it.jsonObject }
        return me.rxresu.core.applications.selectedCompanionLetter(resume, applications)
    }

    suspend fun exportResumePair(expectedLetterId: String): List<ExportFile> {
        awaitWriteEdits()
        val resume = store.state.value.document ?: error("Not loaded")
        val letterId = companionLetterId() ?: error("No selected cover letter for this application")
        check(letterId == expectedLetterId) { "The selected cover letter changed. Review it before exporting." }
        val letter = api { send("GET", "/cover-letters/$letterId") }
        return listOf(
            exportDocument(resume, "resume", ExportFormat.Pdf),
            exportDocument(letter, "letter", ExportFormat.Pdf),
        )
    }

    private suspend fun exportDocument(
        document: JsonObject,
        documentKind: String,
        format: ExportFormat,
    ): ExportFile {
        val letter = documentKind == "letter"
        val raw = if (letter) document else document.getValue("data")
        val name = documentFileName(document, documentKind, format)
        if (format == ExportFormat.Json) {
            val data = if (letter) letterExportDocument(document) else raw
            return ExportFile(
                exportJson.encodeToString(JsonElement.serializer(), data).toByteArray(),
                name,
                format,
            )
        }
        val input = renderInput(documentKind, document, resources)
        if (letter && format == ExportFormat.Pdf)
            return ExportFile(app.renderer.render("letter", input, images).pdf, name, format)
        val composed = if (letter) core("letter.compose", input) else raw
        val data =
            core(
                "resume.exportData",
                buildJsonObject {
                    put("data", composed)
                    put("target", if (letter) "cover-letter" else "resume")
                },
            )
        val bytes =
            when (format) {
                ExportFormat.Pdf ->
                    app.renderer.render("pdf", buildJsonObject { put("data", data) }, images).pdf
                ExportFormat.Docx -> app.renderer.export("export.docx", data).blobs.getValue("file")
                ExportFormat.Odt -> app.renderer.export("export.odt", data).blobs.getValue("file")
                ExportFormat.Markdown ->
                    core("resume.markdown", buildJsonObject { put("data", data) })
                        .jsonPrimitive
                        .content
                        .toByteArray()
                ExportFormat.Json -> error("unreachable")
            }
        return ExportFile(bytes, name, format)
    }

    /** Saves what's left and stops; the replay worker sends it later if this device is offline. */
    fun close() {
        if (app.openDraft == "$kind:$id") app.openDraft = null
        runCatching {
            app.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(network)
        }
        app.scope.launch(Dispatchers.Main.immediate) {
            try {
                awaitWriteEdits()
                store.flush()
                if (store.pending) app.scheduleReplay()
            } finally {
                scope.cancel()
            }
        }
    }

    fun flushInBackground() {
        scope.launch {
            awaitWriteEdits()
            store.flush()
            if (store.pending) app.scheduleReplay()
        }
    }

    companion object {
        const val PREVIEW_DEBOUNCE_MS = 250L
        private const val SERVER_RETRY_MS = 15_000L
        private val exportJson = Json { prettyPrint = true }
    }
}

/** The native core's input for a resume (`pdf.*`) or a letter (`letter.*`). */
fun renderInput(kind: String, document: JsonObject, resources: Resources): JsonObject =
    if (kind == "resume") buildJsonObject { put("data", document.getValue("data")) }
    else
        buildJsonObject {
            put("letter", document)
            putJsonObject("words") {
                (document["letterDate"] as? JsonPrimitive)
                    ?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
                    ?.let {
                        runCatching {
                            val locale =
                                Locale.forLanguageTag(
                                    document.at("style", "metadata", "page", "locale").string
                                        ?: "en-US"
                                )
                            android.icu.text.DateFormat.getDateInstance(
                                    android.icu.text.DateFormat.LONG,
                                    locale,
                                )
                                .apply {
                                    timeZone = android.icu.util.TimeZone.getTimeZone("UTC")
                                }
                                .format(
                                    java.util.Date.from(
                                        LocalDate.parse(it)
                                            .atTime(12, 0)
                                            .toInstant(java.time.ZoneOffset.UTC)
                                    )
                                )
                        }
                            .getOrNull()
                            ?.let { date -> put("date", date) }
                    }
            }
        }

/**
 * PdfRenderer off the main thread: one white-backed bitmap per page (at most [maxPages]) at [width]
 * px.
 */
suspend fun rasterize(
    cacheDir: File,
    pdf: ByteArray,
    width: Int,
    maxPages: Int = Int.MAX_VALUE,
): PdfPages =
    withContext(Dispatchers.IO) {
        val file = File.createTempFile("render", ".pdf", cacheDir)
        try {
            file.writeBytes(pdf)
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                PdfRenderer(descriptor).use { renderer ->
                    val bitmaps =
                        (0 until minOf(renderer.pageCount, maxPages)).map { index ->
                            renderer.openPage(index).use { page ->
                                val bitmap = createBitmap(width, width * page.height / page.width)
                                bitmap.eraseColor(android.graphics.Color.WHITE)
                                page.render(
                                    bitmap,
                                    null,
                                    null,
                                    PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY,
                                )
                                bitmap.asImageBitmap()
                            }
                        }
                    PdfPages(bitmaps, pdf)
                }
            }
        } finally {
            file.delete()
        }
    }

private const val OLD_TEXT_COLOR = "#7d7b73"
private const val NEW_TEXT_BACKGROUND = "#d4efd9"
private val BLOCK = Regex("""^(<(p|li)(?:\s[^>]*)?>)([\s\S]*)(</\2>)$""", RegexOption.IGNORE_CASE)
private val LEAF_BLOCK = Regex("""<(p|li)(?:\s[^>]*)?>[\s\S]*?</\1>""", RegexOption.IGNORE_CASE)

private fun struck(html: String) = "<s style=\"color: $OLD_TEXT_COLOR\">$html</s>"

private fun highlighted(html: String) = "<mark data-color=\"$NEW_TEXT_BACKGROUND\">$html</mark>"

/** Web `markChange`: the old text struck through, then the new highlighted, inside the passage's block. */
internal fun markChange(before: String, after: String): String {
    // An addition keeps the passage and adds a block after it: only the new block is marked.
    if (after.startsWith(before) && after.length > before.length) {
        val added = after.substring(before.length)
        val marked =
            LEAF_BLOCK.replace(added) { block ->
                BLOCK.matchEntire(block.value)?.let {
                    it.groupValues[1] + highlighted(it.groupValues[3]) + it.groupValues[4]
                } ?: block.value
            }
        return before + if (marked == added) highlighted(added) else marked
    }
    val old = BLOCK.matchEntire(before)
    val next = BLOCK.matchEntire(after)
    if (old == null || next == null) return "${struck(before)} ${highlighted(after)}"
    return old.groupValues[1] + struck(old.groupValues[3]) + " " + highlighted(next.groupValues[3]) +
        old.groupValues[4]
}
