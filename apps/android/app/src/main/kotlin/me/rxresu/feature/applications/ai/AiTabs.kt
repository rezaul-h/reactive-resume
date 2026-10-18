package me.rxresu.feature.applications.ai

import android.content.ClipData
import android.content.Intent
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import me.rxresu.R
import me.rxresu.core.applications.Application
import me.rxresu.core.applications.dateLabel
import me.rxresu.core.applications.instant
import me.rxresu.core.applications.text
import me.rxresu.core.safety.ReportSource
import me.rxresu.feature.safety.ReportAiButton

private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

private fun interviews(application: Application): List<JsonObject> =
    application.activity
        .filter { it.text("type") == "interview" }
        .sortedBy { instant(it.text("at")) ?: Instant.MAX }

/** The interview being prepared for: the next upcoming one, else the most recent. */
private fun upcoming(application: Application): JsonObject? {
    val now = Instant.now()
    val all = interviews(application)
    return all.firstOrNull {
        (instant(it.text("at")) ?: Instant.MIN).plusSeconds(3600).isAfter(now)
    } ?: all.lastOrNull()
}

/** The most recent interview that has already happened. */
private fun lastPast(application: Application): JsonObject? =
    interviews(application).lastOrNull {
        (instant(it.text("at")) ?: Instant.MAX).isBefore(Instant.now())
    }

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            content()
        }
    }
}

@Composable
private fun Muted(text: String) =
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

@Composable
private fun copier(): (String) -> Unit {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    return { text ->
        scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("text", text))) }
    }
}

/** A text field whose value saves 2 s after typing stops (web `useDebouncedSave`). */
@Composable
private fun DebouncedField(
    saved: String,
    label: String,
    modifier: Modifier = Modifier,
    minLines: Int = 1,
    enabled: Boolean = true,
    max: Int = 6000,
    onSave: (String) -> Unit,
): String {
    var value by remember(saved) { mutableStateOf(saved) }
    LaunchedEffect(value) {
        if (value == saved) return@LaunchedEffect
        delay(2000)
        onSave(value)
    }
    OutlinedTextField(
        value,
        { value = it.take(max) },
        modifier.fillMaxWidth(),
        label = { Text(label) },
        minLines = minLines,
        enabled = enabled,
    )
    return value
}

// ---------------------------------------------------------------------------------------- Fit

@Composable
internal fun FitTab(workspace: AiWorkspace) {
    val item = workspace.latest("fit")
    val check = { workspace.run(buildJsonObject { put("task", "fit") }) }
    if (item == null) {
        EmptyNotice(
            stringResource(R.string.ai_fit_empty_title),
            stringResource(R.string.ai_fit_empty_body),
        ) {
            AiNotice(workspace)
            GenerateButton(workspace, "fit", stringResource(R.string.ai_fit_check), onClick = check)
        }
        return
    }
    val data = item.data()
    val evidence = workspace.workspace["evidence"] as? JsonObject ?: JsonObject(emptyMap())
    val factIds = workspace.facts.map { it.text("id") }.toSet()
    val requirements = data.list("requirements")
    fun added(requirement: JsonObject) =
        evidence[requirement.text("text")]
            ?.let { (it as? JsonPrimitive)?.contentOrNull }
            ?.takeIf { it in factIds }
    val statuses = requirements.map { if (added(it) != null) "added" else it.text("status") }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(data.text("headline"), style = MaterialTheme.typography.headlineSmall)
        Muted(data.text("summary"))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(
                    R.string.ai_fit_counts,
                    statuses.count { it == "supported" || it == "added" },
                    statuses.count { it == "partial" },
                    statuses.count { it == "missing" },
                ),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f),
            )
            if (item.bool("outdated") == true)
                TextButton(onClick = check, enabled = workspace.generating == null) {
                    Text(stringResource(R.string.ai_fit_again))
                }
        }
        requirements.forEachIndexed { index, requirement ->
            RequirementCard(workspace, requirement, statuses[index], added(requirement))
        }
        val checks = data.list("checks")
        if (checks.isNotEmpty())
            Section(stringResource(R.string.ai_fit_checks)) {
                checks.forEach { entry ->
                    val met = entry.bool("met")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            painterResource(
                                if (met == true) R.drawable.ic_check_circle
                                else if (met == false) R.drawable.ic_error
                                else R.drawable.ic_warning
                            ),
                            stringResource(
                                if (met == true) R.string.ai_fit_met
                                else if (met == false) R.string.ai_fit_unmet
                                else R.string.ai_fit_confirm
                            ),
                            tint =
                                if (met == true) MaterialTheme.colorScheme.primary
                                else if (met == false) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.tertiary,
                        )
                        Text("${entry.text("label")}. ${entry.text("text")}")
                    }
                }
            }
        (data["ask"] as? JsonObject)?.let { ask ->
            val questions = workspace.workspace.list("questions")
            val already = questions.any { it.text("text") == ask.text("text") }
            val origin = stringResource(R.string.ai_fit_from_fit)
            Section(
                if (ask.text("person").isNotBlank())
                    stringResource(R.string.ai_fit_worth_asking_person, ask.text("person"))
                else stringResource(R.string.ai_fit_worth_asking)
            ) {
                Muted(ask.text("text"))
                FilledTonalButton(
                    onClick = {
                        workspace.save(
                            mapOf(
                                "questions" to
                                    JsonArray(
                                        questions +
                                            buildJsonObject {
                                                put("text", ask.text("text"))
                                                put("origin", origin)
                                            }
                                    )
                            )
                        )
                    },
                    enabled = !already,
                ) {
                    Text(
                        stringResource(
                            if (already) R.string.ai_fit_added_prepare
                            else R.string.ai_fit_add_question
                        )
                    )
                }
            }
        }
        ReportAiButton(ReportSource.Career, fitText(data))
    }
}

