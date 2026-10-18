package me.rxresu.feature.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonObject
import me.rxresu.R
import me.rxresu.core.*
import me.rxresu.core.applications.ApplicationsRepository
import me.rxresu.core.search.Searchable
import me.rxresu.core.search.rank

/** Where a search result leads; AppRoot owns the navigation. */
sealed interface SearchTarget {
    data class Document(val document: CreatedDocument) : SearchTarget

    data class Application(val id: String) : SearchTarget

    /** An assistant conversation; it opens on its document ([type] "resume" or "letter"). */
    data class Thread(val id: String, val documentId: String, val type: String) : SearchTarget

    /** "Ask the assistant …": the last-edited document's assistant, with the question sent. */
    data class Ask(val question: String) : SearchTarget

    /** Web command palette "Go to…" rows. */
    data class Action(val id: String) : SearchTarget
}

private data class Hit(
    val group: Int,
    val icon: Int,
    val subtitle: String,
    val target: SearchTarget,
)

/** Web palette's "Go to…" and Settings rows: id, label, icon, extra keywords. */
private data class PaletteAction(val id: String, val label: Int, val icon: Int, val keywords: Int)

private val ACTIONS =
    listOf(
        PaletteAction(
            "documents",
            R.string.documents,
            R.drawable.ic_description,
            R.string.search_kw_documents,
        ),
        PaletteAction(
            "new-document",
            R.string.new_document,
            R.drawable.ic_add,
            R.string.search_kw_new_document,
        ),
        PaletteAction(
            "trash",
            R.string.search_trash,
            R.drawable.ic_delete,
            R.string.search_kw_trash,
        ),
        PaletteAction(
            "ats",
            R.string.ats_checker,
            R.drawable.ic_fact_check,
            R.string.search_kw_ats,
        ),
        PaletteAction(
            "templates",
            R.string.templates_title,
            R.drawable.ic_grid_view,
            R.string.search_kw_templates,
        ),
        PaletteAction(
            "applications",
            R.string.applications,
            R.drawable.ic_work,
            R.string.search_kw_applications,
        ),
        PaletteAction(
            "new-application",
            R.string.search_new_application,
            R.drawable.ic_add,
            R.string.search_kw_new_application,
        ),
        PaletteAction("career", R.string.career, R.drawable.ic_explore, R.string.search_kw_career),
        PaletteAction(
            "settings",
            R.string.settings,
            R.drawable.ic_settings,
            R.string.search_kw_settings,
        ),
        PaletteAction(
            "settings:Profile",
            R.string.profile,
            R.drawable.ic_person,
            R.string.search_kw_profile,
        ),
        PaletteAction(
            "settings:Preferences",
            R.string.preferences,
            R.drawable.ic_settings,
            R.string.search_kw_preferences,
        ),
        PaletteAction(
            "settings:AI providers",
            R.string.search_ai,
            R.drawable.ic_settings,
            R.string.search_kw_ai,
        ),
        PaletteAction(
            "settings:API keys",
            R.string.api_keys,
            R.drawable.ic_settings,
            R.string.search_kw_api_keys,
        ),
        PaletteAction(
            "settings:Account data",
            R.string.search_account_data,
            R.drawable.ic_settings,
            R.string.search_kw_account,
        ),
    )

