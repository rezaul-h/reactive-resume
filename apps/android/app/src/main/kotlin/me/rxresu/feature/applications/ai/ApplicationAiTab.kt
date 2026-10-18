package me.rxresu.feature.applications.ai

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import me.rxresu.R
import me.rxresu.app
import me.rxresu.core.Session
import me.rxresu.core.agent.AgentRepository
import me.rxresu.core.applications.Application
import me.rxresu.core.applications.text
import me.rxresu.feature.assistant.*

/** The workspace tabs, in the web's order. */
val AI_TABS = listOf("fit", "apply", "prepare", "practise", "debrief", "messages", "saved")

/**
 * One AI workspace tab of an application (Fit, Apply, Prepare, Practise, Debrief, Messages, Saved),
 * with "Ask the coach" on every tab. Rendered inside the detail list, so not scrollable.
 */
@Composable
fun ApplicationAiTab(
    tab: String,
    application: Application,
    owner: Session,
    openTab: (String) -> Unit,
    addInterview: () -> Unit,
    story: String? = null,
    clearStory: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repo = remember(owner.sessionId) { AgentRepository(context.app.auth, owner) }
    val workspace =
        remember(owner.sessionId, application.id) { AiWorkspace(repo, application.id, scope) }
    LaunchedEffect(workspace) { workspace.load() }
    var coach by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.ai_ws_private),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            FilledTonalButton(onClick = { coach = true }) {
                Icon(painterResource(R.drawable.ic_auto_awesome), null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.ai_ws_ask_coach))
            }
        }
        workspace.error?.let { error ->
            Card(
                colors =
                    CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    )
            ) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        aiErrorText(error),
                        Modifier.weight(1f),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    TextButton(onClick = { workspace.error = null }) {
                        Text(stringResource(R.string.close))
                    }
                }
            }
        }
        when {
            !workspace.loaded ->
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    @OptIn(ExperimentalMaterial3ExpressiveApi::class) LoadingIndicator()
                }
            workspace.loadError != null ->
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.ai_ws_load_failed),
                        color = MaterialTheme.colorScheme.error,
                    )
                    FilledTonalButton(onClick = workspace::load) {
                        Text(stringResource(R.string.retry))
                    }
                }
            else ->
                when (tab) {
                    "fit" -> FitTab(workspace)
                    "apply" -> ApplyTab(workspace, application)
                    "prepare" -> PrepareTab(workspace, application, openTab, addInterview)
                    "practise" -> PractiseTab(workspace, application, story, clearStory)
                    "debrief" -> DebriefTab(workspace, application)
                    "messages" -> MessagesTab(workspace, application)
                    "saved" -> SavedTab(workspace, application, openTab)
                }
        }
    }
    if (coach) CoachSheet(repo, application, tab) { coach = false }
}

/** The tab's AI action, or provider setup when no tested provider is connected. */
@Composable
internal fun GenerateButton(
    workspace: AiWorkspace,
    task: String,
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    if (workspace.provider == null) {
        ProviderSetup()
        return
    }
    val running = workspace.generating == task
    Button(onClick = onClick, enabled = enabled && workspace.generating == null) {
        if (running) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        else Icon(painterResource(R.drawable.ic_auto_awesome), null, Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(if (running) stringResource(R.string.ai_ws_working) else label)
    }
}

@Composable
internal fun AiNotice(workspace: AiWorkspace) {
    val label = workspace.provider?.text("label") ?: return
    Text(
        stringResource(R.string.ai_ws_notice, label),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun EmptyNotice(title: String, body: String, action: @Composable () -> Unit = {}) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            action()
        }
    }
}