private fun fitText(data: JsonObject) =
    (listOf(data.text("headline"), data.text("summary")) +
            data.list("requirements").map { "${it.text("text")}: ${it.text("evidence")}" } +
            data.list("checks").map { "${it.text("label")}: ${it.text("text")}" } +
            listOfNotNull((data["ask"] as? JsonObject)?.text("text")))
        .filter { it.isNotBlank() }
        .joinToString("\n")

@Composable
private fun RequirementCard(
    workspace: AiWorkspace,
    requirement: JsonObject,
    status: String,
    factId: String?,
) {
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    val evidence =
        factId?.let { id -> workspace.facts.firstOrNull { it.text("id") == id }?.text("text") }
            ?: requirement.text("evidence")
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(requirement.text("text"), style = MaterialTheme.typography.titleSmall)
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val (label, color) =
                    when (status) {
                        "supported" ->
                            R.string.ai_fit_supported to MaterialTheme.colorScheme.primaryContainer
                        "added" ->
                            R.string.ai_fit_added to MaterialTheme.colorScheme.primaryContainer
                        "partial" ->
                            R.string.ai_fit_partial to MaterialTheme.colorScheme.tertiaryContainer
                        else ->
                            R.string.ai_fit_missing to
                                MaterialTheme.colorScheme.surfaceContainerHighest
                    }
                Surface(color = color, shape = MaterialTheme.shapes.small) {
                    Text(
                        stringResource(label),
                        Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                Text(
                    stringResource(
                        if (requirement.text("origin") == "posting") R.string.ai_fit_posting
                        else R.string.ai_fit_inferred
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (evidence.isNotBlank()) Text(evidence, style = MaterialTheme.typography.bodyMedium)
            if (status == "missing" || status == "partial") {
                if (!editing)
                    OutlinedButton(onClick = { editing = true }) {
                        Text(
                            stringResource(
                                if (status == "missing") R.string.ai_fit_add_evidence
                                else R.string.ai_fit_clarify
                            )
                        )
                    }
                else {
                    OutlinedTextField(
                        text,
                        { text = it.take(2000) },
                        Modifier.fillMaxWidth(),
                        label = {
                            Text(
                                stringResource(
                                    R.string.ai_fit_what_you_did,
                                    requirement.text("text"),
                                )
                            )
                        },
                        minLines = 2,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            enabled = text.isNotBlank() && !saving,
                            onClick = {
                                saving = true
                                scope.launch {
                                    // About the user, not this job: a shared Experience fact.
                                    val id =
                                        workspace.saveFact(
                                            text.trim(),
                                            "experience",
                                            private = false,
                                            sourceKind = "manual",
                                        )
                                    if (id != null) {
                                        val current =
                                            workspace.workspace["evidence"] as? JsonObject
                                                ?: JsonObject(emptyMap())
                                        workspace.save(
                                            mapOf(
                                                "evidence" to
                                                    JsonObject(
                                                        current +
                                                            (requirement.text("text") to
                                                                JsonPrimitive(id))
                                                    )
                                            )
                                        )
                                        editing = false
                                        text = ""
                                    }
                                    saving = false
                                }
                            },
                        ) {
                            Text(stringResource(R.string.ai_fit_save_knowledge))
                        }
                        TextButton(onClick = { editing = false }) {
                            Text(stringResource(R.string.cancel))
                        }
                    }
                }
            }
            if (status == "added" && factId != null)
                TextButton(
                    onClick = {
                        val current =
                            workspace.workspace["evidence"] as? JsonObject ?: JsonObject(emptyMap())
                        workspace.save(
                            mapOf("evidence" to JsonObject(current - requirement.text("text")))
                        )
                        workspace.forgetFact(factId)
                    }
                ) {
                    Text(stringResource(R.string.ai_fit_remove_evidence))
                }
        }
    }
}

// -------------------------------------------------------------------------------------- Apply

@Composable
internal fun ApplyTab(workspace: AiWorkspace, application: Application) {
    val scope = rememberCoroutineScope()
    val copy = copier()
    val answers = workspace.workspace.list("answers")
    val sent = workspace.latest("answers")?.data()?.list("answers").orEmpty()
    fun put(next: List<JsonObject>) = workspace.save(mapOf("answers" to JsonArray(next)))
    fun update(id: String, key: String, value: String) =
        put(
            workspace.workspace.list("answers").map {
                if (it.text("id") == id) JsonObject(it + (key to JsonPrimitive(value))) else it
            }
        )
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(R.string.ai_apply_title),
            style = MaterialTheme.typography.headlineSmall,
        )
        Muted(stringResource(R.string.ai_apply_body))
        if (answers.isEmpty() && sent.isNotEmpty())
            Section(stringResource(R.string.ai_apply_sent_title)) {
                FilledTonalButton(
                    onClick = {
                        put(
                            sent.map {
                                buildJsonObject {
                                    put("id", UUID.randomUUID().toString())
                                    put("question", it.text("question"))
                                    put("answer", it.text("answer"))
                                    put("factIds", JsonArray(emptyList()))
                                }
                            }
                        )
                    }
                ) {
                    Text(stringResource(R.string.ai_apply_use_sent))
                }
            }
        answers.forEach { answer ->
            AnswerCard(workspace, answer, ::update) {
                put(
                    workspace.workspace.list("answers").filterNot {
                        it.text("id") == answer.text("id")
                    }
                )
            }
        }
        OutlinedButton(
            onClick = {
                put(
                    answers +
                        buildJsonObject {
                            put("id", UUID.randomUUID().toString())
                            put("question", "")
                            put("answer", "")
                            put("factIds", JsonArray(emptyList()))
                        }
                )
            },
            enabled = answers.size < 30,
        ) {
            Icon(painterResource(R.drawable.ic_add), null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.ai_apply_add_question))
        }
        if (answers.size >= 30) Muted(stringResource(R.string.ai_apply_limit))
        val items =
            listOf(
                R.string.ai_apply_check_1,
                R.string.ai_apply_check_2,
                R.string.ai_apply_check_3,
                R.string.ai_apply_check_4,
                R.string.ai_apply_check_5,
            )
        val ticked = workspace.workspace.texts("checklist").mapNotNull { it.toIntOrNull() }
        Section(
            stringResource(R.string.ai_apply_before, ticked.count { it < items.size }, items.size)
        ) {
            items.forEachIndexed { index, label ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = index in ticked,
                        onCheckedChange = { on ->
                            val next = if (on) (ticked + index).distinct() else ticked - index
                            workspace.save(
                                mapOf("checklist" to JsonArray(next.map(::JsonPrimitive)))
                            )
                        },
                    )
                    Text(stringResource(label))
                }
            }
            val written = answers.filter { it.text("answer").isNotBlank() }
            val tooLong = answers.any {
                it.text("question").length > 2000 || it.text("answer").length > 6000
            }
            if (tooLong)
                Text(
                    stringResource(R.string.ai_apply_too_long),
                    color = MaterialTheme.colorScheme.error,
                )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                var submitting by remember { mutableStateOf(false) }
                val alreadyApplied =
                    application.text("appliedAt").isNotBlank() && application.status != "saved"
                Button(
                    onClick = {
                        submitting = true
                        scope.launch {
                            if (workspace.submit(JsonArray(workspace.workspace.list("answers")))) {
                                val current =
                                    workspace.workspace.texts("checklist").mapNotNull {
                                        it.toIntOrNull()
                                    }
                                workspace.save(
                                    mapOf(
                                        "checklist" to
                                            JsonArray(
                                                (current + (items.size - 1))
                                                    .distinct()
                                                    .map(::JsonPrimitive)
                                            )
                                    )
                                )
                            }
                            submitting = false
                        }
                    },
                    enabled = !submitting && !tooLong && !alreadyApplied,
                ) {
                    Text(
                        stringResource(
                            if (alreadyApplied) R.string.ai_apply_applied
                            else R.string.ai_apply_mark
                        )
                    )
                }
                OutlinedButton(
                    onClick = {
                        copy(
                            written.joinToString("\n\n") {
                                "${it.text("question")}\n\n${it.text("answer")}"
                            }
                        )
                    },
                    enabled = written.isNotEmpty(),
                ) {
                    Text(stringResource(R.string.ai_apply_copy))
                }
            }
            Muted(stringResource(R.string.ai_apply_yourself))
        }
    }
}

