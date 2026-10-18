package me.rxresu.feature.ats

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import me.rxresu.R
import me.rxresu.app
import me.rxresu.core.*
import me.rxresu.feature.builder.PdfPages
import me.rxresu.feature.builder.rasterize

private const val MAX_CHECK_BYTES = 25_000_000L
private const val MAX_IMPORT_BYTES = 10L * 1024 * 1024

private sealed interface Check {
    data class Idle(val error: Int? = null) : Check

    data class Busy(val name: String, val step: Int) : Check

    data class Done(val file: File, val report: JsonObject) : Check

    /** The device couldn't read it; the server is offered, and used only if the person agrees. */
    data class Unreadable(val file: File, val name: String) : Check

    data object Importing : Check
}

private class CheckFailure(val text: Int) : Exception()

private class DeviceUnreadable : Exception()

/**
 * The web's checker on the device: native-core `ats.checkPdf` runs the same pdf.js and rules, so
 * the file never leaves the phone. Returns the report with `fullText`, as `POST /pdf-checks` does.
 */
private suspend fun checkOnDevice(
    engine: NativeCoreEngine,
    file: File,
    posting: String,
): JsonObject {
    val bytes = withContext(Dispatchers.IO) { file.readBytes() }
    val input = buildJsonObject {
        put("name", file.name)
        if (posting.isNotBlank()) put("jobDescription", posting)
    }
    val result =
        try {
            Json.parseToJsonElement(
                    engine.call("ats.checkPdf", input.toString(), mapOf("pdf" to bytes)).json
                        ?: "null"
                )
                .jsonObject
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            throw DeviceUnreadable()
        }
    when (result["error"].string) {
        null -> {}
        "too-large" -> throw CheckFailure(R.string.ats_error_large)
        "unreadable" -> throw CheckFailure(R.string.ats_error_unreadable)
        "password" -> throw CheckFailure(R.string.ats_error_encrypted)
        else -> throw DeviceUnreadable()
    }
    val report = result["report"] as? JsonObject ?: throw DeviceUnreadable()
    return JsonObject(report + ("fullText" to (result["fullText"] ?: JsonPrimitive(""))))
}

