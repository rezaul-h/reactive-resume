@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package me.rxresu.feature.applications

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.layout.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.*
import androidx.navigation3.ui.NavDisplay
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import me.rxresu.R
import me.rxresu.core.*
import me.rxresu.core.applications.*

@Serializable private data object ApplicationsHome : NavKey

@Serializable private data class ApplicationPage(val id: String) : NavKey

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3AdaptiveApi::class)
@Composable
fun ApplicationsScreen(
    auth: AuthRepository,
    cache: DocumentCache,
    openDocument: (CreatedDocument) -> Unit,
    openRequest: ApplicationRequest? = null,
    consumeOpenRequest: () -> Unit = {},
) {
    val session by auth.session.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val model =
        remember(session?.sessionId) {
            session?.let { ApplicationsModel(ApplicationsRepository(auth, it, cache), scope) }
        }
    if (model == null) {
        Box(Modifier.padding(24.dp)) { Text("Sign in to track applications.") }
        return
    }
    key(session?.sessionId) {
        val state by model.state.collectAsStateWithLifecycle()
        val stack = rememberNavBackStack(ApplicationsHome)
        var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
        val directive = calculatePaneScaffoldDirective(currentWindowAdaptiveInfoV2())
        val expanded = directive.maxHorizontalPartitions > 1
        val snackbar = remember { SnackbarHostState() }
        val context = LocalContext.current
        val reminders =
            remember(model) { ApplicationReminders(context, model.repository.owner.storageKey) }
        LaunchedEffect(state.rows) { if (state.loaded) reminders.sync(state.rows) }
        LaunchedEffect(state.message) {
            state.message?.let {
                snackbar.showSnackbar(it)
                model.message(null)
            }
        }
        // A tab (and story to practise) asked for from search or Career, applied on next open.
        var landing by remember { mutableStateOf<ApplicationRequest?>(null) }
        var createRequest by remember { mutableIntStateOf(0) }
        val open: (Application) -> Unit = { application ->
            selectedId = application.id
            if (!expanded) stack.add(ApplicationPage(application.id))
        }
        // Search and Career open an application once the cached rows are in, or the New form.
        LaunchedEffect(openRequest, state.rows) {
            val request = openRequest ?: return@LaunchedEffect
            if (request.id == null) {
                consumeOpenRequest()
                while (stack.size > 1) stack.removeAt(stack.lastIndex)
                createRequest++
                return@LaunchedEffect
            }
            state.rows
                .find { it.id == request.id }
                ?.let {
                    consumeOpenRequest()
                    landing = request
                    while (stack.size > 1) stack.removeAt(stack.lastIndex)
                    open(it)
                }
        }
        val landingFor: (Application) -> ApplicationRequest? = { app ->
            landing?.takeIf { it.id == app.id }
        }
        Scaffold(
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(snackbar) },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                NavDisplay(
                    backStack = stack,
                    onBack = { if (stack.size > 1) stack.removeAt(stack.lastIndex) },
                    entryProvider =
                        entryProvider {
                            entry<ApplicationsHome> {
                                val selected = state.rows.find { it.id == selectedId }
                                if (expanded && selected != null) {
                                    ListDetailPaneScaffold(
                                        directive = directive,
                                        value =
                                            calculateThreePaneScaffoldValue(
                                                directive.maxHorizontalPartitions,
                                                ListDetailPaneScaffoldDefaults.adaptStrategies(),
                                                currentDestination =
                                                    ThreePaneScaffoldDestinationItem(
                                                        ListDetailPaneScaffoldRole.Detail,
                                                        selected.id,
                                                    ),
                                            ),
                                        listPane = {
                                            AnimatedPane {
                                                ApplicationsList(model, open, expanded, createRequest)
                                            }
                                        },
                                        detailPane = {
                                            AnimatedPane {
                                                ApplicationDetail(
                                                    model,
                                                    selected,
                                                    { selectedId = null },
                                                    openDocument,
                                                    landingFor(selected),
                                                    { landing = null },
                                                )
                                            }
                                        },
                                    )
                                } else ApplicationsList(model, open, expanded, createRequest)
                            }
                            entry<ApplicationPage> { entry ->
                                state.rows
                                    .find { it.id == entry.id }
                                    ?.let {
                                        ApplicationDetail(
                                            model,
                                            it,
                                            { stack.removeAt(stack.lastIndex) },
                                            openDocument,
                                            landingFor(it),
                                            { landing = null },
                                        )
                                    }
                                    ?: Column(Modifier.padding(24.dp)) {
                                        Text("Application no longer available.")
                                        TextButton(onClick = { stack.removeAt(stack.lastIndex) }) {
                                            Text("Back")
                                        }
                                    }
                            }
                        },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun ApplicationsList(
    model: ApplicationsModel,
    open: (Application) -> Unit,
    expanded: Boolean,
    createRequest: Int = 0,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var view by rememberSaveable { mutableStateOf("List") }
    val searchFocus = remember { FocusRequester() }
    var query by rememberSaveable { mutableStateOf("") }
    var stageFilter by rememberSaveable { mutableStateOf("All") }
    var showClosed by rememberSaveable { mutableStateOf(false) }
    var tagFilter by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf("Updated") }
    var boardStage by rememberSaveable { mutableStateOf("saved") }
    var filters by remember { mutableStateOf(false) }
    var creating by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(createRequest) { if (createRequest > 0) creating = true }
    var importing by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var bulkTag by remember { mutableStateOf(false) }
    var tag by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf(false) }
    val filtered =
        remember(state.rows, query, stageFilter, showClosed, tagFilter, sort) {
            val rows =
                state.rows.filter {
                    it.matches(query) &&
                        (showClosed || it.status != "closed") &&
                        (stageFilter == "All" || it.status == stageFilter) &&
                        (tagFilter.isBlank() ||
                            it.tags.containsAll(
                                tagFilter.split(",").map(String::trim).filter(String::isNotBlank)
                            ))
                }
            when (sort) {
                "Company" -> rows.sortedBy { it.company.lowercase() }
                "Created" -> rows.sortedByDescending { it.text("createdAt") }
                "Next step" -> rows.sortedBy { nextStep(it).at ?: java.time.Instant.MAX }
                else -> rows.sortedByDescending { it.text("updatedAt") }
            }
        }
    LaunchedEffect(state.rows) {
        selected = selected.filter { id -> state.rows.any { it.id == id } }
    }
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier =
            Modifier.nestedScroll(scroll.nestedScrollConnection).onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown || !event.isCtrlPressed) false
                else
                    when (event.key) {
                        Key.N -> {
                            creating = true
                            true
                        }
                        Key.F -> {
                            searchFocus.requestFocus()
                            true
                        }
                        Key.E -> {
                            exporting = true
                            true
                        }
                        else -> false
                    }
            },
        topBar = {
            LargeFlexibleTopAppBar(
                title = {
                    Text(if (selected.isEmpty()) "Applications" else "${selected.size} selected")
                },
                scrollBehavior = scroll,
                actions = {
                    IconButton(onClick = { filters = true }) {
                        Icon(painterResource(R.drawable.ic_search), "Search and filters")
                    }
                },
            )
        },
        floatingActionButton = {
            if (selected.isEmpty())
                ExtendedFloatingActionButton(
                    modifier = Modifier.semantics { contentDescription = "Save job" },
                    onClick = {
                        model.message(null)
                        creating = true
                    },
                    icon = { Icon(painterResource(R.drawable.ic_add), null) },
                    text = { Text("Save job") },
                )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (state.offline)
                FlowRow(Modifier.padding(horizontal = 16.dp)) {
                    AssistChip(
                        onClick = model::refresh,
                        label = { Text("Offline · cached applications · Retry") },
                    )
                }
            if (selected.isNotEmpty()) {
                FlowRow(
                    Modifier.padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TextButton(onClick = { selected = filtered.take(200).map { it.id } }) {
                        Text("Select all (up to 200)")
                    }
                    TextButton(onClick = { selected = emptyList() }) { Text("Clear") }
                    StageActions("Move selected", !state.busy) { stage, reason ->
                        model.run("Applications moved", done = { selected = emptyList() }) {
                            model.repository.bulk(selected, stage, reason = reason)
                        }
                    }
                    TextButton(onClick = { bulkTag = true }, enabled = !state.busy) {
                        Text("Add tags")
                    }
                    TextButton(onClick = { deleting = true }, enabled = !state.busy) {
                        Text("Delete")
                    }
                }
            }
            PrimaryScrollableTabRow(
                selectedTabIndex = listOf("List", "Board", "Calendar", "Insights").indexOf(view),
                edgePadding = 16.dp,
            ) {
                listOf("List", "Board", "Calendar", "Insights").forEach { name ->
                    Tab(selected = view == name, onClick = { view = name }, text = { Text(name) })
                }
            }
            OutlinedTextField(
                query,
                { query = it },
                label = { Text("Search company, role, contact or tag") },
                modifier =
                    Modifier.fillMaxWidth()
                        .focusRequester(searchFocus)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                singleLine = true,
            )
            FlowRow(
                Modifier.padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = showClosed,
                    onClick = { showClosed = !showClosed },
                    label = { Text("Show closed") },
                )
                AssistChip(onClick = { filters = true }, label = { Text("Filter / sort") })
                AssistChip(onClick = { importing = true }, label = { Text("Import") })
                AssistChip(onClick = { exporting = true }, label = { Text("Export") })
            }
            PullToRefreshBox(
                isRefreshing = state.loading && state.loaded,
                onRefresh = model::refresh,
                modifier = Modifier.weight(1f),
            ) {
                when {
                    state.loading && !state.loaded ->
                        Box(
                            Modifier.fillMaxSize(),
                            contentAlignment = androidx.compose.ui.Alignment.Center,
                        ) {
                            LoadingIndicator()
                        }
                    !state.loaded ->
                        Column(
                            Modifier.padding(24.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            Text("Could not load applications.")
                            Button(onClick = model::refresh) { Text("Retry") }
                        }
                    state.rows.isEmpty() ->
                        Column(
                            Modifier.padding(24.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            Icon(
                                painterResource(R.drawable.ic_work),
                                null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                "Track your first job",
                                style = MaterialTheme.typography.headlineSmall,
                            )
                            Text("Save a posting, plan interviews and follow each opportunity.")
                            FilledTonalButton(onClick = { creating = true }) { Text("Save job") }
                            OutlinedButton(onClick = { importing = true }) { Text("Import CSV") }
                        }
                    view == "Insights" -> InsightsView(model, state.rows)
                    filtered.isEmpty() ->
                        Column(Modifier.padding(24.dp)) {
                            Text("No applications match these filters.")
                            TextButton(
                                onClick = {
                                    query = ""
                                    stageFilter = "All"
                                    tagFilter = ""
                                    showClosed = true
                                }
                            ) {
                                Text("Clear filters")
                            }
                        }
                    view == "Calendar" -> ApplicationCalendar(filtered, open)
                    view == "Board" ->
                        ApplicationBoard(
                            filtered,
                            expanded,
                            boardStage,
                            { boardStage = it },
                            selected,
                            { id -> selected = toggleSelection(selected, id, model) },
                            open,
                            model,
                        )
                    else ->
                        LazyColumn(
                            contentPadding =
                                PaddingValues(start = 16.dp, end = 16.dp, bottom = 100.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val nudge =
                                filtered
                                    .filter { nextStep(it).kind == "no-reply" }
                                    .maxByOrNull { nextStep(it).days }
                            if (nudge != null)
                                item {
                                    ElevatedCard(onClick = { open(nudge) }) {
                                        Text(
                                            "${nudge.company}: no reply in ${nextStep(nudge).days} days. A short follow-up is usually fine now.",
                                            Modifier.padding(16.dp),
                                        )
                                    }
                                }
                            Stages.listOrder.forEach { stage ->
                                val rows = filtered.filter { it.status == stage }
                                if (rows.isNotEmpty()) {
                                    stickyHeader {
                                        Surface(
                                            color = MaterialTheme.colorScheme.surfaceContainer
                                        ) {
                                            Text(
                                                "${stage.replaceFirstChar { it.uppercase() }} · ${rows.size}",
                                                Modifier.fillMaxWidth().padding(12.dp),
                                                style = MaterialTheme.typography.titleSmall,
                                            )
                                        }
                                    }
                                    items(rows, key = { it.id }) { application ->
                                        ApplicationCard(
                                            application,
                                            application.id in selected,
                                            selected.isNotEmpty(),
                                            {
                                                selected =
                                                    toggleSelection(selected, application.id, model)
                                            },
                                            { open(application) },
                                            model,
                                        )
                                    }
                                }
                            }
                        }
                }
            }
        }
    }
    if (creating)
        ApplicationEditor(model, null, { creating = false }) { id ->
            model.state.value.rows.find { it.id == id }?.let(open)
        }
    if (filters)
        ModalBottomSheet(onDismissRequest = { filters = false }) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Filters and sort", style = MaterialTheme.typography.headlineSmall)
                Choice("Stage", stageFilter, listOf("All") + Stages.all) {
                    stageFilter = it
                    if (it == "closed") showClosed = true
                }
                Field("All tags (comma separated)", tagFilter, { tagFilter = it })
                Choice("Sort", sort, listOf("Updated", "Created", "Company", "Next step")) {
                    sort = it
                }
                Button(onClick = { filters = false }) { Text("Done") }
            }
        }
    if (bulkTag)
        AlertDialog(
            onDismissRequest = { bulkTag = false },
            title = { Text("Add tags to selected") },
            text = { Field("Tags (comma separated)", tag, { tag = it }) },
            confirmButton = {
                TextButton(
                    onClick = {
                        model.run(
                            "Tags added",
                            done = {
                                bulkTag = false
                                selected = emptyList()
                            },
                        ) {
                            model.repository.bulk(
                                selected,
                                tags = tag.split(",").map(String::trim).filter(String::isNotBlank),
                            )
                        }
                    },
                    enabled = !state.busy,
                ) {
                    Text("Save")
                }
            },
            dismissButton = { TextButton(onClick = { bulkTag = false }) { Text("Cancel") } },
        )
    if (deleting)
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Delete ${selected.size} applications?") },
            text = { Text("Applications and their timelines will be permanently deleted.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        model.run(
                            "Applications deleted",
                            done = {
                                deleting = false
                                selected = emptyList()
                            },
                        ) {
                            model.repository.delete(selected)
                        }
                    },
                    enabled = !state.busy,
                ) {
                    Text("Delete")
                }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } },
        )
    if (importing) CsvImportSheet(model) { importing = false }
    if (exporting) ExportSheet(model, state.rows, filtered) { exporting = false }
}