@Composable
private fun AnswerCard(
    workspace: AiWorkspace,
    answer: JsonObject,
    update: (String, String, String) -> Unit,
    remove: () -> Unit,
) {
    val id = answer.text("id")
    var proposal by remember { mutableStateOf<JsonObject?>(null) }
    var question = answer.text("question")
    var text = answer.text("answer")
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            question =
                DebouncedField(
                    answer.text("question"),
                    stringResource(R.string.ai_apply_question),
                    max = 2000,
                ) {
                    update(id, "question", it)
                }
            text =
                DebouncedField(
                    answer.text("answer"),
                    stringResource(R.string.ai_apply_answer),
                    minLines = 3,
                ) {
                    update(id, "answer", it)
                }
            val words = text.split(Regex("\\s+")).count { it.isNotBlank() }
            Muted(
                stringResource(R.string.ai_apply_count, words, text.codePointCount(0, text.length))
            )
            val backing =
                answer.texts("factIds").mapNotNull { fid ->
                    workspace.facts.firstOrNull { it.text("id") == fid }?.text("text")
                }
            if (backing.isNotEmpty())
                Muted(stringResource(R.string.ai_apply_backed, backing.joinToString(" · ")))
            proposal?.let { draft ->
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            draft.text("text"),
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    val ids = draft.texts("factIds").take(10)
                                    workspace.save(
                                        mapOf(
                                            "answers" to
                                                JsonArray(
                                                    workspace.workspace.list("answers").map {
                                                        if (it.text("id") == id)
                                                            JsonObject(
                                                                it +
                                                                    mapOf(
                                                                        "answer" to
                                                                            JsonPrimitive(
                                                                                draft
                                                                                    .text("text")
                                                                                    .take(6000)
                                                                            ),
                                                                        "factIds" to
                                                                            JsonArray(
                                                                                ids.map(
                                                                                    ::JsonPrimitive
                                                                                )
                                                                            ),
                                                                    )
                                                            )
                                                        else it
                                                    }
                                                )
                                        )
                                    )
                                    proposal = null
                                }
                            ) {
                                Text(stringResource(R.string.assistant_accept))
                            }
                            OutlinedButton(onClick = { proposal = null }) {
                                Text(stringResource(R.string.ai_apply_skip))
                            }
                        }
                        ReportAiButton(ReportSource.Career, draft.text("text"))
                    }
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GenerateButton(
                    workspace,
                    "answer",
                    stringResource(
                        if (text.isBlank()) R.string.ai_apply_draft else R.string.ai_apply_tighten
                    ),
                    enabled = question.isNotBlank(),
                ) {
                    workspace.run(
                        buildJsonObject {
                            put("task", "answer")
                            put("question", question.trim().take(2000))
                            put("answer", text.take(6000))
                        }
                    ) { result ->
                        (result?.get("answer") as? JsonObject)?.let { proposal = it }
                    }
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = remove) { Text(stringResource(R.string.ai_apply_remove)) }
            }
        }
    }
}

