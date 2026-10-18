package me.rxresu.feature.applications

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.time.*
import kotlinx.serialization.json.*
import me.rxresu.R
import me.rxresu.core.applications.*

/** Display label for an option or field key; keys themselves stay unchanged. */
internal fun keyLabelRes(key: String): Int? =
    when (key) {
        "saved" -> R.string.app_key_saved
        "applied" -> R.string.app_key_applied
        "screening" -> R.string.app_key_screening
        "interview" -> R.string.app_key_interview
        "offer" -> R.string.app_key_offer
        "closed" -> R.string.app_key_closed
        "accepted" -> R.string.app_key_accepted
        "not-selected" -> R.string.app_key_not_selected
        "withdrew" -> R.string.app_key_withdrew
        "accepted-other" -> R.string.app_key_accepted_other
        "no-response" -> R.string.app_key_no_response
        "technical" -> R.string.app_key_technical
        "behavioral" -> R.string.app_key_behavioral
        "onsite" -> R.string.app_key_onsite
        "other" -> R.string.app_key_other
        "recruiter" -> R.string.app_key_recruiter
        "hiring-manager" -> R.string.app_key_hiring_manager
        "practitioner" -> R.string.app_key_practitioner
        "panel" -> R.string.app_key_panel
        "Updated" -> R.string.app_key_updated
        "Created" -> R.string.app_key_created
        "Company",
        "company" -> R.string.app_key_company
        "Next step" -> R.string.app_key_next_step
        "List" -> R.string.app_key_list
        "Board" -> R.string.app_key_board
        "Calendar" -> R.string.app_key_calendar
        "Insights" -> R.string.app_key_insights
        "Filtered" -> R.string.app_key_filtered
        "All" -> R.string.app_key_all
        "Skip" -> R.string.app_key_skip
        "role" -> R.string.app_key_role
        "location" -> R.string.app_key_location
        "salary" -> R.string.app_key_salary
        "source" -> R.string.app_key_source
        "name" -> R.string.app_key_name
        "type" -> R.string.app_key_type
        "email" -> R.string.app_key_email
        "phone" -> R.string.app_key_phone
        else -> null
    }

@Composable
internal fun keyLabel(key: String): String =
    keyLabelRes(key)?.let { stringResource(it) } ?: key.replaceFirstChar { it.uppercase() }

@Composable
internal fun Choice(
    label: String,
    value: String,
    choices: List<String>,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }) {
            Text(stringResource(R.string.app_label_value, label, keyLabel(value)))
        }
        DropdownMenu(expanded, { expanded = false }) {
            choices.forEach { option ->
                DropdownMenuItem(
                    text = { Text(keyLabel(option)) },
                    onClick = {
                        expanded = false
                        onSelect(option)
                    },
                )
            }
        }
    }
}

