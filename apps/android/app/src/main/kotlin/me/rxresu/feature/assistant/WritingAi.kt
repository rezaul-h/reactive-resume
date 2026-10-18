package me.rxresu.feature.assistant

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import me.rxresu.App
import me.rxresu.R
import me.rxresu.core.WriteData
import me.rxresu.core.agent.AgentRepository
import me.rxresu.feature.builder.BuilderModel
import me.rxresu.feature.builder.LocalBuilderSnackbar
import me.rxresu.ui.accessibilityLabel

@Composable
private fun rememberAgentRepository(): AgentRepository? {
    val app = LocalContext.current.applicationContext as App
    val session by app.auth.session.collectAsStateWithLifecycle()
    return remember(session?.sessionId) { session?.let { AgentRepository(app.auth, it) } }
}

/**
 * Write → Improve: pick the line (a paragraph or bullet of the field), then what to change; Replace
 * changes only that line, and only if it's still as it was when asked (web `ImprovePanel`).
 */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun ImproveSheet(
    model: BuilderModel,
    path: List<String>,
    html: String,
    where: String,
    onClose: () -> Unit,
) {
    val repo = rememberAgentRepository() ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var blocks by remember { mutableStateOf<List<JsonObject>>(emptyList()) }
    var chosen by remember { mutableIntStateOf(0) }
    var asking by remember { mutableStateOf(false) }
    var request by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<JsonObject?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var changed by remember { mutableStateOf(false) }
    LaunchedEffect(html) {
        blocks =
            runCatching {
                    model
                        .core("proposals.splitBlocks", buildJsonObject { put("html", html) })
                        .jsonArray
                        .map { it.jsonObject }
                }
                .getOrDefault(emptyList())
                .filter { it.string("text").orEmpty().isNotBlank() }
    }
    val block = blocks.getOrNull(chosen)
    fun run(action: String) {
        val line = block?.string("text") ?: return
        busy = true
        error = null
        scope.launch {
            try {
                result =
                    repo.call(
                        "POST",
                        "/ai/improvements",
                        buildJsonObject {
                            put("action", action)
                            put("line", line.take(2000))
                            put("where", where.take(200))
                            put("context", passageText(html).take(10_000))
                            if (action == "custom") put("request", request.trim().take(500))
                        },
                    ) as? JsonObject
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = aiErrorText(context, e)
            } finally {
                busy = false
            }
        }
    }
    fun replace(text: String) {
        val original = block?.string("html") ?: return
        scope.launch {
            // A resume's fields live under `data`; a letter's (body, recipient) at the top.
            val document = model.store.state.value.document ?: return@launch
            val data = if (model.kind == "resume") document["data"] ?: return@launch else document
            val current = (WriteData.get(data, path) as? JsonPrimitive)?.contentOrNull.orEmpty()
            if (!current.contains(original)) {
                changed = true
                return@launch
            }
            val next =
                model
                    .core(
                        "proposals.replaceBlockText",
                        buildJsonObject {
                            put("block", original)
                            put("text", text)
                        },
                    )
                    .jsonPrimitive
                    .content
            model.store.update(path.joinToString("."), newStep = true) {
                val value = (WriteData.get(it, path) as? JsonPrimitive)?.contentOrNull.orEmpty()
                WriteData.set(it, path, JsonPrimitive(value.replaceFirst(original, next)))
            }
            onClose()
        }
    }
    ModalBottomSheet(onDismissRequest = onClose) {
        Column(
            Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(R.string.improve_title),
                style = MaterialTheme.typography.titleLarge,
            )
            if (blocks.isEmpty()) {
                Text(
                    stringResource(R.string.improve_empty),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                return@Column
            }
            val answer = result
            if (answer == null && !busy && blocks.size > 1)
                blocks.forEachIndexed { index, item ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = chosen == index,
                            onClick = { chosen = index },
                            modifier = Modifier.accessibilityLabel(item.string("text").orEmpty()),
                        )
                        Text(
                            item.string("text").orEmpty(),
                            maxLines = 2,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            else if (block != null)
                Text(
                    block.string("text").orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            when {
                answer != null -> {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = MaterialTheme.shapes.small,
                    ) {
                        Text(
                            answer.string("text").orEmpty(),
                            Modifier.padding(8.dp),
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                    Text(
                        answer.string("why").orEmpty() +
                            if (answer["addsFacts"]?.jsonPrimitive?.booleanOrNull == true)
                                " " + stringResource(R.string.improve_check_accurate)
                            else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (changed)
                        Text(
                            stringResource(R.string.improve_changed),
                            color = MaterialTheme.colorScheme.error,
                        )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!changed)
                            Button(onClick = { replace(answer.string("text").orEmpty()) }) {
                                Text(stringResource(R.string.improve_replace))
                            }
                        OutlinedButton(onClick = onClose) {
                            Text(stringResource(R.string.improve_keep))
                        }
                    }
                    me.rxresu.feature.safety.ReportAiButton(
                        me.rxresu.core.safety.ReportSource.Writing,
                        answer.string("text").orEmpty(),
                    )
                }
                busy ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(stringResource(R.string.improve_working))
                    }
                asking ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            request,
                            { request = it.take(500) },
                            Modifier.weight(1f),
                            placeholder = { Text(stringResource(R.string.improve_what)) },
                            singleLine = true,
                        )
                        Button(onClick = { run("custom") }, enabled = request.isNotBlank()) {
                            Text(stringResource(R.string.improve_ask))
                        }
                    }
                else ->
                    Column {
                        listOf(
                                "verb" to R.string.improve_verb,
                                "result" to R.string.improve_result,
                                "shorter" to R.string.assistant_suggest_shorter,
                            )
                            .forEach { (action, label) ->
                                ListItem(
                                    content = { Text(stringResource(label)) },
                                    leadingContent = {
                                        Icon(painterResource(R.drawable.ic_bolt), null)
                                    },
                                    modifier = Modifier.fillMaxWidth().let { m -> m },
                                    trailingContent = {
                                        TextButton(onClick = { run(action) }) {
                                            Text(stringResource(R.string.improve_go))
                                        }
                                    },
                                )
                            }
                        TextButton(onClick = { asking = true }) {
                            Text(stringResource(R.string.improve_other))
                        }
                    }
            }
            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { error = null }) {
                    Text(stringResource(R.string.improve_try_again))
                }
            }
        }
    }
}