// ------------------------------------------------------------------------------------ Prepare

@Composable
internal fun PrepareTab(
    workspace: AiWorkspace,
    application: Application,
    openTab: (String) -> Unit,
    addInterview: () -> Unit,
) {
    val interview = upcoming(application)
    if (interview == null) {
        EmptyNotice(
            stringResource(R.string.ai_prep_no_interview),
            stringResource(R.string.ai_prep_no_interview_body),
        ) {
            FilledTonalButton(onClick = addInterview) {
                Text(stringResource(R.string.ai_prep_add_interview))
            }
        }
        return
    }
    val interviewId = interview.text("id")
    val item = workspace.latest("briefing", interviewId)
    val plan = {
        workspace.run(
            buildJsonObject {
                put("task", "briefing")
                put("interviewId", interviewId)
            }
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Muted(
            stringResource(
                R.string.ai_prep_for,
                interview.text("kind").ifBlank { "" },
                dateLabel(interview.text("at")),
            )
        )
        if (item == null) {
            EmptyNotice(
                stringResource(R.string.ai_prep_title),
                stringResource(R.string.ai_prep_body),
            ) {
                AiNotice(workspace)
                GenerateButton(
                    workspace,
                    "briefing",
                    stringResource(R.string.ai_prep_plan),
                    onClick = plan,
                )
            }
            Fallback()
            QuestionsToAsk(workspace, emptyList())
            return
        }
        val data = item.data()
        Text(data.text("headline"), style = MaterialTheme.typography.headlineSmall)
        Muted(data.text("summary"))
        TextButton(onClick = plan, enabled = workspace.generating == null) {
            Text(stringResource(R.string.ai_prep_again))
        }
        val key = "plan:${item.text("id")}"
        val ticked = workspace.ticks(key)
        Section(stringResource(R.string.ai_prep_plan_title)) {
            data.list("plan").forEachIndexed { index, row ->
                Row(verticalAlignment = Alignment.Top) {
                    Checkbox(
                        index.toString() in ticked,
                        { workspace.tick(key, index.toString(), it) },
                    )
                    Column(Modifier.weight(1f).padding(top = 12.dp)) {
                        Text(
                            "${row.text("title")} · ${stringResource(R.string.ai_minutes, row.text("minutes").toIntOrNull() ?: 0)}",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Muted(row.text("detail"))
                        if (row.text("action") == "practise")
                            TextButton(onClick = { openTab("practise") }) {
                                Text(stringResource(R.string.ai_tab_practise))
                            }
                    }
                }
            }
        }
        Section(stringResource(R.string.ai_prep_briefing)) {
            listOf(
                    R.string.ai_prep_focus to data.text("focus"),
                    R.string.ai_prep_opening to data.text("opening"),
                    R.string.ai_prep_stories to data.texts("stories").joinToString("\n"),
                    R.string.ai_prep_honest to data.text("honesty"),
                )
                .filter { it.second.isNotBlank() }
                .forEach { (label, text) ->
                    Text(stringResource(label), style = MaterialTheme.typography.labelLarge)
                    Text(
                        text,
                        fontStyle =
                            if (label == R.string.ai_prep_opening) FontStyle.Italic
                            else FontStyle.Normal,
                    )
                }
            data
                .text("missingStory")
                .takeIf { it.isNotBlank() && data["missingStory"] !is JsonNull }
                ?.let {
                    Text(
                        stringResource(R.string.ai_prep_missing_story, it),
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
        }
        val storyIds = data.texts("storyIds")
        val stories = workspace.stories.filter { it.text("id") in storyIds }
        if (stories.isNotEmpty())
            Section(stringResource(R.string.ai_prep_bring)) {
                stories.forEach { Text("• " + it.data().text("title")) }
            }
        QuestionsToAsk(workspace, data.list("questions"))
        ReportAiButton(ReportSource.Career, briefingText(data))
    }
}

private fun briefingText(data: JsonObject) =
    (listOf(
            data.text("headline"),
            data.text("summary"),
            data.text("focus"),
            data.text("opening"),
            data.text("honesty"),
        ) +
            data.list("plan").map { "${it.text("title")}: ${it.text("detail")}" } +
            data.list("questions").map { it.text("text") } +
            data.texts("stories"))
        .filter { it.isNotBlank() }
        .joinToString("\n")

/** "Right now": the four steps that work without AI or research. */
@Composable
private fun Fallback() {
    Section(stringResource(R.string.ai_prep_right_now)) {
        listOf(
                R.string.ai_prep_now_1 to R.string.ai_prep_now_1_detail,
                R.string.ai_prep_now_2 to R.string.ai_prep_now_2_detail,
                R.string.ai_prep_now_3 to R.string.ai_prep_now_3_detail,
                R.string.ai_prep_now_4 to R.string.ai_prep_now_4_detail,
            )
            .forEach { (title, detail) ->
                Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
                Muted(stringResource(detail))
            }
    }
}

@Composable
private fun QuestionsToAsk(workspace: AiWorkspace, suggested: List<JsonObject>) {
    val own = workspace.workspace.list("questions")
    val all = (suggested + own).distinctBy { it.text("text") }
    var adding by remember { mutableStateOf("") }
    val manual = stringResource(R.string.ai_prep_yours)
    Section(stringResource(R.string.ai_prep_questions)) {
        all.forEach { question ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(question.text("text"))
                    if (question.text("origin").isNotBlank()) Muted(question.text("origin"))
                }
                if (question in own)
                    IconButton(
                        onClick = {
                            workspace.save(mapOf("questions" to JsonArray(own - question)))
                        }
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_close),
                            stringResource(R.string.ai_apply_remove),
                        )
                    }
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                adding,
                { adding = it.take(400) },
                Modifier.weight(1f),
                placeholder = { Text(stringResource(R.string.ai_prep_add_q)) },
                singleLine = true,
            )
            FilledTonalButton(
                onClick = {
                    workspace.save(
                        mapOf(
                            "questions" to
                                JsonArray(
                                    own +
                                        buildJsonObject {
                                            put("text", adding.trim())
                                            put("origin", manual)
                                        }
                                )
                        )
                    )
                    adding = ""
                },
                enabled = adding.isNotBlank() && own.size < 20,
            ) {
                Text(stringResource(R.string.ai_prep_add))
            }
        }
    }
}

