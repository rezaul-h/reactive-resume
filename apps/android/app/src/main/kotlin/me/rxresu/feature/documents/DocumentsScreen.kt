package me.rxresu.feature.documents

import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.icu.text.RelativeDateTimeFormatter
import android.provider.Settings
import android.text.format.DateUtils
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.*
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.layout.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import me.rxresu.R
import me.rxresu.core.*

@Composable
internal fun Modifier.dismissOnEscape(onDismiss: () -> Unit): Modifier {
    val focus = remember { FocusRequester() }
    LaunchedEffect(focus) {
        withFrameNanos {}
        focus.requestFocus()
    }
    return focusRequester(focus)
        .onPreviewKeyEvent {
            if (it.key == Key.Escape && it.type == KeyEventType.KeyUp) {
                onDismiss()
                true
            } else false
        }
        .focusable()
}

@OptIn(ExperimentalSharedTransitionApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Modifier.documentBounds(
    key: String,
    shared: SharedTransitionScope?,
    animated: AnimatedVisibilityScope?,
): Modifier {
    val context = LocalContext.current
    val enabled =
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.TRANSITION_ANIMATION_SCALE,
            1f,
        ) != 0f
    val spring = MaterialTheme.motionScheme.defaultSpatialSpec<androidx.compose.ui.geometry.Rect>()
    return if (shared == null || animated == null || !enabled || !ValueAnimator.areAnimatorsEnabled()) this
    else
        with(shared) {
            this@documentBounds.sharedBounds(
                rememberSharedContentState(key),
                animated,
                boundsTransform = BoundsTransform { _, _ -> spring },
            )
        }
}

