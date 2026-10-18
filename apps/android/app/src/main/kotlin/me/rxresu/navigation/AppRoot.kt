package me.rxresu.navigation

import androidx.activity.compose.LocalActivity
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.*
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.layout.*
import androidx.compose.material3.adaptive.navigationsuite.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.*
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigation3.ui.NavDisplay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import me.rxresu.MainViewModel
import me.rxresu.R
import me.rxresu.core.*
import me.rxresu.core.Account
import me.rxresu.feature.applications.ApplicationsScreen
import me.rxresu.feature.ats.AtsCheckerScreen
import me.rxresu.feature.auth.AuthScreen
import me.rxresu.feature.builder.BuilderScreen
import me.rxresu.feature.career.CareerScreen
import me.rxresu.feature.documents.*
import me.rxresu.feature.documents.EmptyState
import me.rxresu.feature.publicresume.PublicResumeScreen
import me.rxresu.feature.search.SearchScreen
import me.rxresu.feature.search.SearchTarget
import me.rxresu.feature.settings.SettingsScreen
import me.rxresu.feature.templates.TemplateGalleryScreen

@Serializable private data object Home : NavKey

@Serializable private data object ServerPicker : NavKey

@Serializable private data object SignIn : NavKey

@Serializable
private data class Public(val origin: String, val username: String, val slug: String) : NavKey

@Serializable private data class TabRoot(val tab: Int) : NavKey

@Serializable private data object Search : NavKey

@Serializable private data object Trash : NavKey

@Serializable private data object AtsChecker : NavKey

@Serializable private data object Templates : NavKey

/**
 * A builder. [panel] opens it on a panel (Design, Check…); [assistant] opens the assistant on a thread
 * id (or "new"); [ask] starts a new assistant conversation with that question.
 */
@Serializable
private data class Builder(
    val id: String,
    val type: String,
    val panel: String? = null,
    val assistant: String? = null,
    val ask: String? = null,
) : NavKey

@Serializable private data class Placeholder(val title: String) : NavKey

@Composable
internal fun AppContent(model: MainViewModel) {
    val ui by model.ui.collectAsStateWithLifecycle()
    val session by model.auth.session.collectAsStateWithLifecycle()
    val preview by model.previewAccount.collectAsStateWithLifecycle()
    val link by model.publicLink.collectAsStateWithLifecycle()
    val browser by model.browser.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val root = rememberNavBackStack(Home)
    var browserError by remember { mutableStateOf(false) }
    LaunchedEffect(browser) {
        browser?.let {
            try {
                CustomTabsIntent.Builder().build().launchUrl(context, it.toUri())
            } catch (_: android.content.ActivityNotFoundException) {
                browserError = true
                model.cancel()
            }
            model.browser.value = null
        }
    }
    LaunchedEffect(link) {
        link?.let {
            val key = Public(it.origin, it.username, it.slug)
            if (root.last() != key) root.add(key)
            model.publicLink.value = null
        }
    }
    NavDisplay(
        backStack = root,
        onBack = { if (root.size > 1) root.removeAt(root.lastIndex) },
        entryProvider =
            entryProvider {
                entry<Home> {
                    val account = preview ?: session?.account
                    if (account == null)
                        Column {
                            Box(Modifier.weight(1f)) { AuthFlow(model, ui) }
                            me.rxresu.DebugPreview.LocalSignIn(model.auth)
                        }
                    else
                        Shell(
                            account,
                            session?.origin ?: ui.origin,
                            model.shortcuts,
                            model::signOut,
                            model,
                        )
                }
                entry<Public> {
                    PublicResumeScreen(it.origin, it.username, it.slug, model.auth) {
                        root.removeAt(root.lastIndex)
                    }
                }
            },
    )
    me.rxresu.feature.safety.AiConsentHost()
    if (browserError)
        AlertDialog(
            onDismissRequest = { browserError = false },
            confirmButton = {
                TextButton(onClick = { browserError = false }) {
                    Text(stringResource(R.string.close))
                }
            },
            text = { Text(stringResource(R.string.network_error)) },
        )
}