// ----------------------------------------------------------------------------------- Practise

@Composable
internal fun PractiseTab(workspace: AiWorkspace, application: Application) {
    val context = LocalContext.current
    val briefing = workspace.latest("briefing")?.data()
    val recalled =
        workspace.saved
            .filter { it.data().text("kind") == "debrief" }
            .map { it.data().text("question") }
            .filter { it.isNotBlank() }
            .distinct()
    val defaults =
        listOf(
            stringResource(R.string.ai_practise_default_1),
            stringResource(R.string.ai_practise_default_2),
            stringResource(R.string.ai_practise_default_3, application.company),
        )
    val questions =
        (briefing?.texts("practiceQuestions").orEmpty().map { it to "simulated" } +
                recalled.map { it to "recalled" })
            .ifEmpty { defaults.map { it to "simulated" } }
    var index by remember { mutableIntStateOf(0) }
    val (question, origin) = questions[index.coerceIn(0, questions.lastIndex)]
    var answer by remember(question) { mutableStateOf("") }
    var mode by remember(question) { mutableStateOf("typed") }
    var feedback by remember(question) { mutableStateOf<JsonObject?>(null) }
    var dictationError by remember { mutableStateOf(false) }
    val dictation =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result
            ->
            val heard =
                result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!heard.isNullOrBlank()) {
                answer = (answer + " " + heard).trim().take(6000)
                mode = "spoken"
            }
        }
    val tts = remember { mutableStateOf<TextToSpeech?>(null) }
    DisposableEffect(Unit) { onDispose { tts.value?.shutdown() } }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Muted(
                    stringResource(R.string.ai_practise_position, index + 1, questions.size) +
                        " · " +
                        stringResource(
                            if (origin == "recalled") R.string.ai_practise_recalled
                            else R.string.ai_practise_practice
                        )
                )
                Text(question, style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Read aloud on the device; nothing leaves it.
                    TextButton(
                        onClick = {
                            val current = tts.value
                            if (current != null)
                                current.speak(question, TextToSpeech.QUEUE_FLUSH, null, "q")
                            else
                                tts.value =
                                    TextToSpeech(context.applicationContext) { status ->
                                        if (status == TextToSpeech.SUCCESS)
                                            tts.value
                                                ?.apply { language = Locale.getDefault() }
                                                ?.speak(
                                                    question,
                                                    TextToSpeech.QUEUE_FLUSH,
                                                    null,
                                                    "q",
                                                )
                                    }
                        }
                    ) {
                        Text(stringResource(R.string.ai_practise_hear))
                    }
                    if (questions.size > 1)
                        TextButton(onClick = { index = (index + 1) % questions.size }) {
                            Text(stringResource(R.string.ai_practise_next))
                        }
                }
            }
        }
        OutlinedTextField(
            answer,
            { answer = it.take(6000) },
            Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.ai_practise_answer)) },
            placeholder = { Text(stringResource(R.string.ai_practise_hint)) },
            minLines = 5,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = {
                    dictationError = false
                    try {
                        dictation.launch(
                            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                                .putExtra(
                                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                                )
                                .putExtra(
                                    RecognizerIntent.EXTRA_LANGUAGE,
                                    Locale.getDefault().toLanguageTag(),
                                )
                        )
                    } catch (_: android.content.ActivityNotFoundException) {
                        dictationError = true
                    }
                }
            ) {
                Icon(painterResource(R.drawable.ic_mic), null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.ai_practise_speak))
            }
            GenerateButton(
                workspace,
                "practice",
                stringResource(R.string.ai_practise_feedback),
                enabled = answer.trim().length >= 10,
            ) {
                workspace.run(
                    buildJsonObject {
                        put("task", "practice")
                        put(
                            "interviewId",
                            upcoming(application)?.text("id")?.let(::JsonPrimitive) ?: JsonNull,
                        )
                        put("question", question.take(500))
                        put("origin", origin)
                        put("mode", mode)
                        put("answer", answer.trim())
                    }
                ) { result ->
                    (result?.get("item") as? JsonObject)
                        ?.data()
                        ?.takeIf { it.text("kind") == "practice" }
                        ?.let { feedback = it }
                }
            }
        }
        if (dictationError)
            Text(
                stringResource(R.string.ai_practise_no_dictation),
                color = MaterialTheme.colorScheme.error,
            )
        Muted(stringResource(R.string.ai_practise_dictation_note))
        feedback?.let { data ->
            Section(stringResource(R.string.ai_practise_feedback_title)) {
                Text(
                    stringResource(R.string.ai_practise_works),
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(data.text("works"))
                Text(
                    stringResource(R.string.ai_practise_strengthen),
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(data.text("strengthen"))
                Text(
                    stringResource(R.string.ai_practise_opening),
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(data.text("opening"), fontStyle = FontStyle.Italic)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { feedback = null }) {
                        Text(stringResource(R.string.ai_practise_try_again))
                    }
                    if (questions.size > 1)
                        TextButton(onClick = { index = (index + 1) % questions.size }) {
                            Text(stringResource(R.string.ai_practise_next))
                        }
                }
                Muted(stringResource(R.string.ai_practise_saved))
                ReportAiButton(
                    ReportSource.Career,
                    listOf(data.text("works"), data.text("strengthen"), data.text("opening"))
                        .joinToString("\n"),
                )
            }
        }
        val attempts = workspace.saved.filter { it.data().text("kind") == "practice" }
        if (attempts.isNotEmpty())
            Section(stringResource(R.string.ai_practise_attempts)) {
                attempts.forEach { item ->
                    val data = item.data()
                    Text(
                        data.text("title").ifBlank { data.text("question") },
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Muted(
                        "${dateLabel(item.text("createdAt"))} · ${stringResource(if (data.text("mode") == "spoken") R.string.ai_practise_spoken else R.string.ai_practise_typed)} · ${data.text("note")}"
                    )
                }
            }
    }
}

