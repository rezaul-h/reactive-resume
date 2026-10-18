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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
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
    val context = LocalContext.current
    val model =
        remember(session?.sessionId) {
            session?.let {
                ApplicationsModel(ApplicationsRepository(auth, it, cache), scope, context.resources)
            }
        }
    if (model == null) {
        Box(Modifier.padding(24.dp)) { Text(stringResource(R.string.app_sign_in)) }
        return
    }
    key(session?.sessionId) {
        val state by model.state.collectAsStateWithLifecycle()
        val stack = rememberNavBackStack(ApplicationsHome)
        var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
        val directive = calculatePaneScaffoldDirective(currentWindowAdaptiveInfoV2())
        val expanded = directive.maxHorizontalPartitions > 1
        val snackbar = remember { SnackbarHostState() }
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
                                        Text(stringResource(R.string.app_unavailable))
                                        TextButton(onClick = { stack.removeAt(stack.lastIndex) }) {
                                            Text(stringResource(R.string.back))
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
                    Text(
                        if (selected.isEmpty()) stringResource(R.string.applications)
                        else stringResource(R.string.app_selected_count, selected.size)
                    )
                },
                scrollBehavior = scroll,
                actions = {
                    IconButton(onClick = { filters = true }) {
                        Icon(
                            painterResource(R.drawable.ic_search),
                            stringResource(R.string.app_search_filters),
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            val saveJob = stringResource(R.string.app_save_job)
            if (selected.isEmpty())
                ExtendedFloatingActionButton(
                    modifier = Modifier.semantics { contentDescription = saveJob },
                    onClick = {
                        model.message(null)
                        creating = true
                    },
                    icon = { Icon(painterResource(R.drawable.ic_add), null) },
                    text = { Text(saveJob) },
                )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (state.offline)
                FlowRow(Modifier.padding(horizontal = 16.dp)) {
                    AssistChip(
                        onClick = model::refresh,
                        label = { Text(stringResource(R.string.app_offline_retry)) },
                    )
                }
            if (selected.isNotEmpty()) {
                FlowRow(
                    Modifier.padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TextButton(onClick = { selected = filtered.take(200).map { it.id } }) {
                        Text(stringResource(R.string.app_select_all))
                    }
                    TextButton(onClick = { selected = emptyList() }) {
                        Text(stringResource(R.string.app_clear))
                    }
                    StageActions(stringResource(R.string.app_move_selected), !state.busy) {
                        stage,
                        reason ->
                        model.run(R.string.app_moved, done = { selected = emptyList() }) {
                            model.repository.bulk(selected, stage, reason = reason)
                        }
                    }
                    TextButton(onClick = { bulkTag = true }, enabled = !state.busy) {
                        Text(stringResource(R.string.app_add_tags))
                    }
                    TextButton(onClick = { deleting = true }, enabled = !state.busy) {
                        Text(stringResource(R.string.app_delete))
                    }
                }
            }
            PrimaryScrollableTabRow(
                selectedTabIndex = listOf("List", "Board", "Calendar", "Insights").indexOf(view),
                edgePadding = 16.dp,
            ) {
                listOf("List", "Board", "Calendar", "Insights").forEach { name ->
                    Tab(selected = view == name, onClick = { view = name }, text = { Text(keyLabel(name)) })
                }
            }
            OutlinedTextField(
                query,
                { query = it },
                label = { Text(stringResource(R.string.app_search_label)) },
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
                    label = { Text(stringResource(R.string.app_show_closed)) },
                )
                AssistChip(
                    onClick = { filters = true },
                    label = { Text(stringResource(R.string.app_filter_sort)) },
                )
                AssistChip(
                    onClick = { importing = true },
                    label = { Text(stringResource(R.string.app_import)) },
                )
                AssistChip(
                    onClick = { exporting = true },
                    label = { Text(stringResource(R.string.app_export)) },
                )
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
                            Text(stringResource(R.string.app_load_failed))
                            Button(onClick = model::refresh) { Text(stringResource(R.string.retry)) }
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
                                stringResource(R.string.app_empty_title),
                                style = MaterialTheme.typography.headlineSmall,
                            )
                            Text(stringResource(R.string.app_empty_body))
                            FilledTonalButton(onClick = { creating = true }) {
                                Text(stringResource(R.string.app_save_job))
                            }
                            OutlinedButton(onClick = { importing = true }) {
                                Text(stringResource(R.string.app_import_csv))
                            }
                        }
                    view == "Insights" -> InsightsView(model, state.rows)
                    filtered.isEmpty() ->
                        Column(Modifier.padding(24.dp)) {
                            Text(stringResource(R.string.app_no_match))
                            TextButton(
                                onClick = {
                                    query = ""
                                    stageFilter = "All"
                                    tagFilter = ""
                                    showClosed = true
                                }
                            ) {
                                Text(stringResource(R.string.app_clear_filters))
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
                                        val days = nextStep(nudge).days.toInt()
                                        Text(
                                            pluralStringResource(
                                                R.plurals.app_nudge,
                                                days,
                                                nudge.company,
                                                days,
                                            ),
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
                                                "${keyLabel(stage)} · ${rows.size}",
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
                Text(stringResource(R.string.app_filters_title), style = MaterialTheme.typography.headlineSmall)
                Choice(stringResource(R.string.app_stage), stageFilter, listOf("All") + Stages.all) {
                    stageFilter = it
                    if (it == "closed") showClosed = true
                }
                Field(stringResource(R.string.app_all_tags), tagFilter, { tagFilter = it })
                Choice(stringResource(R.string.app_sort), sort, listOf("Updated", "Created", "Company", "Next step")) {
                    sort = it
                }
                Button(onClick = { filters = false }) { Text(stringResource(R.string.app_done)) }
            }
        }
    if (bulkTag)
        AlertDialog(
            onDismissRequest = { bulkTag = false },
            title = { Text(stringResource(R.string.app_add_tags_title)) },
            text = { Field(stringResource(R.string.app_tags), tag, { tag = it }) },
            confirmButton = {
                TextButton(
                    onClick = {
                        model.run(
                            R.string.app_tags_added,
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
                    Text(stringResource(R.string.app_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { bulkTag = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    if (deleting)
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = {
                Text(pluralStringResource(R.plurals.app_delete_title, selected.size, selected.size))
            },
            text = { Text(stringResource(R.string.app_delete_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        model.run(
                            R.string.app_deleted,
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
                    Text(stringResource(R.string.app_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    if (importing) CsvImportSheet(model) { importing = false }
    if (exporting) ExportSheet(model, state.rows, filtered) { exporting = false }
}

private fun toggleSelection(ids: List<String>, id: String, model: ApplicationsModel): List<String> =
    if (id in ids) ids - id
    else if (ids.size < 200) ids + id
    else {
        model.message(R.string.app_select_limit)
        ids
    }

@Composable
internal fun nextStepText(application: Application): String {
    val step = nextStep(application)
    val days = step.days.toInt()
    return when (step.kind) {
        "closed" ->
            application.text("closedReason").ifBlank { stringResource(R.string.app_key_closed) }
        "not-applied" -> stringResource(R.string.app_not_applied)
        "interview" ->
            "${stringResource(R.string.app_interview_kind, keyLabel(step.note))} · ${dateLabel(step.at.toString())}"
        "follow-up" ->
            "${step.note.ifBlank { stringResource(R.string.app_follow_up) }} · ${dateLabel(step.at.toString())}"
        "no-reply" -> pluralStringResource(R.plurals.app_no_reply, days, days)
        else ->
            if (application.status == "applied")
                pluralStringResource(R.plurals.app_applied_ago, days, days)
            else pluralStringResource(R.plurals.app_waiting, days, days)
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
    val openLabel = stringResource(R.string.app_open)
    val selectActionLabel = stringResource(if (selected) R.string.app_deselect else R.string.app_select)
    fun move(stage: String, reason: String?) {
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
    val stageActions =
        Stages.pipeline.map { stage ->
            val label = stringResource(R.string.app_label_value, stringResource(R.string.app_stage), keyLabel(stage))
            CustomAccessibilityAction(label) {
                if (state.busy) false
                else {
                    move(stage, null)
                    true
                }
            }
        } + Stages.reasons.map { reason ->
            val label = stringResource(
                R.string.app_label_value, stringResource(R.string.app_close_application), keyLabel(reason),
            )
            CustomAccessibilityAction(label) {
                if (state.busy) false
                else {
                    move("closed", reason)
                    true
                }
            }
        }
    OutlinedCard(
        modifier =
            modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {
                    if (selecting) this.selected = selected
                    customActions = listOf(
                        CustomAccessibilityAction(openLabel) {
                            open()
                            true
                        },
                        CustomAccessibilityAction(selectActionLabel) {
                            select()
                            true
                        },
                    ) + stageActions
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
                        Modifier.clearAndSetSemantics {},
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
                TextButton(onClick = open) { Text(stringResource(R.string.app_open)) }
                TextButton(onClick = select) {
                    Text(
                        stringResource(if (selected) R.string.app_deselect else R.string.app_select)
                    )
                }
                StageActions(application.status, !state.busy, ::move)
            }
        }
    }
}