/**
 * The ATS checker: pick a PDF, the device reads it (native-core pdf.js, nothing uploaded), then the
 * score, what could cost a match, and the text as software reads it. A PDF the device can't read
 * may go to the server (`POST /pdf-checks`, stores nothing) after the person agrees. "Fix these in
 * the editor" imports the same file without AI and opens it. Signed-in only, so web's sign-up
 * pending import has no native counterpart.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AtsCheckerScreen(
    api: DiscoverApi,
    back: () -> Unit,
    openDocument: (CreatedDocument) -> Unit,
    startBlank: () -> Unit,
) {
    val context = LocalContext.current
    var state by remember { mutableStateOf<Check>(Check.Idle()) }
    var posting by rememberSaveable { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()

    /** Steps 1 and 2 of the progress list while [check] runs; neither reader reports progress. */
    suspend fun CoroutineScope.reading(name: String, check: suspend () -> JsonObject): JsonObject {
        state = Check.Busy(name, 1)
        val analysing = launch {
            delay(1500)
            state = Check.Busy(name, 2)
        }
        return try {
            check()
        } finally {
            analysing.cancel()
        }
    }

    fun run(name: String, copy: suspend (File) -> File) {
        job?.cancel()
        job = scope.launch {
            state = Check.Busy(name, 0)
            state =
                try {
                    val dir = File(context.cacheDir, "ats-check").apply { mkdirs() }
                    dir.listFiles()?.forEach { it.delete() }
                    val file = copy(File(dir, name.replace(Regex("[/\\\\:*?\"<>|]"), "-")))
                    try {
                        Check.Done(
                            file,
                            reading(name) { checkOnDevice(context.app.atsEngine, file, posting) },
                        )
                    } catch (_: DeviceUnreadable) {
                        Check.Unreadable(file, name)
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: CheckFailure) {
                    Check.Idle(error.text)
                } catch (_: ApiError.Offline) {
                    Check.Idle(R.string.ats_error_offline)
                } catch (_: Exception) {
                    Check.Idle(R.string.ats_error_generic)
                }
        }
    }

    fun sendToServer(unreadable: Check.Unreadable) {
        job?.cancel()
        job = scope.launch {
            state =
                try {
                    Check.Done(
                        unreadable.file,
                        reading(unreadable.name) { api.checkPdf(unreadable.file, posting) },
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (error: ApiError.Server) {
                    Check.Idle(
                        when (error.status) {
                            413 -> R.string.ats_error_large
                            429 -> R.string.ats_error_rate
                            400 -> R.string.ats_error_unreadable
                            else -> R.string.ats_error_generic
                        }
                    )
                } catch (_: ApiError.Offline) {
                    Check.Idle(R.string.ats_error_offline)
                } catch (_: Exception) {
                    Check.Idle(R.string.ats_error_generic)
                }
        }
    }

    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            uri ?: return@rememberLauncherForActivityResult
            val name =
                context.contentResolver
                    .query(
                        uri,
                        arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                        null,
                        null,
                        null,
                    )
                    ?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    } ?: "resume.pdf"
            run(name) { target ->
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        target.outputStream().use { output ->
                            // Refuse past the limit without reading the whole file.
                            if (input.copyTo(output, 64 * 1024) > MAX_CHECK_BYTES)
                                throw CheckFailure(R.string.ats_error_large)
                        }
                    } ?: throw CheckFailure(R.string.ats_error_unreadable)
                    if (target.length() > MAX_CHECK_BYTES)
                        throw CheckFailure(R.string.ats_error_large)
                    target
                }
            }
        }

    val importAndOpen: (File) -> Unit = { file ->
        job?.cancel()
        job = scope.launch {
            state = Check.Importing
            try {
                openDocument(api.importPdf(file))
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                state = Check.Idle(R.string.ats_error_import)
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(
                            if (state is Check.Done) R.string.ats_report else R.string.ats_checker
                        )
                    )
                },
                navigationIcon = {
                    IconButton(onClick = back) {
                        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
                    }
                },
            )
        },
        bottomBar = {
            (state as? Check.Done)?.let { done ->
                BottomAppBar {
                    if (done.file.length() > MAX_IMPORT_BYTES) {
                        OutlinedButton(
                            onClick = { state = Check.Idle() },
                            Modifier.weight(1f).padding(start = 16.dp),
                        ) {
                            Text(stringResource(R.string.ats_another))
                        }
                        Spacer(Modifier.width(8.dp))
                        Button(onClick = startBlank, Modifier.weight(1f).padding(end = 16.dp)) {
                            Text(stringResource(R.string.ats_start_blank))
                        }
                    } else
                        Button(
                            onClick = { importAndOpen(done.file) },
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        ) {
                            Text(stringResource(R.string.ats_fix))
                        }
                }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (val current = state) {
                is Check.Idle ->
                    Idle(
                        current.error,
                        posting,
                        { posting = it.take(20_000) },
                        { picker.launch(arrayOf("application/pdf")) },
                    ) {
                        run("Sample resume.pdf") { target ->
                            api.asset("/templates/pdf/onyx.pdf", target)
                        }
                    }
                is Check.Unreadable ->
                    ServerFallback(api.origin, { sendToServer(current) }) { state = Check.Idle() }
                is Check.Busy ->
                    Progress(current) {
                        job?.cancel()
                        state = Check.Idle()
                    }
                is Check.Importing ->
                    Column(
                        Modifier.fillMaxSize().padding(24.dp).semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement =
                            Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                    ) {
                        @OptIn(ExperimentalMaterial3ExpressiveApi::class) LoadingIndicator()
                        Text(
                            stringResource(R.string.ats_importing),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            stringResource(R.string.ats_importing_body),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                is Check.Done -> Result(current) { state = Check.Idle() }
            }
        }
    }
}

/** Shown only when the device couldn't read the file: sending it is the person's choice. */
@Composable
private fun ServerFallback(origin: String, send: () -> Unit, another: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            stringResource(R.string.ats_device_unreadable),
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(
            stringResource(R.string.ats_server_disclosure, origin.substringAfter("://")),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = send, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.ats_server_send))
        }
        OutlinedButton(onClick = another, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.ats_another))
        }
    }
}

