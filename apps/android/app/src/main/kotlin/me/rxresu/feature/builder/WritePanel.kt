package me.rxresu.feature.builder

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.serialization.json.*
import me.rxresu.R
import me.rxresu.core.*
import sh.calvin.reorderable.*

/** Write is a view of the draft, never a second document with a separate Save button. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WritePanel(model: BuilderModel, document: JsonObject, locked: Boolean) {
    val data = document.getValue("data")
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var add by rememberSaveable { mutableStateOf(false) }
    var recentlyAdded by remember { mutableStateOf(emptySet<String>()) }
    val focus by model.writeFocus.collectAsStateWithLifecycle()
    val tablet =
        with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() >= 600.dp }
    val rows = WriteData.outline(data, recentlyAdded)
    val haptic = LocalHapticFeedback.current
    val listState = rememberLazyListState()
    var dragNewStep by remember { mutableStateOf(true) }
    val reorder =
        rememberReorderableLazyListState(listState) { from, to ->
            val id = from.key as? String ?: return@rememberReorderableLazyListState
            val target =
                rows.firstOrNull { it.id == to.key } ?: return@rememberReorderableLazyListState
            if (!locked) {
                model.store.update("section:drag", newStep = dragNewStep) {
                    WriteData.moveSection(it, id, target, from.index < to.index)
                }
                dragNewStep = false
                haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
            }
        }
    val typeTitles = (WriteData.types + "summary").associateWith { writeLabel(it) }
    LaunchedEffect(focus) {
        val path = focus?.removePrefix("data.")?.split('.') ?: return@LaunchedEffect
        selected =
            when (path.firstOrNull()) {
                "sections" -> path.getOrNull(1)
                "customSections" ->
                    (WriteData.get(data, path.take(2)) as? JsonObject)?.writeText("id")
                "basics",
                "picture",
                "summary" -> path.first()
                else -> null
            }
    }
    fun change(key: String, edit: (JsonElement) -> JsonElement) =
        model.store.update(key, newStep = true, edit = edit)
    fun move(id: String, delta: Int) {
        val index = rows.indexOfFirst { it.id == id }
        val target = rows.getOrNull(index + delta) ?: return
        change("section:move") { WriteData.moveSection(it, id, target, delta > 0) }
    }
    val detail: @Composable () -> Unit = {
        selected?.let { id ->
            WriteDetail(model, data, id, locked) {
                selected = null
                model.writeFocus.value = null
            }
        }
    }
    Row(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier =
                if (tablet && selected != null) Modifier.weight(0.42f) else Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp, 16.dp, 16.dp, 112.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text("Write", style = MaterialTheme.typography.headlineMedium)
                Text("Your story, section by section", style = MaterialTheme.typography.bodyMedium)
            }
            item {
                OutlinedCard(
                    onClick = { selected = "basics" },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.write_5fcebeefad)) },
                        supportingContent = {
                            Text(
                                (data.jsonObject["basics"] as? JsonObject)
                                    ?.writeText("name")
                                    .orEmpty()
                                    .ifBlank { "Name, headline and contact details" }
                            )
                        },
                    )
                }
            }
            item {
                OutlinedCard(
                    onClick = { selected = "picture" },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.write_61852524b8)) },
                        supportingContent = { Text(stringResource(R.string.write_2d73af982f)) },
                    )
                }
            }
            if (rows.isEmpty())
                item {
                    Text(
                        "Start with a summary, experience or skills. Empty entries stay as drafts until you give them a name."
                    )
                }
            items(rows, key = { it.id }) { row ->
                val section = WriteData.section(data, row.id) ?: return@items
                val title =
                    section.writeText("title").ifBlank {
                        writeLabel(row.id)
                    }
                ReorderableItem(reorder, key = row.id) {
                    OutlinedCard(
                        onClick = { selected = row.id },
                        modifier =
                            Modifier.fillMaxWidth().semantics {
                                customActions =
                                    listOf(
                                        CustomAccessibilityAction("Move up") {
                                            if (!locked) move(row.id, -1)
                                            !locked
                                        },
                                        CustomAccessibilityAction("Move down") {
                                            if (!locked) move(row.id, 1)
                                            !locked
                                        },
                                    )
                            },
                    ) {
                        ListItem(
                            headlineContent = { Text(title) },
                            supportingContent = {
                                Text(
                                    "Page ${row.page + 1} · ${writeLabel(row.column)} · " +
                                        if (section.flag("hidden")) "Hidden"
                                        else if (row.id == "summary") "Summary"
                                        else
                                            "${(section["items"] as? JsonArray)?.size ?: 0} entries"
                                )
                            },
                            leadingContent = {
                                ReorderHandle(
                                    title,
                                    Modifier.longPressDraggableHandle(
                                        enabled = !locked,
                                        onDragStarted = {
                                            dragNewStep = true
                                            haptic.performHapticFeedback(
                                                HapticFeedbackType.LongPress
                                            )
                                        },
                                    ),
                                )
                            },
                            trailingContent = {
                                var menu by remember { mutableStateOf(false) }
                                Box {
                                    TextButton(onClick = { menu = true }) {
                                        Text(
                                            "⋮",
                                            Modifier.semantics {
                                                contentDescription = "Options for $title"
                                            },
                                        )
                                    }
                                    DropdownMenu(menu, { menu = false }) {
                                        DropdownMenuItem(
                                            text = {
                                                Text(stringResource(R.string.write_404c66f0e4))
                                            },
                                            onClick = {
                                                selected = row.id
                                                menu = false
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = {
                                                Text(if (section.flag("hidden")) "Show" else "Hide")
                                            },
                                            enabled = !locked,
                                            onClick = {
                                                change("section:visibility") {
                                                    WriteData.set(
                                                        it,
                                                        WriteData.sectionPath(row.id) + "hidden",
                                                        JsonPrimitive(!section.flag("hidden")),
                                                    )
                                                }
                                                menu = false
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = {
                                                Text(stringResource(R.string.write_b4f57cd0cd))
                                            },
                                            enabled = !locked && rows.first() != row,
                                            onClick = {
                                                move(row.id, -1)
                                                menu = false
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = {
                                                Text(stringResource(R.string.write_260ff8ae71))
                                            },
                                            enabled = !locked && rows.last() != row,
                                            onClick = {
                                                move(row.id, 1)
                                                menu = false
                                            },
                                        )
                                    }
                                }
                            },
                        )
                    }
                }
            }
            item {
                FilledTonalButton(onClick = { add = true }, enabled = !locked) {
                    Text(stringResource(R.string.write_f2cd7c777e))
                }
            }
        }
        if (tablet && selected != null) {
            VerticalDivider()
            Box(Modifier.weight(0.58f)) { detail() }
        }
    }
    if (!tablet && selected != null)
        ModalBottomSheet(
            onDismissRequest = {
                selected = null
                model.writeFocus.value = null
            },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Box(Modifier.fillMaxHeight(0.94f)) { detail() }
        }
    if (add)
        ModalBottomSheet(
            onDismissRequest = { add = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            var custom by remember { mutableStateOf(false) }
            var type by remember { mutableStateOf("experience") }
            var title by remember { mutableStateOf("") }
            Column(
                Modifier.verticalScroll(rememberScrollState())
                    .padding(24.dp)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Add section", style = MaterialTheme.typography.headlineSmall)
                WriteSwitch("Custom section", custom, true) { custom = it }
                if (custom) {
                    WriteChoice("Entry type", type, WriteData.types + "summary", true) { type = it }
                    WriteText("Section name", title, false, { title = it })
                    Button(
                        onClick = {
                            change("section:add") { current ->
                                val result =
                                    WriteData.add(
                                        current,
                                        type,
                                        true,
                                        title.ifBlank { typeTitles.getValue(type) },
                                    )
                                recentlyAdded += result.second
                                selected = result.second
                                result.first
                            }
                            add = false
                        }
                    ) {
                        Text(stringResource(R.string.write_76eb2efe35))
                    }
                } else
                    (listOf("summary") + WriteData.types)
                        .filter { id -> rows.none { it.id == id } }
                        .forEach { type ->
                            TextButton(
                                onClick = {
                                    change("section:add") {
                                        WriteData.add(it, type, false, typeTitles.getValue(type))
                                            .first
                                    }
                                    recentlyAdded += type
                                    selected = type
                                    add = false
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(writeLabel(type))
                            }
                        }
            }
        }
}

/** Library owns hit-testing, item measurements and drag gestures. */
@Composable
internal fun ReorderHandle(label: String, modifier: Modifier) {
    Text(
        "≡",
        modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).wrapContentSize().semantics {
            contentDescription = "Reorder $label. Long press and drag."
        },
        style = MaterialTheme.typography.headlineSmall,
    )
}

