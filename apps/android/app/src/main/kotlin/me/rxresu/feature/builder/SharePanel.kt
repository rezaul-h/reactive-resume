@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package me.rxresu.feature.builder

import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.time.Duration
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import me.rxresu.R
import me.rxresu.core.*

private val SLUG = Regex("^[a-z0-9]+(-[a-z0-9]+)*$")

/**
 * Share: the public switch, the address with its live check, copy and share, visitor downloads,
 * open, QR code and the password, then views and downloads. Changes save at once, outside the
 * draft.
 */
@Composable
fun SharePanel(model: BuilderModel, document: JsonObject, locked: Boolean) {
    val scope = rememberCoroutineScope()
    val snackbar = LocalBuilderSnackbar.current
    val failedText = stringResource(R.string.share_failed)
    val isPublic = document["isPublic"].bool == true
    var username by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { username = runCatching { model.username() }.getOrNull() }
    val host = model.origin.toUri().authority.orEmpty()
    val slug = document["slug"].string.orEmpty()
    val url = "${model.origin}/${username.orEmpty()}/$slug"

    fun act(done: String? = null, action: suspend () -> Unit) {
        busy = true
        scope.launch {
            try {
                action()
                done?.let { snackbar.showSnackbar(it) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                snackbar.showSnackbar(
                    (error as? ApiError.Server)?.message?.takeIf { it.isNotBlank() } ?: failedText
                )
            } finally {
                busy = false
            }
        }
    }
    val live = stringResource(R.string.share_live)
    val off = stringResource(R.string.share_off_done)
    PanelColumn {
        if (!model.online.collectAsStateValue())
            Notice(stringResource(R.string.share_offline), icon = R.drawable.ic_cloud_off)
        OutlinedCard(
            colors =
                CardDefaults.outlinedCardColors(
                    containerColor =
                        if (isPublic) MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.surface
                )
        ) {
            SwitchRow(
                stringResource(R.string.share_public),
                isPublic,
                { checked ->
                    act(if (checked) live else off) {
                        model.updateResume(buildJsonObject { put("isPublic", checked) })
                    }
                },
                description =
                    stringResource(
                        if (isPublic) R.string.share_public_on else R.string.share_public_off
                    ),
                enabled = !busy && !locked,
            )
        }
        AddressField(model, document, host, username, isPublic, locked, url)
        if (isPublic) {
            SwitchRow(
                stringResource(R.string.share_downloads),
                document["showDownloadButtons"].bool != false,
                { checked ->
                    act {
                        model.updateResume(buildJsonObject { put("showDownloadButtons", checked) })
                    }
                },
                enabled = !busy && !locked,
            )
            PasswordRow(model, document, locked, ::act)
            LinkActions(url)
        }
        HorizontalDivider()
        Statistics(model, isPublic)
    }
}

@Composable
private fun kotlinx.coroutines.flow.StateFlow<Boolean>.collectAsStateValue(): Boolean =
    this.collectAsStateWithLifecycle().value

private class SlugCheck(
    val slug: String,
    val status: String,
    val takenBy: String?,
    val suggestion: String?,
)

/** The address, checked as you type (300 ms). The old one stays live until a new one saves. */
@Composable
private fun AddressField(
    model: BuilderModel,
    document: JsonObject,
    host: String,
    username: String?,
    isPublic: Boolean,
    locked: Boolean,
    url: String,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val snackbar = LocalBuilderSnackbar.current
    val saved = document["slug"].string.orEmpty()
    var slug by remember { mutableStateOf(saved) }
    var lastSaved by remember { mutableStateOf(saved) }
    // A save, another device or a restore can move the address; the field follows unless edited.
    if (saved != lastSaved) {
        if (slug == lastSaved) slug = saved
        lastSaved = saved
    }
    var check by remember { mutableStateOf<SlugCheck?>(null) }
    val changed = slug != saved
    val wellFormed = SLUG.matches(slug)
    LaunchedEffect(slug, isPublic) {
        check = null
        if (!isPublic || !changed || !wellFormed) return@LaunchedEffect
        delay(300)
        val result =
            runCatching {
                model.api {
                    send(
                        "GET",
                        "/resumes/${model.id}/slug-check?slug=${android.net.Uri.encode(slug)}",
                    )
                }
            }
                .getOrNull() ?: return@LaunchedEffect
        check =
            SlugCheck(
                slug,
                result["status"].string.orEmpty(),
                result["takenBy"].string,
                result["suggestion"].string,
            )
        // Save as soon as a new address checks out.
        if (check?.status == "available")
            runCatching { model.updateResume(buildJsonObject { put("slug", slug) }) }
                .onFailure {
                    if (it !is CancellationException) snackbar.showSnackbar(it.message.orEmpty())
                }
    }
    val taken = check?.status == "taken"
    val invalid = isPublic && (slug.isEmpty() || !wellFormed || taken)
    val message =
        when {
            !isPublic -> stringResource(R.string.share_address_off)
            slug.isEmpty() -> stringResource(R.string.share_address_empty)
            !wellFormed -> stringResource(R.string.share_address_format)
            !changed -> stringResource(R.string.share_address_live, url.substringAfter("://"))
            taken ->
                (check?.takenBy?.let { stringResource(R.string.share_address_taken_by, it) }
                    ?: stringResource(R.string.share_address_taken))
            check?.status == "available" ->
                stringResource(R.string.share_address_saving, "$host/${username.orEmpty()}/$slug")
            else -> stringResource(R.string.share_address_checking)
        }
    val copied = stringResource(R.string.share_copied)
    OutlinedTextField(
        value = slug,
        onValueChange = { slug = it.lowercase().replace(Regex("\\s+"), "-") },
        label = { Text(stringResource(R.string.share_address)) },
        prefix = { Text("$host/${username.orEmpty()}/", maxLines = 1) },
        supportingText = { Text(message) },
        isError = invalid,
        enabled = isPublic && !locked,
        singleLine = true,
        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth(),
    )
    if (taken)
        check?.suggestion?.let { suggestion ->
            TextButton(onClick = { slug = suggestion }) {
                Text(stringResource(R.string.share_try, suggestion))
            }
        }
    if (isPublic)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    scope.launch {
                        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(url, url)))
                        snackbar.showSnackbar(copied)
                    }
                },
                enabled = !changed && username != null,
            ) {
                Icon(painterResource(R.drawable.ic_content_copy), null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.share_copy))
            }
            Button(
                onClick = {
                    val title = document["name"].string.orEmpty()
                    context.startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_SEND)
                                .setType("text/plain")
                                .putExtra(Intent.EXTRA_TEXT, url)
                                .putExtra(Intent.EXTRA_TITLE, title),
                            title,
                        )
                    )
                },
                enabled = !changed && username != null,
            ) {
                Icon(painterResource(R.drawable.ic_share), null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.share_share_via))
            }
        }
}

