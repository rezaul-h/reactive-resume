@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package me.rxresu.feature.builder

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import me.rxresu.R
import me.rxresu.core.*

private class Version(
    val id: String,
    val kind: String,
    val name: String?,
    val createdAt: OffsetDateTime,
)

/**
 * History: name the current state, or pick a version to see it on the page, read-only, then restore
 * it or go back to now. Restoring saves the current state as "Before restore" first.
 */
@Composable
fun HistoryPanel(model: BuilderModel, locked: Boolean, openPage: (() -> Unit)?) {
    val scope = rememberCoroutineScope()
    val snackbar = LocalBuilderSnackbar.current
    var versions by remember { mutableStateOf<List<Version>?>(null) }
    var loadFailed by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<Version?>(null) }
    var busy by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    val failed = stringResource(R.string.history_failed)
    val unsaved = stringResource(R.string.history_unsaved)
    val viewing by model.versionPreview.collectAsStateValue()
    if (viewing == null && selected != null) selected = null
    LaunchedEffect(refresh) {
        try {
            versions =
                (model.api { request("GET", model.versionsPath) } as? JsonArray).orEmpty().map {
                    Version(
                        it.at("id").string.orEmpty(),
                        it.at("kind").string.orEmpty(),
                        it.at("name").string,
                        OffsetDateTime.parse(it.at("createdAt").string),
                    )
                }
            loadFailed = false
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            loadFailed = true
        }
    }
    fun act(done: String?, action: suspend () -> Unit) {
        busy = true
        scope.launch {
            try {
                action()
                done?.let { snackbar.showSnackbar(it) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                snackbar.showSnackbar(
                    when (error) {
                        is BuilderModel.UnsavedChanges -> unsaved
                        is ApiError.Server -> error.message
                        else -> failed
                    }
                )
            } finally {
                busy = false
            }
        }
    }
    val savedText = stringResource(R.string.history_saved)
    val restoredText = stringResource(R.string.history_restored)
    PanelColumn {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(80) },
                label = { Text(stringResource(R.string.history_name)) },
                placeholder = { Text(stringResource(R.string.history_name_hint)) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            FilledTonalButton(
                onClick = {
                    val trimmed = name.trim()
                    act(savedText.format(trimmed)) {
                        if (!model.savePending()) throw BuilderModel.UnsavedChanges()
                        model.api {
                            send(
                                "POST",
                                model.versionsPath,
                                buildJsonObject { put("name", trimmed) }.toString(),
                            )
                        }
                        name = ""
                        refresh++
                    }
                },
                enabled = name.isNotBlank() && !busy,
            ) {
                Text(stringResource(R.string.history_save))
            }
        }
        selected?.let { version ->
            Surface(
                color = MaterialTheme.colorScheme.inverseSurface,
                shape = MaterialTheme.shapes.medium,
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(
                            R.string.history_viewing,
                            versionTime(version.createdAt),
                            versionTitle(version),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    @OptIn(ExperimentalLayoutApi::class)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                act(restoredText.format(versionMoment(version.createdAt))) {
                                    model.restoreVersion(version.id)
                                    refresh++
                                }
                            },
                            enabled = !locked && !busy,
                        ) {
                            Text(stringResource(R.string.history_restore))
                        }
                        if (openPage != null)
                            TextButton(
                                onClick = openPage,
                                colors =
                                    ButtonDefaults.textButtonColors(
                                        contentColor = MaterialTheme.colorScheme.inversePrimary
                                    ),
                            ) {
                                Text(stringResource(R.string.history_see_page))
                            }
                        TextButton(
                            onClick = { model.versionPreview.value = null },
                            colors =
                                ButtonDefaults.textButtonColors(
                                    contentColor = MaterialTheme.colorScheme.inversePrimary
                                ),
                        ) {
                            Text(stringResource(R.string.history_back_to_now))
                        }
                    }
                }
            }
        }
        if (loadFailed) {
            Notice(stringResource(R.string.history_load_failed), icon = R.drawable.ic_cloud_off)
            TextButton(onClick = { refresh++ }, enabled = !busy) {
                Text(stringResource(R.string.retry))
            }
        }
        Column {
            TimelineItem(
                stringResource(R.string.history_now),
                stringResource(
                    if (model.kind == "resume") R.string.history_now_resume
                    else R.string.history_now_letter
                ),
                selected = selected == null,
                current = true,
                onSelect = { model.versionPreview.value = null },
            )
            versions?.forEach { version ->
                TimelineItem(
                    versionTitle(version),
                    stringResource(
                        R.string.bw_history_time_detail,
                        versionTime(version.createdAt),
                        versionDetail(version.kind),
                    ),
                    selected = selected?.id == version.id,
                    named = version.kind == "named",
                    onSelect = {
                        act(null) {
                            model.versionPreview.value = model.loadVersion(version.id)
                            selected = version
                        }
                    },
                    menu =
                        if (version.kind == "named")
                            ({ NamedVersionMenu(model, version, ::act) { refresh++ } })
                        else null,
                )
            }
        }
        if (versions == null && !loadFailed)
            Box(Modifier.fillMaxWidth(), Alignment.Center) { LoadingIndicator() }
        if (versions != null && versions!!.size <= 1) Hint(stringResource(R.string.history_one))
        Hint(stringResource(R.string.history_hint))
    }
}

