package me.rxresu.feature.assistant

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import me.rxresu.App
import me.rxresu.R
import me.rxresu.core.agent.AgentRepository
import me.rxresu.feature.builder.BuilderModel
import me.rxresu.feature.builder.LocalBuilderSnackbar

/**
 * The open resume or letter, for proposals: states and accepting through native-core into the
 * draft.
 */
class BuilderAssistantDocument(
    private val model: BuilderModel,
    override val name: String,
    override val locked: Boolean,
    override val postingLabel: String?,
    override val revision: Int,
    private val onApplied: suspend (Int) -> Unit,
) : AssistantDocument {
    override val kind = model.kind

    private fun data() =
        model.store.state.value.document?.let { document ->
            if (kind == "resume") document["data"] else document
        }

    override suspend fun states(proposals: List<JsonObject>): List<String> {
        val current = data() ?: return proposals.map { "stale" }
        val result =
            if (kind == "resume")
                model.core(
                    "proposals.state",
                    buildJsonObject {
                        put("data", current)
                        put("proposals", JsonArray(proposals))
                    },
                )
            else
                model.core(
                    "proposals.stateIn",
                    buildJsonObject {
                        put("value", (current as JsonObject)["content"] ?: JsonPrimitive(""))
                        put("proposals", JsonArray(proposals))
                    },
                )
        return result.jsonArray.map { it.jsonPrimitive.content }
    }

    /** Applies the proposals as one undo step (the snackbar's Undo takes them back). */
    override suspend fun accept(proposals: List<JsonObject>) {
        var next = data() ?: return
        var applied = 0
        for (proposal in proposals) {
            if (kind == "resume") {
                val result =
                    model
                        .core(
                            "proposals.apply",
                            buildJsonObject {
                                put("data", next)
                                put("proposal", proposal)
                            },
                        )
                        .jsonObject
                if (result["applied"]?.jsonPrimitive?.booleanOrNull == true) {
                    next = result.getValue("data")
                    applied++
                }
            } else {
                val body = (next as JsonObject)["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val value =
                    model
                        .core(
                            "proposals.applyTo",
                            buildJsonObject {
                                put("value", body)
                                put("proposal", proposal)
                            },
                        )
                        .jsonObject["value"]
                if (value is JsonPrimitive && value.isString) {
                    next = JsonObject(next + ("content" to value))
                    applied++
                }
            }
        }
        if (applied == 0) return
        val result = next
        model.store.update(key = "assistant", newStep = true) {
            if (kind == "resume") result
            else JsonObject(it.jsonObject + ("content" to result.jsonObject.getValue("content")))
        }
        onApplied(applied)
    }
}

/**
 * The builder's assistant, scoped to the open document: this document's conversations, a new one
 * started from a suggestion or question, and the shared thread. Proposals land in the draft.
 */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun BuilderAssistantSheet(
    model: BuilderModel,
    initialThread: String? = null,
    ask: String? = null,
    onClose: () -> Unit,
) {
    val app = LocalContext.current.applicationContext as App
    val session by app.auth.session.collectAsStateWithLifecycle()
    val owner = session ?: return
    val repo = remember(owner.sessionId) { AgentRepository(app.auth, owner) }
    val state by model.store.state.collectAsStateWithLifecycle()
    val document = state.document
    val snackbar = LocalBuilderSnackbar.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    var provider by remember { mutableStateOf<JsonObject?>(null) }
    var providerChecked by remember { mutableStateOf(false) }
    var threads by remember { mutableStateOf<List<JsonObject>>(emptyList()) }
    var threadId by rememberSaveable { mutableStateOf(initialThread) }
    // A question from search (web palette "Ask the assistant") starts one new conversation.
    var asked by rememberSaveable { mutableStateOf(ask == null) }
    var pendingPrompt by remember { mutableStateOf<String?>(null) }
    var showList by remember { mutableStateOf(false) }
    var startError by remember { mutableStateOf<String?>(null) }
    var postingLabel by remember { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    LaunchedEffect(document) { revision++ }

    val applicationId =
        (document?.get(if (model.kind == "resume") "applicationId" else "sourceApplicationId")
                as? JsonPrimitive)
            ?.contentOrNull
    LaunchedEffect(applicationId) {
        postingLabel =
            applicationId
                ?.let { id ->
                    runCatching {
                        (repo.call("GET", "/applications/$id") as? JsonObject)
                            ?.get("company")
                            ?.jsonPrimitive
                            ?.contentOrNull
                    }
                        .getOrNull()
                }
                ?.let { resources.getString(R.string.assistant_posting, it) }
    }
    suspend fun reload() {
        threads =
            repo.threads().filter {
                if (model.kind == "resume")
                    it.string("sourceResumeId") == model.id ||
                        it.string("workingResumeId") == model.id
                else it.string("coverLetterId") == model.id
            }
    }
    var providers by remember { mutableStateOf<List<JsonObject>>(emptyList()) }
    var modelMenu by remember { mutableStateOf(false) }
    LaunchedEffect(owner.sessionId) {
        runCatching {
            providers = repo.usableProviders()
            provider = providers.firstOrNull()
        }
        providerChecked = true
        runCatching { reload() }
    }
    // A conversation runs on its own connection; one switched off or removed moves to the default.
    LaunchedEffect(threadId, threads, providers) {
        val chosen = threads.firstOrNull { it.string("id") == threadId }?.string("aiProviderId")
        providers.firstOrNull { it.string("id") == chosen }?.let { provider = it }
    }
    val switchFailed = stringResource(R.string.assistant_switch_failed)
    fun chooseProvider(next: JsonObject) {
        provider = next
        val id = threadId ?: return
        scope.launch {
            try {
                repo.update(id, aiProviderId = next.string("id"))
                reload()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                snackbar.showSnackbar(switchFailed)
            }
        }
    }
    val name = (document?.get("name") as? JsonPrimitive)?.contentOrNull.orEmpty()
    val locked = state.locked
    val appliedOne = stringResource(R.string.assistant_edit_applied)
    val undo = stringResource(R.string.builder_undo)
    val assistantDocument =
        BuilderAssistantDocument(model, name, locked, postingLabel, revision) { count ->
            scope.launch {
                val result =
                    snackbar.showSnackbar(
                        if (count == 1) appliedOne
                        else resources.getString(R.string.assistant_edits_applied, count),
                        actionLabel = undo,
                        duration = SnackbarDuration.Long,
                    )
                if (result == SnackbarResult.ActionPerformed) model.undo()
            }
        }
    val providerLabel =
        provider?.string("label") ?: stringResource(R.string.assistant_your_provider)
    val initialContext = buildJsonObject {
        put("document", true)
        put("posting", postingLabel != null)
    }

    fun start(prompt: String) {
        startError = null
        scope.launch {
            try {
                val created =
                    repo.start(
                        "document",
                        resumeId = model.id.takeIf { model.kind == "resume" },
                        coverLetterId = model.id.takeIf { model.kind == "letter" },
                        aiProviderId = provider?.string("id"),
                    )
                pendingPrompt = prompt
                threadId = created.string("id")
                reload()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                startError = aiErrorText(context, e)
            }
        }
    }

    LaunchedEffect(provider, asked) {
        if (!asked && provider != null && ask != null && !state.locked) {
            asked = true
            start(ask)
        }
    }

    DisposableEffect(model) { onDispose { model.assistantProposals.value = emptyList() } }
    LaunchedEffect(threadId) { if (threadId == null) model.assistantProposals.value = emptyList() }

    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.95f)) {
            Row(
                Modifier.padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.assistant_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                if (providers.isNotEmpty())
                    Box {
                        TextButton(
                            onClick = { modelMenu = true },
                            modifier = Modifier.widthIn(max = 160.dp),
                        ) {
                            Text(
                                provider?.string("model") ?: providerLabel,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                        val openProviders = LocalOpenAiProviders.current
                        DropdownMenu(modelMenu, { modelMenu = false }) {
                            providers.forEach { item ->
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(item.string("label").orEmpty())
                                            Text(
                                                item.string("model").orEmpty(),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    },
                                    trailingIcon = {
                                        if (item.string("id") == provider?.string("id"))
                                            Icon(painterResource(R.drawable.ic_check), null)
                                    },
                                    onClick = {
                                        modelMenu = false
                                        chooseProvider(item)
                                    },
                                )
                            }
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.assistant_connect_another)) },
                                onClick = {
                                    modelMenu = false
                                    onClose()
                                    openProviders()
                                },
                            )
                        }
                    }
                IconButton(
                    onClick = {
                        threadId = null
                        showList = false
                    }
                ) {
                    Icon(painterResource(R.drawable.ic_add), stringResource(R.string.assistant_new))
                }
                IconButton(onClick = { showList = !showList }) {
                    Icon(
                        painterResource(R.drawable.ic_history),
                        stringResource(R.string.assistant_past),
                    )
                }
                IconButton(onClick = onClose) {
                    Icon(
                        painterResource(R.drawable.ic_close),
                        stringResource(R.string.assistant_close),
                    )
                }
            }
            HorizontalDivider()
            val current = threadId
            when {
                !providerChecked ->
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                provider == null -> ProviderSetup()
                showList ->
                    ThreadList(
                        repo,
                        threads,
                        onOpen = {
                            threadId = it
                            showList = false
                        },
                    ) {
                        scope.launch { runCatching { reload() } }
                    }
                current == null ->
                    StartView(
                        model.kind,
                        postingLabel,
                        locked,
                        startError,
                        onSend = ::start,
                    )
                else -> {
                    val thread =
                        remember(current) {
                            ThreadModel(repo, current, scope, initialContext).also { it.load() }
                        }
                    // Pending proposals show on the page while the assistant is open (web).
                    LaunchedEffect(thread) {
                        snapshotFlow {
                                thread.messages.flatMap { message ->
                                    message
                                        .parts()
                                        .filter {
                                            it.string("type") == "tool-propose_edits" &&
                                                it.string("state") == "output-available"
                                        }
                                        .flatMap { part ->
                                            ((part["output"] as? JsonObject)?.get("edits") as? JsonArray)
                                                ?.mapNotNull { it as? JsonObject }
                                                .orEmpty()
                                                .map { edit ->
                                                    edit.string("id")?.let { thread.editStatuses[it] }
                                                        ?.let { JsonObject(edit + ("status" to JsonPrimitive(it))) }
                                                        ?: edit
                                                }
                                        }
                                }
                            }
                            .collect { model.assistantProposals.value = it }
                    }
                    LaunchedEffect(thread, pendingPrompt) {
                        pendingPrompt?.let {
                            pendingPrompt = null
                            snapshotFlowUntilReady(thread)
                            thread.send(it)
                        }
                    }
                    val kindDisclosure = disclosure(model.kind, thread, providerLabel)
                    ThreadView(
                        thread,
                        assistantDocument,
                        chips =
                            listOfNotNull(
                                ContextChip(
                                    "document",
                                    name,
                                    if (model.kind == "resume") R.drawable.ic_description
                                    else R.drawable.ic_edit_note,
                                ),
                                postingLabel?.let {
                                    ContextChip("posting", it, R.drawable.ic_work)
                                },
                            ),
                        providerLabel = providerLabel,
                        disclosure = kindDisclosure,
                        reportSource =
                            if (model.kind == "letter") me.rxresu.core.safety.ReportSource.Letter
                            else me.rxresu.core.safety.ReportSource.Assistant,
                        modifier = Modifier.weight(1f),
                        onSwitchModel = { modelMenu = true }.takeIf { providers.isNotEmpty() },
                    )
                }
            }
        }
    }
}

