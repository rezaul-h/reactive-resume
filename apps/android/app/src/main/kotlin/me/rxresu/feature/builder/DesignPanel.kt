@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package me.rxresu.feature.builder

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.toColorInt
import androidx.core.net.toUri
import coil3.compose.AsyncImage
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import me.rxresu.R
import me.rxresu.core.*
import sh.calvin.reorderable.ReorderableColumn

/** How a template lays out the page (packages/schema/src/templates.ts `templateLayouts`). */
internal data class TemplateLayout(val columns: Int, val sidebarSide: String?, val atsSafe: Boolean)

private val ONE_COLUMN = TemplateLayout(1, null, true)

internal val TEMPLATES =
    linkedMapOf(
        "azurill" to TemplateLayout(2, "left", false),
        "bronzor" to ONE_COLUMN,
        "chikorita" to TemplateLayout(2, "right", false),
        "ditgar" to TemplateLayout(2, "left", false),
        "ditto" to TemplateLayout(2, "left", false),
        "gengar" to TemplateLayout(2, "left", false),
        "glalie" to TemplateLayout(2, "left", false),
        "kakuna" to ONE_COLUMN,
        "lapras" to ONE_COLUMN,
        "leafish" to TemplateLayout(2, "right", false),
        "meowth" to ONE_COLUMN,
        "onyx" to ONE_COLUMN,
        "persian" to ONE_COLUMN,
        "pikachu" to TemplateLayout(2, "left", false),
        "porygon" to ONE_COLUMN,
        "rhyhorn" to ONE_COLUMN,
        "scizor" to ONE_COLUMN,
        "smeargle" to ONE_COLUMN,
    )

internal fun templateName(id: String) = id.replaceFirstChar { it.titlecase(Locale.ROOT) }

private enum class DesignTab(val label: Int) {
    Template(R.string.design_template),
    Type(R.string.design_type),
    Color(R.string.design_color),
    Page(R.string.design_page),
    Layout(R.string.design_layout),
    Styles(R.string.design_styles),
    Notes(R.string.design_notes),
}

/**
 * Edits the design. [key] names the control so dragging a slider is one undo step; discrete choices
 * are steps of their own. [path] reaches the design in the draft's content: a resume's `metadata`,
 * or a letter's own `metadata` (its style).
 */
private class DesignWriter(private val model: BuilderModel) {
    fun write(key: String, discrete: Boolean = false, edit: (JsonElement) -> JsonElement) =
        model.store.update(if (discrete) null else "design.$key", newStep = discrete, edit)

    fun set(key: String, path: List<String>, value: JsonElement, discrete: Boolean = false) =
        write(key, discrete) { it.with(listOf("metadata") + path, value) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DesignPanel(
    model: BuilderModel,
    document: JsonObject,
    locked: Boolean,
    openResumeDesign: (String) -> Unit = {},
) {
    val resume = model.kind == "resume"
    // A letter's own design sits in its style; the draft edits it as `metadata`.
    val content: JsonElement =
        if (resume) document["data"] ?: JsonNull
        else buildJsonObject { put("metadata", document.at("style", "metadata") ?: JsonNull) }
    val writer = remember(model) { DesignWriter(model) }
    val linked = !resume && document["designLinked"].bool == true
    val tabs =
        if (resume) DesignTab.entries
        else if (linked) listOf(DesignTab.Template)
        else listOf(DesignTab.Template, DesignTab.Type, DesignTab.Color, DesignTab.Page)
    var tab by rememberSaveable { mutableStateOf(DesignTab.Template) }
    if (tab !in tabs) tab = DesignTab.Template
    Column(Modifier.fillMaxSize()) {
        PrimaryScrollableTabRow(selectedTabIndex = tabs.indexOf(tab), edgePadding = 8.dp) {
            tabs.forEach { entry ->
                Tab(
                    selected = tab == entry,
                    onClick = { tab = entry },
                    text = { Text(stringResource(entry.label), maxLines = 1) },
                )
            }
        }
        PanelColumn {
            if (locked) Notice(stringResource(R.string.design_locked), icon = R.drawable.ic_lock)
            val metadata = content.at("metadata") ?: JsonObject(emptyMap())
            when (tab) {
                DesignTab.Template ->
                    if (resume) TemplateGroup(model, content, !locked)
                    else LetterTemplateGroup(model, document, !locked, openResumeDesign)
                DesignTab.Type -> TypeGroup(metadata, writer, !locked)
                DesignTab.Color -> {
                    ColorGroup(metadata, writer, !locked)
                    if (resume) LevelGroup(metadata, writer, !locked)
                }
                DesignTab.Page -> PageGroup(model, metadata, writer, !locked, resume)
                DesignTab.Layout -> LayoutGroup(model, content, !locked)
                DesignTab.Styles -> StylesGroup(model, metadata, !locked)
                DesignTab.Notes -> NotesGroup(model, metadata, !locked)
            }
        }
    }
}

// Template ----------------------------------------------------------------------------------------

@Composable
private fun TemplateGroup(model: BuilderModel, data: JsonElement, enabled: Boolean) {
    val current = data.at("metadata", "template").string
    var filter by rememberSaveable { mutableStateOf("all") }
    val undo = rememberUndo()
    val changed = stringResource(R.string.design_template_changed)
    val shown = TEMPLATES.filter { (_, layout) ->
        when (filter) {
            "one" -> layout.columns == 1
            "two" -> layout.columns == 2
            "ats" -> layout.atsSafe
            else -> true
        }
    }
    TemplateFilters(filter, { filter = it }, shown.size)
    TemplateGrid(model.origin, shown.keys.toList(), current, enabled) { id ->
        if (id == current) return@TemplateGrid
        model.store.update(newStep = true) { it.with("metadata", "template", value = id) }
        undo(changed.format(templateName(id)), model.store::undo)
    }
    if (TEMPLATES[current]?.columns == 2) SidebarGroup(model, data, current!!, enabled)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TemplateFilters(filter: String, onFilter: (String) -> Unit, shown: Int) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        listOf(
                "all" to R.string.design_filter_all,
                "one" to R.string.design_filter_one,
                "two" to R.string.design_filter_two,
                "ats" to R.string.design_filter_ats,
            )
            .forEach { (id, label) ->
                FilterChip(
                    selected = filter == id,
                    onClick = { onFilter(id) },
                    label = { Text(stringResource(label)) },
                )
            }
        Hint(stringResource(R.string.design_shown, shown, TEMPLATES.size))
    }
}

@Composable
internal fun TemplateGrid(
    origin: String,
    ids: List<String>,
    current: String?,
    enabled: Boolean,
    onPick: (String) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val largeText = LocalDensity.current.fontScale >= 1.5f
    BoxWithConstraints {
        val columns = if (largeText) 1 else (maxWidth / 150.dp).toInt().coerceIn(1, 4)
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            ids.chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { id ->
                        val selected = id == current
                        val layout = TEMPLATES.getValue(id)
                        Column(
                            Modifier.weight(1f).clip(MaterialTheme.shapes.medium).selectable(
                                selected,
                                enabled,
                                Role.RadioButton,
                            ) {
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                onPick(id)
                            },
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Box {
                                AsyncImage(
                                    model = "$origin/templates/jpg/$id.jpg",
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    alignment = Alignment.TopCenter,
                                    modifier =
                                        Modifier.fillMaxWidth()
                                            .aspectRatio(1 / 1.414f)
                                            .clip(MaterialTheme.shapes.medium)
                                            .background(Color.White)
                                            .border(
                                                if (selected)
                                                    BorderStroke(
                                                        3.dp,
                                                        MaterialTheme.colorScheme.primary,
                                                    )
                                                else
                                                    BorderStroke(
                                                        1.dp,
                                                        MaterialTheme.colorScheme.outlineVariant,
                                                    ),
                                                MaterialTheme.shapes.medium,
                                            ),
                                )
                                if (selected)
                                    Surface(
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier =
                                            Modifier.align(Alignment.TopEnd)
                                                .padding(6.dp)
                                                .size(24.dp),
                                    ) {
                                        Icon(
                                            painterResource(R.drawable.ic_check),
                                            null,
                                            Modifier.padding(3.dp),
                                        )
                                    }
                            }
                            Text(templateName(id), style = MaterialTheme.typography.labelLarge)
                            Hint(
                                listOfNotNull(
                                        stringResource(
                                            if (layout.columns == 1) R.string.design_filter_one
                                            else R.string.design_filter_two
                                        ),
                                        if (layout.atsSafe)
                                            stringResource(R.string.design_filter_ats)
                                        else null,
                                    )
                                    .joinToString(" · ")
                            )
                        }
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/** Two-column templates: the sidebar's side and width. Layout moves sections between columns. */
@Composable
private fun SidebarGroup(
    model: BuilderModel,
    data: JsonElement,
    template: String,
    enabled: Boolean,
) {
    val own = TEMPLATES[template]?.sidebarSide ?: "left"
    val rtl = isRtlLocale(data.at("metadata", "page", "locale").string)
    val side =
        data.at("metadata", "layout", "sidebarSide").string
            ?: if (rtl) (if (own == "left") "right" else "left") else own
    val width = data.at("metadata", "layout", "sidebarWidth").number ?: 35.0
    OutlinedCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PanelTitle(stringResource(R.string.design_sidebar))
            ChoiceGroup(
                listOf(
                    "left" to stringResource(R.string.design_left),
                    "right" to stringResource(R.string.design_right),
                ),
                side,
                { value ->
                    model.store.update(newStep = true) {
                        it.with("metadata", "layout", "sidebarSide", value = value)
                    }
                },
                enabled = enabled,
            )
            LabeledSlider(
                stringResource(R.string.design_width),
                "${width.roundToInt()}%",
                width.toFloat(),
                10f..50f,
                steps = 39,
                enabled = enabled,
            ) { value ->
                model.store.update("design.sidebarWidth") {
                    it.with("metadata", "layout", "sidebarWidth", value = value.roundToInt())
                }
            }
        }
    }
}

private fun isRtlLocale(tag: String?) =
    tag != null &&
        android.text.TextUtils.getLayoutDirectionFromLocale(Locale.forLanguageTag(tag)) ==
            android.view.View.LAYOUT_DIRECTION_RTL

@Composable
private fun LabeledSlider(
    label: String,
    value: String,
    current: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    enabled: Boolean,
    onChange: (Float) -> Unit,
) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            Text(
                value,
                style = MaterialTheme.typography.labelLarge,
                fontFamily = FontFamily.Monospace,
            )
        }
        Slider(
            value = current.coerceIn(range),
            onValueChange = onChange,
            valueRange = range,
            steps = steps,
            enabled = enabled,
            modifier = Modifier.semantics { contentDescription = label },
        )
    }
}

