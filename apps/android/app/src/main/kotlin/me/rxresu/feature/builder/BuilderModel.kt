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
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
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
        combine(store.state.mapNotNull { it.document }.map { renderInput(it) }, previewVisible) {
                input,
                visible ->
                input.takeIf { visible }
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
                        PreviewState(pages, false, null, rendered.lostCharacters)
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

    private fun record(millis: Long) {
        renderTimes += millis
        val sorted = renderTimes.sorted()
        android.util.Log.i(
            NativeCoreEngine.PERF,
            "preview n=${sorted.size} p50=${sorted[sorted.size / 2]} p95=${sorted[(sorted.size * 95 / 100).coerceAtMost(sorted.size - 1)]} ms",
        )
    }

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
                    PreviewState(rasterize(rendered.pdf), false, null, rendered.lostCharacters)
            }
                .onFailure { error ->
                    if (error is CancellationException) throw error
                    mutablePreview.update {
                        it.copy(error = resources.getString(R.string.builder_preview_failed))
                    }
                }
        }
    }

    /** The current draft as a file, built on device. */
    suspend fun export(format: ExportFormat): ExportFile {
        val document = store.state.value.document ?: error("Not loaded")
        val engine = app.renderer.engine
        val bytes =
            if (kind == "letter") app.renderer.render("letter", renderInput(document), images).pdf
            else {
                val raw = document.getValue("data")
                if (format == ExportFormat.Json)
                    return ExportFile(
                        exportJson.encodeToString(JsonElement.serializer(), raw).toByteArray(),
                        fileName(document, format),
                        format,
                    )
                val data =
                    Json.parseToJsonElement(
                        engine
                            .call(
                                "resume.exportData",
                                buildJsonObject {
                                    put("data", raw)
                                    put("target", "resume")
                                }
                                    .toString(),
                            )
                            .json ?: "null"
                    )
                when (format) {
                    ExportFormat.Pdf ->
                        app.renderer
                            .render("pdf", buildJsonObject { put("data", data) }, images)
                            .pdf
                    ExportFormat.Docx ->
                        app.renderer.export("export.docx", data).blobs.getValue("file")
                    ExportFormat.Odt ->
                        app.renderer.export("export.odt", data).blobs.getValue("file")
                    ExportFormat.Markdown ->
                        Json.parseToJsonElement(
                                engine
                                    .call(
                                        "resume.markdown",
                                        buildJsonObject { put("data", data) }.toString(),
                                    )
                                    .json!!
                            )
                            .jsonPrimitive
                            .content
                            .toByteArray()
                    ExportFormat.Json -> error("unreachable")
                }
            }
        return ExportFile(bytes, fileName(document, format), format)
    }

    /** "First-Last-Resume" like the web; falls back to the document's name. */
    private fun fileName(document: JsonObject, format: ExportFormat): String {
        fun words(text: String?) =
            text
                .orEmpty()
                .replace(Regex("[\\\\/:*?\"<>|]"), "")
                .trim()
                .split(Regex("\\s+"))
                .filter { it.isNotEmpty() }
        val name = (document["name"] as? JsonPrimitive)?.contentOrNull
        val person =
            if (kind == "resume")
                words(
                    document["data"]
                        ?.jsonObject
                        ?.get("basics")
                        ?.jsonObject
                        ?.get("name")
                        ?.jsonPrimitive
                        ?.contentOrNull
                )
            else emptyList()
        val suffix = if (kind == "resume") listOf("Resume") else listOf("Cover", "Letter")
        val base =
            if (person.isNotEmpty()) (person + suffix).joinToString("-")
            else
                (words(name) + if (kind == "letter") suffix else emptyList())
                    .joinToString("-")
                    .ifEmpty { "Resume" }
        return "$base.${format.extension}"
    }

    /** Saves what's left and stops; the replay worker sends it later if this device is offline. */
    fun close() {
        if (app.openDraft == "$kind:$id") app.openDraft = null
        runCatching {
            app.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(network)
        }
        app.scope.launch(Dispatchers.Main.immediate) {
            try {
                store.flush()
                if (store.pending) app.scheduleReplay()
            } finally {
                scope.cancel()
            }
        }
    }

    fun flushInBackground() {
        scope.launch {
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
                // In the letter's language, like the web (the app's own language today).
                put("greeting", resources.getString(R.string.letter_greeting))
                put("teamGreeting", resources.getString(R.string.letter_team_greeting))
                put("hiringTeam", resources.getString(R.string.letter_hiring_team))
                put("signOff", resources.getString(R.string.letter_sign_off))
                (document["letterDate"] as? JsonPrimitive)
                    ?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
                    ?.let {
                        runCatching {
                            LocalDate.parse(it)
                                .format(
                                    DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)
                                        .withLocale(Locale.getDefault())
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
