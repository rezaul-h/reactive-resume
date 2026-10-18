package me.rxresu.feature.builder

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import me.rxresu.R
import me.rxresu.core.*
import me.rxresu.ui.accessibilityLabel
import sh.calvin.reorderable.*

@Composable
internal fun WriteDetail(
    model: BuilderModel,
    data: JsonElement,
    id: String,
    locked: Boolean,
    close: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var sorting by remember(id) { mutableStateOf(false) }
    var sortMessage by remember(id) { mutableStateOf<Int?>(null) }
    val sectionPath = WriteData.sectionPath(id)
    val section = WriteData.section(data, id)
    val type = WriteData.type(data, id)
    var entryId by rememberSaveable(id) { mutableStateOf<String?>(null) }
    var settings by rememberSaveable(id) { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<(() -> Unit)?>(null) }
    val focus by model.writeFocus.collectAsState()
    LaunchedEffect(focus) {
        val parts = focus?.removePrefix("data.")?.split('.') ?: return@LaunchedEffect
        val index = parts.indexOf("items")
        if (
            index < 0 &&
                parts.lastOrNull() in
                    listOf(
                        "title",
                        "icon",
                        "columns",
                        "hidden",
                        "showHeading",
                        "keepTogether",
                        "startOnNewPage",
                        "keywordLayout",
                        "layout",
                    )
        )
            settings = true
        if (index >= 0)
            entryId = (WriteData.get(data, parts.take(index + 2)) as? JsonObject)?.writeText("id")
    }
    fun edit(path: List<String>, newStep: Boolean = false, change: (JsonElement) -> JsonElement) {
        model.store.update(path.joinToString("."), newStep) { WriteData.edit(it, path, change) }
    }
    fun set(path: List<String>, value: JsonElement) = edit(path) { value }
    Column(
        Modifier.fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
            .padding(bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { if (entryId != null) entryId = null else close() }) {
                Text(
                    stringResource(
                        if (entryId != null) R.string.bw_back_to_section else R.string.bw_done
                    )
                )
            }
        }
        when (id) {
            "basics" -> {
                Text(stringResource(R.string.write_5fcebeefad), style = MaterialTheme.typography.headlineSmall)
                val basics = data.jsonObject["basics"] as? JsonObject ?: return@Column
                listOf("name", "headline", "email", "phone", "location").forEach { field ->
                    DraftText(model, listOf("basics", field), basics.writeText(field), locked)
                }
                WebsiteFields(model, data, listOf("basics", "website"), locked, false)
                Text(stringResource(R.string.write_label_customfields), style = MaterialTheme.typography.titleMedium)
                val path = listOf("basics", "customFields")
                val customFields = (basics["customFields"] as? JsonArray).orEmpty()
                customFields.forEachIndexed { index, raw ->
                    val field = raw.jsonObject
                    val itemPath = path + field.writeText("id")
                    OutlinedCard {
                        Column(
                            Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            DraftText(
                                model,
                                itemPath + "text",
                                field.writeText("text"),
                                locked,
                            )
                            DraftText(
                                model,
                                itemPath + "link",
                                field.writeText("link"),
                                locked,
                            )
                            IconField(
                                field.writeText("icon"),
                                locked,
                            ) {
                                set(itemPath + "icon", JsonPrimitive(it))
                            }
                            FlowRow {
                                listOf(-1 to R.string.bw_up, 1 to R.string.bw_down).forEach { (delta, label) ->
                                    TextButton(
                                        enabled = !locked && index + delta in customFields.indices,
                                        onClick = {
                                            edit(path, true) {
                                                WriteData.moveItem(it, field.writeText("id"), delta)
                                            }
                                        },
                                    ) {
                                        Text(stringResource(label))
                                    }
                                }
                            }
                            TextButton(
                                enabled = !locked,
                                onClick = {
                                    confirmDelete = {
                                        edit(path, true) {
                                            JsonArray(
                                                it.jsonArray.filter { item ->
                                                    item.jsonObject.writeText("id") !=
                                                        field.writeText("id")
                                                }
                                            )
                                        }
                                    }
                                },
                            ) {
                                Text(stringResource(R.string.write_2cedac205b))
                            }
                        }
                    }
                }
                TextButton(
                    enabled = !locked,
                    onClick = {
                        edit(path, true) {
                            JsonArray(
                                it.jsonArray +
                                    buildJsonObject {
                                        put("id", WriteData.id())
                                        put("text", "")
                                        put("link", "")
                                        put("icon", "")
                                    }
                            )
                        }
                    },
                ) {
                    Text(stringResource(R.string.write_64c72b0650))
                }
            }
            "picture" -> WritePicture(model, data, locked)
            else -> {
                if (section == null) {
                    Text(stringResource(R.string.write_884a4afe4e))
                    return@Column
                }
                val itemsPath = sectionPath + "items"
                val item = entryId?.let { WriteData.get(data, itemsPath + it) as? JsonObject }
                if (entryId != null && item != null) {
                    Text(writeLabel(type), style = MaterialTheme.typography.headlineSmall)
                    EntryFields(model, data, type, itemsPath + entryId!!, item, locked)
                } else {
                    Text(
                        section.writeText("title").ifBlank {
                            writeLabel(type)
                        },
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    TextButton(onClick = { settings = !settings }) {
                        Text(
                            stringResource(
                                if (settings) R.string.bw_close_settings
                                else R.string.bw_open_settings
                            )
                        )
                    }
                    if (settings) {
                        DraftText(
                            model,
                            sectionPath + "title",
                            section.writeText("title"),
                            locked,
                            stringResource(R.string.bw_section_name),
                        )
                        IconField(
                            section.writeText("icon"),
                            locked,
                        ) {
                            set(sectionPath + "icon", JsonPrimitive(it))
                        }
                        WriteSwitch(stringResource(R.string.bw_show_section), !section.flag("hidden"), !locked) {
                            set(sectionPath + "hidden", JsonPrimitive(!it))
                        }
                        listOf("showHeading", "keepTogether", "startOnNewPage").forEach { key ->
                            WriteSwitch(
                                writeLabel(key),
                                section.flag(key, key == "showHeading"),
                                !locked,
                            ) {
                                set(sectionPath + key, JsonPrimitive(it))
                            }
                        }
                        WriteChoice(
                            stringResource(R.string.bw_columns),
                            section.writeText("columns").ifBlank {
                                "1"
                            },
                            (1..6).map(Int::toString),
                            !locked,
                        ) {
                            set(sectionPath + "columns", JsonPrimitive(it.toInt()))
                        }
                        if (type == "skills") {
                            WriteChoice(
                                stringResource(R.string.bw_keyword_layout),
                                section.writeText("keywordLayout").ifBlank { "inline" },
                                listOf("inline", "list"),
                                !locked,
                            ) {
                                set(sectionPath + "keywordLayout", JsonPrimitive(it))
                            }
                            if (id == "skills")
                                WriteChoice(
                                    stringResource(R.string.bw_skill_layout),
                                    section.writeText("layout").ifBlank { "default" },
                                    listOf("default", "inline"),
                                    !locked,
                                ) {
                                    edit(sectionPath) { value ->
                                        JsonObject(
                                            value.jsonObject +
                                                ("layout" to JsonPrimitive(it)) +
                                                if (it == "inline")
                                                    mapOf("columns" to JsonPrimitive(1))
                                                else emptyMap()
                                        )
                                    }
                                }
                        }
                    }
                    if (id == "summary") {
                        WriteRichText(
                            model,
                            sectionPath + "content",
                            section.writeText("content"),
                            locked,
                            stringResource(R.string.write_label_summary),
                        )
                    } else {
                        val entries = (section["items"] as? JsonArray).orEmpty()
                        if (type in listOf("experience", "education")) {
                            TextButton(
                                enabled = !locked && !sorting && entries.size > 1,
                                onClick = {
                                    val source = JsonArray(entries)
                                    val locale = data.at("metadata", "page", "locale")
                                    sorting = true
                                    sortMessage = null
                                    scope.launch {
                                        try {
                                            val result = model.core(
                                                "resume.sortByPeriod",
                                                buildJsonObject {
                                                    put("items", source)
                                                    put("locale", locale.string ?: "en-US")
                                                },
                                            ).jsonObject
                                            val sorted = result.getValue("items")
                                            // Do not replace edits made while the engine was sorting.
                                            edit(itemsPath, true) { current ->
                                                if (current == source) sorted else current
                                            }
                                            if ((result["unresolvedIds"] as? JsonArray)?.isNotEmpty() == true)
                                                sortMessage = R.string.bw_sort_unresolved
                                        } catch (error: kotlinx.coroutines.CancellationException) {
                                            throw error
                                        } catch (_: Exception) {
                                            sortMessage = R.string.bw_sort_failed
                                        } finally {
                                            sorting = false
                                        }
                                    }
                                },
                            ) {
                                Text(stringResource(R.string.bw_sort_date))
                            }
                            sortMessage?.let { Text(stringResource(it)) }
                        }
                        if (entries.isEmpty()) Text(stringResource(R.string.write_d4dc2f5d89))
                        ReorderableColumn(
                            list = entries,
                            onSettle = { from, to ->
                                val moved = entries.getOrNull(from)?.jsonObject?.writeText("id")
                                if (!locked && moved != null)
                                    edit(itemsPath, true) {
                                        WriteData.moveItem(it, moved, to - from)
                                    }
                            },
                            onMove = {
                                haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            },
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) { index, raw, _ ->
                            key(raw.jsonObject.writeText("id")) {
                                ReorderableItem {
                                    val value = raw.jsonObject
                                    val itemId = value.writeText("id")
                                    val draftEntry = stringResource(R.string.bw_draft_entry)
                                    val title =
                                        value
                                            .writeText(WriteData.primary[type] ?: "content")
                                            .ifBlank { draftEntry }
                                    var menu by remember(itemId) { mutableStateOf(false) }
                                    OutlinedCard(
                                        onClick = { entryId = itemId },
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        ListItem(
                                            headlineContent = { Text(title.take(100)) },
                                            supportingContent = {
                                                Text(
                                                    stringResource(
                                                        if (value.flag("hidden")) R.string.bw_hidden
                                                        else if (title == draftEntry)
                                                            R.string.bw_needs_name
                                                        else R.string.bw_tap_to_edit
                                                    )
                                                )
                                            },
                                            leadingContent = {
                                                ReorderHandle(
                                                    title,
                                                    Modifier.longPressDraggableHandle(
                                                        enabled = !locked,
                                                        onDragStarted = {
                                                            haptic.performHapticFeedback(
                                                                HapticFeedbackType.LongPress
                                                            )
                                                        },
                                                    ),
                                                )
                                            },
                                            trailingContent = {
                                                Box {
                                                    val entryOptions =
                                                        stringResource(R.string.bw_entry_options)
                                                    TextButton(onClick = { menu = true }) {
                                                        Text(
                                                            "⋮",
                                                            Modifier.clearAndSetSemantics {
                                                                contentDescription = entryOptions
                                                            },
                                                        )
                                                    }
                                                    DropdownMenu(menu, { menu = false }) {
                                                        DropdownMenuItem(
                                                            text = {
                                                                Text(
                                                                    stringResource(
                                                                        R.string.write_5301648dcf
                                                                    )
                                                                )
                                                            },
                                                            onClick = {
                                                                entryId = itemId
                                                                menu = false
                                                            },
                                                        )
                                                        DropdownMenuItem(
                                                            text = {
                                                                Text(
                                                                    stringResource(
                                                                        if (value.flag("hidden"))
                                                                            R.string.bw_show
                                                                        else R.string.bw_hide
                                                                    )
                                                                )
                                                            },
                                                            enabled = !locked,
                                                            onClick = {
                                                                set(
                                                                    itemsPath + itemId + "hidden",
                                                                    JsonPrimitive(
                                                                        !value.flag("hidden")
                                                                    ),
                                                                )
                                                                menu = false
                                                            },
                                                        )
                                                        DropdownMenuItem(
                                                            text = {
                                                                Text(
                                                                    stringResource(
                                                                        R.string.write_972d57379d
                                                                    )
                                                                )
                                                            },
                                                            enabled = !locked,
                                                            onClick = {
                                                                edit(itemsPath, true) { current ->
                                                                    val list =
                                                                        current.jsonArray
                                                                            .toMutableList()
                                                                    val copy =
                                                                        JsonObject(
                                                                            value +
                                                                                ("id" to
                                                                                    JsonPrimitive(
                                                                                        WriteData
                                                                                            .id()
                                                                                    )) +
                                                                                ((value["roles"]
                                                                                        as?
                                                                                        JsonArray)
                                                                                    ?.let { roles ->
                                                                                        mapOf(
                                                                                            "roles" to
                                                                                                JsonArray(
                                                                                                    roles
                                                                                                        .map {
                                                                                                            JsonObject(
                                                                                                                it
                                                                                                                    .jsonObject +
                                                                                                                    ("id" to
                                                                                                                        JsonPrimitive(
                                                                                                                            WriteData
                                                                                                                                .id()
                                                                                                                        ))
                                                                                                            )
                                                                                                        }
                                                                                                )
                                                                                        )
                                                                                    } ?: emptyMap())
                                                                        )
                                                                    list.add(index + 1, copy)
                                                                    JsonArray(list)
                                                                }
                                                                menu = false
                                                            },
                                                        )
                                                        listOf(
                                                                -1 to R.string.write_b4f57cd0cd,
                                                                1 to R.string.write_260ff8ae71,
                                                            )
                                                            .forEach { (delta, label) ->
                                                                DropdownMenuItem(
                                                                    text = { Text(stringResource(label)) },
                                                                    enabled =
                                                                        !locked &&
                                                                            index + delta in
                                                                                entries.indices,
                                                                    onClick = {
                                                                        edit(itemsPath, true) {
                                                                            WriteData.moveItem(
                                                                                it,
                                                                                itemId,
                                                                                delta,
                                                                            )
                                                                        }
                                                                        menu = false
                                                                    },
                                                                )
                                                            }
                                                        DropdownMenuItem(
                                                            text = {
                                                                Text(
                                                                    stringResource(
                                                                        R.string.write_f6fdbe48dc
                                                                    )
                                                                )
                                                            },
                                                            enabled = !locked,
                                                            onClick = {
                                                                menu = false
                                                                confirmDelete = {
                                                                    edit(itemsPath, true) {
                                                                        JsonArray(
                                                                            it.jsonArray.filter {
                                                                                it.jsonObject
                                                                                    .writeText(
                                                                                        "id"
                                                                                    ) != itemId
                                                                            }
                                                                        )
                                                                    }
                                                                }
                                                            },
                                                        )
                                                    }
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                        FilledTonalButton(
                            enabled = !locked,
                            onClick = {
                                val value = WriteData.entry(type)
                                edit(itemsPath, true) { JsonArray(it.jsonArray + value) }
                                entryId = value.writeText("id")
                            },
                        ) {
                            Text(stringResource(R.string.write_8c6a8ea298))
                        }
                    }
                    if (id in WriteData.types || id == "summary")
                        TextButton(
                            enabled = !locked,
                            onClick = {
                                confirmDelete = {
                                    if (id == "summary")
                                        edit(sectionPath + "content", true) { JsonPrimitive("") }
                                    else edit(itemsPath, true) { JsonArray(emptyList()) }
                                }
                            },
                        ) {
                            Text(stringResource(R.string.bw_clear_section))
                        }
                    else
                        TextButton(
                            enabled = !locked,
                            onClick = {
                                confirmDelete = {
                                    model.store.update("section:delete", true) { current ->
                                        var next =
                                            WriteData.edit(current, listOf("customSections")) {
                                                JsonArray(
                                                    it.jsonArray.filter {
                                                        it.jsonObject.writeText("id") != id
                                                    }
                                                )
                                            }
                                        next =
                                            WriteData.edit(
                                                next,
                                                listOf("metadata", "layout", "pages"),
                                            ) {
                                                JsonArray(
                                                    it.jsonArray.map { page ->
                                                        JsonObject(
                                                            page.jsonObject.mapValues { (key, value)
                                                                ->
                                                                if (
                                                                    key in listOf("main", "sidebar")
                                                                )
                                                                    JsonArray(
                                                                        value.jsonArray.filter {
                                                                            it.jsonPrimitive
                                                                                .content != id
                                                                        }
                                                                    )
                                                                else value
                                                            }
                                                        )
                                                    }
                                                )
                                            }
                                        next
                                    }
                                    close()
                                }
                            },
                        ) {
                            Text(stringResource(R.string.write_f9310bf74c))
                        }
                }
            }
        }
    }
    confirmDelete?.let { action ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text(stringResource(R.string.write_f42ba6ce79)) },
            text = { Text(stringResource(R.string.write_4055aab01e)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        action()
                        confirmDelete = null
                    }
                ) {
                    Text(stringResource(R.string.write_f6fdbe48dc))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = null }) {
                    Text(stringResource(R.string.write_77dfd2135f))
                }
            },
        )
    }
}

@Composable
internal fun EntryFields(
    model: BuilderModel,
    data: JsonElement,
    type: String,
    path: List<String>,
    item: JsonObject,
    locked: Boolean,
) {
    fun set(key: String, value: JsonElement) {
        model.store.update((path + key).joinToString(".")) { WriteData.set(it, path + key, value) }
    }
    if (type != "role")
        WriteSwitch(stringResource(R.string.bw_show_entry), !item.flag("hidden"), !locked) {
            set("hidden", JsonPrimitive(!it))
        }
    WriteData.fields[type].orEmpty().forEach { key ->
        when (key) {
            "period",
            "date" -> WriteDates(model, data, path, item, locked, key == "date")
            "description",
            "content",
            "recipient" ->
                WriteRichText(model, path + key, item.writeText(key), locked, writeLabel(key))
            "website" -> WebsiteFields(model, data, path + key, locked)
            "level" -> {
                Text(stringResource(R.string.bw_level, item.writeText(key).ifBlank { "0" }))
                Slider(
                    modifier = Modifier.accessibilityLabel(writeLabel(key)),
                    value = (item[key] as? JsonPrimitive)?.floatOrNull ?: 0f,
                    onValueChange = { set(key, JsonPrimitive(it.toInt())) },
                    valueRange = 0f..5f,
                    steps = 4,
                    enabled = !locked,
                )
            }
            "icon" -> IconField(item.writeText(key), locked) { set(key, JsonPrimitive(it)) }
            "keywords" ->
                KeywordFields(item[key] as? JsonArray ?: JsonArray(emptyList()), locked) {
                    set(key, it)
                }
            "roles" -> {
                Text(stringResource(R.string.bw_roles_heading), style = MaterialTheme.typography.titleMedium)
                val rolesPath = path + key
                val roles = (item[key] as? JsonArray).orEmpty()
                roles.forEachIndexed { index, role ->
                    key(role.jsonObject.writeText("id")) {
                        OutlinedCard {
                            Column(
                                Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    stringResource(R.string.bw_role_number, index + 1),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                EntryFields(
                                    model,
                                    data,
                                    "role",
                                    rolesPath + role.jsonObject.writeText("id"),
                                    role.jsonObject,
                                    locked,
                                )
                                FlowRow {
                                    listOf(-1 to R.string.bw_up, 1 to R.string.bw_down).forEach { (delta, label) ->
                                        TextButton(
                                            enabled = !locked && index + delta in roles.indices,
                                            onClick = {
                                                model.store.update("role:move", true) {
                                                    WriteData.edit(it, rolesPath) {
                                                        WriteData.moveItem(
                                                            it,
                                                            role.jsonObject.writeText("id"),
                                                            delta,
                                                        )
                                                    }
                                                }
                                            },
                                        ) {
                                            Text(stringResource(label))
                                        }
                                    }
                                    TextButton(
                                        enabled = !locked,
                                        onClick = {
                                            model.store.update("role:delete", true) {
                                                WriteData.edit(it, rolesPath) {
                                                    JsonArray(
                                                        it.jsonArray.filter {
                                                            it.jsonObject.writeText("id") !=
                                                                role.jsonObject.writeText("id")
                                                        }
                                                    )
                                                }
                                            }
                                        },
                                    ) {
                                        Text(stringResource(R.string.write_fbf0667eaa))
                                    }
                                }
                            }
                        }
                    }
                }
                TextButton(
                    enabled = !locked,
                    onClick = {
                        model.store.update("role:add", true) {
                            WriteData.edit(it, rolesPath) {
                                JsonArray(it.jsonArray + WriteData.entry("role"))
                            }
                        }
                    },
                ) {
                    Text(stringResource(R.string.write_d8d5d55c4c))
                }
            }
            else -> DraftText(model, path + key, item.writeText(key), locked)
        }
    }
}

@Composable
internal fun DraftText(
    model: BuilderModel,
    path: List<String>,
    value: String,
    locked: Boolean,
    label: String = writeLabel(path.last()),
) {
    WriteText(
        label,
        value,
        locked,
        { next ->
            model.store.update(path.joinToString(".")) {
                WriteData.set(it, path, JsonPrimitive(next))
            }
        },
        Modifier.writeFieldFocus(model, path),
        path.last(),
    )
}

/** Resolves Check paths using either saved IDs or OpenAPI array indices. */
@Composable
internal fun Modifier.writeFieldFocus(
    model: BuilderModel,
    path: List<String>,
    aliases: List<List<String>> = emptyList(),
): Modifier {
    val focus by model.writeFocus.collectAsState()
    val requester = remember { FocusRequester() }
    val bring = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(focus) {
        val target = focus?.removePrefix("data.")?.split('.') ?: return@LaunchedEffect
        val data = model.store.state.value.document?.get("data") ?: return@LaunchedEffect
        val matches =
            (listOf(path) + aliases).any { candidate ->
                target.lastOrNull() == candidate.lastOrNull() &&
                    WriteData.get(data, target.dropLast(1)) ==
                        WriteData.get(data, candidate.dropLast(1))
            }
        if (matches) {
            requester.requestFocus()
            bring.bringIntoView()
        }
    }
    return this.focusRequester(requester).bringIntoViewRequester(bring).onFocusChanged {
        if (it.isFocused) scope.launch { bring.bringIntoView() }
    }
}

@Composable
internal fun WriteText(
    label: String,
    value: String,
    locked: Boolean,
    change: (String) -> Unit,
    modifier: Modifier = Modifier,
    field: String = "",
) {
    var touched by remember { mutableStateOf(false) }
    var wasFocused by remember { mutableStateOf(false) }
    val error =
        if (!touched || value.isBlank()) null
        else
            when (field) {
                "email" ->
                    if (!Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]{2,}$").matches(value.trim()))
                        stringResource(R.string.bw_email_error)
                    else null
                "url",
                "link" ->
                    if (
                        runCatching {
                                val uri =
                                    java.net.URI(
                                        if (value.contains("://")) value else "https://$value"
                                    )
                                uri.scheme in listOf("http", "https") &&
                                    uri.host?.contains('.') == true
                            }
                            .getOrDefault(false)
                    )
                        null
                    else stringResource(R.string.bw_url_error)
                else -> null
            }
    OutlinedTextField(
        value,
        change,
        modifier.fillMaxWidth().onFocusChanged {
            if (wasFocused && !it.isFocused) touched = true
            wasFocused = it.isFocused
        },
        label = { Text(label) },
        readOnly = locked,
        singleLine = true,
        isError = error != null,
        supportingText = error?.let { { Text(it) } },
        keyboardOptions =
            KeyboardOptions(
                keyboardType =
                    when (field) {
                        "email" -> KeyboardType.Email
                        "phone" -> KeyboardType.Phone
                        "url",
                        "link" -> KeyboardType.Uri
                        else -> KeyboardType.Text
                    }
            ),
    )
}

@Composable
internal fun WriteSwitch(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    change: (Boolean) -> Unit,
) {
    val on = stringResource(R.string.bw_on)
    val off = stringResource(R.string.bw_off)
    ListItem(
        headlineContent = { Text(label) },
        trailingContent = {
            Switch(
                checked,
                change,
                enabled = enabled,
                modifier =
                    Modifier.clearAndSetSemantics {
                        contentDescription = label
                        this.stateDescription = if (checked) on else off
                        role = Role.Switch
                        onClick {
                            if (enabled) change(!checked)
                            enabled
                        }
                    },
            )
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WriteChoice(
    label: String,
    value: String,
    choices: List<String>,
    enabled: Boolean,
    change: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded, { if (enabled) expanded = it }) {
        OutlinedTextField(
            writeLabel(value),
            {},
            label = { Text(label) },
            readOnly = true,
            enabled = enabled,
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier =
                Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                    .fillMaxWidth(),
        )
        ExposedDropdownMenu(expanded, { expanded = false }) {
            choices.forEach { option ->
                DropdownMenuItem(
                    text = { Text(writeLabel(option)) },
                    onClick = {
                        change(option)
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
private fun WebsiteFields(
    model: BuilderModel,
    data: JsonElement,
    path: List<String>,
    locked: Boolean,
    inline: Boolean = true,
) {
    val value = WriteData.get(data, path) as? JsonObject ?: JsonObject(emptyMap())
    DraftText(
        model,
        path + "url",
        value.writeText("url"),
        locked,
        stringResource(R.string.write_d0517071aa),
    )
    DraftText(
        model,
        path + "label",
        value.writeText("label"),
        locked,
        stringResource(R.string.bw_link_label),
    )
    if (inline)
        WriteSwitch(stringResource(R.string.bw_show_link_in_title), value.flag("inlineLink"), !locked) { selected ->
            model.store.update(path.joinToString(".")) {
                WriteData.set(it, path + "inlineLink", JsonPrimitive(selected))
            }
        }
}

@Composable
private fun KeywordFields(values: JsonArray, locked: Boolean, change: (JsonArray) -> Unit) {
    var input by remember { mutableStateOf("") }
    Text(stringResource(R.string.bw_keywords), style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        values.forEachIndexed { index, value ->
            InputChip(
                selected = false,
                onClick = { change(JsonArray(values.filterIndexed { i, _ -> i != index })) },
                enabled = !locked,
                label = { Text(value.jsonPrimitive.content + " ×") },
            )
        }
    }
    WriteText(stringResource(R.string.bw_new_keyword), input, locked, { input = it })
    TextButton(
        enabled = !locked && input.isNotBlank(),
        onClick = {
            change(JsonArray(values + JsonPrimitive(input.trim())))
            input = ""
        },
    ) {
        Text(stringResource(R.string.write_b4383fdac3))
    }
}

@Composable
internal fun IconField(value: String, locked: Boolean, change: (String) -> Unit) {
    var show by remember { mutableStateOf(false) }
    WriteText(stringResource(R.string.bw_icon_name), value, locked, change)
    TextButton(enabled = !locked, onClick = { show = !show }) {
        Text(stringResource(R.string.write_b0047cec1d))
    }
    if (show)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                    "",
                    "none",
                    "user",
                    "briefcase",
                    "graduation-cap",
                    "code",
                    "globe",
                    "star",
                    "heart",
                    "trophy",
                    "certificate",
                    "book",
                    "hand-heart",
                    "users",
                    "github-logo",
                    "linkedin-logo",
                    "envelope",
                    "phone",
                    "map-pin",
                    "link",
                )
                .forEach { icon ->
                    SuggestionChip(
                        onClick = {
                            change(icon)
                            show = false
                        },
                        label = { Text(icon.ifBlank { stringResource(R.string.write_label_default) }) },
                    )
                }
        }
}