/**
 * Letters match their resume's design by default; turned off, they keep a template of their own.
 */
@Composable
private fun LetterTemplateGroup(
    model: BuilderModel,
    document: JsonObject,
    enabled: Boolean,
    openResumeDesign: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val snackbar = LocalBuilderSnackbar.current
    val failed = stringResource(R.string.design_failed)
    val linked = document["designLinked"].bool == true
    val source = document["sourceResumeId"].string
    var busy by remember { mutableStateOf(false) }
    fun change(fields: JsonObject, done: String?) {
        busy = true
        scope.launch {
            try {
                model.updateLetterDesign(fields)
                done?.let { snackbar.showSnackbar(it) }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                snackbar.showSnackbar(failed)
            } finally {
                busy = false
            }
        }
    }
    val matched = stringResource(R.string.design_letter_matched)
    val own = stringResource(R.string.design_letter_own)
    PanelTitle(stringResource(R.string.design_letter_matching))
    if (source != null) {
        SwitchRow(
            stringResource(R.string.design_letter_match),
            linked,
            { change(buildJsonObject { put("designLinked", it) }, if (it) matched else own) },
            description =
                stringResource(
                    if (linked) R.string.design_letter_match_on
                    else R.string.design_letter_match_off
                ),
            enabled = enabled && !busy,
        )
        if (linked)
            FilledTonalButton(onClick = { openResumeDesign(source) }) {
                Icon(painterResource(R.drawable.ic_palette), null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.design_letter_change_resume))
            }
    } else Hint(stringResource(R.string.design_letter_no_resume))
    if (!linked) {
        PanelTitle(stringResource(R.string.design_template))
        TemplateGrid(
            model.origin,
            TEMPLATES.keys.toList(),
            document.at("style", "metadata", "template").string,
            enabled && !busy,
        ) { id ->
            change(buildJsonObject { put("template", id) }, null)
        }
    }
}

// Type --------------------------------------------------------------------------------------------

private data class Pairing(
    val id: Int,
    val heading: String,
    val body: String,
    val headingWeight: String,
)

/** Five traditional resume faces (apps/web/…/design/presets.ts `FONT_PAIRINGS`). */
private val PAIRINGS =
    listOf(
        Pairing(R.string.design_pairing_classic, "EB Garamond", "EB Garamond", "600"),
        Pairing(R.string.design_pairing_traditional, "Tinos", "Tinos", "700"),
        Pairing(R.string.design_pairing_balanced, "Source Serif 4", "Source Sans 3", "600"),
        Pairing(R.string.design_pairing_professional, "Carlito", "Carlito", "700"),
        Pairing(R.string.design_pairing_clean, "Lato", "Lato", "700"),
    )

