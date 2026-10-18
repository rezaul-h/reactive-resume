package me.rxresu.feature.career

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.*
import me.rxresu.R
import me.rxresu.core.agent.toolName
import me.rxresu.feature.assistant.ProviderSetup
import me.rxresu.feature.assistant.Status
import me.rxresu.feature.assistant.ThreadModel
import me.rxresu.feature.assistant.ThreadView

/**
 * Career-scope conversations, newest first. Job-specific ones live in each application's workspace.
 */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun CoachList(career: CareerScope, open: (String?) -> Unit) {
    val threads =
        rememberLoaded(career.revision) {
            career.repo
                .threads()
                .filter { it.str("scope") == "career" }
                .sortedByDescending { it.str("lastMessageAt") }
        }
    PullToRefreshBox(
        isRefreshing = threads.loading && threads.data != null,
        onRefresh = threads::reload,
    ) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 8.dp)) {
            item {
                Button(
                    onClick = { open(null) },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_add), null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.cr_new_conversation))
                }
            }
            item {
                Text(
                    stringResource(R.string.cr_job_conversations),
                    Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                LoadBox(threads) {
                    if (it.isEmpty())
                        Text(stringResource(R.string.cr_no_conversations), Modifier.padding(16.dp))
                }
            }
            items(threads.data.orEmpty(), key = { it.str("id") }) { thread ->
                ListItem(
                    headlineContent = {
                        Text(threadTitle(thread), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                    supportingContent = { Text(dateTime(thread.str("lastMessageAt"))) },
                    leadingContent = { Icon(painterResource(R.drawable.ic_chat), null) },
                    modifier = Modifier.clickable { open(thread.str("id")) },
                )
            }
        }
    }
}

@Composable
private fun threadTitle(thread: JsonObject?): String =
    thread?.str("title")?.takeIf { it.isNotBlank() && it != "New conversation" }
        ?: stringResource(R.string.cr_new_conversation)

