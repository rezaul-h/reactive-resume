package me.rxresu.feature.assistant

import android.content.ClipData
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.text.HtmlCompat
import com.mikepenz.markdown.m3.Markdown
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import me.rxresu.R
import me.rxresu.app
import me.rxresu.core.agent.ChatAttachment
import me.rxresu.core.agent.isTool
import me.rxresu.core.agent.toolName

/**
 * The document the assistant works on: proposals' state against it now, and applying them as one
 * undo step. Resumes and letters each provide one.
 */
interface AssistantDocument {
    val kind: String
    val name: String
    val locked: Boolean
    /** The posting shared as context, e.g. "Acme posting"; null when there's none. */
    val postingLabel: String?
    /** Bumps whenever the document changes, so proposal states are read again. */
    val revision: Int

    suspend fun states(proposals: List<JsonObject>): List<String>

    suspend fun accept(proposals: List<JsonObject>)
}

/** A context chip: removing it leaves `key` out of what the next message shares. */
data class ContextChip(val key: String, val label: String, val icon: Int)

/**
 * The shared conversation UI: the thread (live region), proposal sets and questions in it, and the
 * composer. [extraPart] renders scope-specific tool parts (career tools); return true when handled.
 */
@Composable
fun ThreadView(
    model: ThreadModel,
    document: AssistantDocument?,
    chips: List<ContextChip>,
    providerLabel: String,
    disclosure: String,
    reportSource: me.rxresu.core.safety.ReportSource,
    modifier: Modifier = Modifier,
    readOnly: Boolean = false,
    empty: @Composable () -> Unit = {},
    extraPart: @Composable (message: JsonObject, part: JsonObject) -> Boolean = { _, _ -> false },
    onSwitchModel: (() -> Unit)? = null,
) {
    val list = rememberLazyListState()
    val messages = model.messages
    var report by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(messages.size, model.status) {
        if (
            messages.isNotEmpty() &&
                (model.streaming || !list.canScrollForward || list.firstVisibleItemIndex == 0)
        )
            list.animateScrollToItem(messages.lastIndex)
    }
    Column(modifier) {
        if (model.loadError != null && messages.isEmpty()) {
            Column(
                Modifier.weight(1f).fillMaxWidth().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    stringResource(R.string.assistant_open_failed),
                    color = MaterialTheme.colorScheme.error,
                )
                FilledTonalButton(onClick = { model.load() }) {
                    Text(stringResource(R.string.retry))
                }
            }
        } else if (model.status == ThreadModel.Status.Loading) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                @OptIn(ExperimentalMaterial3ExpressiveApi::class) LoadingIndicator()
            }
        } else if (messages.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth()) { empty() }
        } else
            LazyColumn(
                state = list,
                modifier =
                    Modifier.weight(1f).fillMaxWidth().semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                itemsIndexed(
                    messages,
                    key = { index, message -> message.string("id") ?: "m$index" },
                ) { index, message ->
                    MessageView(
                        model,
                        message,
                        streaming = model.streaming && index == messages.lastIndex,
                        readOnly = readOnly,
                        document = document,
                        onReport = { report = it },
                        extraPart = extraPart,
                    )
                }
                item(key = "footer") { ThreadFooter(model, providerLabel, onSwitchModel) }
            }
        Composer(model, chips, disclosure, readOnly || document?.locked == true)
    }
    report?.let { text ->
        me.rxresu.feature.safety.ReportSheet(reportSource, text) { report = null }
    }
}