/** Density: body line height and the gap between entries ("normal" is the default). */
private val DENSITIES =
    mapOf("compact" to (1.35 to 4.0), "normal" to (1.5 to 6.0), "roomy" to (1.65 to 8.0))

/** Page margins in points. */
private val MARGINS =
    mapOf("narrow" to (10.0 to 8.0), "normal" to (14.0 to 12.0), "wide" to (19.0 to 16.0))

@Composable
private fun TypeGroup(metadata: JsonElement, writer: DesignWriter, enabled: Boolean) {
    val heading = metadata.at("typography", "heading")
    val body = metadata.at("typography", "body")
    val pairing = PAIRINGS.firstOrNull {
        it.heading == heading.at("fontFamily").string && it.body == body.at("fontFamily").string
    }
    val size = body.at("fontSize").number ?: 10.0
    val density =
        DENSITIES.entries
            .firstOrNull { (_, value) ->
                body.at("lineHeight").number == value.first &&
                    metadata.at("page", "gapY").number == value.second
            }
            ?.key

    PanelTitle(stringResource(R.string.design_font_pairing))
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PAIRINGS.forEach { option ->
            val selected = option == pairing
            OutlinedCard(
                border =
                    if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                    else CardDefaults.outlinedCardBorder(),
                modifier =
                    Modifier.fillMaxWidth().selectable(selected, enabled, Role.RadioButton) {
                        writer.write("pairing", discrete = true) { data ->
                            data
                                .with(
                                    "metadata",
                                    "typography",
                                    "heading",
                                    "fontFamily",
                                    value = option.heading,
                                )
                                .with(
                                    listOf("metadata", "typography", "heading", "fontWeights"),
                                    listOf(option.headingWeight).toJson(),
                                )
                                .with(
                                    "metadata",
                                    "typography",
                                    "body",
                                    "fontFamily",
                                    value = option.body,
                                )
                                .with(
                                    listOf("metadata", "typography", "body", "fontWeights"),
                                    listOf("400", "700").toJson(),
                                )
                        }
                    },
            ) {
                ListItem(
                    headlineContent = { Text(stringResource(option.id)) },
                    supportingContent = {
                        Text(
                            if (option.heading == option.body) option.heading
                            else "${option.heading} + ${option.body}"
                        )
                    },
                    trailingContent = {
                        if (selected) Icon(painterResource(R.drawable.ic_check), null)
                    },
                )
            }
        }
    }

    LabeledSlider(
        stringResource(R.string.design_text_size),
        stringResource(R.string.design_points, formatNumber(size)),
        size.toFloat(),
        9f..12.5f,
        steps = 6,
        enabled = enabled,
    ) { value ->
        val next = (value * 2).roundToInt() / 2.0
        writer.write("size") { data ->
            val ratio =
                (heading.at("fontSize").number ?: 14.0) / size.takeIf { it > 0 }.let { it ?: 10.0 }
            data
                .with("metadata", "typography", "body", "fontSize", value = next)
                .with(
                    "metadata",
                    "typography",
                    "heading",
                    "fontSize",
                    value = (next * ratio * 2).roundToInt() / 2.0,
                )
        }
    }
    Hint(stringResource(R.string.design_size_hint))

    PanelTitle(stringResource(R.string.design_density))
    ChoiceGroup(
        listOf(
            "compact" to stringResource(R.string.design_compact),
            "normal" to stringResource(R.string.design_normal),
            "roomy" to stringResource(R.string.design_roomy),
        ),
        density,
        { id ->
            val (lineHeight, gapY) = DENSITIES.getValue(id)
            writer.write("density", discrete = true) { data ->
                data
                    .with("metadata", "typography", "body", "lineHeight", value = lineHeight)
                    .with("metadata", "page", "gapY", value = gapY)
            }
        },
        enabled = enabled,
    )

    Expandable(stringResource(R.string.design_custom_fonts)) {
        FontGroup(
            stringResource(R.string.design_body),
            "body",
            metadata,
            writer,
            enabled,
            single = false,
        )
        FontGroup(
            stringResource(R.string.design_heading),
            "heading",
            metadata,
            writer,
            enabled,
            single = true,
        )
        SwitchRow(
            stringResource(R.string.design_hyphenation),
            metadata.at("typography", "hyphenation").bool == true,
            {
                writer.set(
                    "hyphenation",
                    listOf("typography", "hyphenation"),
                    JsonPrimitive(it),
                    discrete = true,
                )
            },
            description = stringResource(R.string.design_hyphenation_hint),
            enabled = enabled,
        )
    }
}

private fun formatNumber(value: Double) =
    if (value == Math.floor(value)) value.toLong().toString() else value.toString()

/** One font family as packages/fonts lists it. */
class FontEntry(val family: String, val weights: List<String>)

/** The web's font list (standard PDF fonts + webfontlist.json), read once off the main thread. */
object FontList {
    private var fonts: List<FontEntry>? = null

    suspend fun get(context: Context): List<FontEntry> =
        fonts
            ?: withContext(Dispatchers.IO) {
                    val web =
                        context.assets.open("webfontlist.json").use { stream ->
                            Json.parseToJsonElement(stream.readBytes().decodeToString())
                                .jsonArray
                                .map {
                                    FontEntry(
                                        it.at("family").string.orEmpty(),
                                        it.at("weights").strings,
                                    )
                                }
                        }
                    (listOf(
                            FontEntry("Helvetica", listOf("400", "700")),
                            FontEntry("Courier", listOf("400", "700")),
                            FontEntry("Times-Roman", listOf("400", "700")),
                        ) + web)
                        .sortedBy { it.family.lowercase() }
                }
                .also { fonts = it }