private suspend fun snapshotFlowUntilReady(thread: ThreadModel) {
    snapshotFlow { thread.status }.first { it != ThreadModel.Status.Loading }
}

@Composable
private fun disclosure(kind: String, thread: ThreadModel, provider: String): String {
    val document = thread.context["document"]?.jsonPrimitive?.booleanOrNull == true
    val posting = thread.context["posting"]?.jsonPrimitive?.booleanOrNull == true
    return stringResource(
        when {
            document && kind == "letter" && posting -> R.string.assistant_disclose_letter_posting
            document && kind == "letter" -> R.string.assistant_disclose_letter
            document && posting -> R.string.assistant_disclose_resume_posting
            document -> R.string.assistant_disclose_resume
            posting -> R.string.assistant_disclose_message_posting
            else -> R.string.assistant_disclose_message
        },
        provider,
    )
}

@Composable
private fun StartView(
    kind: String,
    posting: String?,
    locked: Boolean,
    error: String?,
    onSend: (String) -> Unit,
) {
    var text by remember { mutableStateOf("") }
    val suggestions = buildList {
        if (posting != null) {
            if (kind == "resume")
                add(
                    stringResource(
                        R.string.assistant_suggest_tailor,
                        posting.removeSuffix(" posting"),
                    )
                )
            add(stringResource(R.string.assistant_suggest_fit))
            add(stringResource(R.string.assistant_suggest_follow_up))
            add(stringResource(R.string.assistant_suggest_interview))
        }
        if (kind == "letter") {
            add(stringResource(R.string.assistant_suggest_opening))
            add(stringResource(R.string.assistant_suggest_shorter))
            add(stringResource(R.string.assistant_suggest_specific))
        } else {
            add(stringResource(R.string.assistant_suggest_weak))
            add(stringResource(R.string.assistant_suggest_one_page))
            add(stringResource(R.string.assistant_suggest_summary))
        }
    }
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Text(
                stringResource(R.string.assistant_work_on),
                style = MaterialTheme.typography.headlineSmall,
            )
            Text(
                stringResource(
                    when {
                        locked -> R.string.assistant_locked
                        kind == "letter" -> R.string.assistant_sees_letter
                        else -> R.string.assistant_sees_resume
                    }
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        items(suggestions) { suggestion ->
            OutlinedCard(
                onClick = { onSend(suggestion) },
                enabled = !locked,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        painterResource(R.drawable.ic_auto_awesome),
                        null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(suggestion)
                }
            }
        }
        item {
            OutlinedTextField(
                text,
                { text = it },
                Modifier.fillMaxWidth(),
                enabled = !locked,
                placeholder = { Text(stringResource(R.string.assistant_placeholder)) },
                trailingIcon = {
                    IconButton(
                        onClick = { onSend(text.trim()) },
                        enabled = text.isNotBlank() && !locked,
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_send),
                            stringResource(R.string.assistant_send),
                        )
                    }
                },
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

/** Conversations about this document: open, or delete with confirmation. */
@Composable
fun ThreadList(
    repo: AgentRepository,
    threads: List<JsonObject>,
    onOpen: (String) -> Unit,
    onChanged: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var deleting by remember { mutableStateOf<JsonObject?>(null) }
    if (threads.isEmpty())
        Text(
            stringResource(R.string.assistant_no_threads),
            Modifier.padding(24.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    LazyColumn {
        items(threads, key = { it.string("id").orEmpty() }) { thread ->
            val proposed = thread["editsProposed"]?.jsonPrimitive?.doubleOrNull?.toInt() ?: 0
            val accepted = thread["editsAccepted"]?.jsonPrimitive?.doubleOrNull?.toInt() ?: 0
            ListItem(
                content = {
                    Text(
                        thread.string("title").orEmpty(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                supportingContent = {
                    Text(
                        if (proposed == 0) stringResource(R.string.assistant_edits_none)
                        else stringResource(R.string.assistant_edits_count, accepted, proposed)
                    )
                },
                trailingContent = {
                    IconButton(onClick = { deleting = thread }) {
                        Icon(
                            painterResource(R.drawable.ic_delete),
                            stringResource(
                                R.string.assistant_delete_named,
                                thread.string("title").orEmpty(),
                            ),
                        )
                    }
                },
                modifier = Modifier.clickable { thread.string("id")?.let(onOpen) },
            )
        }
    }
    deleting?.let { thread ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.assistant_delete_thread)) },
            text = { Text(stringResource(R.string.assistant_delete_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleting = null
                        scope.launch {
                            runCatching { repo.delete(thread.string("id").orEmpty()) }
                            onChanged()
                        }
                    }
                ) {
                    Text(stringResource(R.string.assistant_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}