/** Visitors enter a password before they see the resume. */
@Composable
private fun PasswordRow(
    model: BuilderModel,
    document: JsonObject,
    locked: Boolean,
    act: (String?, suspend () -> Unit) -> Unit,
) {
    val hasPassword = document["hasPassword"].bool == true
    var dialog by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    val setText = stringResource(R.string.share_password_set)
    val removedText = stringResource(R.string.share_password_removed)
    SwitchRow(
        stringResource(R.string.share_password),
        hasPassword,
        { checked -> if (checked) dialog = true else confirmRemove = true },
        description = if (hasPassword) stringResource(R.string.share_password_on) else null,
        enabled = !locked,
    )
    if (dialog)
        PasswordDialog(
            onDismiss = { dialog = false },
            onSet = { password ->
                dialog = false
                act(setText) {
                    model.api {
                        request(
                            "PUT",
                            "/resumes/${model.id}/password",
                            buildJsonObject { put("password", password) }.toString(),
                        )
                    }
                    model.refreshSettings()
                }
            },
        )
    if (confirmRemove)
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text(stringResource(R.string.share_password_remove_title)) },
            text = { Text(stringResource(R.string.share_password_remove_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRemove = false
                        act(removedText) {
                            model.api { request("DELETE", "/resumes/${model.id}/password") }
                            model.refreshSettings()
                        }
                    }
                ) {
                    Text(
                        stringResource(R.string.share_remove),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
}

@Composable
private fun PasswordDialog(onDismiss: () -> Unit, onSet: (String) -> Unit) {
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    val valid = password.length in 6..64 && password == confirm
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.share_password_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.share_password_body))
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it.take(64) },
                    label = { Text(stringResource(R.string.share_password_field)) },
                    supportingText = { Text(stringResource(R.string.share_password_length)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                )
                OutlinedTextField(
                    value = confirm,
                    onValueChange = { confirm = it.take(64) },
                    label = { Text(stringResource(R.string.share_password_confirm)) },
                    isError = confirm.isNotEmpty() && confirm != password,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSet(password) }, enabled = valid) {
                Text(stringResource(R.string.share_password_set_button))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun LinkActions(url: String) {
    val context = LocalContext.current
    var qr by remember { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }) {
            Icon(painterResource(R.drawable.ic_open), null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.share_open))
        }
        TextButton(onClick = { qr = true }) { Text(stringResource(R.string.share_qr)) }
    }
    if (qr) {
        val bitmap = remember(url) { qrBitmap(url, 512) }
        val description = stringResource(R.string.share_qr_for, url)
        AlertDialog(
            onDismissRequest = { qr = false },
            confirmButton = {
                TextButton(onClick = { qr = false }) { Text(stringResource(R.string.share_done)) }
            },
            text = {
                Image(
                    bitmap.asImageBitmap(),
                    description,
                    Modifier.size(240.dp)
                        .clip(MaterialTheme.shapes.small)
                        .background(androidx.compose.ui.graphics.Color.White),
                )
            },
        )
    }
}