@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalMaterial3ExpressiveApi::class,
    ExperimentalMaterial3AdaptiveApi::class,
    ExperimentalSharedTransitionApi::class,
)
@Composable
fun DocumentsScreen(
    model: DocumentsModel,
    shared: SharedTransitionScope,
    animated: AnimatedVisibilityScope,
    onOpen: (CreatedDocument) -> Unit,
    onTrash: () -> Unit,
    onBack: (() -> Unit)? = null,
    trash: Boolean = false,
    globalSearch: Boolean = false,
    newRequest: Int = 0,
    dismissRequest: Int = 0,
    consumeNewRequest: () -> Unit = {},
    onTemplates: (() -> Unit)? = null,
    onAtsChecker: (() -> Unit)? = null,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val resources = LocalResources.current
    val publicResumeLabel = stringResource(R.string.doc_public_resume_16ce7)
    var query by rememberSaveable { mutableStateOf("") }
    var type by rememberSaveable { mutableStateOf("all") }
    var sort by rememberSaveable { mutableStateOf("edited") }
    var tagFilters by rememberSaveable { mutableStateOf(listOf<String>()) }
    var publicOnly by rememberSaveable { mutableStateOf(false) }
    var listView by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf(listOf<String>()) }
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<List<Document>>(emptyList()) }
    var purging by remember { mutableStateOf<Document?>(null) }
    var focused by rememberSaveable { mutableStateOf<String?>(null) }
    val all = state.documents.filter { (it.trashedAt != null) == trash }
    val locale = LocalConfiguration.current.locales[0]
    val collator =
        remember(locale) {
            (android.icu.text.Collator.getInstance(locale) as android.icu.text.RuleBasedCollator)
                .apply {
                    strength = android.icu.text.Collator.PRIMARY
                    numericCollation = true
                }
        }
    val shown =
        all.filter { doc ->
                (type == "all" || doc.type == type) &&
                    tagFilters.all { it in doc.tags } &&
                    (!publicOnly || doc.isPublic) &&
                    (query.isBlank() ||
                        listOf(doc.name, doc.company.orEmpty(), doc.role.orEmpty())
                            .plus(doc.tags)
                            .any { it.contains(query.trim(), ignoreCase = true) })
            }
            .let { rows ->
                when (sort) {
                    "name" -> rows.sortedWith { a, b -> collator.compare(a.name, b.name) }
                    "created" -> rows.sortedByDescending { it.createdAt }
                    else -> rows.sortedByDescending { it.updatedAt }
                }
            }
    val selection = shown.filter { it.key in selected }
    val tags = all.flatMap { it.tags }.distinct().sortedWith(String.CASE_INSENSITIVE_ORDER)
    val window = currentWindowAdaptiveInfoV2()
    val expanded = window.windowSizeClass.isWidthAtLeastBreakpoint(840) && !globalSearch && !trash
    val fontScale = LocalDensity.current.fontScale
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    LaunchedEffect(dismissRequest) {
        if (dismissRequest > 0) {
            sheet = null
            selected = emptyList()
        }
    }
    LaunchedEffect(newRequest) {
        if (newRequest > 0 && !trash && !globalSearch) {
            sheet = "new"
            consumeNewRequest()
        }
    }
    LaunchedEffect(model) {
        model.notices.collect { notice ->
            val result =
                snackbar.showSnackbar(
                    notice.message,
                    if (notice.undo.isEmpty()) null
                    else resources.getString(R.string.doc_undo_39fc7),
                    withDismissAction = true,
                )
            if (result == SnackbarResult.ActionPerformed) model.batch(notice.undo, "restore")
        }
    }
    fun toggle(doc: Document) {
        selected = if (doc.key in selected) selected - doc.key else selected + doc.key
    }
    fun action(doc: Document, command: String) {
        when (command) {
            "open" -> onOpen(CreatedDocument(doc.id, doc.type))
            "rename",
            "tags",
            "copy",
            "link" -> {
                editing = listOf(doc)
                sheet = command
            }
            "select" -> toggle(doc)
            "duplicate" ->
                model.run {
                    model.repository.duplicate(doc)
                    model.notify(resources.getString(R.string.doc_document_duplicated_21feb))
                }
            "share" ->
                model.run {
                    val url = model.repository.publicUrl(doc)
                    if (url != null) {
                        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                            .setPrimaryClip(ClipData.newPlainText(publicResumeLabel, url))
                        model.notify(resources.getString(R.string.doc_link_copied_c2e98))
                    }
                }
            "purge" -> purging = doc
            else -> model.batch(listOf(doc), command)
        }
    }
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = {
                    Text(
                        if (selection.isNotEmpty())
                            resources.getString(R.string.doc_selected_count, selection.size)
                        else if (trash) resources.getString(R.string.doc_trash_e3bf6)
                        else if (globalSearch) resources.getString(R.string.doc_search_bce06)
                        else resources.getString(R.string.doc_documents_687c8)
                    )
                },
                navigationIcon = {
                    if (onBack != null)
                        IconButton(onClick = onBack) {
                            Icon(
                                painterResource(R.drawable.ic_back),
                                resources.getString(R.string.doc_back_b52b3),
                            )
                        }
                },
                actions = {
                    if (selection.isNotEmpty())
                        TextButton(onClick = { selected = emptyList() }) {
                            Text(stringResource(R.string.doc_clear_selection_247fd))
                        }
                    else if (!trash && !globalSearch)
                        TextButton(onClick = onTrash) {
                            Text(stringResource(R.string.doc_trash_e3bf6))
                        }
                },
                scrollBehavior = scroll,
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            if (!trash && !globalSearch)
                ExtendedFloatingActionButton(
                    onClick = { sheet = "new" },
                    modifier =
                        Modifier.semantics {
                            contentDescription =
                                resources.getString(R.string.doc_new_document_762b8)
                        },
                    icon = { Icon(painterResource(R.drawable.ic_add), null) },
                    text = { Text(stringResource(R.string.doc_new_6403f)) },
                )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (state.offline)
                AssistChip(
                    onClick = model::refresh,
                    label = {
                        Text(
                            stringResource(
                                if (state.loaded)
                                    R.string
                                        .doc_offline_showing_cached_documents_reconnect_to_ma_227f7
                                else R.string.doc_offline_no_cache
                            )
                        )
                    },
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            val searchState = rememberSearchBarState()
            val inputState = rememberTextFieldState(query)
            LaunchedEffect(inputState.text) { query = inputState.text.toString() }
            val searchInput: @Composable () -> Unit = {
                SearchBarDefaults.InputField(
                    textFieldState = inputState,
                    searchBarState = searchState,
                    onSearch = { scope.launch { searchState.animateToCollapsed() } },
                    leadingIcon = {
                        if (searchState.currentValue == SearchBarValue.Expanded)
                            IconButton(
                                onClick = {
                                    scope.launch { searchState.animateToCollapsed() }
                                }
                            ) {
                                Icon(
                                    painterResource(R.drawable.ic_back),
                                    resources.getString(R.string.doc_close_search_0906f),
                                )
                            }
                        else Icon(painterResource(R.drawable.ic_search), null)
                    },
                    placeholder = {
                        Text(
                            resources.getString(
                                R.string.doc_search_titles_tags_and_applications_d7bd4
                            )
                        )
                    },
                )
            }
            SearchBar(
                state = searchState,
                inputField = searchInput,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
            ExpandedFullScreenSearchBar(state = searchState, inputField = searchInput) {
                LazyColumn(Modifier.fillMaxSize()) {
                    if (shown.isEmpty())
                        item {
                            Text(
                                resources.getString(R.string.doc_no_matching_documents_f5d96),
                                Modifier.padding(24.dp),
                            )
                        }
                    items(shown, key = { it.key }) { doc ->
                        ListItem(
                            headlineContent = { Text(doc.name) },
                            supportingContent = {
                                Text(
                                    (doc.tags + listOfNotNull(doc.company, doc.role)).joinToString(
                                        " · "
                                    )
                                )
                            },
                            modifier =
                                Modifier.clickable {
                                    if (!trash) onOpen(CreatedDocument(doc.id, doc.type))
                                    scope.launch { searchState.animateToCollapsed() }
                                },
                        )
                    }
                }
            }
            if (!globalSearch && !trash) {
                Row(
                    Modifier.fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(
                            "all" to resources.getString(R.string.doc_all_6a720),
                            "resume" to resources.getString(R.string.doc_resumes_676d7),
                            "letter" to resources.getString(R.string.doc_letters_6a37a),
                        )
                        .forEach { (value, label) ->
                            FilterChip(
                                type == value,
                                onClick = {
                                    type = value
                                    selected = emptyList()
                                },
                                label = { Text(label) },
                            )
                        }
                    AssistChip(
                        onClick = { sheet = "filters" },
                        label = { Text(stringResource(R.string.doc_filter_sort_07eb1)) },
                    )
                }
            }
            if (trash)
                Text(
                    stringResource(R.string.doc_items_are_deleted_permanently_after_30_days_e4747),
                    Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            if (selection.isNotEmpty()) {
                FlowRow(
                    Modifier.padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TextButton(onClick = { selected = shown.map { it.key } }) {
                        Text(stringResource(R.string.doc_select_all_913af))
                    }
                    TextButton(
                        onClick = {
                            editing = selection
                            sheet = "tags"
                        },
                        enabled = !state.busy,
                    ) {
                        Text(stringResource(R.string.doc_tags_848ee))
                    }
                    var batchMenu by remember { mutableStateOf(false) }
                    Box {
                        TextButton(onClick = { batchMenu = true }) {
                            Text(stringResource(R.string.doc_actions_c3cd6))
                        }
                        DropdownMenu(batchMenu, onDismissRequest = { batchMenu = false }) {
                            listOf(
                                    "public" to resources.getString(R.string.doc_make_public_012e4),
                                    "private" to
                                        resources.getString(R.string.doc_make_private_df1b5),
                                    "lock" to resources.getString(R.string.doc_lock_editing_94775),
                                    "unlock" to resources.getString(R.string.doc_unlock_1526a),
                                    "trash" to
                                        resources.getString(R.string.doc_move_to_trash_dffd3),
                                )
                                .forEach { (cmd, label) ->
                                    DropdownMenuItem(
                                        text = { Text(label) },
                                        enabled = !state.busy,
                                        onClick = {
                                            model.batch(selection, cmd)
                                            batchMenu = false
                                            selected = emptyList()
                                        },
                                    )
                                }
                        }
                    }
                }
            }
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            PullToRefreshBox(
                isRefreshing = state.refreshing,
                onRefresh = model::refresh,
                modifier = Modifier.weight(1f),
            ) {
                when {
                    !state.loaded && state.refreshing ->
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            LoadingIndicator()
                        }
                    !state.loaded && state.error != null ->
                        LibraryState(
                            resources.getString(R.string.doc_could_not_load_documents_75e35),
                            state.error!!,
                            resources.getString(R.string.doc_retry_9f5cd),
                            model::refresh,
                            error = true,
                        )
                    shown.isEmpty() -> {
                        val empty =
                            all.isEmpty() &&
                                query.isBlank() &&
                                tagFilters.isEmpty() &&
                                type == "all" &&
                                !publicOnly
                        LibraryState(
                            if (trash && empty)
                                resources.getString(R.string.doc_trash_is_empty_49b79)
                            else if (empty && !globalSearch)
                                resources.getString(
                                    R.string.doc_your_next_chapter_starts_here_1045e
                                )
                            else resources.getString(R.string.doc_no_matching_documents_f5d96),
                            if (trash && empty)
                                resources.getString(
                                    R.string.doc_documents_moved_here_stay_for_30_days_d01a1
                                )
                            else if (empty && !globalSearch)
                                resources.getString(
                                    R.string
                                        .doc_create_a_resume_import_your_own_or_start_from_a__93c13
                                )
                            else
                                resources.getString(
                                    R.string
                                        .doc_search_covers_titles_tags_and_linked_application_f41eb
                                ),
                            if (empty && !trash && !globalSearch)
                                resources.getString(R.string.doc_new_resume_8b70e)
                            else resources.getString(R.string.doc_clear_search_and_filters_d0089),
                            {
                                if (empty && !trash && !globalSearch)
                                    model.run { onOpen(model.repository.create()) }
                                else {
                                    query = ""
                                    inputState.edit { replace(0, length, "") }
                                    type = "all"
                                    tagFilters = emptyList()
                                    publicOnly = false
                                }
                            },
                        )
                    }
                    expanded -> {
                        val directive = calculatePaneScaffoldDirective(window)
                        ListDetailPaneScaffold(
                            directive = directive,
                            value =
                                calculateThreePaneScaffoldValue(
                                    directive.maxHorizontalPartitions,
                                    ListDetailPaneScaffoldDefaults.adaptStrategies(),
                                    currentDestination =
                                        ThreePaneScaffoldDestinationItem(
                                            ListDetailPaneScaffoldRole.List,
                                            focused,
                                        ),
                                ),
                            listPane = {
                                AnimatedPane {
                                    DocumentGrid(
                                        shown,
                                        listView,
                                        fontScale,
                                        selected,
                                        selection.isNotEmpty(),
                                        state.busy,
                                        model.repository.owner.origin,
                                        shared,
                                        animated,
                                        filterKey =
                                            listOf(
                                                query,
                                                type,
                                                sort,
                                                tagFilters,
                                                publicOnly,
                                                listView,
                                            ),
                                        onClick = {
                                            if (selection.isNotEmpty()) toggle(it)
                                            else focused = it.key
                                        },
                                        onLongClick = ::toggle,
                                        onAction = ::action,
                                    )
                                }
                            },
                            detailPane = {
                                AnimatedPane {
                                    val doc = shown.find { it.key == focused } ?: shown.first()
                                    Column(
                                        Modifier.fillMaxSize()
                                            .verticalScroll(rememberScrollState())
                                            .padding(24.dp),
                                        verticalArrangement = Arrangement.spacedBy(16.dp),
                                    ) {
                                        Text(
                                            doc.name,
                                            style = MaterialTheme.typography.headlineMedium,
                                        )
                                        Paper(
                                            doc,
                                            model.repository.owner.origin,
                                            Modifier.fillMaxWidth(),
                                        )
                                        Text(
                                            doc.company.orEmpty(),
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                        Button(
                                            onClick = { onOpen(CreatedDocument(doc.id, doc.type)) }
                                        ) {
                                            Text(stringResource(R.string.doc_open_cf9b7))
                                        }
                                    }
                                }
                            },
                        )
                    }
                    else ->
                        DocumentGrid(
                            shown,
                            listView || trash,
                            fontScale,
                            selected,
                            selection.isNotEmpty(),
                            state.busy,
                            model.repository.owner.origin,
                            shared,
                            animated,
                            filterKey = listOf(query, type, sort, tagFilters, publicOnly, listView),
                            onClick = {
                                if (selection.isNotEmpty()) toggle(it)
                                else if (!trash) onOpen(CreatedDocument(it.id, it.type))
                            },
                            onLongClick = { if (!trash) toggle(it) },
                            onAction = ::action,
                        )
                }
            }
        }
    }
    if (purging != null)
        AlertDialog(
            onDismissRequest = { purging = null },
            title = { Text(stringResource(R.string.doc_delete_permanently_afd1a)) },
            text = {
                Text(
                    stringResource(
                        R.string.doc_this_document_and_its_versions_will_be_deleted_t_cc7ba
                    )
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !state.busy,
                    onClick = {
                        val doc = purging ?: return@TextButton
                        purging = null
                        model.run {
                            model.repository.purge(doc)
                            model.notify(resources.getString(R.string.doc_document_deleted_e4db4))
                        }
                    },
                ) {
                    Text(stringResource(R.string.doc_delete_now_119cd))
                }
            },
            dismissButton = {
                TextButton(onClick = { purging = null }) {
                    Text(stringResource(R.string.doc_keep_in_trash_926df))
                }
            },
        )
    when (sheet) {
        "new" ->
            NewDocumentSheet(
                model,
                onClose = { sheet = null },
                onOpen = onOpen,
                onCopy = {
                    editing = all.filter { it.type == "resume" }
                    sheet = "copy"
                },
                onTemplates = onTemplates,
                onAtsChecker = onAtsChecker,
            )
        "filters" ->
            ModalBottomSheet(
                onDismissRequest = { sheet = null },
                modifier = Modifier.dismissOnEscape { sheet = null },
            ) {
                Column(
                    Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        stringResource(R.string.doc_filter_and_sort_a2225),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                                "edited" to resources.getString(R.string.doc_last_edited_7e2f4),
                                "name" to resources.getString(R.string.doc_name_709a2),
                                "created" to resources.getString(R.string.doc_created_accf4),
                            )
                            .forEach { (value, label) ->
                                FilterChip(
                                    sort == value,
                                    onClick = { sort = value },
                                    label = { Text(label) },
                                )
                            }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            publicOnly,
                            onClick = { publicOnly = !publicOnly },
                            label = { Text(stringResource(R.string.doc_public_dc5eb)) },
                        )
                        tags.forEach { tag ->
                            FilterChip(
                                tag in tagFilters,
                                onClick = {
                                    tagFilters =
                                        if (tag in tagFilters) tagFilters - tag
                                        else tagFilters + tag
                                },
                                label = { Text(tag) },
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(
                            listView,
                            onCheckedChange = { listView = it },
                            modifier =
                                Modifier.semantics {
                                    contentDescription =
                                        resources.getString(R.string.doc_list_view_694bb)
                                },
                        )
                        Text(
                            stringResource(R.string.doc_list_view_694bb),
                            Modifier.padding(start = 12.dp),
                        )
                    }
                    Button(onClick = { sheet = null }) {
                        Text(stringResource(R.string.doc_done_e9b45))
                    }
                }
            }
        "rename",
        "tags" -> {
            val command = sheet!!
            val initial =
                if (command == "rename") editing.firstOrNull()?.name.orEmpty()
                else
                    editing
                        .firstOrNull()
                        ?.tags
                        .orEmpty()
                        .filter { tag -> editing.all { tag in it.tags } }
                        .joinToString(", ")
            EditDocumentSheet(command, initial, state.busy, onClose = { sheet = null }) { text ->
                if (command == "rename")
                    model.run {
                        model.repository.rename(editing.first(), text.trim())
                        model.notify(resources.getString(R.string.doc_document_renamed_0d9df))
                    }
                else
                    model.batch(
                        editing,
                        "tags",
                        text.split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                    )
                sheet = null
            }
        }
        "copy",
        "link" ->
            CopyJobSheet(
                model,
                editing,
                copy = sheet == "copy",
                onClose = { sheet = null },
                onOpen = onOpen,
            )
    }
}

