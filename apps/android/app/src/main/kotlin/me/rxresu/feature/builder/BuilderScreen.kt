package me.rxresu.feature.builder

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import me.rxresu.R
import me.rxresu.core.ConflictChoice
import me.rxresu.core.Document
import me.rxresu.core.SaveStatus
import me.rxresu.feature.documents.Paper
import me.rxresu.feature.documents.documentBounds

/** The builder's panels, named as the web names its modes and sheets. */
enum class Panel(@StringRes val label: Int, @DrawableRes val icon: Int) {
    Write(R.string.builder_write, R.drawable.ic_edit),
    Page(R.string.builder_page, R.drawable.ic_description),
    Design(R.string.builder_design, R.drawable.ic_palette),
    Check(R.string.builder_check, R.drawable.ic_fact_check),
    Share(R.string.builder_share, R.drawable.ic_share),
    History(R.string.builder_history, R.drawable.ic_history),
    Export(R.string.builder_export, R.drawable.ic_download),
}

@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalMaterial3ExpressiveApi::class,
    ExperimentalMaterial3AdaptiveApi::class,
    ExperimentalSharedTransitionApi::class,
)
@Composable
fun BuilderScreen(
    model: BuilderModel,
    doc: Document?,
    shared: SharedTransitionScope,
    animated: AnimatedVisibilityScope,
    onBack: () -> Unit,
    initialPanel: String? = null,
    assistant: String? = null,
    ask: String? = null,
    openResumeDesign: (String) -> Unit = {},
) {
    val state by model.store.state.collectAsStateWithLifecycle()
    val preview by model.preview.collectAsStateWithLifecycle()
    val letterChanging by model.letterChanging.collectAsStateWithLifecycle()
    val editingLocked = state.locked || letterChanging
    val online by model.online.collectAsStateWithLifecycle()
    val window = currentWindowAdaptiveInfoV2()
    val directive = calculatePaneScaffoldDirective(window)
    val twoPane = directive.maxHorizontalPartitions > 1
    var panel by rememberSaveable {
        mutableStateOf(
            Panel.entries.firstOrNull { it.name == initialPanel }
                ?: if (twoPane) Panel.Write else Panel.Page
        )
    }
    if (twoPane && panel == Panel.Page) panel = Panel.Write
    // Letters have no checks or public link on the web; their Share is Export + History.
    val panels =
        Panel.entries.filter {
            !(twoPane && it == Panel.Page) &&
                !(model.kind == "letter" && (it == Panel.Check || it == Panel.Share))
        }
    val writeFocus by model.writeFocus.collectAsStateWithLifecycle()
    LaunchedEffect(writeFocus) { if (writeFocus != null) panel = Panel.Write }
    val versionPreview by model.versionPreview.collectAsStateWithLifecycle()
    // The page shows a version only while History (or, on phones, the page it opened) is open.
    LaunchedEffect(panel) {
        if (panel != Panel.History && panel != Panel.Page) model.versionPreview.value = null
        // Show-on-page outlines belong to Check (and the page it opened on phones).
        if (panel != Panel.Check && panel != Panel.Page) model.pin.value = null
    }
    val snackbar = remember { SnackbarHostState() }
    var assistantOpen by rememberSaveable { mutableStateOf(assistant != null || ask != null) }
    val restoredText = stringResource(R.string.builder_restored)
    val kindLabel =
        stringResource(
            if (model.kind == "resume") R.string.doc_resume_b3bd0
            else R.string.doc_cover_letter_80c40
        )
    val name =
        (state.document?.get("name") as? JsonPrimitive)?.contentOrNull ?: doc?.name ?: kindLabel
    // Phone Design shows the page above its controls, like the web's half-height sheet over the page.
    LaunchedEffect(twoPane, panel) {
        model.previewVisible.value = twoPane || panel == Panel.Page || panel == Panel.Design
    }
    LaunchedEffect(state.restored) { if (state.restored) snackbar.showSnackbar(restoredText) }
    // Going to the background saves at once, as the web does before unload.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { model.flushInBackground() }

    CompositionLocalProvider(LocalBuilderSnackbar provides snackbar) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbar, Modifier.padding(bottom = 88.dp)) },
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                name,
                                Modifier.documentBounds(
                                    "title:${model.kind}:${model.id}",
                                    shared,
                                    animated,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            SaveStatusLine(state.status, model.store::retry)
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                painterResource(R.drawable.ic_back),
                                stringResource(R.string.doc_back_b52b3),
                            )
                        }
                    },
                    actions = {
                        IconButton(onClick = { assistantOpen = true }) {
                            Icon(
                                painterResource(R.drawable.ic_auto_awesome),
                                stringResource(R.string.assistant_title),
                            )
                        }
                        IconButton(
                            onClick = model::undo,
                            enabled = state.canUndo && !editingLocked,
                        ) {
                            Icon(
                                painterResource(R.drawable.ic_undo),
                                stringResource(R.string.builder_undo),
                            )
                        }
                        IconButton(
                            onClick = model::redo,
                            enabled = state.canRedo && !editingLocked,
                        ) {
                            Icon(
                                painterResource(R.drawable.ic_redo),
                                stringResource(R.string.builder_redo),
                            )
                        }
                    },
                )
            },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                Column(Modifier.fillMaxSize()) {
                    if (state.status == SaveStatus.Offline || !online)
                        Banner(R.drawable.ic_cloud_off, R.string.builder_offline_banner)
                    if (state.locked)
                        Banner(
                            R.drawable.ic_lock,
                            if (model.kind == "resume") R.string.builder_locked_resume
                            else R.string.builder_locked_letter,
                        )
                    if (state.loadError && state.document == null)
                        Banner(R.drawable.ic_error, R.string.builder_load_failed, error = true)
                    val page: @Composable () -> Unit = {
                        PreviewPane(
                            model,
                            preview,
                            doc,
                            shared,
                            animated,
                            model::retryPreview,
                            versionPreview != null,
                        )
                    }
                    val main: @Composable () -> Unit = {
                        PanelContent(
                            panel,
                            model,
                            state.document,
                            editingLocked,
                            page,
                            // Check's fixes open Write on the field to edit (schema path).
                            openWrite = { field ->
                                model.focusWriteField(field?.let { "basics.$it" } ?: "basics")
                            },
                            openPage = if (twoPane) null else ({ panel = Panel.Page }),
                            openResumeDesign = openResumeDesign,
                        )
                    }
                    if (twoPane)
                        SupportingPaneScaffold(
                            directive = directive,
                            value =
                                calculateThreePaneScaffoldValue(
                                    directive.maxHorizontalPartitions,
                                    SupportingPaneScaffoldDefaults.adaptStrategies(),
                                    currentDestination =
                                        ThreePaneScaffoldDestinationItem<Nothing>(
                                            SupportingPaneScaffoldRole.Main,
                                            null,
                                        ),
                                ),
                            mainPane = { AnimatedPane { main() } },
                            supportingPane = { AnimatedPane { page() } },
                            modifier = Modifier.weight(1f),
                        )
                    else Box(Modifier.weight(1f)) { main() }
                }
                HorizontalFloatingToolbar(
                    expanded = true,
                    colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors(),
                    modifier =
                        Modifier.align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .imePadding()
                            .offset(y = -FloatingToolbarDefaults.ScreenOffset),
                ) {
                    panels.forEach { entry ->
                        val label = stringResource(entry.label)
                        FilledIconToggleButton(
                            checked = panel == entry,
                            onCheckedChange = { panel = entry },
                            colors =
                                IconButtonDefaults.filledIconToggleButtonColors(
                                    containerColor = androidx.compose.ui.graphics.Color.Transparent,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    checkedContainerColor = MaterialTheme.colorScheme.primary,
                                    checkedContentColor = MaterialTheme.colorScheme.onPrimary,
                                ),
                            modifier = Modifier.semantics { contentDescription = label },
                        ) {
                            Icon(painterResource(entry.icon), null)
                        }
                    }
                }
            }
        }
    }

    if (assistantOpen)
        CompositionLocalProvider(LocalBuilderSnackbar provides snackbar) {
            me.rxresu.feature.assistant.BuilderAssistantSheet(
                model,
                initialThread = assistant?.takeIf { it != "new" },
                ask = ask,
            ) {
                assistantOpen = false
            }
        }
    state.conflict?.let { remote ->
        ConflictSheet(
            kind = model.kind,
            name = name,
            locked = remote["isLocked"]?.jsonPrimitive?.booleanOrNull == true,
            onResolve = { model.store.resolve(it) },
        )
    }
}

