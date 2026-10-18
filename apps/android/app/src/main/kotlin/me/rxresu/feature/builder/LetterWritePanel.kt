package me.rxresu.feature.builder

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import me.rxresu.R
import me.rxresu.core.*

/** Structured framing and freeform HTML both edit the existing letter draft. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LetterWritePanel(model: BuilderModel, document: JsonObject, locked: Boolean) {
    var resumes by remember { mutableStateOf<List<JsonObject>>(emptyList()) }
    var applications by remember { mutableStateOf<List<JsonObject>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    val disabled = locked || busy
    val structured = document["layout"].string == "structured"
    LaunchedEffect(model, retry) {
        loading = true
        failed = false
        try {
            resumes = model.api { request("GET", "/resumes") }!!.jsonArray.map { it.jsonObject }
            applications =
                model.api { request("GET", "/applications") }!!.jsonArray.map { it.jsonObject }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            failed = true
        } finally {
            loading = false
        }
    }
    fun change(fields: JsonObject) {
        busy = true
        failed = false
        model.launchWriteTask {
            try {
                model.updateLetterDesign(fields)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                failed = true
            } finally {
                busy = false
            }
        }
    }
    fun edit(field: String, value: JsonElement) {
        model.store.update(field) { it.with(listOf(field), value) }
    }
    var framing by remember { mutableStateOf<JsonObject?>(null) }
    LaunchedEffect(document.at("style"), document["recipientName"], document["letterDate"]) {
        try {
            framing = model.letterFraming(document)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            failed = true
        }
    }
    Column(
        Modifier.fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
            .padding(bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PanelTitle(stringResource(R.string.letter_write))
        if (loading || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (failed) {
            Text(
                stringResource(R.string.letter_change_failed),
                color = MaterialTheme.colorScheme.error,
            )
            TextButton(onClick = { retry++ }) { Text(stringResource(R.string.letter_retry)) }
        }
        LetterChoice(
            stringResource(R.string.letter_application),
            document["sourceApplicationId"].string,
            applications.filter {
                it["status"].string != "closed" || it["id"] == document["sourceApplicationId"]
            },
            stringResource(R.string.letter_no_application),
            !disabled && !loading,
            title = { listOfNotNull(it["role"].string, it["company"].string).joinToString(" · ") },
        ) { chosen ->
            change(
                buildJsonObject {
                    put("applicationId", chosen?.get("id") ?: JsonNull)
                    if (chosen != null && structured) {
                        put("recipientCompany", chosen["company"] ?: JsonPrimitive(""))
                        put(
                            "recipientName",
                            chosen.at("contacts", "0", "name") ?: JsonPrimitive(""),
                        )
                    }
                }
            )
        }
        if (structured) {
            LetterText(
                stringResource(R.string.letter_recipient_name),
                document["recipientName"].string.orEmpty(),
                disabled,
                200,
            ) {
                edit("recipientName", JsonPrimitive(it))
            }
            LetterText(
                stringResource(R.string.letter_company),
                document["recipientCompany"].string.orEmpty(),
                disabled,
                200,
            ) {
                edit("recipientCompany", JsonPrimitive(it))
            }
            var dateOpen by remember { mutableStateOf(false) }
            OutlinedButton(enabled = !disabled, onClick = { dateOpen = true }) {
                Text(
                    stringResource(R.string.letter_date) +
                        ": " +
                        document["letterDate"].string.orEmpty().let { iso ->
                            // The device locale's date style; anything unparsable shows as stored.
                            runCatching {
                                    LocalDate.parse(iso)
                                        .format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
                                }
                                .getOrDefault(iso)
                        }
                )
            }
            if (dateOpen) {
                val date =
                    rememberDatePickerState(
                        initialSelectedDateMillis =
                            document["letterDate"].string?.let {
                                runCatching {
                                    LocalDate.parse(it)
                                        .atStartOfDay(ZoneOffset.UTC)
                                        .toInstant()
                                        .toEpochMilli()
                                }
                                    .getOrNull()
                            }
                    )
                DatePickerDialog(
                    onDismissRequest = { dateOpen = false },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                edit(
                                    "letterDate",
                                    date.selectedDateMillis?.let {
                                        JsonPrimitive(
                                            Instant.ofEpochMilli(it)
                                                .atZone(ZoneOffset.UTC)
                                                .toLocalDate()
                                                .toString()
                                        )
                                    } ?: JsonNull,
                                )
                                dateOpen = false
                            }
                        ) {
                            Text(stringResource(R.string.letter_done))
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = {
                                edit("letterDate", JsonNull)
                                dateOpen = false
                            }
                        ) {
                            Text(stringResource(R.string.letter_clear_date))
                        }
                    },
                ) {
                    DatePicker(date)
                }
            }
        } else {
            WriteRichText(
                model,
                listOf("recipient"),
                document["recipient"].string.orEmpty(),
                disabled,
                stringResource(R.string.letter_recipient),
            )
        }
        LetterChoice(
            stringResource(R.string.letter_resume),
            document["sourceResumeId"].string,
            resumes,
            stringResource(R.string.letter_no_resume),
            !disabled && !loading,
        ) { chosen ->
            change(
                buildJsonObject {
                    put("resumeId", chosen?.get("id") ?: JsonNull)
                    if (chosen != null && document["sourceResumeId"].string == null) {
                        put("senderLinked", true)
                        put("designLinked", true)
                    }
                }
            )
        }
        if (document["sourceResumeId"].string != null) {
            SwitchRow(
                stringResource(R.string.letter_sender_linked),
                document["senderLinked"].bool == true,
                { change(buildJsonObject { put("senderLinked", it) }) },
                description = stringResource(R.string.letter_sender_hint),
                enabled = !disabled,
            )
        } else Hint(stringResource(R.string.letter_sender_no_resume))
        document.at("style", "basics")?.let { sender ->
            Text(
                listOf("name", "email", "phone", "location")
                    .mapNotNull { sender.at(it).string?.takeIf(String::isNotBlank) }
                    .joinToString("\n")
            )
        }
        if (structured)
            LetterFraming(
                model,
                document,
                "greeting",
                framing?.get("greeting").string.orEmpty(),
                disabled,
            )
        WriteRichText(
            model,
            listOf("content"),
            document["content"].string.orEmpty(),
            disabled,
            stringResource(R.string.builder_letter_body),
        )
        if (structured) {
            LetterFraming(
                model,
                document,
                "signOff",
                framing?.get("signOff").string.orEmpty(),
                disabled,
            )
            Hint(stringResource(R.string.letter_framing_hint))
        }
        val words = LetterLength.count(document["content"].string.orEmpty())
        Text(
            pluralStringResource(R.plurals.letter_word_count, words, words),
            style = MaterialTheme.typography.titleMedium,
        )
        LinearProgressIndicator(
            progress = { (words.toFloat() / LetterLength.SCALE).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
        )
        Hint(
            stringResource(
                when (LetterLength.range(words)) {
                    LetterLength.Range.Empty -> R.string.letter_length_empty
                    LetterLength.Range.Short -> R.string.letter_length_short
                    LetterLength.Range.Comfortable -> R.string.letter_length_comfortable
                    LetterLength.Range.Long -> R.string.letter_length_long
                }
            )
        )
        Hint(
            stringResource(
                if (document["designLinked"].bool == true) R.string.letter_design_linked
                else R.string.letter_design_own
            )
        )
    }
}

@Composable
private fun LetterFraming(
    model: BuilderModel,
    document: JsonObject,
    field: String,
    fallback: String,
    disabled: Boolean,
) {
    val label =
        stringResource(
            if (field == "greeting") R.string.letter_greeting_label
            else R.string.letter_sign_off_label
        )
    LetterText(label, document[field].string ?: fallback, disabled, 2000) { value ->
        model.store.update(field) { it.with(listOf(field), JsonPrimitive(value)) }
    }
    if (document[field].string != null)
        TextButton(
            enabled = !disabled,
            onClick = {
                model.store.update(field, newStep = true) { it.with(listOf(field), JsonNull) }
            },
        ) {
            Text(stringResource(R.string.letter_use_default))
        }
}

@Composable
private fun LetterText(
    label: String,
    value: String,
    disabled: Boolean,
    max: Int,
    change: (String) -> Unit,
) {
    OutlinedTextField(
        value,
        { if (it.length <= max) change(it) },
        label = { Text(label) },
        readOnly = disabled,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun LetterChoice(
    label: String,
    selected: String?,
    choices: List<JsonObject>,
    none: String,
    enabled: Boolean,
    title: (JsonObject) -> String = { it["name"].string.orEmpty() },
    choose: (JsonObject?) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val current = choices.find { it["id"].string == selected }
    Box {
        OutlinedButton(
            onClick = { open = true },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("$label: " + (current?.let(title) ?: selected ?: none))
        }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem(
                text = { Text(none) },
                onClick = {
                    open = false
                    choose(null)
                },
            )
            choices.forEach { item ->
                DropdownMenuItem(
                    text = { Text(title(item)) },
                    onClick = {
                        open = false
                        choose(item)
                    },
                )
            }
        }
    }
}