    /** Weights picked with a new family (apps/web/…/typography/get-next-weights.ts). */
    fun nextWeights(font: FontEntry?, single: Boolean): List<String>? {
        val weights = font?.weights?.distinct()?.takeIf { it.isNotEmpty() } ?: return null
        if (single) return listOf(if ("600" in weights) "600" else weights.last())
        val next = mutableListOf<String>()
        if ("400" in weights) next += "400"
        if ("700" in weights) next += "700"
        if (next.isEmpty()) next += weights.first()
        if (next.size < 2 && weights.last() !in next) next += weights.last()
        return next
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FontGroup(
    title: String,
    prefix: String,
    metadata: JsonElement,
    writer: DesignWriter,
    enabled: Boolean,
    single: Boolean,
) {
    val context = LocalContext.current
    val group = metadata.at("typography", prefix)
    val family = group.at("fontFamily").string.orEmpty()
    var picking by remember { mutableStateOf(false) }
    var fonts by remember { mutableStateOf<List<FontEntry>>(emptyList()) }
    LaunchedEffect(Unit) { fonts = FontList.get(context) }
    val path = listOf("typography", prefix)
    Text(title, style = MaterialTheme.typography.titleSmall)
    OutlinedCard(Modifier.fillMaxWidth().clickable(enabled) { picking = true }) {
        ListItem(
            overlineContent = { Text(stringResource(R.string.design_font_family)) },
            headlineContent = { Text(family) },
            trailingContent = { Icon(painterResource(R.drawable.ic_expand_more), null) },
        )
    }
    val available = fonts.firstOrNull { it.family == family }?.weights ?: listOf("400", "700")
    val chosen = group.at("fontWeights").strings
    Text(
        stringResource(if (single) R.string.design_font_weight else R.string.design_font_weights),
        style = MaterialTheme.typography.labelLarge,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        available.forEach { weight ->
            FilterChip(
                selected = weight in chosen,
                enabled = enabled,
                onClick = {
                    val next =
                        if (single) listOf(weight)
                        else if (weight in chosen) (chosen - weight).ifEmpty { chosen }
                        else (chosen + weight).sortedBy { it.toInt() }
                    writer.set(
                        "$prefix.weights",
                        path + "fontWeights",
                        next.toJson(),
                        discrete = true,
                    )
                },
                label = { Text(weight) },
            )
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        NumberField(
            stringResource(R.string.design_font_size),
            group.at("fontSize").number ?: 10.0,
            { writer.set("$prefix.size", path + "fontSize", JsonPrimitive(it)) },
            Modifier.weight(1f),
            min = 6.0,
            max = 24.0,
            suffix = "pt",
            enabled = enabled,
        )
        NumberField(
            stringResource(R.string.design_line_height),
            group.at("lineHeight").number ?: 1.5,
            { writer.set("$prefix.lineHeight", path + "lineHeight", JsonPrimitive(it)) },
            Modifier.weight(1f),
            min = 0.5,
            max = 4.0,
            suffix = "×",
            enabled = enabled,
        )
    }
    if (picking)
        FontPicker(fonts, family, onDismiss = { picking = false }) { font ->
            picking = false
            writer.write("$prefix.family", discrete = true) { data ->
                val withFamily =
                    data.with(listOf("metadata") + path + "fontFamily", JsonPrimitive(font.family))
                FontList.nextWeights(font, single)?.let {
                    withFamily.with(listOf("metadata") + path + "fontWeights", it.toJson())
                } ?: withFamily
            }
        }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FontPicker(
    fonts: List<FontEntry>,
    current: String,
    onDismiss: () -> Unit,
    onPick: (FontEntry) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val shown =
        remember(fonts, query) {
            fonts.filter { it.family.contains(query.trim(), ignoreCase = true) }
        }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text(stringResource(R.string.design_search_fonts)) },
            leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = 8.dp)) {
            items(shown, key = { it.family }) { font ->
                ListItem(
                    headlineContent = { Text(font.family) },
                    supportingContent = { Text(font.weights.joinToString(" ")) },
                    trailingContent = {
                        if (font.family == current) Icon(painterResource(R.drawable.ic_check), null)
                    },
                    modifier = Modifier.clickable { onPick(font) },
                )
            }
        }
    }
}

// Color -------------------------------------------------------------------------------------------

/** Eight accents, all readable on white (presets.ts `ACCENTS`). */
private val ACCENTS =
    listOf(
        R.string.design_accent_moss to "#3E6B4F",
        R.string.design_accent_ink to "#2F5A8A",
        R.string.design_accent_teal to "#1F6E73",
        R.string.design_accent_plum to "#6B3E6E",
        R.string.design_accent_rust to "#A0442A",
        R.string.design_accent_burgundy to "#8A2C3F",
        R.string.design_accent_ochre to "#7A5A12",
        R.string.design_accent_graphite to "#3B3F45",
    )

private val HEX = Regex("^#?([0-9a-fA-F]{6})$")

fun hexToRgba(hex: String): String {
    val value = HEX.find(hex.trim())?.groupValues?.get(1)?.toInt(16) ?: 0
    return "rgba(${(value shr 16) and 255}, ${(value shr 8) and 255}, ${value and 255}, 1)"
}

fun rgbaToHex(color: String?): String? {
    val match =
        Regex("rgba?\\(\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)", RegexOption.IGNORE_CASE)
            .find(color ?: return null)
            ?: return HEX.find(color.trim())?.let { "#" + it.groupValues[1].uppercase() }
    return "#" +
        match.groupValues.drop(1).joinToString("") { "%02X".format(it.toInt().coerceIn(0, 255)) }
}

private fun argb(hex: String) = hex.toColorInt()

private fun contrastOnWhite(hex: String) =
    ColorUtils.calculateContrast(argb(hex), android.graphics.Color.WHITE)

/** The same hue, darkened until it reads on white (at least 4.6:1). */
private fun darkenForWhite(hex: String): String {
    var channels =
        argb(hex).let {
            listOf((it shr 16) and 255, (it shr 8) and 255, it and 255).map(Int::toDouble)
        }
    repeat(40) {
        val candidate = "#" + channels.joinToString("") { "%02X".format(it.roundToInt()) }
        if (contrastOnWhite(candidate) >= 4.6) return candidate
        channels = channels.map { it * 0.93 }
    }
    return "#333333"
}