private fun toggleSelection(ids: List<String>, id: String, model: ApplicationsModel): List<String> =
    if (id in ids) ids - id
    else if (ids.size < 200) ids + id
    else {
        model.message("Select up to 200 applications.")
        ids
    }

internal fun nextStepText(application: Application): String {
    val step = nextStep(application)
    return when (step.kind) {
        "closed" -> application.text("closedReason").ifBlank { "Closed" }
        "not-applied" -> "Not applied yet"
        "interview" ->
            "${step.note.replaceFirstChar { it.uppercase() }} interview · ${dateLabel(step.at.toString())}"
        "follow-up" -> "${step.note.ifBlank { "Follow up" }} · ${dateLabel(step.at.toString())}"
        "no-reply" -> "No reply in ${step.days} days"
        else ->
            if (application.status == "applied") "Applied ${step.days} days ago"
            else "Waiting to hear back · ${step.days} days"
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun ApplicationCard(
    application: Application,
    selected: Boolean,
    selecting: Boolean,
    select: () -> Unit,
    open: () -> Unit,
    model: ApplicationsModel,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val state by model.state.collectAsStateWithLifecycle()
    OutlinedCard(
        modifier =
            modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {
                    customActions =
                        listOf(
                            CustomAccessibilityAction("Select application") {
                                select()
                                true
                            }
                        )
                }
                .combinedClickable(
                    onClick = { if (selecting) select() else open() },
                    onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        select()
                    },
                )
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (selecting)
                Checkbox(
                    checked = selected,
                    onCheckedChange = { select() },
                    modifier =
                        Modifier.semantics {
                            contentDescription = "Select ${application.company} ${application.role}"
                        },
                )
            Text(application.company, style = MaterialTheme.typography.titleMedium)
            Text(application.role, style = MaterialTheme.typography.bodyLarge)
            Text(
                nextStepText(application),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (application.tags.isNotEmpty())
                Text(
                    application.tags.joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium,
                )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = open) { Text("Open") }
                TextButton(onClick = select) { Text(if (selected) "Deselect" else "Select") }
                StageActions(application.status, !state.busy) { stage, reason ->
                    model.run {
                        model.repository.update(
                            application.id,
                            buildJsonObject {
                                put("status", stage)
                                reason?.let { put("closedReason", it) }
                            },
                        )
                    }
                }
            }
        }
    }
}