@Composable
private fun kotlinx.coroutines.flow.StateFlow<JsonObject?>.collectAsStateValue() =
    this.collectAsStateWithLifecycle()

@Composable
private fun TimelineItem(
    title: String,
    detail: String,
    selected: Boolean,
    onSelect: () -> Unit,
    current: Boolean = false,
    named: Boolean = false,
    menu: (@Composable () -> Unit)? = null,
) {
    ListItem(
        leadingContent = {
            RadioButton(selected = selected, onClick = null)
        },
        headlineContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (named)
                    Icon(
                        painterResource(R.drawable.ic_bookmark),
                        null,
                        Modifier.padding(start = 6.dp).size(16.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
            }
        },
        supportingContent = { Text(detail) },
        trailingContent = menu,
        colors =
            ListItemDefaults.colors(
                containerColor =
                    if (selected && !current) MaterialTheme.colorScheme.secondaryContainer
                    else androidx.compose.ui.graphics.Color.Transparent
            ),
        modifier =
            Modifier.clip(MaterialTheme.shapes.medium)
                .selectable(selected, role = Role.RadioButton, onClick = onSelect),
    )
}

/** Named versions are the user's own: they can be renamed or deleted. The rest expire. */
@Composable
private fun NamedVersionMenu(
    model: BuilderModel,
    version: Version,
    act: (String?, suspend () -> Unit) -> Unit,
    refresh: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val title = versionTitle(version)
    val deletedText = stringResource(R.string.history_deleted, title)
    Box {
        IconButton(onClick = { menu = true }) {
            Icon(
                painterResource(R.drawable.ic_more),
                stringResource(R.string.history_options, title),
            )
        }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.history_rename)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_edit), null) },
                onClick = {
                    menu = false
                    renaming = true
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.history_delete)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_delete), null) },
                onClick = {
                    menu = false
                    deleting = true
                },
            )
        }
    }
    if (renaming) {
        var name by remember { mutableStateOf(version.name.orEmpty()) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text(stringResource(R.string.history_rename_title)) },
            text = { OutlinedTextField(name, { name = it.take(80) }, singleLine = true) },
            confirmButton = {
                TextButton(
                    onClick = {
                        renaming = false
                        val trimmed = name.trim()
                        if (trimmed.isNotEmpty() && trimmed != version.name)
                            act(null) {
                                model.api {
                                    send(
                                        "PATCH",
                                        "${model.versionsPath}/${version.id}",
                                        buildJsonObject { put("name", trimmed) }.toString(),
                                    )
                                }
                                refresh()
                            }
                    },
                    enabled = name.isNotBlank(),
                ) {
                    Text(stringResource(R.string.history_rename_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { renaming = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    if (deleting)
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(R.string.history_delete_title, title)) },
            text = { Text(stringResource(R.string.history_delete_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleting = false
                        act(deletedText) {
                            model.api { request("DELETE", "${model.versionsPath}/${version.id}") }
                            if (model.versionPreview.value != null)
                                model.versionPreview.value = null
                            refresh()
                        }
                    }
                ) {
                    Text(
                        stringResource(R.string.history_delete),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
}

@Composable
private fun versionTitle(version: Version): String =
    when (version.kind) {
        "named" ->
            version.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.history_kind_named)
        "created" -> stringResource(R.string.history_kind_created)
        "import" -> stringResource(R.string.history_kind_import)
        "auto" -> stringResource(R.string.history_kind_auto)
        "before-restore" -> stringResource(R.string.history_kind_before_restore)
        "restored" -> stringResource(R.string.history_kind_restored)
        "ai" -> stringResource(R.string.history_kind_ai)
        "sent" ->
            version.name?.let { stringResource(R.string.history_kind_sent_to, it) }
                ?: stringResource(R.string.history_kind_sent)
        else -> version.kind
    }

@Composable
private fun versionDetail(kind: String) =
    stringResource(
        when (kind) {
            "named" -> R.string.history_detail_named
            "auto",
            "before-restore" -> R.string.history_detail_auto
            "ai" -> R.string.history_detail_ai
            else -> R.string.history_detail_saved
        }
    )

/** "Today 14:02", "Yesterday 09:15", "Sep 16", or "Sep 16, 2025" for another year. */
@Composable
private fun versionTime(at: OffsetDateTime): String {
    val local = at.atZoneSameInstant(ZoneId.systemDefault())
    val today = LocalDate.now()
    val time = local.toLocalTime().format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))
    return when (local.toLocalDate()) {
        today -> stringResource(R.string.history_today, time)
        today.minusDays(1) -> stringResource(R.string.history_yesterday, time)
        else ->
            local.format(
                DateTimeFormatter.ofPattern(
                    android.text.format.DateFormat.getBestDateTimePattern(
                        androidx.compose.ui.platform.LocalConfiguration.current.locales[0],
                        if (local.year == today.year) "MMMd" else "yMMMd",
                    )
                )
            )
    }
}

private fun versionMoment(at: OffsetDateTime) =
    at.atZoneSameInstant(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT))