@Composable
private fun ColorGroup(metadata: JsonElement, writer: DesignWriter, enabled: Boolean) {
    val current = rgbaToHex(metadata.at("design", "colors", "primary").string) ?: "#000000"
    var typed by remember { mutableStateOf<String?>(null) }
    val hex = typed ?: current
    val valid = HEX.matches(hex.trim())
    val normalized = if (valid) "#" + hex.trim().removePrefix("#").uppercase() else current
    val ratio = contrastOnWhite(normalized)
    fun setAccent(next: String, discrete: Boolean = true) =
        writer.set(
            "accent",
            listOf("design", "colors", "primary"),
            JsonPrimitive(hexToRgba(next)),
            discrete,
        )

    PanelTitle(stringResource(R.string.design_accent))
    @OptIn(ExperimentalLayoutApi::class)
    FlowRow(
        Modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ACCENTS.forEach { (label, accent) ->
            val selected = accent == current
            val name = stringResource(label)
            Box(
                Modifier.size(48.dp)
                    .border(
                        if (selected) 3.dp else 0.dp,
                        if (selected) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                        CircleShape,
                    )
                    .selectable(selected, enabled, Role.RadioButton) {
                        typed = null
                        setAccent(accent)
                    }
                    .semantics { contentDescription = name }
                    .padding(5.dp)
                    .clip(CircleShape)
                    .background(Color(argb(accent))),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) Icon(painterResource(R.drawable.ic_check), null, tint = Color.White)
            }
        }
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(40.dp)
                .clip(MaterialTheme.shapes.small)
                .background(Color(argb(normalized)))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.small)
        )
        OutlinedTextField(
            value = hex,
            onValueChange = {
                typed = it
                if (HEX.matches(it.trim()))
                    setAccent("#" + it.trim().removePrefix("#"), discrete = false)
            },
            label = { Text(stringResource(R.string.design_custom_hex)) },
            singleLine = true,
            enabled = enabled,
            isError = !valid,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
            textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier.weight(1f),
        )
        Text(
            "%.1f:1".format(ratio),
            fontFamily = FontFamily.Monospace,
            color =
                if (valid && ratio < 4.5) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (valid && ratio < 4.5)
        Surface(
            color = MaterialTheme.colorScheme.errorContainer,
            shape = MaterialTheme.shapes.medium,
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.design_too_light),
                    style = MaterialTheme.typography.bodyMedium,
                )
                FilledTonalButton(
                    onClick = {
                        typed = null
                        setAccent(darkenForWhite(normalized))
                    },
                    enabled = enabled,
                ) {
                    Text(stringResource(R.string.design_darker))
                }
            }
        }
    Hint(stringResource(R.string.design_accent_hint))

    Expandable(stringResource(R.string.design_more_colors)) {
        ColorField(
            stringResource(R.string.design_text_color),
            metadata.at("design", "colors", "text").string,
            enabled,
        ) {
            writer.set("text", listOf("design", "colors", "text"), JsonPrimitive(hexToRgba(it)))
        }
        ColorField(
            stringResource(R.string.design_background_color),
            metadata.at("design", "colors", "background").string,
            enabled,
        ) {
            writer.set(
                "background",
                listOf("design", "colors", "background"),
                JsonPrimitive(hexToRgba(it)),
            )
        }
    }
}

@Composable
private fun ColorField(label: String, value: String?, enabled: Boolean, onHex: (String) -> Unit) {
    val current = rgbaToHex(value) ?: "#000000"
    var typed by remember { mutableStateOf<String?>(null) }
    val text = typed ?: current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(40.dp)
                .clip(MaterialTheme.shapes.small)
                .background(Color(argb(current)))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.small)
        )
        OutlinedTextField(
            value = text,
            onValueChange = {
                typed = it
                if (HEX.matches(it.trim())) onHex("#" + it.trim().removePrefix("#"))
            },
            label = { Text(label) },
            singleLine = true,
            enabled = enabled,
            isError = !HEX.matches(text.trim()),
            textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier.weight(1f),
        )
    }
}

// Page --------------------------------------------------------------------------------------------

/** Resume languages (apps/web/src/libs/locale.ts `localeMap`); names come from the platform. */
private val LOCALES =
    "af-ZA am-ET ar-SA az-AZ bg-BG bn-BD ca-ES cs-CZ da-DK de-DE el-GR en-US en-GB es-ES fa-IR fi-FI fr-FR he-IL hi-IN hu-HU id-ID it-IT ja-JP km-KH kn-IN ko-KR lt-LT lv-LV ml-IN mr-IN ms-MY ne-NP nl-NL no-NO or-IN pl-PL pt-BR pt-PT ro-RO ru-RU sk-SK sl-SI sq-AL sr-SP sv-SE ta-IN te-IN th-TH tr-TR uk-UA uz-UZ vi-VN zh-CN zh-TW zu-ZA"
        .split(" ")

private fun localeName(tag: String) = Locale.forLanguageTag(tag).getDisplayName(Locale.getDefault())

@OptIn(ExperimentalMaterial3Api::class)
// Level ------------------------------------------------------------------------------------------

private val LEVEL_TYPES =
    listOf(
        "hidden" to R.string.design_level_hidden,
        "circle" to R.string.design_level_circle,
        "square" to R.string.design_level_square,
        "rectangle" to R.string.design_level_rectangle,
        "rectangle-full" to R.string.design_level_rectangle_full,
        "progress-bar" to R.string.design_level_progress_bar,
        "icon" to R.string.design_level_icon,
    )

/** How skill and language levels show on the page (web Design → Level): type, and the icon for "Icon". */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LevelGroup(metadata: JsonElement, writer: DesignWriter, enabled: Boolean) {
    val type = metadata.at("design", "level", "type").string ?: "circle"
    var expanded by remember { mutableStateOf(false) }
    PanelTitle(stringResource(R.string.design_level))
    ExposedDropdownMenuBox(expanded, { if (enabled) expanded = it }) {
        OutlinedTextField(
            stringResource(LEVEL_TYPES.firstOrNull { it.first == type }?.second ?: R.string.design_level_circle),
            {},
            label = { Text(stringResource(R.string.design_level_type)) },
            readOnly = true,
            enabled = enabled,
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier =
                Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
        )
        ExposedDropdownMenu(expanded, { expanded = false }) {
            LEVEL_TYPES.forEach { (id, label) ->
                DropdownMenuItem(
                    text = { Text(stringResource(label)) },
                    onClick = {
                        writer.set("levelType", listOf("design", "level", "type"), JsonPrimitive(id), discrete = true)
                        expanded = false
                    },
                )
            }
        }
    }
    if (type == "icon")
        IconField(metadata.at("design", "level", "icon").string.orEmpty(), !enabled) {
            writer.set("levelIcon", listOf("design", "level", "icon"), JsonPrimitive(it))
        }
}