/**
 * Global search (web command palette): cached documents and applications, assistant threads and
 * actions, ranked together. Opens from the search buttons, Ctrl+K and Ctrl+F.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    documents: List<Document>,
    auth: AuthRepository,
    owner: Session,
    cache: DocumentCache,
    back: () -> Unit,
    open: (SearchTarget) -> Unit,
) {
    val query = rememberTextFieldState()
    val resources = androidx.compose.ui.platform.LocalResources.current
    var applications by remember {
        mutableStateOf(emptyList<me.rxresu.core.applications.Application>())
    }
    var threads by remember { mutableStateOf(emptyList<JsonObject>()) }
    LaunchedEffect(owner.sessionId) {
        applications =
            runCatching { ApplicationsRepository(auth, owner, cache).cached() }
                .getOrNull()
                .orEmpty()
        // Threads aren't cached; offline search simply leaves them out.
        threads = runCatching { DiscoverApi(auth, owner).threads() }.getOrDefault(emptyList())
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val text = query.text.toString()
    val docLabels =
        mapOf(
            "resume" to stringResource(R.string.search_resume),
            "letter" to stringResource(R.string.search_letter),
        )
    val actionItems = ACTIONS.map { action ->
        Searchable(
            resources.getString(action.label),
            resources.getString(action.keywords).split(","),
            value = Hit(3, action.icon, "", SearchTarget.Action(action.id)),
        )
    }
    val items =
        documents
            .filter { it.trashedAt == null }
            .map { doc ->
                Searchable(
                    doc.name,
                    doc.tags + listOfNotNull(doc.company, doc.role, doc.slug),
                    doc.updatedAt,
                    Hit(
                        0,
                        R.drawable.ic_description,
                        (listOf(docLabels[doc.type].orEmpty()) + doc.tags)
                            .filter { it.isNotEmpty() }
                            .joinToString(" · "),
                        SearchTarget.Document(CreatedDocument(doc.id, doc.type)),
                    ),
                )
            } +
            applications.map { app ->
                Searchable(
                    listOf(app.company, app.role).filter { it.isNotBlank() }.joinToString(" · "),
                    app.tags + app.status,
                    0,
                    Hit(1, R.drawable.ic_work, app.status, SearchTarget.Application(app.id)),
                )
            } +
            threads.mapNotNull { thread ->
                // Like the web palette: document conversations, opened on their document.
                val letter = thread.at("coverLetterId").string
                val resume = thread.at("workingResumeId").string
                if (thread.at("scope").string != "document" || (letter ?: resume) == null)
                    return@mapNotNull null
                Searchable(
                    thread.at("title").string.orEmpty(),
                    listOfNotNull(
                        thread.at("resumeName").string,
                        thread.at("coverLetterName").string,
                    ),
                    thread.at("lastMessageAt").string?.let {
                        runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }
                            .getOrNull()
                    } ?: 0,
                    Hit(
                        2,
                        R.drawable.ic_explore,
                        (thread.at("coverLetterName").string ?: thread.at("resumeName").string)
                            .orEmpty(),
                        SearchTarget.Thread(
                            thread.at("id").string.orEmpty(),
                            letter ?: resume.orEmpty(),
                            if (letter != null) "letter" else "resume",
                        ),
                    ),
                )
            } +
            actionItems
    // An empty query shows the actions only, like the palette's first page.
    val ask =
        Searchable(
            resources.getString(R.string.search_ask, text.trim()),
            emptyList(),
            value = Hit(4, R.drawable.ic_auto_awesome, "", SearchTarget.Ask(text.trim())),
        )
    // The web palette's last row asks the assistant about the typed words.
    val results =
        if (text.isBlank()) actionItems
        else rank(text, items).take(60) + listOfNotNull(ask.takeIf { documents.any { it.trashedAt == null } })

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    SearchBarDefaults.InputField(
                        state = query,
                        onSearch = { results.firstOrNull()?.let { open(it.value.target) } },
                        expanded = false,
                        onExpandedChange = {},
                        placeholder = { Text(stringResource(R.string.search_palette_hint)) },
                        modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    )
                },
                navigationIcon = {
                    IconButton(onClick = back) {
                        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
                    }
                },
            )
        }
    ) { padding ->
        if (results.isEmpty())
            Text(
                stringResource(R.string.search_no_match),
                Modifier.padding(padding).padding(24.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        else
            LazyColumn(Modifier.padding(padding)) {
                items(results, key = { it.value.target.toString() }) { row ->
                    ListItem(
                        headlineContent = { Text(row.title, maxLines = 1) },
                        supportingContent =
                            row.value.subtitle
                                .takeIf { it.isNotEmpty() }
                                ?.let { { Text(it, maxLines = 1) } },
                        leadingContent = { Icon(painterResource(row.value.icon), null) },
                        overlineContent = {
                            Text(
                                stringResource(
                                    when (row.value.group) {
                                        0 -> R.string.documents
                                        1 -> R.string.applications
                                        2 -> R.string.search_conversations
                                        4 -> R.string.search_ask_group
                                        else -> R.string.search_go_to
                                    }
                                )
                            )
                        },
                        modifier = Modifier.clickable { open(row.value.target) },
                    )
                }
            }
    }
}