@Composable
private fun ThreadFooter(
    model: ThreadModel,
    providerLabel: String,
    onSwitchModel: (() -> Unit)?,
) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val you = stringResource(R.string.assistant_you)
    val assistant = stringResource(R.string.assistant_title)
    val sourcesLabel = stringResource(R.string.assistant_sources)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (model.status == ThreadModel.Status.Submitted)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Text(
                    stringResource(R.string.assistant_thinking),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        val last = model.messages.lastOrNull()
        val proposedInLast =
            last?.string("role") == "assistant" &&
                last.parts().any { it.string("type") == "tool-propose_edits" }
        if (model.stopped && !model.streaming && !proposedInLast)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.assistant_stopped),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                val again = stringResource(R.string.assistant_continue)
                TextButton(onClick = { model.send(again) }) { Text(again) }
            }
        model.error
            ?.takeIf { !model.streaming }
            ?.let { error ->
                Card(
                    colors =
                        CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer
                        )
                ) {
                    Column(
                        Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            stringResource(
                                R.string.assistant_reply_failed,
                                providerLabel,
                                aiErrorText(error),
                            ),
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(onClick = model::retry) {
                                Text(stringResource(R.string.retry))
                            }
                            onSwitchModel?.let {
                                TextButton(onClick = it) {
                                    Text(stringResource(R.string.assistant_switch_model))
                                }
                            }
                        }
                    }
                }
            }
        if (!model.streaming && model.messages.isNotEmpty())
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(
                    onClick = {
                        val text =
                            model.messages
                                .mapNotNull { message ->
                                    val body = message.plainText()
                                    val sources =
                                        message.webSources().joinToString("\n") {
                                            "${it.second}: ${it.first}"
                                        }
                                    val content =
                                        listOf(
                                                body,
                                                if (sources.isEmpty()) ""
                                                else "$sourcesLabel:\n$sources",
                                            )
                                            .filter { it.isNotBlank() }
                                            .joinToString("\n\n")
                                    if (content.isEmpty()) null
                                    else
                                        "${if (message.string("role") == "user") you else assistant}: $content"
                                }
                                .joinToString("\n\n")
                        scope.launch {
                            clipboard.setClipEntry(
                                ClipEntry(ClipData.newPlainText(assistant, text))
                            )
                        }
                    }
                ) {
                    Icon(painterResource(R.drawable.ic_content_copy), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.assistant_copy_transcript))
                }
            }
    }
}