@Composable
private fun PageGroup(
    model: BuilderModel,
    metadata: JsonElement,
    writer: DesignWriter,
    enabled: Boolean,
    resume: Boolean,
) {
    val page = metadata.at("page") ?: JsonObject(emptyMap())
    val margins =
        MARGINS.entries
            .firstOrNull { (_, value) ->
                page.at("marginX").number == value.first &&
                    page.at("marginY").number == value.second
            }
            ?.key
    PanelTitle(stringResource(R.string.design_paper))
    ChoiceGroup(
        listOf(
            "letter" to stringResource(R.string.design_paper_letter),
            "a4" to "A4",
            "free-form" to stringResource(R.string.design_paper_free),
        ),
        page.at("format").string,
        { writer.set("format", listOf("page", "format"), JsonPrimitive(it), discrete = true) },
        enabled = enabled,
    )

    var languages by remember { mutableStateOf(false) }
    val locale = page.at("locale").string ?: "en-US"
    ExposedDropdownMenuBox(languages, { if (enabled) languages = it }) {
        OutlinedTextField(
            value = localeName(locale),
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            label = { Text(stringResource(R.string.design_language)) },
            supportingText = { Text(stringResource(R.string.design_language_hint)) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(languages) },
            modifier =
                Modifier.fillMaxWidth()
                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled),
        )
        ExposedDropdownMenu(languages, { languages = false }) {
            LOCALES.sortedBy { localeName(it) }
                .forEach { tag ->
                    DropdownMenuItem(
                        text = { Text(localeName(tag)) },
                        trailingIcon = { Text(tag, style = MaterialTheme.typography.labelSmall) },
                        onClick = {
                            languages = false
                            writer.set(
                                "locale",
                                listOf("page", "locale"),
                                JsonPrimitive(tag),
                                discrete = true,
                            )
                        },
                    )
                }
        }
    }

    PanelTitle(stringResource(R.string.design_margins))
    ChoiceGroup(
        listOf(
            "narrow" to stringResource(R.string.design_narrow),
            "normal" to stringResource(R.string.design_normal),
            "wide" to stringResource(R.string.design_wide),
        ),
        margins,
        { id ->
            val (x, y) = MARGINS.getValue(id)
            writer.write("margins", discrete = true) {
                it.with("metadata", "page", "marginX", value = x)
                    .with("metadata", "page", "marginY", value = y)
            }
        },
        enabled = enabled,
    )
    Column {
        SwitchRow(
            stringResource(R.string.design_icons),
            page.at("hideIcons").bool != true,
            {
                writer.set(
                    "icons",
                    listOf("page", "hideIcons"),
                    JsonPrimitive(!it),
                    discrete = true,
                )
            },
            description = stringResource(R.string.design_icons_hint),
            enabled = enabled,
        )
        SwitchRow(
            stringResource(R.string.design_underline),
            page.at("hideLinkUnderline").bool != true,
            {
                writer.set(
                    "underline",
                    listOf("page", "hideLinkUnderline"),
                    JsonPrimitive(!it),
                    discrete = true,
                )
            },
            enabled = enabled,
        )
    }

    Expandable(stringResource(R.string.design_more_page)) {
        listOf(
                Triple("marginX", R.string.design_margin_x, 100.0),
                Triple("marginY", R.string.design_margin_y, 100.0),
                Triple("gapX", R.string.design_gap_x, Double.MAX_VALUE),
                Triple("gapY", R.string.design_gap_y, Double.MAX_VALUE),
            )
            .chunked(2)
            .forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { (field, label, max) ->
                        NumberField(
                            stringResource(label),
                            page.at(field).number ?: 0.0,
                            { writer.set(field, listOf("page", field), JsonPrimitive(it)) },
                            Modifier.weight(1f),
                            max = max,
                            suffix = "pt",
                            enabled = enabled,
                        )
                    }
                }
            }
        SwitchRow(
            stringResource(R.string.design_hide_section_icons),
            page.at("hideSectionIcons").bool == true,
            {
                writer.set(
                    "sectionIcons",
                    listOf("page", "hideSectionIcons"),
                    JsonPrimitive(it),
                    discrete = true,
                )
            },
            enabled = enabled,
        )
        if (resume) {
            Text(
                stringResource(R.string.design_date_format),
                style = MaterialTheme.typography.labelLarge,
            )
            ChoiceGroup(
                listOf(
                    "short" to "Mar 2022",
                    "long" to "March 2022",
                    "numeric" to "03/2022",
                    "iso" to "2022-03",
                ),
                page.at("dateFormat").string ?: "short",
                {
                    writer.set(
                        "dateFormat",
                        listOf("page", "dateFormat"),
                        JsonPrimitive(it),
                        discrete = true,
                    )
                },
                enabled = enabled,
            )
            ResetDesign(model, enabled)
        }
    }
}

/**
 * Resets the look (type, colours, spacing) to the defaults; paper, language, layout and CSS stay.
 */
@Composable
private fun ResetDesign(model: BuilderModel, enabled: Boolean) {
    val scope = rememberCoroutineScope()
    val undo = rememberUndo()
    val done = stringResource(R.string.design_reset_done)
    OutlinedButton(
        onClick = {
            scope.launch {
                val defaults =
                    model.core("resume.defaults", JsonObject(emptyMap())).at("metadata")
                        ?: return@launch
                model.store.update(newStep = true) { data ->
                    var next =
                        data
                            .with(listOf("metadata", "typography"), defaults.at("typography")!!)
                            .with(listOf("metadata", "design"), defaults.at("design")!!)
                            .with(
                                listOf("metadata", "layout", "sidebarWidth"),
                                defaults.at("layout", "sidebarWidth")!!,
                            )
                    for (field in
                        listOf(
                            "gapX",
                            "gapY",
                            "marginX",
                            "marginY",
                            "hideIcons",
                            "hideLinkUnderline",
                            "hideSectionIcons",
                        )) defaults.at("page", field)?.let {
                        next = next.with(listOf("metadata", "page", field), it)
                    }
                    next
                }
                undo(done, model.store::undo)
            }
        },
        enabled = enabled,
    ) {
        Icon(painterResource(R.drawable.ic_restart_alt), null)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.design_reset))
    }
}

// Layout ------------------------------------------------------------------------------------------

/** A section prints when it has a visible entry with a title (layout/visibility.ts). */
private fun visibleSection(data: JsonElement, id: String): Boolean {
    if (id == "summary")
        return data.at("summary", "hidden").bool != true &&
            !data.at("summary", "content").string.isNullOrBlank()
    val section = sectionObject(data, id) ?: return false
    if (section.at("hidden").bool == true) return false
    val field = ENTRY_TITLE_FIELDS[sectionType(data, id)]
    return (section.at("items") as? JsonArray).orEmpty().any { item ->
        item.at("hidden").bool != true && (field == null || !item.at(field).string.isNullOrBlank())
    }
}

@Composable
private fun sectionTitle(data: JsonElement, id: String): String {
    val title = sectionObject(data, id)?.at("title").string
    if (!title.isNullOrBlank()) return title
    return sectionTypeName(sectionType(data, id) ?: id) ?: id
}

@Composable
fun sectionTypeName(type: String): String? = SECTION_NAMES[type]?.let { stringResource(it) }

private val SECTION_NAMES =
    mapOf(
        "summary" to R.string.section_summary,
        "profiles" to R.string.section_profiles,
        "experience" to R.string.section_experience,
        "education" to R.string.section_education,
        "projects" to R.string.section_projects,
        "skills" to R.string.section_skills,
        "languages" to R.string.section_languages,
        "interests" to R.string.section_interests,
        "awards" to R.string.section_awards,
        "certifications" to R.string.section_certifications,
        "publications" to R.string.section_publications,
        "volunteer" to R.string.section_volunteer,
        "references" to R.string.section_references,
        "cover-letter" to R.string.section_cover_letter,
    )