/** A QR code drawn black on white (it must scan in dark mode too). */
private fun qrBitmap(text: String, size: Int): Bitmap {
    val matrix =
        QRCodeWriter()
            .encode(
                text,
                BarcodeFormat.QR_CODE,
                size,
                size,
                mapOf(com.google.zxing.EncodeHintType.MARGIN to 2),
            )
    val pixels =
        IntArray(size * size) { index ->
            if (matrix[index % size, index / size]) android.graphics.Color.BLACK
            else android.graphics.Color.WHITE
        }
    return createBitmap(size, size).apply { setPixels(pixels, 0, size, 0, 0, size, size) }
}

/** Views and downloads, only for the owner. */
@Composable
private fun Statistics(model: BuilderModel, isPublic: Boolean) {
    var totals by remember { mutableStateOf<JsonObject?>(null) }
    var daily by remember { mutableStateOf<List<JsonElement>>(emptyList()) }
    LaunchedEffect(isPublic) {
        totals =
            runCatching { model.api { send("GET", "/resumes/${model.id}/statistics") } }.getOrNull()
        if (isPublic)
            daily =
                runCatching {
                        (model.api {
                                request("GET", "/resumes/${model.id}/statistics/daily?days=30")
                            } as? JsonArray)
                            .orEmpty()
                    }
                    .getOrDefault(emptyList())
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        PanelTitle(stringResource(R.string.share_stats), Modifier.weight(1f))
        Hint(stringResource(R.string.share_stats_private))
    }
    if (!isPublic) {
        Text(stringResource(R.string.share_stats_off), style = MaterialTheme.typography.bodyMedium)
    } else {
        val days = daily.takeLast(30)
        val views = days.sumOf { it.at("views").number?.toInt() ?: 0 }
        val downloads = days.sumOf { it.at("downloads").number?.toInt() ?: 0 }
        val peak = days.maxOfOrNull { it.at("views").number?.toInt() ?: 0 } ?: 0
        val last = totals?.get("lastViewedAt").string?.let { since(it) } ?: "—"
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Stat("$views", stringResource(R.string.share_views), Modifier.weight(1f))
            Stat("$downloads", stringResource(R.string.share_downloads_count), Modifier.weight(1f))
            Stat(last, stringResource(R.string.share_since_view), Modifier.weight(1f))
        }
        val chart = stringResource(R.string.share_chart, peak)
        Row(
            Modifier.fillMaxWidth().height(56.dp).semantics(mergeDescendants = true) {
                contentDescription = chart
            },
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            days.forEach { day ->
                val value = day.at("views").number?.toFloat() ?: 0f
                Box(
                    Modifier.weight(1f)
                        .fillMaxHeight(if (peak > 0) maxOf(0.06f, value / peak) else 0.06f)
                        .clip(MaterialTheme.shapes.extraSmall)
                        .background(MaterialTheme.colorScheme.outlineVariant)
                )
            }
        }
        Row {
            Hint(
                days
                    .firstOrNull()
                    ?.at("date")
                    .string
                    ?.let {
                        runCatching {
                            LocalDate.parse(it)
                                .format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
                        }
                            .getOrNull()
                    }
                    .orEmpty(),
                Modifier.weight(1f),
            )
            Hint(stringResource(R.string.share_today))
        }
    }
    Hint(stringResource(R.string.share_repeat_clicks))
}

@Composable
private fun Stat(value: String, label: String, modifier: Modifier) {
    Column(modifier.semantics(mergeDescendants = true) {}) {
        Text(value, style = MaterialTheme.typography.headlineSmall)
        Hint(label)
    }
}

/** Time since a moment in its largest whole unit, short: 5m, 2h, 3d, 6w, 1y. */
private fun since(iso: String): String {
    val elapsed =
        runCatching { Duration.between(OffsetDateTime.parse(iso), OffsetDateTime.now()) }
            .getOrNull() ?: return "—"
    val minutes = elapsed.toMinutes().coerceAtLeast(0)
    return when {
        minutes < 60 -> "${minutes}m"
        minutes < 60 * 24 -> "${minutes / 60}h"
        minutes < 60 * 24 * 7 -> "${minutes / (60 * 24)}d"
        minutes < 60 * 24 * 365 -> "${minutes / (60 * 24 * 7)}w"
        else -> "${minutes / (60 * 24 * 365)}y"
    }
}
