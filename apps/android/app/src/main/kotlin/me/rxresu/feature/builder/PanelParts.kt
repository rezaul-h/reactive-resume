@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package me.rxresu.feature.builder

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.rxresu.R

/** Snackbars from panels (Undo after one-step changes, failures). */
val LocalBuilderSnackbar = staticCompositionLocalOf { SnackbarHostState() }

/** A scrolling panel body that clears the floating toolbar. */
@Composable
fun PanelColumn(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(16.dp)
            .padding(bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        content = content,
    )
}

@Composable
fun PanelTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.semantics { heading() },
        style = MaterialTheme.typography.titleMedium,
    )
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** A labelled switch whose whole row toggles it. */
@Composable
fun SwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    enabled: Boolean = true,
) {
    ListItem(
        headlineContent = { Text(label) },
        supportingContent = description?.let { { Text(it) } },
        trailingContent = { Switch(checked = checked, onCheckedChange = null, enabled = enabled) },
        colors =
            ListItemDefaults.colors(
                containerColor = androidx.compose.ui.graphics.Color.Transparent
            ),
        modifier =
            modifier.toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            ),
    )
}

/** Connected toggle buttons for one choice out of a few (Expressive button group). */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun <T> ChoiceGroup(
    options: List<Pair<T, String>>,
    selected: T?,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (LocalDensity.current.fontScale >= 1.5f) {
        FlowRow(
            modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { (value, label) ->
                FilterChip(
                    selected = value == selected,
                    onClick = { onSelect(value) },
                    enabled = enabled,
                    modifier = Modifier.semantics { role = Role.RadioButton },
                    label = { Text(label) },
                )
            }
        }
        return
    }
    Row(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        options.forEachIndexed { index, (value, label) ->
            ToggleButton(
                checked = value == selected,
                onCheckedChange = { onSelect(value) },
                enabled = enabled,
                shapes =
                    when (index) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    },
                modifier = Modifier.weight(1f).semantics { role = Role.RadioButton },
            ) {
                Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** A number typed in a field; written only when it parses and is in range. */
@Composable
fun NumberField(
    label: String,
    value: Double,
    onValue: (Double) -> Unit,
    modifier: Modifier = Modifier,
    min: Double = 0.0,
    max: Double = Double.MAX_VALUE,
    suffix: String? = null,
    enabled: Boolean = true,
) {
    fun format(number: Double) =
        if (number == Math.floor(number)) number.toLong().toString() else number.toString()
    var text by remember { mutableStateOf(format(value)) }
    // Undo and server updates move the value; the field follows unless it holds what's typed.
    if (text.toDoubleOrNull() != value && text.toDoubleOrNull()?.let { it in min..max } != false)
        text = format(value)
    val number = text.toDoubleOrNull()
    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it
            it.toDoubleOrNull()?.takeIf { parsed -> parsed in min..max }?.let(onValue)
        },
        label = { Text(label) },
        suffix = suffix?.let { { Text(it) } },
        isError = number == null || number !in min..max,
        enabled = enabled,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier,
    )
}

/** A collapsible group ("More options", Advanced). */
@Composable
fun Expandable(
    title: String,
    modifier: Modifier = Modifier,
    initiallyOpen: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(initiallyOpen) }
    Column(modifier) {
        ListItem(
            headlineContent = { Text(title, style = MaterialTheme.typography.titleSmall) },
            trailingContent = {
                Icon(
                    painterResource(R.drawable.ic_expand_more),
                    null,
                    Modifier.rotate(if (open) 180f else 0f),
                )
            },
            colors =
                ListItemDefaults.colors(
                    containerColor = androidx.compose.ui.graphics.Color.Transparent
                ),
            modifier = Modifier.toggleable(open, role = Role.Button) { open = it },
        )
        AnimatedVisibility(open) {
            Column(
                Modifier.padding(top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content,
            )
        }
    }
}

/** A read-only notice with an icon (offline, locked, coming soon). */
@Composable
fun Notice(text: String, modifier: Modifier = Modifier, icon: Int = R.drawable.ic_error) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(12.dp).semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(icon), null)
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Shows [message] with Undo, which takes back the last step. */
fun undoSnackbar(
    scope: kotlinx.coroutines.CoroutineScope,
    snackbar: SnackbarHostState,
    message: String,
    undoLabel: String,
    undo: () -> Unit,
) {
    scope.launch {
        snackbar.currentSnackbarData?.dismiss()
        if (
            snackbar.showSnackbar(message, undoLabel, duration = SnackbarDuration.Short) ==
                SnackbarResult.ActionPerformed
        )
            undo()
    }
}

@Composable
fun rememberUndo(): (String, () -> Unit) -> Unit {
    val scope = rememberCoroutineScope()
    val snackbar = LocalBuilderSnackbar.current
    val undoLabel = stringResource(R.string.builder_undo)
    return { message, undo -> undoSnackbar(scope, snackbar, message, undoLabel, undo) }
}

/**
 * Rich text (letter body, notes) as plain paragraphs. Text with formatting the plain editor can't
 * keep is shown read-only with a notice, so editing never strips it.
 */
@Composable
fun PlainTextEditor(
    html: String,
    label: String,
    enabled: Boolean,
    onHtml: (String) -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    minLines: Int = 6,
) {
    var text by remember { mutableStateOf(me.rxresu.core.PlainText.fromHtml(html)) }
    var produced by remember { mutableStateOf(html) }
    // Undo, conflicts and server updates replace the content; the editor's own typing doesn't.
    if (html != produced) {
        produced = html
        text = me.rxresu.core.PlainText.fromHtml(html)
    }
    if (!me.rxresu.core.PlainText.editable(html)) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Notice(stringResource(R.string.builder_formatting_soon), icon = R.drawable.ic_edit_note)
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(AnnotatedString.fromHtml(html), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        return
    }
    OutlinedTextField(
        value = text,
        onValueChange = { value ->
            text = value
            val next = me.rxresu.core.PlainText.toHtml(value)
            produced = next
            onHtml(next)
        },
        label = { Text(label) },
        supportingText = supporting?.let { { Text(it) } },
        readOnly = !enabled,
        minLines = minLines,
        modifier = modifier.fillMaxWidth(),
    )
}