// ------------------------------------------------------------------------------------ Debrief

@Composable
internal fun DebriefTab(workspace: AiWorkspace, application: Application) {
    val scope = rememberCoroutineScope()
    val round = lastPast(application) ?: upcoming(application)
    var question by remember { mutableStateOf("") }
    var answer by remember { mutableStateOf("") }
    var landed by remember { mutableStateOf<String?>(null) }
    val review = workspace.latest("debrief")
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(R.string.ai_debrief_title),
            style = MaterialTheme.typography.headlineSmall,
        )
        round?.let {
            Muted(
                stringResource(R.string.ai_debrief_round, it.text("kind"), dateLabel(it.text("at")))
            )
        }
        OutlinedTextField(
            question,
            { question = it.take(500) },
            Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.ai_debrief_asked)) },
            minLines = 2,
        )
        OutlinedTextField(
            answer,
            { answer = it.take(6000) },
            Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.ai_debrief_said)) },
            minLines = 4,
        )
        Text(
            stringResource(R.string.ai_debrief_landed),
            style = MaterialTheme.typography.labelLarge,
        )
        val options =
            listOf(
                "well" to R.string.ai_debrief_well,
                "mixed" to R.string.ai_debrief_mixed,
                "not" to R.string.ai_debrief_not,
            )
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            options.forEachIndexed { index, (value, label) ->
                SegmentedButton(
                    selected = landed == value,
                    onClick = { landed = value },
                    shape = SegmentedButtonDefaults.itemShape(index, options.size),
                ) {
                    Text(stringResource(label))
                }
            }
        }
        AiNotice(workspace)
        GenerateButton(
            workspace,
            "debrief",
            stringResource(R.string.ai_debrief_review),
            enabled = question.isNotBlank() && answer.isNotBlank() && landed != null,
        ) {
            workspace.run(
                buildJsonObject {
                    put("task", "debrief")
                    put("interviewId", round?.text("id")?.let(::JsonPrimitive) ?: JsonNull)
                    put("question", question.trim())
                    put("answer", answer.trim())
                    put("landed", landed!!)
                }
            ) { result ->
                if (result?.get("item") is JsonObject) {
                    question = ""
                    answer = ""
                    landed = null
                }
            }
        }
        if (review == null) Muted(stringResource(R.string.ai_debrief_plan_later))
        review?.let { item ->
            val data = item.data()
            Section(data.text("title").ifBlank { stringResource(R.string.ai_tab_debrief) }) {
                data.list("verdicts").forEach { verdict ->
                    Text(
                        stringResource(
                            if (verdict.text("tag") == "supported") R.string.ai_debrief_supported
                            else R.string.ai_debrief_observation
                        ),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(verdict.text("text"))
                }
                if (data.text("nextRound").isNotBlank())
                    Text(stringResource(R.string.ai_debrief_next, data.text("nextRound")))
                if (data.text("priority").isNotBlank())
                    Text(stringResource(R.string.ai_debrief_priority, data.text("priority")))
                data
                    .text("remember")
                    .takeIf { it.isNotBlank() && data["remember"] !is JsonNull }
                    ?.let { remember ->
                        var saved by remember(item.text("id")) { mutableStateOf(false) }
                        Text(
                            stringResource(R.string.ai_debrief_remember, application.company),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Muted(remember)
                        if (saved)
                            Text(
                                stringResource(R.string.ai_debrief_remembered),
                                color = MaterialTheme.colorScheme.primary,
                            )
                        else
                            FilledTonalButton(
                                onClick = {
                                    scope.launch {
                                        saved =
                                            workspace.saveFact(
                                                remember,
                                                "preference",
                                                private = true,
                                                sourceKind = "debrief",
                                                sourceId = item.text("id"),
                                            ) != null
                                    }
                                }
                            ) {
                                Text(stringResource(R.string.ai_debrief_remember_action))
                            }
                    }
                ReportAiButton(
                    ReportSource.Career,
                    (data.list("verdicts").map { it.text("text") } +
                            data.text("nextRound") +
                            data.text("priority"))
                        .joinToString("\n"),
                )
            }
            val week = data.list("plan")
            if (week.isNotEmpty()) {
                val key = "week:${item.text("id")}"
                val ticked = workspace.ticks(key)
                Section(stringResource(R.string.ai_debrief_week, ticked.size, week.size)) {
                    week.forEachIndexed { index, row ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                index.toString() in ticked,
                                { workspace.tick(key, index.toString(), it) },
                            )
                            Text(
                                "${row.text("day").replaceFirstChar { it.uppercase() }} · ${stringResource(R.string.ai_minutes, row.text("minutes").toIntOrNull() ?: 0)} · ${row.text("task")}"
                            )
                        }
                    }
                    Muted(stringResource(R.string.ai_debrief_honest))
                }
            }
        }
    }
}