@Composable
private fun SaveStatusLine(status: SaveStatus, retry: () -> Unit) {
    val style = MaterialTheme.typography.labelMedium
    Row(
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        when (status) {
            SaveStatus.Saving -> {
                CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp)
                Text(
                    stringResource(R.string.builder_saving),
                    style = style,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SaveStatus.Idle,
            SaveStatus.Saved -> {
                Icon(
                    painterResource(R.drawable.ic_cloud_done),
                    null,
                    Modifier.size(16.dp),
                    MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(R.string.builder_saved),
                    style = style,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SaveStatus.Offline -> {
                Icon(
                    painterResource(R.drawable.ic_cloud_off),
                    null,
                    Modifier.size(16.dp),
                    MaterialTheme.colorScheme.tertiary,
                )
                Text(
                    stringResource(R.string.builder_offline),
                    style = style,
                    color = MaterialTheme.colorScheme.tertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            SaveStatus.Error -> {
                Icon(
                    painterResource(R.drawable.ic_error),
                    null,
                    Modifier.size(16.dp),
                    MaterialTheme.colorScheme.error,
                )
                Text(
                    stringResource(R.string.builder_not_saved),
                    style = style,
                    color = MaterialTheme.colorScheme.error,
                )
                TextButton(onClick = retry, contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Text(stringResource(R.string.builder_retry), style = style)
                }
            }
        }
    }
}

@Composable
private fun Banner(@DrawableRes icon: Int, @StringRes text: Int, error: Boolean = false) {
    Surface(
        color =
            if (error) MaterialTheme.colorScheme.errorContainer
            else MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 12.dp).semantics(
                mergeDescendants = true
            ) {},
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(icon), null)
            Text(stringResource(text), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun PanelContent(
    panel: Panel,
    model: BuilderModel,
    document: JsonObject?,
    locked: Boolean,
    page: @Composable () -> Unit,
    openWrite: (String?) -> Unit,
    openPage: (() -> Unit)?,
    openResumeDesign: (String) -> Unit,
) {
    if (document == null && panel != Panel.Page && panel != Panel.Export) {
        Box(Modifier.fillMaxSize(), Alignment.Center) { LoadingIndicatorBox() }
        return
    }
    when (panel) {
        Panel.Page -> page()
        Panel.Write ->
            if (model.kind == "resume") WritePanel(model, document!!, locked)
            else LetterWritePanel(model, document!!, locked)
        Panel.Design ->
            if (openPage == null) DesignPanel(model, document!!, locked, openResumeDesign)
            else
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(0.4f).fillMaxWidth()) { page() }
                    HorizontalDivider()
                    Box(Modifier.weight(0.6f).fillMaxWidth()) {
                        DesignPanel(model, document!!, locked, openResumeDesign)
                    }
                }
        Panel.Check -> CheckPanel(model, document!!, locked, openWrite, openPage)
        Panel.Share -> SharePanel(model, document!!, locked)
        Panel.History -> HistoryPanel(model, locked, openPage)
        Panel.Export -> ExportPanel(model, document != null)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LoadingIndicatorBox() = LoadingIndicator()

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun PreviewPane(
    model: BuilderModel,
    preview: PreviewState,
    doc: Document?,
    shared: SharedTransitionScope,
    animated: AnimatedVisibilityScope,
    retry: () -> Unit,
    version: Boolean,
) {
    var scale by rememberSaveable { mutableFloatStateOf(1f) }
    val zoomIn = stringResource(R.string.a11y_zoom_in)
    val zoomOut = stringResource(R.string.a11y_zoom_out)
    val fitPage = stringResource(R.string.a11y_fit_page)
    val zoomActions = listOf(
        CustomAccessibilityAction(zoomIn) {
            scale = (scale * 1.25f).coerceAtMost(4f)
            true
        },
        CustomAccessibilityAction(zoomOut) {
            scale = (scale / 1.25f).coerceAtLeast(1f)
            true
        },
        CustomAccessibilityAction(fitPage) {
            scale = 1f
            true
        },
    )
    val horizontal = rememberScrollState()
    val listState = rememberLazyListState()
    // Check → Show on page: outline the finding's section or entry and scroll to its page.
    val pin by model.pin.collectAsStateWithLifecycle()
    val pinned = remember(pin, preview.pageMap) { pinRects(preview.pageMap, pin) }
    LaunchedEffect(pinned) { pinned.firstOrNull()?.let { listState.animateScrollToItem(it.first) } }
    val pinColor = MaterialTheme.colorScheme.primary
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainer)) {
        if (version)
            Surface(
                color = MaterialTheme.colorScheme.inverseSurface,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(painterResource(R.drawable.ic_history), null)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        stringResource(R.string.history_viewing_short),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    TextButton(
                        onClick = { model.versionPreview.value = null },
                        colors =
                            ButtonDefaults.textButtonColors(
                                contentColor = MaterialTheme.colorScheme.inversePrimary
                            ),
                    ) {
                        Text(stringResource(R.string.history_back_to_now))
                    }
                }
            }
        preview.error?.let { message ->
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(message, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = retry) { Text(stringResource(R.string.builder_retry)) }
                }
            }
        }
        preview.lostCharacters?.let { lost ->
            Surface(
                color = MaterialTheme.colorScheme.tertiaryContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    if (lost.isEmpty()) stringResource(R.string.builder_lost_characters_unknown)
                    else
                        androidx.compose.ui.platform.LocalResources.current.getQuantityString(
                            R.plurals.builder_lost_characters,
                            lost.size,
                            lost.joinToString(", "),
                        ),
                    Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        BoxWithConstraints(
            Modifier.weight(1f).fillMaxWidth().pointerInput(Unit) {
                // Pinch to zoom; one finger scrolls. Pages are drawn once and scaled.
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.count { it.pressed } >= 2) {
                            scale = (scale * event.calculateZoom()).coerceIn(1f, 4f)
                            event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
        ) {
            val width = maxWidth * scale
            val pages = preview.pages
            Box(Modifier.fillMaxSize().horizontalScroll(horizontal, enabled = scale > 1f)) {
                LazyColumn(
                    Modifier.width(width).fillMaxHeight(),
                    state = listState,
                    contentPadding =
                        PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 112.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    if (pages == null)
                        item {
                            Box {
                                if (doc != null)
                                    Paper(
                                        doc,
                                        model.origin,
                                        Modifier.documentBounds(
                                                "paper:${doc.key}",
                                                shared,
                                                animated,
                                            )
                                            .fillMaxWidth(),
                                    )
                                if (preview.error == null)
                                    Box(Modifier.matchParentSize(), Alignment.Center) {
                                        LoadingIndicatorBox()
                                    }
                            }
                        }
                    else
                        itemsIndexed(pages.bitmaps, key = { index, _ -> index }) { index, _ ->
                            val pageModifier =
                                if (index == 0 && doc != null)
                                    Modifier.documentBounds("paper:${doc.key}", shared, animated)
                                else Modifier
                            // Keep the old page until the new render is ready, then crossfade.
                            Crossfade(
                                pages.bitmaps.getOrNull(index),
                                animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
                                label = "page",
                            ) { bitmap ->
                                if (bitmap != null)
                                    Image(
                                        bitmap,
                                        contentDescription =
                                            stringResource(R.string.builder_page_number, index + 1),
                                        contentScale = ContentScale.FillWidth,
                                        modifier =
                                            pageModifier
                                                .semantics { customActions = zoomActions }
                                                .fillMaxWidth()
                                                .aspectRatio(bitmap.width.toFloat() / bitmap.height)
                                                .shadow(2.dp, RoundedCornerShape(4.dp))
                                                .clip(RoundedCornerShape(4.dp))
                                                .drawWithContent {
                                                    drawContent()
                                                    pinned
                                                        .filter { it.first == index }
                                                        .forEach { (_, box) ->
                                                            val pad = 3.dp.toPx()
                                                            drawRoundRect(
                                                                pinColor,
                                                                topLeft =
                                                                    Offset(
                                                                        box.left * size.width - pad,
                                                                        box.top * size.height - pad,
                                                                    ),
                                                                size =
                                                                    Size(
                                                                        box.width * size.width + 2 * pad,
                                                                        box.height * size.height + 2 * pad,
                                                                    ),
                                                                cornerRadius = CornerRadius(pad),
                                                                style = Stroke(2.dp.toPx()),
                                                            )
                                                        }
                                                },
                                    )
                            }
                        }
                }
            }
            if (preview.rendering && pages != null)
                LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ExportPanel(model: BuilderModel, ready: Boolean) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf<ExportFormat?>(null) }
    var failed by remember { mutableStateOf(false) }
    var includeLetter by remember(model.id) { mutableStateOf(false) }
    var pairBusy by remember(model.id) { mutableStateOf(false) }
    var pendingSave by remember { mutableStateOf<ExportFile?>(null) }
    val document by model.store.state.collectAsStateWithLifecycle()
    val defaultName = document.document?.let {
        documentFileName(it, model.kind, ExportFormat.Pdf).removeSuffix(".pdf")
    }.orEmpty()
    var fileName by rememberSaveable(model.id) { mutableStateOf<String?>(null) }
    val save =
        rememberLauncherForActivityResult(
            object : ActivityResultContracts.CreateDocument("application/octet-stream") {
                override fun createIntent(context: android.content.Context, input: String) =
                    super.createIntent(context, input)
                        .setType(pendingSave?.format?.mime ?: "application/octet-stream")
            }
        ) { uri ->
            val file = pendingSave
            pendingSave = null
            if (uri != null && file != null)
                scope.launch {
                    try {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            context.contentResolver.openOutputStream(uri)?.use {
                                it.write(file.bytes)
                            } ?: error("Could not write file")
                        }
                        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                    } catch (error: kotlinx.coroutines.CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        failed = true
                    }
                }
        }
    fun run(format: ExportFormat, share: Boolean) {
        busy = format
        failed = false
        scope.launch {
            try {
                val exported = model.export(format)
                val base = fileName.orEmpty().replace(Regex("[\\\\/:*?\"<>|]"), "").trim()
                val file = ExportFile(
                    exported.bytes,
                    if (base.isEmpty()) exported.name else "$base.${format.extension}",
                    format,
                )
                if (share) {
                    val target =
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            File(context.cacheDir, "exports")
                                .apply { mkdirs() }
                                .resolve(file.name)
                                .apply { writeBytes(file.bytes) }
                        }
                    val uri =
                        FileProvider.getUriForFile(context, "${context.packageName}.files", target)
                    val intent =
                        Intent(Intent.ACTION_SEND)
                            .setType(format.mime)
                            .putExtra(Intent.EXTRA_STREAM, uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    context.startActivity(Intent.createChooser(intent, file.name))
                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                } else {
                    pendingSave = file
                    save.launch(file.name)
                }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (_: Exception) {
                failed = true
            } finally {
                busy = null
            }
        }
    }
    val formats =
        listOf(
            ExportFormat.Pdf to R.string.builder_export_pdf,
            ExportFormat.Docx to R.string.builder_export_docx,
            ExportFormat.Odt to R.string.builder_export_odt,
            ExportFormat.Json to R.string.builder_export_json,
            ExportFormat.Markdown to R.string.builder_export_markdown,
        )
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 96.dp)) {
        Text(
            stringResource(R.string.builder_export_title),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(16.dp),
        )
        Text(
            stringResource(R.string.builder_export_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        if (failed)
            Text(
                stringResource(R.string.builder_export_failed),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(16.dp),
            )
        OutlinedTextField(
            value = fileName ?: defaultName,
            onValueChange = { fileName = it },
            label = { Text(stringResource(R.string.builder_export_file_name)) },
            enabled = busy == null && pendingSave == null,
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(16.dp),
        )
        LetterPairExport(
            model, ready && busy == null && pendingSave == null,
            onIncludeChange = { includeLetter = it }, onBusyChange = { pairBusy = it },
        )
        formats.filterNot { includeLetter && it.first == ExportFormat.Pdf }.forEach { (format, label) ->
            ListItem(
                headlineContent = { Text(stringResource(label)) },
                supportingContent = { Text(".${format.extension}") },
                trailingContent = {
                    if (busy == format) LoadingIndicator(Modifier.size(32.dp))
                    else
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { run(format, share = false) },
                                enabled = ready && busy == null && !pairBusy && pendingSave == null,
                            ) {
                                Text(stringResource(R.string.builder_save_file))
                            }
                            Button(
                                onClick = { run(format, share = true) },
                                enabled = ready && busy == null && !pairBusy && pendingSave == null,
                            ) {
                                Text(stringResource(R.string.builder_share_file))
                            }
                        }
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConflictSheet(
    kind: String,
    name: String,
    locked: Boolean,
    onResolve: suspend (ConflictChoice) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val sheet =
        rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = { it != SheetValue.Hidden },
        )
    fun resolve(choice: ConflictChoice) {
        confirm = false
        busy = true
        failed = false
        scope.launch {
            try {
                onResolve(choice)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (_: Exception) {
                failed = true
            } finally {
                busy = false
            }
        }
    }
    // A required choice: Back, scrim taps and swipes can't discard an unsaved draft.
    ModalBottomSheet(
        onDismissRequest = {},
        sheetState = sheet,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = false),
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(
                    if (kind == "resume") R.string.conflict_title_resume
                    else R.string.conflict_title_letter
                ),
                style = MaterialTheme.typography.headlineSmall,
            )
            Text(
                stringResource(R.string.conflict_body, name),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (locked)
                Text(
                    stringResource(R.string.conflict_locked),
                    color = MaterialTheme.colorScheme.error,
                )
            Button(
                onClick = { resolve(ConflictChoice.KeepMine) },
                enabled = !locked && !busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.conflict_keep_mine))
            }
            Text(
                stringResource(R.string.conflict_keep_mine_hint),
                style = MaterialTheme.typography.bodySmall,
            )
            FilledTonalButton(
                onClick = { confirm = true },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.conflict_use_theirs))
            }
            Text(
                stringResource(R.string.conflict_use_theirs_hint),
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton(
                onClick = { resolve(ConflictChoice.KeepBoth) },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.conflict_keep_both))
            }
            Text(
                stringResource(R.string.conflict_keep_both_hint),
                style = MaterialTheme.typography.bodySmall,
            )
            if (failed)
                Text(
                    stringResource(R.string.conflict_failed),
                    color = MaterialTheme.colorScheme.error,
                )
        }
    }
    if (confirm)
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.conflict_discard_title)) },
            text = { Text(stringResource(R.string.conflict_discard_body)) },
            confirmButton = {
                TextButton(onClick = { resolve(ConflictChoice.UseTheirs) }) {
                    Text(
                        stringResource(R.string.conflict_use_theirs),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
}

/**
 * The page-map boxes (page index, box as fractions of the page) for a Check finding: its entry,
 * else its section, else the header.
 */
private fun pinRects(map: JsonObject?, target: me.rxresu.core.IssueTarget?): List<Pair<Int, Rect>> {
    if (map == null || target == null) return emptyList()
    val pages = (map["pages"] as? JsonArray)?.map { it as? JsonObject }.orEmpty()
    val nodes = (map["nodes"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
    fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    fun JsonObject.num(key: String) = (this[key] as? JsonPrimitive)?.doubleOrNull?.toFloat()
    fun matches(kind: String) =
        nodes.filter {
            it.text("kind") == kind &&
                (kind == "header" || it.text("sectionId") == target.sectionId) &&
                (kind != "item" || it.text("itemId") == target.itemId)
        }
    val found =
        when {
            target.header -> matches("header")
            target.itemId != null -> matches("item").ifEmpty { matches("section") }
            else -> matches("section")
        }
    return found.mapNotNull { node ->
        val page = node.num("page")?.toInt() ?: return@mapNotNull null
        val size = pages.getOrNull(page) ?: return@mapNotNull null
        val w = size.num("width")?.takeIf { it > 0 } ?: return@mapNotNull null
        val h = size.num("height")?.takeIf { it > 0 } ?: return@mapNotNull null
        val x = node.num("x") ?: return@mapNotNull null
        val y = node.num("y") ?: return@mapNotNull null
        page to Rect(x / w, y / h, (x + (node.num("width") ?: 0f)) / w, (y + (node.num("height") ?: 0f)) / h)
    }
}
