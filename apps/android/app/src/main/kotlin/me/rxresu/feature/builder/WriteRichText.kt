package me.rxresu.feature.builder

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.mohamedrejeb.richeditor.model.HeadingStyle
import com.mohamedrejeb.richeditor.ui.material3.OutlinedRichTextEditor
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import me.rxresu.R
import me.rxresu.core.richtext.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WriteRichText(
    model: BuilderModel,
    path: List<String>,
    html: String,
    locked: Boolean,
    label: String,
) {
    var imported by remember(path) { mutableStateOf<RichTextImport?>(null) }
    var produced by remember(path) { mutableStateOf(html) }
    var failure by remember(path) { mutableStateOf<String?>(null) }
    var command by remember(path) { mutableIntStateOf(0) }
    var improve by remember { mutableStateOf(false) }
    val saveFailed = stringResource(R.string.bw_rich_save_failed)
    // Local emissions don't replace the editor (or selection). Undo/conflict replacement does.
    LaunchedEffect(path, html) {
        if (imported == null || html != produced) {
            imported = null
            val result = withContext(Dispatchers.Default) { RichTextHtml.fromHtml(html) }
            produced = html
            imported = result
        }
    }
    val field = imported
    LaunchedEffect(field, locked) {
        if (field !is RichTextImport.Editable || locked) return@LaunchedEffect
        snapshotFlow { field.state.annotatedString to command }
            .collectLatest {
                // Copy is on main, export is off-main. Never share mutable mounted state with
                // worker.
                val snapshot = field.snapshotForSave()
                model.saveRichText(path, snapshot) { result ->
                    result
                        .onSuccess {
                            produced = it
                            failure = null
                        }
                        .onFailure {
                            failure =
                                it.message
                                    ?: saveFailed
                        }
                }
            }
    }
    Text(label, style = MaterialTheme.typography.titleMedium)
    when (field) {
        null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        is RichTextImport.ReadOnly ->
            OutlinedCard {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.bw_rich_read_only), style = MaterialTheme.typography.titleSmall)
                    Text(field.reasons.joinToString("\n"))
                    Text(stringResource(R.string.bw_rich_preserved))
                }
            }
        is RichTextImport.Editable -> {
            SideEffect { field.state.config.richClipboardEnabled = false }
            OutlinedRichTextEditor(
                state = field.state,
                readOnly = locked,
                label = { Text(label) },
                modifier = Modifier.writeFieldFocus(model, path).fillMaxWidth(),
                minLines = 4,
            )
            // Bottom bar belongs to this field. Stock buttons retain accessible names at large
            // type.
            BottomAppBar {
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    fun act(action: () -> Unit) {
                        action()
                        command++
                    }
                    listOf(
                            stringResource(R.string.bw_rich_bold) to
                                {
                                    field.state.toggleSpanStyle(
                                        SpanStyle(fontWeight = FontWeight.Bold)
                                    )
                                },
                            stringResource(R.string.bw_rich_italic) to
                                {
                                    field.state.toggleSpanStyle(
                                        SpanStyle(fontStyle = FontStyle.Italic)
                                    )
                                },
                            stringResource(R.string.bw_rich_underline) to
                                {
                                    field.state.toggleSpanStyle(
                                        SpanStyle(textDecoration = TextDecoration.Underline)
                                    )
                                },
                            stringResource(R.string.bw_rich_strike) to
                                {
                                    field.state.toggleSpanStyle(
                                        SpanStyle(textDecoration = TextDecoration.LineThrough)
                                    )
                                },
                            stringResource(R.string.bw_rich_code) to { field.state.toggleCodeSpan() },
                            stringResource(R.string.bw_rich_bullets) to { field.state.toggleUnorderedList() },
                            stringResource(R.string.bw_rich_numbers) to { field.state.toggleOrderedList() },
                            stringResource(R.string.bw_rich_indent) to { field.state.increaseListLevel() },
                            stringResource(R.string.bw_rich_outdent) to { field.state.decreaseListLevel() },
                        )
                        .forEach { (title, action) ->
                            TextButton(enabled = !locked, onClick = { act(action) }) { Text(title) }
                        }
                    var more by remember { mutableStateOf(false) }
                    Box {
                        TextButton(enabled = !locked, onClick = { more = true }) {
                            Text(stringResource(R.string.write_1b8593617e))
                        }
                        DropdownMenu(more, { more = false }) {
                            listOf(
                                    HeadingStyle.Normal,
                                    HeadingStyle.H1,
                                    HeadingStyle.H2,
                                    HeadingStyle.H3,
                                )
                                .forEach { heading ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                if (heading == HeadingStyle.Normal)
                                                    stringResource(R.string.bw_rich_paragraph)
                                                else
                                                    stringResource(
                                                        R.string.bw_rich_heading,
                                                        heading.level,
                                                    )
                                            )
                                        },
                                        onClick = {
                                            act { field.state.setHeadingStyle(heading) }
                                            more = false
                                        },
                                    )
                                }
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.write_8d48d1f9e7)) },
                                onClick = {
                                    act { field.state.removeLink() }
                                    more = false
                                },
                            )
                            listOf(
                                    stringResource(R.string.bw_rich_left) to TextAlign.Left,
                                    stringResource(R.string.bw_rich_center) to TextAlign.Center,
                                    stringResource(R.string.bw_rich_right) to TextAlign.Right,
                                    stringResource(R.string.bw_rich_justify) to TextAlign.Justify,
                                )
                                .forEach { (title, align) ->
                                    DropdownMenuItem(
                                        text = { Text(title) },
                                        onClick = {
                                            act {
                                                field.state.addParagraphStyle(
                                                    ParagraphStyle(textAlign = align)
                                                )
                                            }
                                            more = false
                                        },
                                    )
                                }
                            // These literal colors are document-format values from the web palette.
                            listOf(
                                    stringResource(R.string.bw_rich_red) to 0xffdc2626,
                                    stringResource(R.string.bw_rich_orange) to 0xffea580c,
                                    stringResource(R.string.bw_rich_green) to 0xff16a34a,
                                    stringResource(R.string.bw_rich_blue) to 0xff2563eb,
                                    stringResource(R.string.bw_rich_purple) to 0xff9333ea,
                                    stringResource(R.string.bw_rich_grey) to 0xff6b7280,
                                )
                                .forEach { (title, color) ->
                                    DropdownMenuItem(
                                        text = { Text(title) },
                                        onClick = {
                                            act {
                                                field.state.addSpanStyle(
                                                    SpanStyle(color = Color(color))
                                                )
                                            }
                                            more = false
                                        },
                                    )
                                }
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.write_e1da9275bc)) },
                                onClick = {
                                    act {
                                        field.state.toggleSpanStyle(
                                            SpanStyle(background = Color.Yellow)
                                        )
                                    }
                                    more = false
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.write_bae451f8fe)) },
                                onClick = {
                                    act { field.state.clearSpanStyles() }
                                    more = false
                                },
                            )
                        }
                    }
                    var link by remember { mutableStateOf(false) }
                    TextButton(enabled = !locked, onClick = { link = true }) {
                        Text(stringResource(R.string.write_d0517071aa))
                    }
                    if (link) {
                        var address by remember { mutableStateOf("") }
                        var text by remember { mutableStateOf("") }
                        AlertDialog(
                            onDismissRequest = { link = false },
                            title = { Text(stringResource(R.string.write_538b47ced8)) },
                            text = {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    WriteText(stringResource(R.string.bw_rich_link_text), text, false, { text = it })
                                    WriteText(
                                        stringResource(R.string.bw_rich_link_address),
                                        address,
                                        false,
                                        { address = it },
                                        field = "url",
                                    )
                                }
                            },
                            confirmButton = {
                                TextButton(
                                    enabled = text.isNotBlank() && safeEditorLink(address),
                                    onClick = {
                                        act { field.state.addLink(text, address) }
                                        link = false
                                    },
                                ) {
                                    Text(stringResource(R.string.write_61cc55aa04))
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { link = false }) {
                                    Text(stringResource(R.string.write_77dfd2135f))
                                }
                            },
                        )
                    }
                }
            }
        }
    }
    failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    TextButton(enabled = !locked, onClick = { improve = true }) {
        Text(stringResource(R.string.write_a911f9eac3))
    }
    if (improve)
        me.rxresu.feature.assistant.ImproveSheet(model, path, html, label) { improve = false }
}

private fun safeEditorLink(value: String) = runCatching {
    val uri = java.net.URI(value)
    !value.any { it.isWhitespace() || it.code < 32 } &&
        uri.scheme in listOf("http", "https", "mailto", "tel")
}
    .getOrDefault(false)
