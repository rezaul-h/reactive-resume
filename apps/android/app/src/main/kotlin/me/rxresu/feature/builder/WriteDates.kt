package me.rxresu.feature.builder

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import me.rxresu.R
import me.rxresu.core.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WriteDates(
    model: BuilderModel,
    data: JsonElement,
    path: List<String>,
    item: JsonObject,
    locked: Boolean,
    single: Boolean,
) {
    val dates = item["dates"] as? JsonObject ?: WriteData.dates()
    val page =
        WriteData.get(data, listOf("metadata", "page")) as? JsonObject ?: JsonObject(emptyMap())
    val options = buildJsonObject {
        put("locale", page.writeText("locale").ifBlank { "en-US" })
        put("format", page.writeText("dateFormat").ifBlank { "short" })
    }
    val presentFallback = stringResource(R.string.bw_present)
    val presentLabel by
        produceState(presentFallback, options) {
            value =
                try {
                    model.writeServices
                        .call(
                            "dates.presentLabel",
                            buildJsonObject { put("locale", options.getValue("locale")) },
                        )
                        .jsonPrimitive
                        .content
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    presentFallback
                }
        }
    var error by remember { mutableStateOf<String?>(null) }
    var raw by
        remember(dates["raw"]) {
            mutableStateOf(dates.writeText("raw"))
        }
    var calendar by remember { mutableStateOf<String?>(null) }
    fun commit(
        part: String,
        value: JsonElement,
        failed: () -> Unit = {},
        saved: (JsonObject) -> Unit = {},
    ) {
        model.saveDate(path, part, value, options, single) { result ->
            error = result.exceptionOrNull()?.message
            result.onSuccess(saved).onFailure { failed() }
        }
    }
    Text(stringResource(if (single) R.string.bw_date else R.string.bw_dates), style = MaterialTheme.typography.titleMedium)
    listOf("start", "end")
        .filter { !single || it == "start" }
        .forEach { part ->
            key(path, part) {
                val value = dates[part]
                var typed by remember {
                    mutableStateOf(value?.jsonPrimitive?.contentOrNull.orEmpty())
                }
                var produced by remember { mutableStateOf(value) }
                var invalid by remember { mutableStateOf(false) }
                var formatted by remember { mutableStateOf("") }
                LaunchedEffect(value, options) {
                    if (value != produced) {
                        typed = value?.jsonPrimitive?.contentOrNull.orEmpty()
                        produced = value
                    }
                    formatted =
                        if (value == null || value == JsonNull) ""
                        else
                            runCatching {
                                    model.writeServices
                                        .call(
                                            "dates.formatYearMonth",
                                            buildJsonObject {
                                                put("value", value)
                                                put("options", options)
                                            },
                                        )
                                        .jsonPrimitive
                                        .content
                                }
                                .getOrDefault(typed)
                }
                val ongoing = part == "end" && dates.flag("present")
                var focused by remember { mutableStateOf(false) }
                OutlinedTextField(
                    if (ongoing) presentLabel
                    else if (focused || invalid) typed else formatted.ifBlank { typed },
                    {
                        typed = it
                        commit(part, JsonPrimitive(it), failed = { invalid = true }) { updated ->
                            produced = updated[part]
                            invalid = false
                        }
                    },
                    label = { Text(if (single) stringResource(R.string.bw_date) else writeLabel(part)) },
                    supportingText = { Text(stringResource(R.string.write_2211f8f0e6)) },
                    readOnly = locked || ongoing,
                    isError = invalid,
                    modifier =
                        Modifier.writeFieldFocus(
                                model,
                                path + listOf("dates", part),
                                if (part == "start")
                                    listOf(
                                        path + (if (single) "date" else "period"),
                                        path + "dates",
                                    )
                                else emptyList(),
                            )
                            .fillMaxWidth()
                            .onFocusChanged { focused = it.isFocused },
                    trailingIcon = {
                        TextButton(enabled = !locked && !ongoing, onClick = { calendar = part }) {
                            Text(stringResource(R.string.write_04d2414cdd))
                        }
                    },
                )
            }
        }
    if (!single)
        WriteSwitch(presentLabel, dates.flag("present"), !locked) {
            commit("present", JsonPrimitive(it))
        }
    dates["raw"]?.let {
        Text(
            stringResource(R.string.bw_original_date, dates.writeText("raw")),
            color = MaterialTheme.colorScheme.tertiary,
        )
    }
    var freeText by remember { mutableStateOf(false) }
    TextButton(
        enabled = !locked,
        onClick = {
            if (freeText) commit("structured", JsonNull)
            freeText = !freeText
        },
    ) {
        Text(
            stringResource(
                if (freeText) R.string.bw_use_structured_dates else R.string.bw_use_free_text
            )
        )
    }
    if (freeText)
        WriteText(
            stringResource(R.string.bw_date_as_printed),
            raw,
            locked,
            {
                raw = it
                commit("raw", JsonPrimitive(it))
            },
        )
    val start = dates.writeText("start")
    val end = dates.writeText("end")
    if (
        !single &&
            !dates.flag("present") &&
            start.isNotBlank() &&
            end.isNotBlank() &&
            end < start &&
            !start.startsWith(end)
    )
        Text(stringResource(R.string.bw_end_before_start), color = MaterialTheme.colorScheme.tertiary)
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    calendar?.let { part ->
        val picker = rememberDatePickerState()
        DatePickerDialog(
            onDismissRequest = { calendar = null },
            confirmButton = {
                TextButton(
                    enabled = picker.selectedDateMillis != null,
                    onClick = {
                        picker.selectedDateMillis?.let { millis ->
                            val month =
                                Instant.ofEpochMilli(millis)
                                    .atZone(ZoneOffset.UTC)
                                    .toLocalDate()
                                    .toString()
                                    .take(7)
                            commit(part, JsonPrimitive(month))
                        }
                        calendar = null
                    },
                ) {
                    Text(stringResource(R.string.write_d0a00499af))
                }
            },
            dismissButton = {
                TextButton(onClick = { calendar = null }) {
                    Text(stringResource(R.string.write_77dfd2135f))
                }
            },
        ) {
            DatePicker(picker)
        }
    }
}