@Composable
private fun AuthFlow(model: MainViewModel, ui: me.rxresu.AuthUi) {
    val stack = rememberNavBackStack(ServerPicker)
    LaunchedEffect(ui.server) {
        if (ui.server == null) {
            while (stack.size > 1) stack.removeAt(stack.lastIndex)
        } else if (stack.last() != SignIn) stack.add(SignIn)
    }
    NavDisplay(
        backStack = stack,
        onBack = {
            model.changeServer()
            if (stack.size > 1) stack.removeAt(stack.lastIndex)
        },
        entryProvider =
            entryProvider {
                entry<ServerPicker> {
                    AuthScreen(
                        ui.copy(server = null),
                        model::choose,
                        model::signIn,
                        model::changeServer,
                        model::cancel,
                    )
                }
                entry<SignIn> {
                    AuthScreen(ui, model::choose, model::signIn, model::changeServer, model::cancel)
                }
            },
    )
}

@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalMaterial3ExpressiveApi::class,
    ExperimentalMaterial3AdaptiveApi::class,
    ExperimentalSharedTransitionApi::class,
)
@Composable
private fun Shell(
    account: Account,
    origin: String,
    shortcuts: Flow<Int>,
    signOut: () -> Unit,
    model: MainViewModel,
) {
    val labels =
        listOf(R.string.documents, R.string.applications, R.string.career, R.string.settings)
    val icons =
        listOf(
            R.drawable.ic_description,
            R.drawable.ic_work,
            R.drawable.ic_explore,
            R.drawable.ic_settings,
        )
    val filledIcons =
        listOf(
            R.drawable.ic_description_filled,
            R.drawable.ic_work_filled,
            R.drawable.ic_explore_filled,
            R.drawable.ic_settings_filled,
        )
    var selected by rememberSaveable { mutableIntStateOf(0) }
    val documents = rememberNavBackStack(TabRoot(0))
    val applications = rememberNavBackStack(TabRoot(1))
    val career = rememberNavBackStack(TabRoot(2))
    val settings = rememberNavBackStack(TabRoot(3))
    val stack = listOf(documents, applications, career, settings)[selected]
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val owner by model.auth.session.collectAsStateWithLifecycle()
    val documentResources = LocalResources.current
    val library =
        remember(owner?.sessionId) {
            owner?.let {
                DocumentsModel(
                    DocumentsRepository(model.auth, it, model.documentCache),
                    coroutineScope,
                    documentResources,
                )
            }
        }
    val app = LocalContext.current.applicationContext as me.rxresu.App
    val thumbnails =
        remember(owner?.sessionId) { owner?.let { Thumbnails(app, it, documentResources) } }
    var newRequest by remember { mutableIntStateOf(0) }
    var openApplication by remember {
        mutableStateOf<me.rxresu.feature.applications.ApplicationRequest?>(null)
    }
    val requestApplication: (me.rxresu.feature.applications.ApplicationRequest) -> Unit = {
        openApplication = it
        selected = 1
    }
    var settingsPage by remember { mutableStateOf<String?>(null) }
    val openAiProviders: () -> Unit = {
        selected = 3
        settingsPage = "AI providers"
    }
    var dismissRequest by remember { mutableIntStateOf(0) }
    val openDocument: (CreatedDocument) -> Unit = { stack.add(Builder(it.id, it.type)) }

    val browserError = stringResource(R.string.network_error)
    val browser: (String) -> Unit = {
        try {
            CustomTabsIntent.Builder().build().launchUrl(context, it.toUri())
        } catch (_: android.content.ActivityNotFoundException) {
            coroutineScope.launch { snackbar.showSnackbar(browserError) }
        }
    }
    val placeholder: (String) -> Unit = { stack.add(Placeholder(it)) }
    val search = stringResource(R.string.search)
    val newDocument = stringResource(R.string.new_document)
    LaunchedEffect(shortcuts) {
        shortcuts.collect { action ->
            if (action in 0..3) selected = action
            else if (action == 5) {
                selected = 0
                while (documents.size > 1) documents.removeAt(documents.lastIndex)
                newRequest++
            } else if (action == 6) {
                val currentStack = listOf(documents, applications, career, settings)[selected]
                if (currentStack.size > 1) currentStack.removeAt(currentStack.lastIndex)
                else dismissRequest++
            } else {
                val currentStack = listOf(documents, applications, career, settings)[selected]
                if (currentStack.last() != Search) currentStack.add(Search)
            }
        }
    }
    // `/agent/{id}` links open the conversation's document with the assistant showing (web redirect).
    val agentLink by model.agentLink.collectAsStateWithLifecycle()
    LaunchedEffect(agentLink, owner?.sessionId) {
        val id = agentLink ?: return@LaunchedEffect
        val current = owner ?: return@LaunchedEffect
        model.agentLink.value = null
        val thread =
            runCatching {
                    me.rxresu.core.agent.AgentRepository(model.auth, current).thread(id)["thread"]
                        as? kotlinx.serialization.json.JsonObject
                }
                .getOrNull()
        val letter = thread?.at("coverLetterId").string
        val resume = thread?.at("workingResumeId").string
        selected = 0
        while (documents.size > 1) documents.removeAt(documents.lastIndex)
        if (letter != null) documents.add(Builder(letter, "letter", assistant = id))
        else if (resume != null) documents.add(Builder(resume, "resume", assistant = id))
    }
    val window = currentWindowAdaptiveInfoV2()
    val iconOnlyNavigation =
        LocalDensity.current.fontScale >= 1.5f &&
            !window.windowSizeClass.isWidthAtLeastBreakpoint(600)
    // The builder takes the whole window; its own toolbar replaces the tabs.
    val navigationState = rememberNavigationSuiteScaffoldState()
    val inBuilder = stack.lastOrNull() is Builder
    LaunchedEffect(inBuilder) { if (inBuilder) navigationState.hide() else navigationState.show() }
    NavigationSuiteScaffold(
        state = navigationState,
        navigationSuiteItems = {
            labels.forEachIndexed { index, label ->
                item(
                    selected = selected == index,
                    onClick = { selected = index },
                    icon = {
                        Icon(
                            painterResource(
                                if (selected == index) filledIcons[index] else icons[index]
                            ),
                            contentDescription =
                                if (iconOnlyNavigation) stringResource(label) else null,
                        )
                    },
                    label = if (iconOnlyNavigation) null else ({ Text(stringResource(label)) }),
                )
            }
        },
        layoutType =
            if (window.windowSizeClass.isWidthAtLeastBreakpoint(1200))
                NavigationSuiteType.WideNavigationRailExpanded
            else NavigationSuiteScaffoldDefaults.calculateFromAdaptiveInfo(window),
    ) {
        CompositionLocalProvider(
            LocalThumbnails provides thumbnails,
            me.rxresu.feature.assistant.LocalOpenAiProviders provides openAiProviders,
        ) {
            SharedTransitionLayout {
                val shared = this
                NavDisplay(
                    backStack = stack,
                    onBack = { if (stack.size > 1) stack.removeAt(stack.lastIndex) },
                    entryProvider =
                        entryProvider {
                            entry<TabRoot> { entry ->
                                if (entry.tab == 0 && library != null) {
                                    DocumentsScreen(
                                        library,
                                        shared,
                                        LocalNavAnimatedContentScope.current,
                                        openDocument,
                                        onTrash = { stack.add(Trash) },
                                        newRequest = newRequest,
                                        dismissRequest = dismissRequest,
                                        consumeNewRequest = { newRequest = 0 },
                                        onTemplates = { stack.add(Templates) },
                                        onAtsChecker = { stack.add(AtsChecker) },
                                    )
                                } else if (entry.tab == 1) {
                                    ApplicationsScreen(
                                        model.auth,
                                        model.documentCache,
                                        openDocument,
                                        openRequest = openApplication,
                                        consumeOpenRequest = { openApplication = null },
                                    )
                                } else {
                                    val scroll =
                                        TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
                                    Scaffold(
                                        snackbarHost = { SnackbarHost(snackbar) },
                                        modifier =
                                            Modifier.nestedScroll(scroll.nestedScrollConnection),
                                        topBar = {
                                            LargeFlexibleTopAppBar(
                                                title = { Text(stringResource(labels[entry.tab])) },
                                                scrollBehavior = scroll,
                                                actions = {
                                                    IconButton(
                                                        onClick = {
                                                            if (stack.last() != Search)
                                                                stack.add(Search)
                                                        }
                                                    ) {
                                                        Icon(
                                                            painterResource(R.drawable.ic_search),
                                                            search,
                                                        )
                                                    }
                                                },
                                            )
                                        },
                                        floatingActionButton = {
                                            if (entry.tab == 0)
                                                ExtendedFloatingActionButton(
                                                    onClick = { placeholder(newDocument) },
                                                    icon = {
                                                        Icon(
                                                            painterResource(R.drawable.ic_add),
                                                            null,
                                                        )
                                                    },
                                                    text = { Text(newDocument) },
                                                )
                                        },
                                    ) { padding ->
                                        Box(Modifier.fillMaxSize().padding(padding)) {
                                            when (entry.tab) {
                                                0,
                                                1 ->
                                                    ListDetailPaneScaffold(
                                                        directive =
                                                            calculatePaneScaffoldDirective(window),
                                                        value =
                                                            calculateThreePaneScaffoldValue(
                                                                calculatePaneScaffoldDirective(
                                                                        window
                                                                    )
                                                                    .maxHorizontalPartitions,
                                                                ListDetailPaneScaffoldDefaults
                                                                    .adaptStrategies(),
                                                                currentDestination =
                                                                    ThreePaneScaffoldDestinationItem<
                                                                        Nothing
                                                                    >(
                                                                        ListDetailPaneScaffoldRole
                                                                            .List,
                                                                        null,
                                                                    ),
                                                            ),
                                                        listPane = {
                                                            AnimatedPane {
                                                                if (entry.tab == 0)
                                                                    FoundationDocumentsScreen(
                                                                        onSearch = {
                                                                            if (
                                                                                stack.last() !=
                                                                                    Search
                                                                            )
                                                                                stack.add(Search)
                                                                        },
                                                                        action = {
                                                                            placeholder(newDocument)
                                                                        },
                                                                    )
                                                                else
                                                                    ApplicationsScreen(
                                                                        model.auth,
                                                                        model.documentCache,
                                                                        openDocument,
                                                                    )
                                                            }
                                                        },
                                                        detailPane = {
                                                            AnimatedPane {
                                                                Box(
                                                                    Modifier.fillMaxSize()
                                                                        .padding(24.dp)
                                                                ) {
                                                                    Text(
                                                                        stringResource(
                                                                            if (entry.tab == 0)
                                                                                R.string
                                                                                    .select_document
                                                                            else
                                                                                R.string
                                                                                    .select_application
                                                                        ),
                                                                        color =
                                                                            MaterialTheme
                                                                                .colorScheme
                                                                                .onSurfaceVariant,
                                                                    )
                                                                }
                                                            }
                                                        },
                                                    )
                                                2 -> CareerScreen(model.auth, requestApplication)
                                                3 ->
                                                    SettingsScreen(
                                                        account,
                                                        origin,
                                                        browser,
                                                        placeholder,
                                                        signOut,
                                                        model.auth,
                                                        openPage = settingsPage,
                                                        consumeOpenPage = { settingsPage = null },
                                                    )
                                            }
                                        }
                                    }
                                }
                            }
                            entry<Trash> {
                                if (library != null)
                                    DocumentsScreen(
                                        library,
                                        shared,
                                        LocalNavAnimatedContentScope.current,
                                        openDocument,
                                        onTrash = {},
                                        onBack = { stack.removeAt(stack.lastIndex) },
                                        trash = true,
                                    )
                            }
                            entry<Builder> { entry ->
                                val current = owner
                                if (library != null && current != null) {
                                    val activity = LocalActivity.current
                                    val width = LocalWindowInfo.current.containerSize.width
                                    val builder =
                                        remember(entry, current.sessionId) {
                                            model.builder(
                                                current,
                                                entry.id,
                                                entry.type,
                                                documentResources,
                                                width,
                                            )
                                        }
                                    DisposableEffect(builder) {
                                        onDispose {
                                            if (activity?.isChangingConfigurations != true) {
                                                model.closeBuilder(builder)
                                                library.refresh()
                                            }
                                        }
                                    }
                                    val libraryState by library.state.collectAsStateWithLifecycle()
                                    BuilderScreen(
                                        builder,
                                        libraryState.documents.find {
                                            it.id == entry.id && it.type == entry.type
                                        },
                                        shared,
                                        LocalNavAnimatedContentScope.current,
                                        onBack = { stack.removeAt(stack.lastIndex) },
                                        initialPanel = entry.panel,
                                        assistant = entry.assistant,
                                        ask = entry.ask,
                                        openResumeDesign = { stack.add(Builder(it, "resume", panel = "Design")) },
                                    )
                                }
                            }
                            entry<Search> {
                                val current = owner
                                if (current != null) {
                                    val libraryState by
                                        (library?.state
                                                ?: remember {
                                                    kotlinx.coroutines.flow.MutableStateFlow(
                                                        DocumentsState()
                                                    )
                                                })
                                            .collectAsStateWithLifecycle()
                                    SearchScreen(
                                        libraryState.documents,
                                        model.auth,
                                        current,
                                        model.documentCache,
                                        back = { stack.removeAt(stack.lastIndex) },
                                    ) { target ->
                                        stack.removeAt(stack.lastIndex)
                                        when (target) {
                                            is SearchTarget.Document ->
                                                openDocument(target.document)
                                            is SearchTarget.Application ->
                                                requestApplication(
                                                    me.rxresu.feature.applications
                                                        .ApplicationRequest(target.id)
                                                )
                                            // A conversation opens on its document, assistant showing.
                                            is SearchTarget.Thread ->
                                                stack.add(
                                                    Builder(
                                                        target.documentId,
                                                        target.type,
                                                        assistant = target.id,
                                                    )
                                                )
                                            // Asks about the document edited last (web palette).
                                            is SearchTarget.Ask ->
                                                libraryState.documents
                                                    .filter { it.trashedAt == null }
                                                    .maxByOrNull { it.updatedAt }
                                                    ?.let {
                                                        stack.add(
                                                            Builder(it.id, it.type, ask = target.question)
                                                        )
                                                    }
                                            is SearchTarget.Action ->
                                                when (val id = target.id) {
                                                    "documents" -> selected = 0
                                                    "new-document" -> {
                                                        selected = 0
                                                        while (documents.size > 1) documents
                                                            .removeAt(documents.lastIndex)
                                                        newRequest++
                                                    }
                                                    "trash" -> {
                                                        selected = 0
                                                        documents.add(Trash)
                                                    }
                                                    "ats" -> stack.add(AtsChecker)
                                                    "templates" -> stack.add(Templates)
                                                    "applications" -> selected = 1
                                                    "new-application" ->
                                                        requestApplication(
                                                            me.rxresu.feature.applications
                                                                .ApplicationRequest(null)
                                                        )
                                                    "career" -> selected = 2
                                                    else -> {
                                                        settingsPage =
                                                            id.removePrefix("settings")
                                                                .removePrefix(":")
                                                                .ifEmpty { null }
                                                        selected = 3
                                                    }
                                                }
                                        }
                                    }
                                }
                            }
                            entry<AtsChecker> {
                                owner?.let { current ->
                                    AtsCheckerScreen(
                                        remember(current.sessionId) {
                                            DiscoverApi(model.auth, current)
                                        },
                                        back = { stack.removeAt(stack.lastIndex) },
                                        // "Fix these in the editor" opens the builder on Check.
                                        openDocument = {
                                            stack.removeAt(stack.lastIndex)
                                            stack.add(Builder(it.id, it.type, panel = "Check"))
                                        },
                                        startBlank = {
                                            stack.removeAt(stack.lastIndex)
                                            newRequest++
                                        },
                                    )
                                }
                            }
                            entry<Templates> {
                                owner?.let { current ->
                                    TemplateGalleryScreen(
                                        remember(current.sessionId) {
                                            DiscoverApi(model.auth, current)
                                        },
                                        back = { stack.removeAt(stack.lastIndex) },
                                    ) {
                                        stack.removeAt(stack.lastIndex)
                                        openDocument(it)
                                    }
                                }
                            }
                            entry<Placeholder> { entry ->
                                Scaffold(
                                    topBar = {
                                        TopAppBar(
                                            title = { Text(entry.title) },
                                            navigationIcon = {
                                                IconButton(
                                                    onClick = { stack.removeAt(stack.lastIndex) }
                                                ) {
                                                    Icon(
                                                        painterResource(R.drawable.ic_back),
                                                        stringResource(R.string.back),
                                                    )
                                                }
                                            },
                                        )
                                    }
                                ) { padding ->
                                    Text(
                                        stringResource(R.string.foundation_placeholder),
                                        modifier = Modifier.padding(padding).padding(24.dp),
                                    )
                                }
                            }
                        },
                )
            }
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun FoundationDocumentsScreen(onSearch: () -> Unit, action: () -> Unit) {
    val query = rememberTextFieldState()
    val searchState = rememberSearchBarState()
    LaunchedEffect(searchState.currentValue) {
        if (searchState.currentValue == SearchBarValue.Expanded) {
            searchState.animateToCollapsed()
            onSearch()
        }
    }
    Column {
        SearchBar(
            state = searchState,
            inputField = {
                SearchBarDefaults.InputField(
                    textFieldState = query,
                    searchBarState = searchState,
                    onSearch = { onSearch() },
                    placeholder = { Text(stringResource(R.string.search_hint)) },
                )
            },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
        Box(Modifier.weight(1f)) {
            EmptyState(
                R.drawable.ic_description,
                R.string.documents_empty,
                R.string.documents_description,
                action,
            )
        }
    }
}