private fun JsonElement.pages() = (at("metadata", "layout", "pages") as? JsonArray).orEmpty()

private fun JsonElement.withPages(pages: List<JsonElement>) =
    with(listOf("metadata", "layout", "pages"), JsonArray(pages))

private fun JsonElement.withColumn(page: Int, column: String, ids: List<String>) =
    with(listOf("metadata", "layout", "pages", "$page", column), ids.toJson())

@Composable
private fun LayoutGroup(model: BuilderModel, data: JsonElement, enabled: Boolean) {
    val template = data.at("metadata", "template").string
    val oneColumn = TEMPLATES[template]?.columns == 1
    val pages = data.pages()
    Hint(stringResource(R.string.design_layout_hint))
    pages.forEachIndexed { index, page ->
        val fullWidth = page.at("fullWidth").bool == true
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(vertical = 8.dp)) {
                Row(
                    Modifier.padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.design_page_number, index + 1),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    if (pages.size > 1)
                        TextButton(
                            onClick = {
                                model.store.update(newStep = true) { data ->
                                    val all = data.pages()
                                    val target = if (index == 0) 1 else 0
                                    val removed = all[index]
                                    val merged = all.mapIndexed { i, other ->
                                        if (i != target) other
                                        else
                                            other
                                                .with(
                                                    listOf("main"),
                                                    (other.at("main").strings +
                                                            removed.at("main").strings)
                                                        .toJson(),
                                                )
                                                .with(
                                                    listOf("sidebar"),
                                                    (other.at("sidebar").strings +
                                                            removed.at("sidebar").strings)
                                                        .toJson(),
                                                )
                                    }
                                    data.withPages(merged.filterIndexed { i, _ -> i != index })
                                }
                            },
                            enabled = enabled,
                        ) {
                            Text(stringResource(R.string.design_delete_page))
                        }
                }
                SwitchRow(
                    stringResource(R.string.design_full_width),
                    fullWidth,
                    { on ->
                        model.store.update(newStep = true) { data ->
                            val current = data.pages()[index]
                            var next = current.with(listOf("fullWidth"), JsonPrimitive(on))
                            if (on)
                                next =
                                    next
                                        .with(
                                            listOf("main"),
                                            (current.at("main").strings +
                                                    current.at("sidebar").strings)
                                                .toJson(),
                                        )
                                        .with(listOf("sidebar"), JsonArray(emptyList()))
                            data.with(listOf("metadata", "layout", "pages", "$index"), next)
                        }
                    },
                    enabled = enabled,
                )
                LayoutColumn(
                    model,
                    data,
                    index,
                    "main",
                    if (oneColumn) null else stringResource(R.string.design_main),
                    enabled,
                    pages.size,
                    oneColumn,
                )
                // One-column templates print sidebar sections after the main ones; they stay
                // listed.
                if (!fullWidth)
                    LayoutColumn(
                        model,
                        data,
                        index,
                        "sidebar",
                        if (oneColumn) null else stringResource(R.string.design_sidebar),
                        enabled,
                        pages.size,
                        oneColumn,
                    )
            }
        }
    }
    FilledTonalButton(
        onClick = {
            model.store.update(newStep = true) { data ->
                data.withPages(
                    data.pages() +
                        buildJsonObject {
                            put("fullWidth", false)
                            put("main", JsonArray(emptyList()))
                            put("sidebar", JsonArray(emptyList()))
                        }
                )
            }
        },
        enabled = enabled,
    ) {
        Icon(painterResource(R.drawable.ic_add), null)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.design_add_page))
    }
}