@Composable
private fun Idle(
    error: Int?,
    posting: String,
    onPosting: (String) -> Unit,
    choose: () -> Unit,
    sample: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(stringResource(R.string.ats_headline), style = MaterialTheme.typography.headlineMedium)
        Text(stringResource(R.string.ats_intro), color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedCard(onClick = choose, modifier = Modifier.fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    painterResource(R.drawable.ic_upload_file),
                    null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Text(
                    stringResource(R.string.ats_choose),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    stringResource(R.string.ats_disclosure),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        error?.let {
            Text(
                stringResource(it),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        TextButton(onClick = sample, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text(stringResource(R.string.ats_sample))
        }
        OutlinedTextField(
            posting,
            onPosting,
            label = { Text(stringResource(R.string.ats_posting)) },
            placeholder = { Text(stringResource(R.string.ats_posting_hint)) },
            minLines = 3,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun Progress(state: Check.Busy, cancel: () -> Unit) {
    val steps = listOf(R.string.ats_step_open, R.string.ats_step_read, R.string.ats_step_check)
    Column(
        Modifier.padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            stringResource(R.string.ats_checking, state.name),
            style = MaterialTheme.typography.titleLarge,
            maxLines = 2,
        )
        steps.forEachIndexed { index, label ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                    when {
                        index < state.step ->
                            Icon(
                                painterResource(R.drawable.ic_check),
                                null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        index == state.step ->
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else -> RadioButton(false, null, enabled = false)
                    }
                }
                Text(
                    stringResource(label),
                    color =
                        if (index > state.step) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        OutlinedButton(onClick = cancel) { Text(stringResource(R.string.cancel)) }
    }
}

private data class IssueRow(val category: String, val tone: Int, val findings: List<JsonObject>)

/**
 * One row per category with something to fix, worst first (web `issueRows`). 0 blocker, 1 warning,
 * 2 tips only.
 */
private fun issueRows(report: JsonObject): List<IssueRow> =
    ((report["findings"] as? JsonArray).orEmpty() + (report["tips"] as? JsonArray).orEmpty())
        .filterIsInstance<JsonObject>()
        .groupBy { it.at("category").string.orEmpty() }
        .map { (category, findings) ->
            val severities = findings.map { it.at("severity").string }
            IssueRow(
                category,
                when {
                    "blocker" in severities -> 0
                    severities.all { it == "tip" } -> 2
                    else -> 1
                },
                findings,
            )
        }
        .sortedBy { it.tone }

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
private fun Result(done: Check.Done, reset: () -> Unit) {
    val report = done.report
    val score = report.at("score").number?.toInt() ?: 0
    val issues = (report["findings"] as? JsonArray)?.size ?: 0
    val rows = remember(report) { issueRows(report) }
    val jd = report["jd"] as? JsonObject
    var open by rememberSaveable {
        mutableStateOf(if (jd != null) "posting" else rows.firstOrNull()?.category)
    }
    var lens by rememberSaveable { mutableIntStateOf(0) }
    val description = stringResource(R.string.check_score_label, score)
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(84.dp).semantics(mergeDescendants = true) {
                        contentDescription = description
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    CircularWavyProgressIndicator(
                        progress = { score / 100f },
                        modifier = Modifier.fillMaxSize(),
                        color =
                            if (score >= 80) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.tertiary,
                    )
                    Text("$score", style = MaterialTheme.typography.headlineSmallEmphasized)
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        stringResource(
                            when {
                                score >= 80 -> R.string.check_verdict_clean
                                score >= 50 -> R.string.check_verdict_mostly
                                else -> R.string.check_verdict_hard
                            }
                        ),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        (if (issues > 0) pluralStringResource(R.plurals.ats_issues, issues, issues)
                        else stringResource(R.string.ats_no_issues)) +
                            " " +
                            stringResource(R.string.ats_score_meaning),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (report.at("document", "truncated").bool == true)
            item {
                Card(
                    colors =
                        CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer
                        )
                ) {
                    Text(
                        (report.at("document", "pageCount").number?.toInt() ?: 0).let {
                            pluralStringResource(R.plurals.ats_truncated, it, it)
                        },
                        Modifier.padding(16.dp),
                    )
                }
            }
        item {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf(R.string.ats_lens_report, R.string.ats_lens_page, R.string.ats_lens_text)
                    .forEachIndexed { index, label ->
                        SegmentedButton(
                            selected = lens == index,
                            onClick = { lens = index },
                            shape = SegmentedButtonDefaults.itemShape(index, 3),
                        ) {
                            Text(stringResource(label), maxLines = 1)
                        }
                    }
            }
        }
        when (lens) {
            0 -> {
                if (jd != null)
                    item {
                        Section(
                            stringResource(R.string.ats_posting_terms),
                            "${jd.at("matchedCount").number?.toInt() ?: 0}/${jd.at("totalTerms").number?.toInt() ?: 0}",
                            R.drawable.ic_fact_check,
                            MaterialTheme.colorScheme.tertiary,
                            open == "posting",
                            { open = if (open == "posting") null else "posting" },
                        ) {
                            val missing = jd.at("missingTerms").strings
                            val matched = jd.at("matchedTerms").strings
                            when {
                                (jd.at("totalTerms").number ?: 0.0) == 0.0 ->
                                    Hint(R.string.ats_posting_none)
                                missing.isEmpty() -> Hint(R.string.ats_posting_all)
                                else -> {
                                    Hint(R.string.ats_not_found)
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        missing.forEach {
                                            SuggestionChip(onClick = {}, label = { Text(it) })
                                        }
                                    }
                                    if (matched.isNotEmpty()) {
                                        Hint(R.string.ats_covered)
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            matched.forEach {
                                                FilterChip(
                                                    selected = true,
                                                    onClick = {},
                                                    label = { Text(it) },
                                                )
                                            }
                                        }
                                    }
                                    Hint(R.string.ats_coverage_note)
                                }
                            }
                        }
                    }
                items(rows, key = { it.category }) { row ->
                    val (label, _) =
                        PDF_CATEGORIES[row.category] ?: (R.string.pdf_category_content to 0)
                    val count = row.findings.size.toString()
                    Section(
                        stringResource(label),
                        if (row.category == "content")
                            stringResource(R.string.ats_not_scored, count)
                        else count,
                        if (row.tone == 2) R.drawable.ic_edit_note else R.drawable.ic_warning,
                        when (row.tone) {
                            0 -> MaterialTheme.colorScheme.error
                            1 -> MaterialTheme.colorScheme.tertiary
                            else -> MaterialTheme.colorScheme.primary
                        },
                        open == row.category,
                        { open = if (open == row.category) null else row.category },
                    ) {
                        row.findings.forEach { finding ->
                            val code = finding.at("code").string.orEmpty()
                            val (title, action) = PDF_MESSAGES[code] ?: return@forEach
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    stringResource(title),
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    stringResource(action),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                item { Hint(R.string.ats_disclaimer) }
                item {
                    TextButton(onClick = reset, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.ats_another))
                    }
                }
            }
            1 -> item { OriginalPages(done.file) }
            else ->
                item {
                    OutlinedCard(Modifier.fillMaxWidth()) {
                        SelectionContainer(Modifier.horizontalScroll(rememberScrollState())) {
                            Text(
                                report.at("fullText").string?.takeIf { it.isNotBlank() }
                                    ?: stringResource(R.string.pdf_no_text_layer_title),
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                    }
                }
        }
    }
}

@Composable
private fun Hint(text: Int) =
    Text(
        stringResource(text),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

@Composable
private fun Section(
    title: String,
    count: String,
    icon: Int,
    tint: androidx.compose.ui.graphics.Color,
    expanded: Boolean,
    toggle: () -> Unit,
    body: @Composable ColumnScope.() -> Unit,
) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        ListItem(
            headlineContent = { Text(title) },
            leadingContent = { Icon(painterResource(icon), null, tint = tint) },
            trailingContent = { Text(count, style = MaterialTheme.typography.labelLarge) },
            colors =
                ListItemDefaults.colors(
                    containerColor = androidx.compose.ui.graphics.Color.Transparent
                ),
            modifier =
                Modifier.clickable(onClickLabel = title, onClick = toggle).semantics {
                    stateDescription = if (expanded) "expanded" else "collapsed"
                },
        )
        if (expanded)
            Column(
                Modifier.padding(start = 56.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = body,
            )
    }
}

@Composable
private fun OriginalPages(file: File) {
    val context = LocalContext.current
    val width = LocalWindowInfo.current.containerSize.width
    var pages by remember { mutableStateOf<PdfPages?>(null) }
    LaunchedEffect(file) {
        pages =
            runCatching {
                rasterize(context.cacheDir, file.readBytes(), width.coerceAtMost(1600), 30)
            }
                .getOrNull()
    }
    val current = pages
    if (current == null)
        Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
    else
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            current.bitmaps.forEach {
                Image(
                    it,
                    null,
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
}