@Composable
private fun LibraryState(
    title: String,
    message: String,
    label: String,
    action: () -> Unit,
    error: Boolean = false,
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            painterResource(R.drawable.ic_description),
            null,
            Modifier.size(48.dp),
            tint =
                if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.titleLarge)
        Text(
            message,
            Modifier.padding(vertical = 12.dp),
            style = MaterialTheme.typography.bodyMedium,
        )
        FilledTonalButton(onClick = action) { Text(label) }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class, ExperimentalFoundationApi::class)
@Composable
private fun DocumentGrid(
    documents: List<Document>,
    list: Boolean,
    fontScale: Float,
    selected: List<String>,
    selecting: Boolean,
    busy: Boolean,
    origin: String,
    shared: SharedTransitionScope,
    animated: AnimatedVisibilityScope,
    filterKey: Any,
    onClick: (Document) -> Unit,
    onLongClick: (Document) -> Unit,
    onAction: (Document, String) -> Unit,
) {
    val resources = LocalResources.current
    val gridState = rememberLazyGridState()
    LaunchedEffect(filterKey) { gridState.scrollToItem(0) }
    LazyVerticalGrid(
        state = gridState,
        columns = if (list || fontScale >= 1.5f) GridCells.Fixed(1) else GridCells.Adaptive(160.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 100.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        items(documents, key = { it.key }) { doc ->
            val actions = documentActions(doc)
            Card(
                modifier =
                    Modifier.fillMaxWidth()
                        .combinedClickable(
                            onClick = { onClick(doc) },
                            onLongClick = { onLongClick(doc) },
                        )
                        .semantics(mergeDescendants = true) {
                            if (selecting) this.selected = doc.key in selected
                            customActions = actions.filter { it.enabled && !busy }.map { (cmd, label, _) ->
                                CustomAccessibilityAction(label) {
                                    onAction(doc, cmd)
                                    true
                                }
                            }
                        },
                border =
                    BorderStroke(
                        if (doc.key in selected) 2.dp else 1.dp,
                        if (doc.key in selected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.outlineVariant,
                    ),
            ) {
                if (!list)
                    Paper(
                        doc,
                        origin,
                        Modifier.documentBounds("paper:${doc.key}", shared, animated)
                            .fillMaxWidth(),
                    )
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (selecting)
                            Checkbox(
                                doc.key in selected,
                                onCheckedChange = { onLongClick(doc) },
                                modifier = Modifier.clearAndSetSemantics {},
                            )
                        Text(
                            doc.name,
                            Modifier.documentBounds("title:${doc.key}", shared, animated)
                                .weight(1f),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        var menu by remember { mutableStateOf(false) }
                        Box {
                            IconButton(onClick = { menu = true }, modifier = Modifier.clearAndSetSemantics {}) {
                                Icon(
                                    painterResource(R.drawable.ic_more),
                                    resources.getString(R.string.doc_options_for, doc.name),
                                )
                            }
                            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                                actions.forEach { (cmd, label, enabled) ->
                                    DropdownMenuItem(
                                        text = { Text(label) },
                                        enabled = enabled && !busy,
                                        onClick = {
                                            menu = false
                                            onAction(doc, cmd)
                                        },
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        if (doc.trashedAt != null) {
                            val days =
                                kotlin.math
                                    .ceil(
                                        (requireNotNull(doc.trashedAt) + 30L * 86_400_000 -
                                                System.currentTimeMillis())
                                            .coerceAtLeast(0) / 86_400_000.0
                                    )
                                    .toInt()
                            resources.getString(R.string.doc_deleted_in_days, days)
                        } else relativeTime(doc.updatedAt),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (doc.isLocked)
                        Text(
                            stringResource(R.string.doc_locked_a7988),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    if (doc.isPublic)
                        Text(
                            stringResource(R.string.doc_public_dc5eb),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    FlowRow(
                        modifier = Modifier.semantics { text = AnnotatedString(doc.tags.joinToString(", ")) },
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        doc.tags.forEach { tag ->
                            // Tags read as labels, not buttons: tonal fill, no border, never greyed out.
                            SuggestionChip(
                                onClick = { if (!doc.isLocked && !busy) onAction(doc, "tags") },
                                label = { Text(tag) },
                                colors =
                                    SuggestionChipDefaults.suggestionChipColors(
                                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                        labelColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                    ),
                                border = null,
                                modifier = Modifier.clearAndSetSemantics {},
                            )
                        }
                    }
                    if (doc.company != null)
                        Text(
                            "${doc.company} · ${doc.role.orEmpty()}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                }
            }
        }
    }
}

private data class DocumentAction(
    val command: String,
    val label: String,
    val enabled: Boolean = true,
)

@Composable
private fun documentActions(doc: Document): List<DocumentAction> {
    val resources = LocalResources.current
    return if (doc.trashedAt != null)
        listOf(
            DocumentAction("restore", resources.getString(R.string.doc_restore_3cbe6)),
            DocumentAction("purge", resources.getString(R.string.doc_delete_now_0ed73)),
        )
    else
        listOfNotNull(
            DocumentAction("open", resources.getString(R.string.doc_open_cf9b7)),
            if (doc.isPublic && doc.slug != null)
                DocumentAction("share", resources.getString(R.string.doc_copy_public_link_a06b0))
            else null,
            DocumentAction("select", resources.getString(R.string.doc_select_85982)),
            DocumentAction("rename", resources.getString(R.string.doc_rename_d3f4c), !doc.isLocked),
            DocumentAction("duplicate", resources.getString(R.string.doc_duplicate_972d5)),
            if (doc.type == "resume")
                DocumentAction("copy", resources.getString(R.string.doc_copy_for_a_job_e9d04))
            else
                DocumentAction(
                    "link",
                    resources.getString(R.string.doc_link_to_application_7409c),
                    !doc.isLocked,
                ),
            DocumentAction("tags", resources.getString(R.string.doc_tags_fac13), !doc.isLocked),
            DocumentAction(
                if (doc.isLocked) "unlock" else "lock",
                if (doc.isLocked) resources.getString(R.string.doc_unlock_1526a)
                else resources.getString(R.string.doc_lock_editing_94775),
            ),
            DocumentAction(
                "trash",
                resources.getString(R.string.doc_move_to_trash_dffd3),
                !doc.isLocked,
            ),
        )
}

@Composable
internal fun Paper(doc: Document, origin: String, modifier: Modifier = Modifier) {
    val resources = LocalResources.current
    Surface(
        modifier.aspectRatio(0.707f),
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        val thumbnails = LocalThumbnails.current
        val rendered by
            androidx.compose.runtime.produceState<androidx.compose.ui.graphics.ImageBitmap?>(
                null,
                thumbnails,
                doc.key,
                doc.updatedAt,
            ) {
                value = thumbnails?.get(doc)
            }
        val thumbnail = rendered
        // The native render replaces the template picture once it is ready.
        if (thumbnail != null)
            androidx.compose.foundation.Image(
                thumbnail,
                contentDescription =
                    resources.getString(R.string.doc_template_preview_for, doc.name),
                modifier = Modifier.fillMaxSize(),
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                alignment = androidx.compose.ui.Alignment.TopCenter,
            )
        else if (doc.type == "resume" && doc.template != null)
            AsyncImage(
                model = "$origin/templates/jpg/${android.net.Uri.encode(doc.template)}.jpg",
                contentDescription =
                    resources.getString(R.string.doc_template_preview_for, doc.name),
                modifier = Modifier.fillMaxSize(),
                contentScale = androidx.compose.ui.layout.ContentScale.Fit,
            )
        else
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    if (doc.type == "letter") resources.getString(R.string.doc_cover_letter_80c40)
                    else resources.getString(R.string.doc_resume_b3bd0),
                    style = MaterialTheme.typography.titleSmall,
                )
                repeat(7) {
                    HorizontalDivider(Modifier.fillMaxWidth(if (it % 3 == 0) 0.7f else 1f))
                }
            }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditDocumentSheet(
    command: String,
    initial: String,
    busy: Boolean,
    onClose: () -> Unit,
    onSave: (String) -> Unit,
) {
    val resources = LocalResources.current
    var value by rememberSaveable(command, initial) { mutableStateOf(initial) }
    val tags = value.split(",").map { it.trim() }.filter { it.isNotEmpty() }
    val valid =
        if (command == "rename") value.trim().length in 1..100
        else tags.size <= 20 && tags.all { it.length <= 40 }
    ModalBottomSheet(onDismissRequest = onClose, modifier = Modifier.dismissOnEscape(onClose)) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).imePadding().padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                if (command == "rename") resources.getString(R.string.doc_rename_d3f4c)
                else resources.getString(R.string.doc_tags_848ee),
                style = MaterialTheme.typography.titleLarge,
            )
            OutlinedTextField(
                value,
                onValueChange = { value = it },
                label = {
                    Text(
                        if (command == "rename") resources.getString(R.string.doc_name_709a2)
                        else resources.getString(R.string.doc_tags_separated_by_commas_f8a47)
                    )
                },
                modifier = Modifier.fillMaxWidth(),
                isError = !valid,
                supportingText = {
                    Text(
                        if (command == "rename")
                            resources.getString(R.string.doc_1_100_characters_3d82a)
                        else
                            resources.getString(
                                R.string.doc_up_to_20_tags_40_characters_each_shared_tag_chan_13ae3
                            )
                    )
                },
            )
            Button(onClick = { onSave(value) }, enabled = valid && !busy) {
                Text(stringResource(R.string.doc_save_efc00))
            }
        }
    }
}

/** Like the web library: under a minute reads "now" (ICU, locale aware), otherwise minutes/hours/days ago. */
private fun relativeTime(time: Long): String {
    val now = System.currentTimeMillis()
    return if (kotlin.math.abs(now - time) < DateUtils.MINUTE_IN_MILLIS)
        RelativeDateTimeFormatter.getInstance()
            .format(RelativeDateTimeFormatter.Direction.PLAIN, RelativeDateTimeFormatter.AbsoluteUnit.NOW)
    else DateUtils.getRelativeTimeSpanString(time, now, DateUtils.MINUTE_IN_MILLIS).toString()
}