/**
 * The coach for this application: its newest conversation (or a new one), told which tab is open.
 */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun CoachSheet(
    repo: AgentRepository,
    application: Application,
    tab: String,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var threads by remember { mutableStateOf<List<JsonObject>?>(null) }
    var provider by remember { mutableStateOf<JsonObject?>(null) }
    var failed by remember { mutableStateOf(false) }
    var model by remember { mutableStateOf<ThreadModel?>(null) }
    var first by remember { mutableStateOf("") }
    var starting by remember { mutableStateOf(false) }
    var startError by remember { mutableStateOf<Throwable?>(null) }
    val context = buildJsonObject {
        put("document", true)
        put("posting", true)
        put("application", true)
        put("memory", true)
        put("web", false)
        put("tab", tab)
        put("applicationId", application.id)
    }
    LaunchedEffect(application.id) {
        try {
            provider = runCatching { repo.usableProvider() }.getOrNull()
            val list =
                repo.threads().filter {
                    it.text("scope") == "application" && it.text("applicationId") == application.id
                }
            threads = list
            list.firstOrNull()?.let { summary ->
                model = ThreadModel(repo, summary.text("id"), scope, context).also { it.load() }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    val label =
        provider?.text("label")?.ifBlank { null }
            ?: stringResource(R.string.assistant_your_provider)
    val disclosure = stringResource(R.string.ai_coach_disclosure, label)
    val chips =
        listOf(
            ContextChip("application", application.company, R.drawable.ic_work),
            ContextChip(
                "memory",
                stringResource(R.string.ai_coach_knowledge),
                R.drawable.ic_psychology,
            ),
        )
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f)) {
            Row(
                Modifier.padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.ai_coach_title),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        "${application.company} · ${tabLabel(tab)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if ((threads?.size ?: 0) > 1) {
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { menu = true }) {
                            Icon(
                                painterResource(R.drawable.ic_history),
                                stringResource(R.string.assistant_past),
                            )
                        }
                        DropdownMenu(menu, { menu = false }) {
                            threads.orEmpty().forEach { thread ->
                                DropdownMenuItem(
                                    text = { Text(thread.text("title")) },
                                    onClick = {
                                        menu = false
                                        model =
                                            ThreadModel(repo, thread.text("id"), scope, context)
                                                .also { it.load() }
                                    },
                                )
                            }
                        }
                    }
                }
                IconButton(onClick = { model = null }, enabled = model != null) {
                    Icon(painterResource(R.drawable.ic_add), stringResource(R.string.assistant_new))
                }
            }
            val current = model
            when {
                failed ->
                    Text(
                        stringResource(R.string.assistant_open_failed),
                        Modifier.padding(24.dp),
                        color = MaterialTheme.colorScheme.error,
                    )
                threads == null ->
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                current != null ->
                    ThreadView(
                        current,
                        document = null,
                        chips = chips,
                        providerLabel = label,
                        disclosure = disclosure,
                        reportSource = me.rxresu.core.safety.ReportSource.Career,
                        modifier = Modifier.weight(1f),
                        readOnly = provider == null,
                        empty = {
                            Text(
                                stringResource(R.string.ai_coach_empty, tabLabel(tab)),
                                Modifier.padding(24.dp),
                            )
                        },
                    )
                provider == null -> ProviderSetup(Modifier.weight(1f))
                else ->
                    Column(
                        Modifier.weight(1f).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            stringResource(R.string.ai_coach_empty, tabLabel(tab)),
                            Modifier.weight(1f),
                        )
                        startError?.let {
                            Text(aiErrorText(it), color = MaterialTheme.colorScheme.error)
                        }
                        OutlinedTextField(
                            first,
                            { first = it },
                            Modifier.fillMaxWidth(),
                            placeholder = { Text(stringResource(R.string.ai_coach_placeholder)) },
                            maxLines = 6,
                        )
                        Button(
                            onClick = {
                                starting = true
                                startError = null
                                scope.launch {
                                    try {
                                        val thread =
                                            repo.start(
                                                "application",
                                                applicationId = application.id,
                                                aiProviderId = provider?.text("id"),
                                            )
                                        val next =
                                            ThreadModel(repo, thread.text("id"), scope, context)
                                        threads = listOf(thread) + threads.orEmpty()
                                        model = next
                                        next.send(first.trim())
                                        first = ""
                                    } catch (e: kotlinx.coroutines.CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        startError = e
                                    } finally {
                                        starting = false
                                    }
                                }
                            },
                            enabled = first.isNotBlank() && !starting,
                            modifier = Modifier.align(Alignment.End),
                        ) {
                            Text(stringResource(R.string.assistant_send))
                        }
                        Text(
                            disclosure,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
            }
        }
    }
}

@Composable
internal fun tabLabel(tab: String): String =
    stringResource(
        when (tab) {
            "fit" -> R.string.ai_tab_fit
            "apply" -> R.string.ai_tab_apply
            "prepare" -> R.string.ai_tab_prepare
            "practise" -> R.string.ai_tab_practise
            "debrief" -> R.string.ai_tab_debrief
            "messages" -> R.string.ai_tab_messages
            else -> R.string.ai_tab_saved
        }
    )