@Composable
internal fun Field(
    label: String,
    value: String,
    change: (String) -> Unit,
    lines: Int = 1,
    enabled: Boolean = true,
) {
    OutlinedTextField(
        value,
        change,
        label = { Text(label) },
        enabled = enabled,
        minLines = lines,
        singleLine = lines == 1,
        modifier = Modifier.fillMaxWidth(),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DateField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    withTime: Boolean = false,
) {
    var picking by remember { mutableStateOf(false) }
    var timePicking by remember { mutableStateOf(false) }
    var day by rememberSaveable {
        mutableStateOf(value.take(10).ifBlank { LocalDate.now().toString() })
    }
    val initial = runCatching {
        LocalDate.parse(value.take(10)).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    }
        .getOrNull()
    val picker = rememberDatePickerState(initialSelectedDateMillis = initial)
    Column {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { picking = true }) {
                val choose = stringResource(R.string.app_choose)
                Text(
                    stringResource(
                        R.string.app_label_value,
                        label,
                        if (withTime) dateLabel(value).ifBlank { choose } else value.ifBlank { choose },
                    )
                )
            }
            if (value.isNotBlank()) TextButton(onClick = { onChange("") }) {
                    Text(stringResource(R.string.app_clear_label, label))
                }
        }
    }
    if (picking)
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        picker.selectedDateMillis?.let {
                            day =
                                Instant.ofEpochMilli(it)
                                    .atZone(ZoneOffset.UTC)
                                    .toLocalDate()
                                    .toString()
                            if (withTime) timePicking = true else onChange(day)
                        }
                        picking = false
                    }
                ) {
                    Text(stringResource(R.string.app_next))
                }
            },
            dismissButton = {
                TextButton(onClick = { picking = false }) { Text(stringResource(R.string.cancel)) }
            },
        ) {
            DatePicker(picker)
        }
    if (timePicking) {
        val local = instant(value)?.atZone(ZoneId.systemDefault()) ?: ZonedDateTime.now()
        val time = rememberTimePickerState(local.hour, local.minute, true)
        BasicAlertDialog(onDismissRequest = { timePicking = false }) {
            Surface(shape = MaterialTheme.shapes.extraLarge) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(
                        "$label · ${ZoneId.systemDefault().id}",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    TimeInput(time)
                    FlowRow {
                        TextButton(onClick = { timePicking = false }) {
                            Text(stringResource(R.string.cancel))
                        }
                        TextButton(
                            onClick = {
                                onChange(
                                    LocalDate.parse(day)
                                        .atTime(time.hour, time.minute)
                                        .atZone(ZoneId.systemDefault())
                                        .toInstant()
                                        .toString()
                                )
                                timePicking = false
                            }
                        ) {
                            Text(stringResource(R.string.app_done))
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditorSheet(
    title: String,
    busy: Boolean,
    message: String?,
    close: () -> Unit,
    save: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = { if (!busy) close() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.fillMaxWidth()
                .fillMaxHeight(.94f)
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown && event.key == Key.Escape && !busy) {
                        close()
                        true
                    } else false
                }
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content,
            )
            message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            FlowRow(
                Modifier.fillMaxWidth().padding(bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(onClick = close, enabled = !busy) { Text(stringResource(R.string.cancel)) }
                Button(onClick = save, enabled = !busy) {
                    Text(stringResource(if (busy) R.string.app_saving else R.string.app_save))
                }
            }
        }
    }
}

@Composable
internal fun ApplicationEditor(
    model: ApplicationsModel,
    initial: Application?,
    close: () -> Unit,
    created: (String) -> Unit,
) {
    val state by model.state.collectAsState()
    val keys =
        listOf(
            "company",
            "role",
            "sourceUrl",
            "location",
            "salary",
            "source",
            "jobDescription",
            "notes",
            "followUpAt",
            "followUpNote",
        )
    var values by
        rememberSaveable(initial?.id) {
            mutableStateOf(keys.associateWith { initial?.text(it).orEmpty() })
        }
    var stage by rememberSaveable(initial?.id) { mutableStateOf(initial?.status ?: "saved") }
    var stageDate by rememberSaveable(initial?.id) { mutableStateOf("") }
    var reason by
        rememberSaveable(initial?.id) {
            mutableStateOf(
                initial?.text("closedReason")?.ifBlank { "no-response" } ?: "no-response"
            )
        }
    var tags by
        rememberSaveable(initial?.id) {
            mutableStateOf(initial?.tags?.joinToString(", ").orEmpty())
        }
    var newId by remember { mutableStateOf<String?>(null) }
    var posting by remember { mutableStateOf<JsonObject?>(null) }
    fun set(key: String, value: String) {
        values = values + (key to value)
    }
    EditorSheet(
        stringResource(if (initial == null) R.string.app_save_job else R.string.app_edit_application),
        state.busy,
        state.message,
        close,
        save = {
            if (values["company"].isNullOrBlank() || values["role"].isNullOrBlank())
                model.message(R.string.app_company_role_required)
            else
                model.run(
                    done = {
                        close()
                        newId?.let(created)
                    }
                ) {
                    val body = buildJsonObject {
                        keys.forEach { key ->
                            val value = values[key].orEmpty().trim()
                            if (initial == null || value != initial.text(key))
                                put(
                                    key,
                                    if (value.isBlank() && key !in listOf("company", "role"))
                                        JsonNull
                                    else JsonPrimitive(value),
                                )
                        }
                        if (initial == null || initial.status != stage) put("status", stage)
                        if (stage == "closed") put("closedReason", reason)
                        if (stageDate.isNotBlank()) put("stageEnteredAt", stageDate)
                        put(
                            "tags",
                            JsonArray(
                                tags
                                    .split(",")
                                    .map(String::trim)
                                    .filter(String::isNotEmpty)
                                    .distinct()
                                    .map(::JsonPrimitive)
                            ),
                        )
                        posting?.get("postingSource")?.let { put("postingSource", it) }
                        posting?.get("requirements")?.let { put("requirements", it) }
                    }
                    if (initial == null) newId = model.repository.create(body)
                    else model.repository.update(initial.id, body)
                }
        },
    ) {
        Field(stringResource(R.string.app_posting_field), values["sourceUrl"].orEmpty(), { set("sourceUrl", it) })
        Text(
            stringResource(R.string.app_posting_notice),
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedButton(
            enabled = !state.busy && values["sourceUrl"].orEmpty().isNotBlank(),
            onClick = {
                model.run(R.string.app_posting_read) {
                    val result = model.repository.posting(values["sourceUrl"].orEmpty())
                    posting = result
                    set("sourceUrl", result.text("sourceUrl"))
                    listOf("company", "role", "location", "salary", "jobDescription", "sourceUrl")
                        .forEach { key ->
                            if (result.text(key).isNotBlank()) set(key, result.text(key))
                        }
                }
            },
        ) {
            Text(stringResource(R.string.app_read_posting))
        }
        keys.take(2).forEach { key ->
            Field(
                keyLabel(key) + " *",
                values[key].orEmpty(),
                { set(key, it) },
            )
        }
        Choice(stringResource(R.string.app_stage), stage, Stages.all) { stage = it }
        if (stage == "closed")
            Choice(stringResource(R.string.app_reason), reason, Stages.reasons) { reason = it }
        DateField(stringResource(R.string.app_stage_date), stageDate, { stageDate = it })
        listOf("location", "salary", "source").forEach { key ->
            Field(keyLabel(key), values[key].orEmpty(), { set(key, it) })
        }
        Field(stringResource(R.string.app_tags), tags, { tags = it })
        DateField(
            stringResource(R.string.app_follow_up_deadline),
            values["followUpAt"].orEmpty(),
            { set("followUpAt", it) },
            withTime = true,
        )
        Field(stringResource(R.string.app_follow_up_note), values["followUpNote"].orEmpty(), { set("followUpNote", it) })
        Field(
            stringResource(R.string.app_job_description),
            values["jobDescription"].orEmpty(),
            { set("jobDescription", it.take(20_000)) },
            5,
        )
        Field(stringResource(R.string.app_notes), values["notes"].orEmpty(), { set("notes", it) }, 4)
    }
}

@Composable
internal fun TimelineEditor(
    model: ApplicationsModel,
    application: Application,
    entry: JsonObject?,
    interview: Boolean,
    close: () -> Unit,
) {
    val state by model.state.collectAsState()
    var text by
        rememberSaveable(entry?.text("id")) {
            mutableStateOf(entry?.text(if (interview) "notes" else "text").orEmpty())
        }
    var date by
        rememberSaveable(entry?.text("id")) {
            mutableStateOf(
                entry?.text("at")?.let { if (interview) it else it.take(10) }
                    ?: if (interview) Instant.now().plusSeconds(86400).toString()
                    else LocalDate.now().toString()
            )
        }
    var kind by
        rememberSaveable(entry?.text("id")) { mutableStateOf(entry?.text("kind") ?: "screening") }
    var duration by
        rememberSaveable(entry?.text("id")) {
            mutableStateOf(entry?.text("durationMinutes") ?: "60")
        }
    var location by
        rememberSaveable(entry?.text("id")) { mutableStateOf(entry?.text("location").orEmpty()) }
    var timezone by
        rememberSaveable(entry?.text("id")) {
            mutableStateOf(entry?.text("timezone") ?: ZoneId.systemDefault().id)
        }
    var audience by
        rememberSaveable(entry?.text("id")) { mutableStateOf(entry?.text("audience") ?: "other") }
    var participants by remember { mutableStateOf(entry?.objects("participants").orEmpty()) }
    EditorSheet(
        stringResource(
            if (interview) R.string.app_schedule_interview else R.string.app_timeline_entry
        ),
        state.busy,
        state.message,
        close,
        save = {
            model.run(done = close) {
                require(date.isNotBlank()) { model.string(R.string.app_choose_date) }
                if (interview) {
                    val minutes = duration.toIntOrNull()
                    require(minutes != null && minutes in 5..1440) {
                        model.string(R.string.app_duration_range)
                    }
                    require(!timezone.startsWith("+") && !timezone.startsWith("-"))
                    ZoneId.of(timezone)
                    model.repository.interview(
                        application.id,
                        entry?.text("id"),
                        buildJsonObject {
                            put("at", date)
                            put("kind", kind)
                            put("durationMinutes", minutes)
                            put("location", location)
                            put("notes", text)
                            put("timezone", timezone)
                            put("audience", audience)
                            put(
                                "participants",
                                JsonArray(
                                    participants.map { person ->
                                        JsonObject(
                                            person.filter { (key, value) ->
                                                key != "profileUrl" ||
                                                    (value as? JsonPrimitive)
                                                        ?.contentOrNull
                                                        ?.isNotBlank() == true
                                            }
                                        )
                                    }
                                ),
                            )
                        },
                    )
                } else {
                    val body = buildJsonObject {
                        put("date", date)
                        if (entry?.text("type") != "stage") {
                            require(text.isNotBlank()) { model.string(R.string.app_enter_note) }
                            put("text", text)
                        }
                    }
                    if (entry == null) model.repository.note(application.id, body)
                    else model.repository.timeline(application.id, entry.text("id"), body)
                }
            }
        },
    ) {
        DateField(stringResource(if (interview) R.string.app_start else R.string.app_date), date, { date = it }, interview)
        if (interview) {
            Choice(
                stringResource(R.string.app_kind),
                kind,
                listOf("screening", "technical", "behavioral", "onsite", "other"),
            ) {
                kind = it
            }
            Field(stringResource(R.string.app_duration), duration, { duration = it })
            Field(stringResource(R.string.app_location_link), location, { location = it })
            Field(stringResource(R.string.app_timezone), timezone, { timezone = it })
            Text(
                stringResource(R.string.app_timezone_notice, ZoneId.systemDefault().id),
                style = MaterialTheme.typography.bodySmall,
            )
            Choice(
                stringResource(R.string.app_audience),
                audience,
                listOf("recruiter", "hiring-manager", "practitioner", "panel", "other"),
            ) {
                audience = it
            }
            Text(stringResource(R.string.app_participants), style = MaterialTheme.typography.titleMedium)
            participants.forEachIndexed { index, participant ->
                OutlinedCard {
                    Column(
                        Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(
                                "name" to stringResource(R.string.app_key_name),
                                "role" to stringResource(R.string.app_key_role),
                                "profileUrl" to stringResource(R.string.app_profile_url),
                            )
                            .forEach { (key, label) ->
                                Field(
                                    label,
                                    participant.text(key),
                                    { value ->
                                        participants = participants.mapIndexed { i, row ->
                                            if (i == index)
                                                JsonObject(row + (key to JsonPrimitive(value)))
                                            else row
                                        }
                                    },
                                )
                            }
                        TextButton(
                            onClick = {
                                participants = participants.filterIndexed { i, _ -> i != index }
                            }
                        ) {
                            Text(stringResource(R.string.app_remove_participant))
                        }
                    }
                }
            }
            OutlinedButton(
                onClick = {
                    participants =
                        participants +
                            buildJsonObject {
                                put("name", "")
                                put("role", "")
                            }
                },
                enabled = participants.size < 20,
            ) {
                Text(stringResource(R.string.app_add_participant))
            }
        }
        if (entry?.text("type") != "stage")
            Field(
                stringResource(if (interview) R.string.app_interview_notes else R.string.app_note),
                text,
                { text = it },
                4,
            )
        else Text(stringResource(R.string.app_stage_entry, entry.text("stage")))
    }
}