/** One column of a page: drag to reorder; the menu moves a section to another column or page. */
@Composable
private fun LayoutColumn(
    model: BuilderModel,
    data: JsonElement,
    page: Int,
    column: String,
    label: String?,
    enabled: Boolean,
    pageCount: Int,
    oneColumn: Boolean,
) {
    val haptics = LocalHapticFeedback.current
    val all = data.pages().getOrNull(page)?.at(column).strings
    val visible = all.filter { visibleSection(data, it) }
    label?.let {
        Text(
            it,
            Modifier.padding(start = 16.dp, top = 8.dp),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (visible.isEmpty())
        Hint(
            stringResource(R.string.design_column_empty),
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
    fun reorder(from: String, to: String) {
        model.store.update(newStep = true) { current ->
            val ids = current.pages()[page].at(column).strings.toMutableList()
            val target = ids.indexOf(to)
            if (!ids.remove(from) || target == -1) current
            else current.withColumn(page, column, ids.apply { add(target, from) })
        }
    }
    fun moveTo(id: String, toPage: Int?, toColumn: String) {
        model.store.update(newStep = true) { current ->
            val without =
                current.withColumn(page, column, current.pages()[page].at(column).strings - id)
            if (toPage == null)
                without.withPages(
                    without.pages() +
                        buildJsonObject {
                            put("fullWidth", false)
                            put("main", listOf(id).toJson())
                            put("sidebar", JsonArray(emptyList()))
                        }
                )
            else
                without.withColumn(
                    toPage,
                    toColumn,
                    without.pages()[toPage].at(toColumn).strings + id,
                )
        }
    }
    ReorderableColumn(
        list = visible,
        onSettle = { from, to -> if (from != to) reorder(visible[from], visible[to]) },
        onMove = { haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick) },
    ) { index, id, dragging ->
        key(id) {
            ReorderableItem {
                val title = sectionTitle(data, id)
                var menu by remember { mutableStateOf(false) }
                val up = stringResource(R.string.design_move_up)
                val down = stringResource(R.string.design_move_down)
                Surface(
                    tonalElevation = if (dragging) 6.dp else 0.dp,
                    shadowElevation = if (dragging) 6.dp else 0.dp,
                    modifier =
                        Modifier.semantics {
                            customActions =
                                listOfNotNull(
                                    if (index > 0)
                                        CustomAccessibilityAction(up) {
                                            reorder(id, visible[index - 1])
                                            true
                                        }
                                    else null,
                                    if (index < visible.lastIndex)
                                        CustomAccessibilityAction(down) {
                                            reorder(id, visible[index + 1])
                                            true
                                        }
                                    else null,
                                )
                        },
                ) {
                    ListItem(
                        leadingContent = {
                            Icon(
                                painterResource(R.drawable.ic_drag_indicator),
                                stringResource(R.string.design_drag, title),
                                Modifier.draggableHandle(
                                    enabled = enabled,
                                    onDragStarted = {
                                        haptics.performHapticFeedback(
                                            HapticFeedbackType.GestureThresholdActivate
                                        )
                                    },
                                    onDragStopped = {
                                        haptics.performHapticFeedback(HapticFeedbackType.GestureEnd)
                                    },
                                ),
                            )
                        },
                        headlineContent = {
                            Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        },
                        trailingContent = {
                            Box {
                                IconButton(onClick = { menu = true }, enabled = enabled) {
                                    Icon(
                                        painterResource(R.drawable.ic_more),
                                        stringResource(R.string.design_move_to, title),
                                    )
                                }
                                DropdownMenu(menu, { menu = false }) {
                                    repeat(pageCount) { target ->
                                        val targetPage = data.pages()[target]
                                        listOf("main", "sidebar").forEach { targetColumn ->
                                            val hidden =
                                                targetColumn == "sidebar" &&
                                                    (oneColumn ||
                                                        targetPage.at("fullWidth").bool == true)
                                            if (
                                                !hidden &&
                                                    !(target == page && targetColumn == column)
                                            )
                                                DropdownMenuItem(
                                                    text = {
                                                        Text(
                                                            stringResource(
                                                                if (targetColumn == "main")
                                                                    R.string.design_move_page_main
                                                                else
                                                                    R.string
                                                                        .design_move_page_sidebar,
                                                                target + 1,
                                                            )
                                                        )
                                                    },
                                                    onClick = {
                                                        menu = false
                                                        moveTo(id, target, targetColumn)
                                                    },
                                                )
                                        }
                                    }
                                    DropdownMenuItem(
                                        text = {
                                            Text(stringResource(R.string.design_move_new_page))
                                        },
                                        leadingIcon = {
                                            Icon(painterResource(R.drawable.ic_add), null)
                                        },
                                        onClick = {
                                            menu = false
                                            moveTo(id, null, "main")
                                        },
                                    )
                                    sectionPath(data, id)?.let { path ->
                                        HorizontalDivider()
                                        SectionBreakItem(model, data, path, "keepTogether", R.string.write_label_keeptogether)
                                        Hint(
                                            stringResource(R.string.design_keep_together_hint),
                                            Modifier.padding(horizontal = 16.dp),
                                        )
                                        SectionBreakItem(model, data, path, "startOnNewPage", R.string.write_label_startonnewpage)
                                    }
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}

/** Where a section's settings live: the summary, a built-in section or a custom section. */
private fun sectionPath(data: JsonElement, id: String): List<String>? =
    when {
        id == "summary" -> listOf("summary")
        data.at("sections", id) != null -> listOf("sections", id)
        else ->
            (data.at("customSections") as? JsonArray)
                ?.indexOfFirst { it.at("id").string == id }
                ?.takeIf { it >= 0 }
                ?.let { listOf("customSections", "$it") }
    }

/** Web Layout's per-section page breaks: keep together, start on a new page. */
@Composable
private fun SectionBreakItem(model: BuilderModel, data: JsonElement, path: List<String>, field: String, label: Int) {
    val checked = data.at(path + field).bool == true
    DropdownMenuItem(
        text = { Text(stringResource(label)) },
        leadingIcon = { Checkbox(checked, null) },
        onClick = {
            model.store.update(newStep = true) { it.with(path + field, JsonPrimitive(!checked)) }
        },
    )
}

// Custom styles -----------------------------------------------------------------------------------

private class Diagnostic(val message: String, val line: Int?)

@Composable
private fun StylesGroup(model: BuilderModel, metadata: JsonElement, enabled: Boolean) {
    val context = LocalContext.current
    val validationFailed = stringResource(R.string.rich2_css_validation_failed)
    val source = metadata.at("stylesheet", "source")
    val version = source.at("languageVersion").number?.toInt() ?: 1
    // Stylesheets saved with a leading `@version 1;` don't show it; the first edit drops it.
    val text =
        source
            .at("text")
            .string
            .orEmpty()
            .replace(Regex("^\\s*@version\\s+\\d+\\s*;[ \\t]*\\r?\\n?"), "")
    var diagnostics by remember { mutableStateOf<List<Diagnostic>>(emptyList()) }
    LaunchedEffect(text, version) {
        delay(180)
        diagnostics =
            runCatching {
                    val result =
                        model.core(
                            "stylesheet.compile",
                            buildJsonObject {
                                put("languageVersion", version)
                                put("text", text)
                            },
                        )
                    (result.at("diagnostics") as? JsonArray)
                        .orEmpty()
                        .filter { it.at("severity").string == "error" }
                        .map {
                            Diagnostic(
                                it.at("message").string.orEmpty(),
                                it.at("range", "start", "line").number?.toInt(),
                            )
                        }
                }
                .getOrElse { failure ->
                    if (failure is CancellationException) throw failure
                    listOf(Diagnostic(validationFailed, null))
                }
    }
    PanelTitle(stringResource(R.string.design_styles_title))
    StylesheetEditor(
        text = text,
        data = model.store.state.value.document.at("data") ?: JsonNull,
        enabled = enabled,
        hasErrors = diagnostics.isNotEmpty(),
        onChange = { next ->
            model.store.update("design.stylesheet") {
                it.with(listOf("metadata", "stylesheet"), buildJsonObject {
                    put("mode", "semantic")
                    putJsonObject("source") { put("languageVersion", version); put("text", next) }
                })
            }
        },
        validate = { snapshot ->
            val result = model.core("stylesheet.compile", buildJsonObject { put("languageVersion", version); put("text", snapshot) })
            result.at("fatal").bool != true && (result.at("diagnostics") as? JsonArray).orEmpty().none { it.at("severity").string == "error" }
        },
    )
    if (diagnostics.isNotEmpty())
        Surface(
            color = MaterialTheme.colorScheme.errorContainer,
            shape = MaterialTheme.shapes.medium,
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(R.string.design_styles_errors),
                    style = MaterialTheme.typography.bodyMedium,
                )
                diagnostics.forEach { diagnostic ->
                    Text(
                        diagnostic.line?.let {
                            stringResource(R.string.design_styles_line, it, diagnostic.message)
                        } ?: diagnostic.message,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    Hint(stringResource(R.string.design_styles_hint))
    TextButton(
        onClick = {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, "https://docs.rxresu.me/applying-custom-styles".toUri())
            )
        }
    ) {
        Text(stringResource(R.string.design_styles_guide))
    }
}

// Notes -------------------------------------------------------------------------------------------

@Composable
private fun NotesGroup(model: BuilderModel, metadata: JsonElement, enabled: Boolean) {
    PanelTitle(stringResource(R.string.design_notes))
    Hint(stringResource(R.string.design_notes_hint))
    PlainTextEditor(
        html = metadata.at("notes").string.orEmpty(),
        label = stringResource(R.string.design_notes),
        enabled = enabled,
        onHtml = { html ->
            model.store.update("metadata.notes") { it.with("metadata", "notes", value = html) }
        },
    )
    Hint(stringResource(R.string.design_notes_example))
}