/**
 * One coach conversation (or a new one, created on the first message): context toggles, the shared
 * thread UI and the coach's own tool cards (memory, stories).
 */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun CoachThread(
    career: CareerScope,
    id: String?,
    offerIds: List<String>,
    onBack: () -> Unit,
) {
    val repo = career.repo
    val scope = rememberCoroutineScope()
    var threadId by rememberSaveable { mutableStateOf(id) }
    var first by remember { mutableStateOf<String?>(null) }
    val provider = rememberLoaded(Unit) { repo.usableProvider() ?: JsonObject(emptyMap()) }
    val initial = remember {
        buildJsonObject {
            put("application", true)
            put("memory", true)
            put("web", false)
            if (offerIds.isNotEmpty()) put("offerIds", JsonArray(offerIds.map(::JsonPrimitive)))
        }
    }
    var draftContext by remember { mutableStateOf(initial) }
    val model = threadId?.let { current ->
        remember(current) {
            ThreadModel(repo, current, scope, draftContext).also { created ->
                val text = first
                if (text != null) {
                    first = null
                    created.send(text)
                } else created.load()
            }
        }
    }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val providerLabel =
        model?.thread?.str("providerLabel")?.ifBlank { null }
            ?: provider.data?.str("label")?.ifBlank { null }
            ?: stringResource(R.string.cr_your_ai)
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Text(threadTitle(model?.thread), maxLines = 1, overflow = TextOverflow.Ellipsis)
            },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
                }
            },
            actions = {
                if (model != null) {
                    IconButton(onClick = { renaming = true }) {
                        Icon(
                            painterResource(R.drawable.ic_edit),
                            stringResource(R.string.cr_rename),
                        )
                    }
                    IconButton(onClick = { deleting = true }) {
                        Icon(
                            painterResource(R.drawable.ic_delete),
                            stringResource(R.string.cr_delete),
                        )
                    }
                }
            },
        )
        val context = model?.context ?: draftContext
        fun toggle(key: String) {
            val on = context[key]?.jsonPrimitive?.booleanOrNull == true
            val next =
                if (key == "offerIds") JsonObject(context - "offerIds")
                else JsonObject(context + (key to JsonPrimitive(!on)))
            if (model != null) model.context = next else draftContext = next
        }
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(
                    "application" to R.string.cr_chip_applications,
                    "memory" to R.string.cr_chip_knowledge,
                    "web" to R.string.cr_chip_web,
                )
                .forEach { (key, label) ->
                    FilterChip(
                        selected = context[key]?.jsonPrimitive?.booleanOrNull == true,
                        onClick = { toggle(key) },
                        label = { Text(stringResource(label)) },
                    )
                }
            if (context["offerIds"] != null)
                FilterChip(
                    selected = true,
                    onClick = { toggle("offerIds") },
                    label = { Text(stringResource(R.string.cr_chip_offers)) },
                )
        }
        val shared = buildList {
            add(stringResource(R.string.cr_share_message))
            if (context["application"]?.jsonPrimitive?.booleanOrNull == true)
                add(stringResource(R.string.cr_share_applications))
            if (context["memory"]?.jsonPrimitive?.booleanOrNull == true)
                add(stringResource(R.string.cr_share_knowledge))
            if (context["offerIds"] != null) add(stringResource(R.string.cr_share_offers))
        }
        val disclosure =
            stringResource(R.string.cr_disclosure, shared.joinToString(", "), providerLabel) +
                if (context["web"]?.jsonPrimitive?.booleanOrNull == true)
                    " " + stringResource(R.string.cr_disclosure_web)
                else ""
        if (model == null) {
            NewConversation(provider, disclosure) { text ->
                career.run(R.string.cr_start_failed) {
                    val thread = repo.start("career")
                    first = text
                    threadId = thread.str("id")
                    career.revision++
                }
            }
        } else
            ThreadView(
                model,
                document = null,
                chips = emptyList(),
                providerLabel = providerLabel,
                disclosure = disclosure,
                reportSource = me.rxresu.core.safety.ReportSource.Career,
                modifier = Modifier.weight(1f),
                empty = { Starters { model.send(it) } },
                extraPart = { _, part -> CareerToolPart(career, part) },
            )
    }
    if (renaming && model != null) {
        var title by remember { mutableStateOf(model.thread?.str("title").orEmpty()) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text(stringResource(R.string.cr_rename)) },
            text = {
                OutlinedTextField(
                    title,
                    { title = it.take(200) },
                    singleLine = true,
                    label = { Text(stringResource(R.string.cr_conversation_name)) },
                )
            },
            confirmButton = {
                TextButton(
                    enabled = title.isNotBlank(),
                    onClick = {
                        renaming = false
                        career.run(R.string.cr_change_failed) {
                            repo.update(model.threadId, title = title.trim())
                            model.load(resume = false)
                            career.revision++
                        }
                    },
                ) {
                    Text(stringResource(R.string.cr_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { renaming = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    if (deleting && model != null)
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(R.string.cr_delete_conversation)) },
            text = { Text(stringResource(R.string.cr_delete_conversation_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleting = false
                        career.run(R.string.cr_change_failed) {
                            repo.delete(model.threadId)
                            career.revision++
                            onBack()
                        }
                    }
                ) {
                    Text(stringResource(R.string.cr_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
}

@Composable
private fun Starters(pick: (String) -> Unit) {
    val starters =
        listOf(R.string.cr_starter_match, R.string.cr_starter_story, R.string.cr_starter_practise)
            .map { stringResource(it) }
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        Text(stringResource(R.string.cr_working_on), style = MaterialTheme.typography.headlineSmall)
        starters.forEach { text ->
            OutlinedCard(onClick = { pick(text) }, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(
                        painterResource(R.drawable.ic_lightbulb),
                        null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(text)
                }
            }
        }
    }
}

/** Before the first message: starters and a message box; the conversation is created on send. */
@Composable
private fun ColumnScope.NewConversation(
    provider: Loaded<JsonObject>,
    disclosure: String,
    send: (String) -> Unit,
) {
    var text by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    val usable = provider.data?.isNotEmpty() == true
    Box(Modifier.weight(1f)) {
        when {
            provider.data == null && provider.error == null -> LoadBox(provider) {}
            !usable -> ProviderSetup()
            else ->
                Starters {
                    sending = true
                    send(it)
                }
        }
    }
    if (usable)
        Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(
                Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    OutlinedTextField(
                        text,
                        { text = it },
                        Modifier.weight(1f),
                        placeholder = { Text(stringResource(R.string.cr_message_coach)) },
                        maxLines = 6,
                        enabled = !sending,
                    )
                    FilledIconButton(
                        onClick = {
                            sending = true
                            send(text.trim())
                        },
                        enabled = text.isNotBlank() && !sending,
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_send),
                            stringResource(R.string.assistant_send),
                        )
                    }
                }
                Text(
                    disclosure,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
}

/** The coach's own tools. Returns false for tools the shared view handles (web, questions). */
@Composable
private fun CareerToolPart(career: CareerScope, part: JsonObject): Boolean {
    val state = part.str("state")
    val working = state == "input-streaming" || state == "input-available"
    when (part.toolName()) {
        "search_career_knowledge" -> Status(working, stringResource(R.string.cr_tool_knowledge))
        "list_opportunities" -> Status(working, stringResource(R.string.cr_tool_applications))
        "read_real_interview_history" -> Status(working, stringResource(R.string.cr_tool_debriefs))
        "save_story" ->
            if (state == "output-available")
                Status(
                    false,
                    stringResource(
                        R.string.cr_tool_story,
                        part.obj("output")?.obj("data")?.str("title").orEmpty(),
                    ),
                )
            else if (state == "output-error") Unit
            else Status(true, stringResource(R.string.cr_tool_saving_story))
        "remember_fact" -> if (state == "output-available") RememberCard(career, part)
        else -> return false
    }
    return true
}

/**
 * Ask-first memory: the fact the coach heard, Remember / Not now; automatic saves show with Undo.
 */
@Composable
private fun RememberCard(career: CareerScope, part: JsonObject) {
    val output = part.obj("output") ?: return
    val fact = output.obj("fact") ?: return
    val callId = part.str("toolCallId")
    var status by rememberSaveable(callId) { mutableStateOf(output.str("status")) }
    var savedId by rememberSaveable(callId) { mutableStateOf(output.str("id")) }
    var busy by remember { mutableStateOf(false) }
    val text = fact.str("text")
    Card(
        colors =
            CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (status) {
                "proposed" -> {
                    Text(
                        stringResource(R.string.cr_remember_question),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text("“$text”")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            enabled = !busy,
                            onClick = {
                                busy = true
                                career.run(R.string.cr_remember_failed) {
                                    try {
                                        val saved =
                                            career.repo.call("POST", "/career/facts", fact)
                                                as? JsonObject
                                        if (saved == null) status = "forgotten"
                                        else {
                                            savedId = saved.str("id")
                                            status = "saved"
                                        }
                                        career.revision++
                                    } finally {
                                        busy = false
                                    }
                                }
                            },
                        ) {
                            Text(stringResource(R.string.cr_remember))
                        }
                        TextButton(onClick = { status = "dismissed" }) {
                            Text(stringResource(R.string.cr_not_now))
                        }
                    }
                }
                "saved" ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.cr_remembered, text), Modifier.weight(1f))
                        TextButton(
                            enabled = !busy && savedId.isNotBlank(),
                            onClick = {
                                busy = true
                                career.run(R.string.cr_change_failed) {
                                    try {
                                        career.repo.call("DELETE", "/career/facts/$savedId")
                                        status = "dismissed"
                                        career.revision++
                                    } finally {
                                        busy = false
                                    }
                                }
                            },
                        ) {
                            Text(stringResource(R.string.cr_undo))
                        }
                    }
                "forgotten" -> Text(stringResource(R.string.cr_forgotten_before))
                "dismissed" ->
                    Text(
                        stringResource(R.string.cr_not_saved),
                        style = MaterialTheme.typography.bodySmall,
                    )
                else -> Unit
            }
        }
    }
}