// ----------------------------------------------------------------------------------- Messages

@Composable
internal fun MessagesTab(workspace: AiWorkspace, application: Application) {
    val copy = copier()
    val stored = workspace.workspace.text("message")
    val message =
        DebouncedField(
            stored,
            stringResource(R.string.ai_messages_paste, application.company),
            minLines = 5,
            max = 20_000,
        ) {
            workspace.save(mapOf("message" to JsonPrimitive(it)))
        }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AiNotice(workspace)
        GenerateButton(
            workspace,
            "reply",
            stringResource(R.string.ai_messages_read),
            enabled = message.isNotBlank(),
        ) {
            workspace.run(
                buildJsonObject {
                    put("task", "reply")
                    put("message", message.trim())
                }
            )
        }
        val item = workspace.latest("reply") ?: return@Column
        val data = item.data()
        Text(data.text("title"), style = MaterialTheme.typography.headlineSmall)
        if (data.texts("asks").isNotEmpty())
            Section(stringResource(R.string.ai_messages_asks)) {
                data.texts("asks").forEach { Text("• $it") }
            }
        if (data.texts("unconfirmed").isNotEmpty())
            Section(stringResource(R.string.ai_messages_unconfirmed)) {
                data.texts("unconfirmed").forEach { Text("• $it") }
            }
        Section(stringResource(R.string.ai_messages_reply)) {
            Text(data.text("reply"))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledTonalButton(onClick = { copy(data.text("reply")) }) {
                    Text(stringResource(R.string.ai_messages_copy))
                }
                Muted(stringResource(R.string.ai_messages_own_email))
            }
            ReportAiButton(ReportSource.Career, data.text("reply"))
        }
        ReplyChanges(workspace, application, item)
    }
}

@Composable
private fun ReplyChanges(workspace: AiWorkspace, application: Application, item: JsonObject) {
    val scope = rememberCoroutineScope()
    val data = item.data()
    val changes = data.list("changes")
    if (changes.isEmpty()) return
    val applied = data["applied"] as? JsonObject
    val appliedIndexes = applied?.texts("changes")?.mapNotNull { it.toIntOrNull() }.orEmpty()
    var chosen by remember(item.text("id")) { mutableStateOf(changes.indices.toSet()) }
    var busy by remember { mutableStateOf(false) }
    Section(stringResource(R.string.ai_messages_changes)) {
        changes.forEachIndexed { index, change ->
            val (title, detail) = describe(change, application)
            Row(verticalAlignment = Alignment.Top) {
                Checkbox(
                    checked = if (applied != null) index in appliedIndexes else index in chosen,
                    onCheckedChange = { on -> chosen = if (on) chosen + index else chosen - index },
                    enabled = applied == null,
                )
                Column(Modifier.padding(top = 12.dp)) {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    Muted(detail)
                }
            }
        }
        if (applied != null)
            Text(
                stringResource(R.string.ai_messages_applied),
                color = MaterialTheme.colorScheme.primary,
            )
        else
            Button(
                onClick = {
                    busy = true
                    scope.launch {
                        workspace.applyReply(item.text("id"), chosen.sorted())
                        busy = false
                    }
                },
                enabled = chosen.isNotEmpty() && !busy,
            ) {
                Text(
                    if (chosen.isEmpty()) stringResource(R.string.ai_messages_nothing)
                    else
                        androidx.compose.ui.res.pluralStringResource(
                            R.plurals.ai_messages_apply,
                            chosen.size,
                            chosen.size,
                        )
                )
            }
        Muted(stringResource(R.string.ai_messages_confirm_time))
    }
}