/**
 * Check → Writing: an opt-in AI review of the wording. Rewrites of bullets and paragraphs come back
 * as proposals to accept or reject; everything else is a note. Never part of the score.
 */
@Composable
fun WritingTab(
    model: BuilderModel,
    data: JsonElement,
    findings: List<JsonObject>,
    locked: Boolean,
) {
    val repo = rememberAgentRepository() ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = LocalBuilderSnackbar.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    var provider by remember { mutableStateOf<JsonObject?>(null) }
    var checked by remember { mutableStateOf(false) }
    var passages by remember { mutableStateOf<List<JsonObject>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var review by remember(model.id) { mutableStateOf<JsonObject?>(null) }
    var proposals by remember(model.id) { mutableStateOf<List<JsonObject>>(emptyList()) }
    var notes by remember(model.id) { mutableStateOf<List<JsonObject>>(emptyList()) }
    var revision by remember { mutableIntStateOf(0) }
    val summary = stringResource(R.string.writing_summary_label)
    val bullet = stringResource(R.string.writing_bullet)
    val paragraph = stringResource(R.string.writing_paragraph)
    LaunchedEffect(Unit) {
        runCatching { provider = repo.usableProvider() }
        checked = true
    }
    LaunchedEffect(data) {
        revision++
        passages =
            runCatching {
                    model
                        .core(
                            "proposals.passages",
                            buildJsonObject {
                                put("data", data)
                                put("summary", summary)
                                put("bullet", bullet)
                                put("paragraph", paragraph)
                            },
                        )
                        .jsonArray
                        .map { it.jsonObject }
                        .take(120)
                }
                .getOrDefault(emptyList())
    }
    fun run() {
        busy = true
        error = null
        scope.launch {
            try {
                val markdown =
                    model
                        .core("resume.markdown", buildJsonObject { put("data", data) })
                        .jsonPrimitive
                        .content
                val result =
                    repo.call(
                        "POST",
                        "/ai/ats-reviews",
                        buildJsonObject {
                            provider?.string("id")?.let { put("aiProviderId", it) }
                            put("extractedText", markdown.take(50_000))
                            put("findings", JsonArray(findings.take(120)))
                            put(
                                "passages",
                                JsonArray(
                                    passages.map {
                                        buildJsonObject {
                                            put("id", it.string("id").orEmpty())
                                            put("where", it.string("location").orEmpty().take(200))
                                            put("text", it.string("text").orEmpty().take(1000))
                                        }
                                    }
                                ),
                            )
                        },
                    ) as? JsonObject ?: return@launch
                val mapped =
                    model
                        .core(
                            "proposals.fromReview",
                            buildJsonObject {
                                put("passages", JsonArray(passages))
                                put(
                                    "suggestions",
                                    result["suggestions"] as? JsonArray ?: JsonArray(emptyList()),
                                )
                            },
                        )
                        .jsonObject
                proposals = mapped["proposals"]?.jsonArray?.map { it.jsonObject }.orEmpty()
                notes = mapped["notes"]?.jsonArray?.map { it.jsonObject }.orEmpty()
                review = result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = aiErrorText(context, e)
            } finally {
                busy = false
            }
        }
    }
    val appliedOne = stringResource(R.string.assistant_edit_applied)
    val undo = stringResource(R.string.builder_undo)
    val document =
        BuilderAssistantDocument(model, "", locked, null, revision) { count ->
            scope.launch {
                val shown =
                    snackbar.showSnackbar(
                        if (count == 1) appliedOne
                        else resources.getString(R.string.assistant_edits_applied, count),
                        actionLabel = undo,
                    )
                if (shown == SnackbarResult.ActionPerformed) model.undo()
            }
        }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when {
            !checked -> CircularProgressIndicator()
            provider == null -> {
                Text(
                    stringResource(R.string.writing_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    stringResource(R.string.writing_needs_provider),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FilledTonalButton(onClick = LocalOpenAiProviders.current) {
                    Text(stringResource(R.string.provider_setup_action))
                }
            }
            busy ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(
                        pluralStringResource(
                            R.plurals.writing_reading,
                            passages.size,
                            passages.size,
                        )
                    )
                }
            error != null -> {
                Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = ::run) { Text(stringResource(R.string.retry)) }
                    OutlinedButton(onClick = LocalOpenAiProviders.current) {
                        Text(stringResource(R.string.provider_setup_action))
                    }
                }
                Text(
                    stringResource(R.string.writing_still_work),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            review == null -> {
                Text(
                    stringResource(R.string.writing_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    stringResource(R.string.writing_body),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(
                        R.string.writing_sends,
                        provider?.string("label").orEmpty(),
                        provider?.string("model").orEmpty(),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                FilledTonalButton(onClick = ::run, enabled = passages.isNotEmpty()) {
                    Icon(painterResource(R.drawable.ic_auto_awesome), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.writing_run))
                }
                if (passages.isEmpty())
                    Text(
                        stringResource(R.string.writing_nothing),
                        style = MaterialTheme.typography.bodySmall,
                    )
            }
            else -> {
                val result = review!!
                result.string("summary")?.takeIf { it.isNotBlank() }?.let { Text(it) }
                if (proposals.isNotEmpty())
                    ProposalList(proposals, document, locked) { chosen, next ->
                        val ids = chosen.mapNotNull { it.string("id") }.toSet()
                        proposals = proposals.map {
                            if (it.string("id") in ids)
                                JsonObject(it + ("status" to JsonPrimitive(next)))
                            else it
                        }
                    }
                notes.forEach { note ->
                    OutlinedCard(Modifier.fillMaxWidth()) {
                        Column(
                            Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row {
                                Text(
                                    note.string("location").orEmpty(),
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    when (note.string("impact")) {
                                        "high" -> stringResource(R.string.writing_high)
                                        "medium" -> stringResource(R.string.writing_medium)
                                        else -> stringResource(R.string.writing_low)
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color =
                                        if (note.string("impact") == "high")
                                            MaterialTheme.colorScheme.error
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            val quote = note.string("quote").orEmpty()
                            Text(
                                (if (quote.isNotEmpty()) "“$quote” " else "") +
                                    note.string("note").orEmpty(),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
                val strengths =
                    (result["strengths"] as? JsonArray)
                        ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                        .orEmpty()
                if (strengths.isNotEmpty()) {
                    Text(
                        stringResource(R.string.writing_working),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    strengths.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.writing_opinion),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = ::run) { Text(stringResource(R.string.writing_again)) }
                }
                me.rxresu.feature.safety.ReportAiButton(
                    me.rxresu.core.safety.ReportSource.Writing,
                    listOfNotNull(result.string("summary"))
                        .plus(notes.map { it.string("note").orEmpty() })
                        .plus(proposals.map { passageText(it.string("after").orEmpty()) })
                        .joinToString("\n\n"),
                )
            }
        }
    }
}