@Composable
private fun MessageView(
    model: ThreadModel,
    message: JsonObject,
    streaming: Boolean,
    readOnly: Boolean,
    document: AssistantDocument?,
    onReport: (String) -> Unit,
    extraPart: @Composable (JsonObject, JsonObject) -> Boolean,
) {
    val parts = message.parts()
    if (message.string("role") == "user") {
        val text =
            parts
                .filter { it.string("type") == "text" }
                .joinToString("\n") { it.string("text").orEmpty() }
        Column(
            Modifier.fillMaxWidth().padding(start = 32.dp),
            horizontalAlignment = Alignment.End,
        ) {
            if (text.isNotBlank())
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.large,
                ) {
                    Text(text, Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                }
            parts
                .filter { it.string("type") == "file" }
                .forEach {
                    AssistChip(
                        onClick = {},
                        label = {
                            Text(
                                it.string("filename")
                                    ?: stringResource(R.string.assistant_attachment)
                            )
                        },
                        leadingIcon = {
                            Icon(
                                painterResource(R.drawable.ic_attach_file),
                                null,
                                Modifier.size(16.dp),
                            )
                        },
                    )
                }
        }
        return
    }
    val uri = LocalUriHandler.current
    val lastText = parts.indexOfLast { it.string("type") == "text" }
    Column(
        Modifier.fillMaxWidth().animateContentSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        parts.forEachIndexed { index, part ->
            when {
                part.string("type") == "text" -> {
                    val text = part.string("text").orEmpty()
                    if (text.isNotEmpty())
                        Markdown(text + if (streaming && index == lastText) " ▍" else "")
                }
                part.isTool() ->
                    if (!extraPart(message, part))
                        ToolPart(model, message, part, streaming, readOnly, document)
            }
        }
        val sources = message.webSources()
        if (sources.isNotEmpty())
            Column {
                Text(
                    stringResource(R.string.assistant_sources),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                sources.forEach { (url, title) ->
                    TextButton(
                        onClick = { runCatching { uri.openUri(url) } },
                        contentPadding = PaddingValues(0.dp),
                    ) {
                        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        val text = message.plainText()
        if (!streaming && text.isNotEmpty())
            TextButton(
                onClick = { onReport(text) },
                contentPadding = PaddingValues(horizontal = 0.dp),
            ) {
                Icon(painterResource(R.drawable.ic_flag), null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    stringResource(R.string.report_ai_content),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
    }
}

/** A tool step: a status line, a question, or a proposal set. */
@Composable
fun ToolPart(
    model: ThreadModel,
    message: JsonObject,
    part: JsonObject,
    streaming: Boolean,
    readOnly: Boolean,
    document: AssistantDocument?,
) {
    val state = part.string("state")
    val working = state == "input-streaming" || state == "input-available"
    when (val name = part.toolName()) {
        "read_resume" -> Status(working, stringResource(R.string.assistant_read_resume))
        "read_letter" -> Status(working, stringResource(R.string.assistant_read_letter))
        "read_attachment" -> Status(working, stringResource(R.string.assistant_read_attachment))
        "web_search",
        "google_search",
        "search_web",
        "read_page" -> {
            val reading = name == "read_page"
            when {
                working && !streaming ->
                    Status(
                        false,
                        stringResource(
                            if (reading) R.string.assistant_page_unfinished
                            else R.string.assistant_search_unfinished
                        ),
                    )
                state == "output-error" ->
                    Text(
                        stringResource(
                            if (reading) R.string.assistant_page_failed
                            else R.string.assistant_search_failed,
                            part.string("errorText").orEmpty(),
                        ),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                else -> {
                    Status(
                        working,
                        stringResource(
                            when {
                                reading && working -> R.string.assistant_reading_page
                                reading -> R.string.assistant_read_page
                                working -> R.string.assistant_searching
                                else -> R.string.assistant_searched
                            }
                        ),
                    )
                    val page = part["output"] as? JsonObject
                    if (reading && page != null) {
                        if (
                            page["truncated"]?.jsonPrimitive?.booleanOrNull == true ||
                                page.string("completeness") == "incomplete"
                        )
                            Hint(stringResource(R.string.assistant_page_clipped))
                        if (page.string("fallbackReason") != null)
                            Hint(stringResource(R.string.assistant_page_fallback))
                    }
                }
            }
        }
        "apply_resume_patch" -> Status(false, stringResource(R.string.assistant_old_patch))
        "ask_user_question" ->
            QuestionCard(part, readOnly) { callId, answer -> model.answer(callId, answer) }
        "propose_edits" ->
            when (state) {
                "output-error" ->
                    Text(
                        stringResource(
                            R.string.assistant_propose_failed,
                            part.string("errorText").orEmpty(),
                        ),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                "output-available" -> {
                    val output = part["output"] as? JsonObject
                    val edits =
                        (output?.get("edits") as? JsonArray)
                            ?.mapNotNull { it as? JsonObject }
                            .orEmpty()
                            .map { edit ->
                                edit
                                    .string("id")
                                    ?.let { id -> model.editStatuses[id] }
                                    ?.let {
                                        JsonObject(edit + ("status" to JsonPrimitive(it)))
                                    } ?: edit
                            }
                    val skipped = (output?.get("skipped") as? JsonArray)?.size ?: 0
                    if (document != null && edits.isNotEmpty())
                        ProposalList(edits, document, locked = readOnly) { chosen, next ->
                            val callId = part.string("toolCallId") ?: return@ProposalList
                            model.record(
                                message.string("id").orEmpty(),
                                callId,
                                chosen.mapNotNull { it.string("id") },
                                next,
                            )
                        }
                    if (skipped > 0)
                        Hint(pluralStringResource(R.plurals.assistant_skipped, skipped, skipped))
                }
                else -> Status(true, stringResource(R.string.assistant_preparing_edits))
            }
        else -> Unit
    }
}

@Composable
fun Status(working: Boolean, text: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
            if (working) CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 2.dp)
            else
                Icon(
                    painterResource(R.drawable.ic_check),
                    null,
                    Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
        }
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Hint(text: String) =
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

/**
 * The assistant asks before writing anything the document doesn't say: its choices, or your own
 * words.
 */
@Composable
private fun QuestionCard(part: JsonObject, readOnly: Boolean, onAnswer: (String, String) -> Unit) {
    val input = part["input"] as? JsonObject
    val question = input?.string("question").orEmpty()
    if (question.isEmpty()) return
    val choices =
        (input?.get("choices") as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            .orEmpty()
    val answer =
        (part["output"] as? JsonPrimitive)
            ?.takeIf { part.string("state") == "output-available" }
            ?.contentOrNull
    val callId = part.string("toolCallId")
    var other by remember { mutableStateOf("") }
    Card(
        colors =
            CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(question, style = MaterialTheme.typography.titleSmall)
            if (answer != null)
                Text(
                    stringResource(R.string.assistant_you_answered, answer),
                    style = MaterialTheme.typography.bodySmall,
                )
            else if (!readOnly && callId != null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    choices.forEach { choice ->
                        SuggestionChip(
                            onClick = { onAnswer(callId, choice) },
                            label = { Text(choice) },
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        other,
                        { other = it },
                        Modifier.weight(1f),
                        placeholder = { Text(stringResource(R.string.assistant_own_words)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions =
                            KeyboardActions(
                                onSend = { if (other.isNotBlank()) onAnswer(callId, other.trim()) }
                            ),
                    )
                    FilledTonalButton(
                        onClick = { onAnswer(callId, other.trim()) },
                        enabled = other.isNotBlank(),
                    ) {
                        Text(stringResource(R.string.assistant_send))
                    }
                }
            }
        }
    }
}

/** Plain text of a proposal passage (HTML block). */
fun passageText(html: String): String =
    HtmlCompat.fromHtml(html, HtmlCompat.FROM_HTML_MODE_COMPACT).toString().trim()

/**
 * Proposed edits, one by one: before struck through, after, why; Accept / Reject while pending,
 * Accept all. Shared by the assistant, Improve and Check → Writing.
 */
@Composable
fun ProposalList(
    proposals: List<JsonObject>,
    document: AssistantDocument,
    locked: Boolean = false,
    onDecision: (List<JsonObject>, String) -> Unit,
) {
    var states by remember { mutableStateOf<List<String>?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(proposals, document.revision) {
        states =
            runCatching { document.states(proposals) }
                .getOrNull()
                ?.mapIndexed { index, state ->
                    // A local rejection isn't visible in the document.
                    if (state == "pending" && proposals[index].string("status") == "rejected")
                        "rejected"
                    else state
                }
    }
    val current = states ?: proposals.map { it.string("status") ?: "pending" }
    val pending = proposals.filterIndexed { index, _ -> current.getOrNull(index) == "pending" }
    val accepted = current.count { it == "accepted" }
    val disabled = locked || document.locked
    fun accept(chosen: List<JsonObject>) {
        scope.launch {
            document.accept(chosen)
            onDecision(chosen, "accepted")
        }
    }
    OutlinedCard {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (pending.isNotEmpty())
                        pluralStringResource(
                            R.plurals.assistant_proposed,
                            proposals.size,
                            proposals.size,
                        )
                    else stringResource(R.string.assistant_applied_of, accepted, proposals.size),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                if (pending.size > 1)
                    TextButton(onClick = { accept(pending) }, enabled = !disabled) {
                        Text(stringResource(R.string.assistant_accept_all))
                    }
            }
            proposals.forEachIndexed { index, proposal ->
                if (index > 0) HorizontalDivider()
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "${index + 1} · ${proposal.string("location").orEmpty()}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val before = passageText(proposal.string("before").orEmpty())
                    if (before.isNotEmpty())
                        Text(
                            before,
                            style =
                                MaterialTheme.typography.bodyMedium.copy(
                                    textDecoration = TextDecoration.LineThrough
                                ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = MaterialTheme.shapes.extraSmall,
                    ) {
                        Text(
                            passageText(proposal.string("after").orEmpty()),
                            Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                    proposal.string("why")?.takeIf { it.isNotBlank() }?.let { Hint(it) }
                    when (current.getOrNull(index)) {
                        "pending" ->
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { accept(listOf(proposal)) },
                                    enabled = !disabled,
                                ) {
                                    Text(stringResource(R.string.assistant_accept))
                                }
                                OutlinedButton(
                                    onClick = { onDecision(listOf(proposal), "rejected") }
                                ) {
                                    Text(stringResource(R.string.assistant_reject))
                                }
                            }
                        "accepted" -> Status(false, stringResource(R.string.assistant_applied))
                        "rejected" -> Hint(stringResource(R.string.assistant_rejected))
                        else -> Hint(stringResource(R.string.assistant_out_of_date))
                    }
                }
            }
        }
    }
}

/** Context chips, attachments, the message box with Send / Stop, and what's sent where. */
@Composable
private fun Composer(
    model: ThreadModel,
    chips: List<ContextChip>,
    disclosure: String,
    disabled: Boolean,
) {
    val app = LocalContext.current.app
    val persistenceScope = remember(app) {
        kotlinx.coroutines.CoroutineScope(app.scope.coroutineContext + Dispatchers.Main.immediate)
    }
    val composer = remember(model) {
        model.connectComposer(app.documentCache, persistenceScope)
        requireNotNull(model.composer)
    }
    val draft by composer.state.collectAsState()
    val ready by composer.ready.collectAsState()
    val persistenceError by composer.error.collectAsState()
    val text = draft.text
    val attachments = draft.attachments
    LaunchedEffect(model, ready) { if (ready) model.load(resume = false) }
    var uploading by remember { mutableStateOf(false) }
    var attachError by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val failed = stringResource(R.string.assistant_attach_failed)
    val tooLarge = stringResource(R.string.assistant_attach_too_large)
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
            uris: List<Uri> ->
            if (uris.isEmpty()) return@rememberLauncherForActivityResult
            uploading = true
            attachError = null
            scope.launch {
                try {
                    for (uri in uris) {
                        val (name, bytes, type) =
                            withContext(Dispatchers.IO) {
                                val resolver = context.contentResolver
                                val name =
                                    resolver
                                        .query(
                                            uri,
                                            arrayOf(OpenableColumns.DISPLAY_NAME),
                                            null,
                                            null,
                                            null,
                                        )
                                        ?.use {
                                            if (it.moveToFirst()) it.getString(0) else null
                                        } ?: "attachment"
                                val bytes =
                                    resolver.openInputStream(uri)?.use { stream ->
                                        val out = java.io.ByteArrayOutputStream()
                                        val buffer = ByteArray(65536)
                                        while (true) {
                                            val read = stream.read(buffer)
                                            if (read < 0) break
                                            out.write(buffer, 0, read)
                                            if (out.size() > MAX_ATTACHMENT) break
                                        }
                                        out.toByteArray()
                                    } ?: ByteArray(0)
                                Triple(
                                    name,
                                    bytes,
                                    resolver.getType(uri) ?: "application/octet-stream",
                                )
                            }
                        if (bytes.size > MAX_ATTACHMENT) {
                            attachError = tooLarge
                            continue
                        }
                        val created = model.repo.attach(model.threadId, name, type, bytes)
                        val attachment = ChatAttachment(
                            created.string("id").orEmpty(),
                            created.string("filename") ?: name,
                            created.string("mediaType") ?: type,
                        )
                        composer.update { it.copy(attachments = it.attachments + attachment) }.join()
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    attachError = aiErrorText(context, e).ifBlank { failed }
                } finally {
                    uploading = false
                }
            }
        }
    fun submit() {
        if (text.isBlank() || model.streaming || disabled || uploading || !ready) return
        model.send(text.trim(), attachments)
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val shown = chips.filter { model.context[it.key]?.jsonPrimitive?.booleanOrNull == true }
            if (shown.isNotEmpty() || attachments.isNotEmpty())
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    shown.forEach { chip ->
                        val remove = stringResource(R.string.assistant_dont_send, chip.label)
                        InputChip(
                            selected = true,
                            onClick = {
                                model.context =
                                    JsonObject(model.context + (chip.key to JsonPrimitive(false)))
                            },
                            label = {
                                Text(
                                    chip.label,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 160.dp),
                                )
                            },
                            leadingIcon = {
                                Icon(painterResource(chip.icon), null, Modifier.size(16.dp))
                            },
                            trailingIcon = {
                                Icon(
                                    painterResource(R.drawable.ic_close),
                                    remove,
                                    Modifier.size(16.dp),
                                )
                            },
                        )
                    }
                    attachments.forEach { attachment ->
                        InputChip(
                            selected = false,
                            onClick = {
                                scope.launch {
                                    try {
                                        model.repo.detach(attachment.id)
                                        composer.update { it.copy(attachments = it.attachments - attachment) }
                                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                                    catch (e: Exception) { attachError = aiErrorText(context, e) }
                                }
                            },
                            label = {
                                Text(
                                    attachment.filename,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 140.dp),
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    painterResource(R.drawable.ic_attach_file),
                                    null,
                                    Modifier.size(16.dp),
                                )
                            },
                            trailingIcon = {
                                Icon(
                                    painterResource(R.drawable.ic_close),
                                    stringResource(R.string.assistant_remove, attachment.filename),
                                    Modifier.size(16.dp),
                                )
                            },
                        )
                    }
                }
            (attachError ?: persistenceError?.let { aiErrorText(context, it) })?.let {
                Text(
                    it,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                OutlinedTextField(
                    text,
                    { value -> composer.update { it.copy(text = value) } },
                    Modifier.weight(1f),
                    enabled = !disabled && ready,
                    placeholder = { Text(stringResource(R.string.assistant_placeholder)) },
                    minLines = 1,
                    maxLines = 6,
                    label = null,
                )
                IconButton(
                    onClick = { picker.launch(arrayOf("*/*")) },
                    enabled = !disabled && !uploading && ready,
                ) {
                    if (uploading)
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else
                        Icon(
                            painterResource(R.drawable.ic_attach_file),
                            stringResource(R.string.assistant_attach),
                        )
                }
                if (model.streaming)
                    FilledIconButton(onClick = model::stop) {
                        Icon(
                            painterResource(R.drawable.ic_stop),
                            stringResource(R.string.assistant_stop),
                        )
                    }
                else
                    FilledIconButton(
                        onClick = ::submit,
                        enabled = text.isNotBlank() && !disabled && !uploading && ready,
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

private const val MAX_ATTACHMENT = 25 * 1024 * 1024
