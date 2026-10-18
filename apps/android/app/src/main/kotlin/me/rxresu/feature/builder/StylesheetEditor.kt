package me.rxresu.feature.builder

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import me.rxresu.R
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import me.rxresu.core.*
import me.rxresu.core.stylesheet.StylesheetEditing

/** Stock editor owns selection and IME. Menus explicitly insert completions and exact document selectors. */
@Composable
internal fun StylesheetEditor(
    text: String,
    data: JsonElement,
    enabled: Boolean,
    hasErrors: Boolean,
    onChange: (String) -> Unit,
    validate: suspend (String) -> Boolean,
) {
    var value by remember { mutableStateOf(TextFieldValue(text)) }
    // Undo/conflict replacement must replace this local selection model too.
    LaunchedEffect(text) { if (text != value.text) value = TextFieldValue(text) }
    var menu by remember { mutableStateOf<String?>(null) }
    var colour by remember { mutableStateOf("#2563eb") }
    var failure by remember { mutableStateOf<String?>(null) }
    var formatting by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val fixErrors = stringResource(R.string.rich2_css_fix_errors)
    val validationFailed = stringResource(R.string.rich2_css_validation_failed)
    val header = stringResource(R.string.rich2_css_header)
    fun replace(start: Int, end: Int, insert: String) {
        val next = value.text.replaceRange(start, end, insert)
        value = TextFieldValue(next, TextRange(start + insert.length))
        onChange(next)
    }
    OutlinedTextField(
        value = value,
        onValueChange = { next -> value = next; if (next.text != text) onChange(next.text) },
        label = { Text(stringResource(R.string.rich2_css_label)) },
        readOnly = !enabled,
        minLines = 10,
        isError = hasErrors,
        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, capitalization = KeyboardCapitalization.None),
        modifier = Modifier.fillMaxWidth(),
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box {
            TextButton(enabled = enabled, onClick = { menu = "target" }) { Text(stringResource(R.string.rich2_css_target)) }
            DropdownMenu(menu == "target", { menu = null }) {
                stylesheetTargets(data, header).forEach { (label, selector) ->
                    DropdownMenuItem(text = { Column { Text(label); Text(selector, style = MaterialTheme.typography.bodySmall) } }, onClick = {
                        val existing = value.text.indexOf("$selector {")
                        if (existing >= 0) value = value.copy(selection = TextRange(existing + selector.length + 2))
                        else {
                            val block = (if (value.text.isEmpty()) "" else "\n\n") + "$selector {\n\t\n}\n"
                            replace(value.text.length, value.text.length, block)
                            value = value.copy(selection = TextRange(value.text.length - 3))
                        }
                        menu = null
                    })
                }
            }
        }
        Box {
            TextButton(enabled = enabled, onClick = { menu = "complete" }) { Text(stringResource(R.string.rich2_css_complete)) }
            DropdownMenu(menu == "complete", { menu = null }) {
                StylesheetEditing.completions(value.text, value.selection.end).forEach { label ->
                    DropdownMenuItem(text = { Text(label) }, onClick = {
                        replace(StylesheetEditing.completionStart(value.text, value.selection.end), value.selection.end, label)
                        menu = null
                    })
                }
            }
        }
        TextButton(enabled = enabled && !formatting, onClick = {
            val snapshot = value.text
            formatting = true
            scope.launch {
                try {
                    val formatted = if (validate(snapshot)) StylesheetEditing.format(snapshot) else null
                    if (formatted == null) failure = fixErrors
                    else if (value.text == snapshot) {
                        value = TextFieldValue(formatted); onChange(formatted); failure = null
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { failure = validationFailed }
                finally { formatting = false }
            }
        }) { Text(stringResource(R.string.rich2_css_format)) }
    }
    OutlinedTextField(value = colour, onValueChange = { colour = it }, enabled = enabled,
        label = { Text(stringResource(R.string.rich2_css_colour)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
    TextButton(enabled = enabled && colour.matches(Regex("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?")), onClick = {
        replace(value.selection.min, value.selection.max, colour)
    }) { Text(stringResource(R.string.rich2_css_insert_colour)) }
    Text(stringResource(R.string.rich2_css_hint), style = MaterialTheme.typography.bodySmall)
    failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}

private fun stylesheetTargets(data: JsonElement, header: String): List<Pair<String, String>> = buildList {
    add(header to "header")
    fun section(id: String, value: JsonElement) {
        val label = value.at("title").string?.takeIf { it.isNotEmpty() } ?: id
        val selector = StylesheetEditing.selector("section", id)
        add(label to selector)
        (value.at("items") as? JsonArray).orEmpty().forEach { item ->
            val itemId = item.at("id").string ?: return@forEach
            val name = listOf("name", "company", "school", "title", "network", "language").mapNotNull { item.at(it).string }.firstOrNull { it.isNotEmpty() } ?: itemId
            add("$label › $name" to "$selector ${StylesheetEditing.selector("item", itemId)}")
        }
    }
    data.at("summary")?.let { section("summary", it) }
    (data.at("sections") as? JsonObject)?.toSortedMap()?.forEach { (id, value) -> section(id, value) }
    (data.at("customSections") as? JsonArray).orEmpty().forEach { custom -> custom.at("id").string?.let { section(it, custom) } }
}