@Composable
private fun describe(change: JsonObject, application: Application): Pair<String, String> =
    when (change.text("type")) {
        "stage" -> {
            val stage = change.text("stage")
            if (stage == application.status)
                stringResource(R.string.ai_messages_stage_stays, stage) to
                    stringResource(R.string.ai_messages_stage_same, stage)
            else if (application.status == "saved")
                stringResource(R.string.ai_messages_move, stage) to
                    stringResource(R.string.ai_messages_apply_first)
            else
                stringResource(R.string.ai_messages_move, stage) to
                    stringResource(R.string.ai_messages_moves_from, application.status)
        }
        "follow-up" ->
            if (change.text("note").isNotBlank() && change.text("at").isBlank())
                stringResource(R.string.ai_messages_next_step, change.text("note")) to
                    stringResource(R.string.ai_messages_replaces)
            else
                stringResource(R.string.ai_messages_follow_up, dateLabel(change.text("at"))) to
                    stringResource(R.string.ai_messages_reminder)
        else ->
            stringResource(R.string.ai_messages_offer) to
                stringResource(R.string.ai_messages_offer_detail)
    }

// -------------------------------------------------------------------------------------- Saved

private val SAVED_KINDS =
    listOf("fit", "briefing", "practice", "debrief", "answers", "reply", "offer")

@Composable
internal fun SavedTab(workspace: AiWorkspace, application: Application, openTab: (String) -> Unit) {
    val items = workspace.saved
    if (items.isEmpty()) {
        EmptyNotice(
            stringResource(R.string.ai_saved_empty),
            stringResource(R.string.ai_saved_empty_body),
        )
        return
    }
    var filter by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<JsonObject?>(null) }
    val present = SAVED_KINDS.filter { kind -> items.any { it.data().text("kind") == kind } }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                filter == null,
                { filter = null },
                label = { Text(stringResource(R.string.ai_saved_all)) },
            )
            present.forEach { kind ->
                FilterChip(filter == kind, { filter = kind }, label = { Text(kindLabel(kind)) })
            }
        }
        Muted(stringResource(R.string.ai_saved_intro, application.company))
        items
            .filter { filter == null || it.data().text("kind") == filter }
            .forEach { item ->
                val data = item.data()
                val kind = data.text("kind")
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            "${kindLabel(kind)} · ${dateLabel(item.text("createdAt"))}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            item.text("title").ifBlank {
                                data.text("title").ifBlank { data.text("headline") }
                            },
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Muted(savedSummary(data))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val tab =
                                when (kind) {
                                    "fit" -> "fit"
                                    "briefing" -> "prepare"
                                    "practice" -> "practise"
                                    "debrief" -> "debrief"
                                    "answers" -> "apply"
                                    "reply" -> "messages"
                                    else -> null
                                }
                            if (tab != null)
                                TextButton(onClick = { openTab(tab) }) {
                                    Text(stringResource(R.string.ai_saved_open, tabLabel(tab)))
                                }
                            Spacer(Modifier.weight(1f))
                            IconButton(onClick = { deleting = item }) {
                                Icon(
                                    painterResource(R.drawable.ic_delete),
                                    stringResource(R.string.ai_saved_delete),
                                )
                            }
                        }
                    }
                }
            }
    }
    deleting?.let { item ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.ai_saved_delete_title)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        workspace.deleteSaved(item.text("id"))
                        deleting = null
                    }
                ) {
                    Text(stringResource(R.string.ai_saved_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun kindLabel(kind: String) =
    stringResource(
        when (kind) {
            "fit" -> R.string.ai_tab_fit
            "briefing" -> R.string.ai_kind_briefing
            "practice" -> R.string.ai_kind_practice
            "debrief" -> R.string.ai_tab_debrief
            "answers" -> R.string.ai_kind_answers
            "reply" -> R.string.ai_kind_reply
            else -> R.string.ai_kind_offer
        }
    )

private fun savedSummary(data: JsonObject): String =
    when (data.text("kind")) {
        "fit" -> data.text("summary")
        "briefing" -> data.text("summary")
        "practice" -> data.text("question")
        "debrief" -> data.text("question")
        "answers" -> data.list("answers").joinToString(" · ") { it.text("question") }
        "reply" -> data.text("reply")
        else ->
            listOf(data.text("currency"), data.text("base"), data.text("period"))
                .filter { it.isNotBlank() }
                .joinToString(" ")
    }.take(300)