@Composable
internal fun writeLabel(key: String): String {
    val resource =
        when (key) {
            "name" -> R.string.write_label_name
            "headline" -> R.string.write_label_headline
            "email" -> R.string.write_label_email
            "phone" -> R.string.write_label_phone
            "location" -> R.string.write_label_location
            "network" -> R.string.write_label_network
            "username" -> R.string.write_label_username
            "company" -> R.string.write_label_company
            "position" -> R.string.write_label_position
            "school" -> R.string.write_label_school
            "degree" -> R.string.write_label_degree
            "area" -> R.string.write_label_area
            "grade" -> R.string.write_label_grade
            "title" -> R.string.write_label_title
            "awarder" -> R.string.write_label_awarder
            "issuer" -> R.string.write_label_issuer
            "publisher" -> R.string.write_label_publisher
            "organization" -> R.string.write_label_organization
            "language" -> R.string.write_label_language
            "fluency" -> R.string.write_label_fluency
            "proficiency" -> R.string.write_label_proficiency
            "description" -> R.string.write_label_description
            "content" -> R.string.write_label_content
            "recipient" -> R.string.write_label_recipient
            "start" -> R.string.write_label_start
            "end" -> R.string.write_label_end
            "profiles" -> R.string.write_label_profiles
            "experience" -> R.string.write_label_experience
            "education" -> R.string.write_label_education
            "projects" -> R.string.write_label_projects
            "skills" -> R.string.write_label_skills
            "languages" -> R.string.write_label_languages
            "interests" -> R.string.write_label_interests
            "awards" -> R.string.write_label_awards
            "certifications" -> R.string.write_label_certifications
            "publications" -> R.string.write_label_publications
            "volunteer" -> R.string.write_label_volunteer
            "references" -> R.string.write_label_references
            "summary" -> R.string.write_label_summary
            "cover" -> R.string.write_label_cover
            "contain" -> R.string.write_label_contain
            "main" -> R.string.write_label_main
            "sidebar" -> R.string.write_label_sidebar
            "default" -> R.string.write_label_default
            "inline" -> R.string.write_label_inline
            "list" -> R.string.write_label_list
            "iconColor" -> R.string.write_label_iconcolor
            "showHeading" -> R.string.write_label_showheading
            "keepTogether" -> R.string.write_label_keeptogether
            "startOnNewPage" -> R.string.write_label_startonnewpage
            "customFields" -> R.string.write_label_customfields
            else -> null
        }
    return resource?.let { stringResource(it) }
        ?: key.replace(Regex("([a-z])([A-Z])"), "$1 $2").replaceFirstChar { it.uppercase() }
}
