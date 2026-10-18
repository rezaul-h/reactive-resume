package me.rxresu.feature.builder

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import me.rxresu.R
import me.rxresu.core.*

internal fun documentFileName(document: JsonObject, kind: String, format: ExportFormat): String {
    fun words(value: String?) =
        value.orEmpty().replace(Regex("[\\\\/:*?\"<>|]"), "").trim().split(Regex("\\s+")).filter {
            it.isNotEmpty()
        }
    val person =
        words(
            if (kind == "letter") document.at("style", "basics", "name").string
            else document.at("data", "basics", "name").string
        )
    val suffix = if (kind == "letter") listOf("Cover", "Letter") else listOf("Resume")
    val base =
        if (person.isNotEmpty()) (person + suffix).joinToString("-")
        else
            (words(document["name"].string) + if (kind == "letter") suffix else emptyList())
                .joinToString("-")
                .ifEmpty { "Resume" }
    return "$base.${format.extension}"
}

/** Native multi-file share, or one directory picker that saves the two matching PDFs. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun LetterPairExport(
    model: BuilderModel,
    enabled: Boolean,
    onIncludeChange: (Boolean) -> Unit,
    onBusyChange: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val draft by model.store.state.collectAsState()
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var includeLetter by remember(model.id) { mutableStateOf(false) }
    var companionId by remember(model.id) { mutableStateOf<String?>(null) }
    var loadingCompanion by remember(model.id) { mutableStateOf(false) }
    var companionFailed by remember(model.id) { mutableStateOf(false) }
    var reloadCompanion by remember(model.id) { mutableIntStateOf(0) }
    LaunchedEffect(model.id, draft.document?.get("applicationId"), reloadCompanion) {
        if (model.kind == "resume") {
            includeLetter = false
            companionId = null
            loadingCompanion = true
            companionFailed = false
            try {
                companionId = model.companionLetterId()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                companionFailed = true
            } finally {
                loadingCompanion = false
            }
        }
    }
    var pending by remember { mutableStateOf<List<ExportFile>?>(null) }
    LaunchedEffect(includeLetter) { onIncludeChange(includeLetter) }
    LaunchedEffect(busy, pending) { onBusyChange(busy || pending != null) }
    DisposableEffect(Unit) { onDispose { onIncludeChange(false); onBusyChange(false) } }
    val save =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            val files = pending
            pending = null
            if (uri != null && files != null)
                scope.launch {
                    busy = true
                    try {
                        withContext(Dispatchers.IO) {
                            val resolver = context.contentResolver
                            val parent =
                                android.provider.DocumentsContract.buildDocumentUriUsingTree(
                                    uri,
                                    android.provider.DocumentsContract.getTreeDocumentId(uri),
                                )
                            files.forEach { file ->
                                val target =
                                    android.provider.DocumentsContract.createDocument(
                                        resolver,
                                        parent,
                                        file.format.mime,
                                        file.name,
                                    ) ?: error("Could not create file")
                                resolver.openOutputStream(target)?.use { it.write(file.bytes) }
                                    ?: error("Could not write file")
                            }
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        failed = true
                    } finally {
                        busy = false
                    }
                }
        }
    fun run(share: Boolean) {
        busy = true
        failed = false
        scope.launch {
            try {
                val files = if (model.kind == "resume") model.exportResumePair(companionId ?: error("No selected cover letter")) else model.exportLetterPair()
                if (share) {
                    val uris =
                        withContext(Dispatchers.IO) {
                            val directory = File(context.cacheDir, "exports").apply { mkdirs() }
                            ArrayList(
                                files.map { file ->
                                    val target =
                                        File(directory, file.name).apply { writeBytes(file.bytes) }
                                    FileProvider.getUriForFile(
                                        context,
                                        "${context.packageName}.files",
                                        target,
                                    )
                                }
                            )
                        }
                    context.startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_SEND_MULTIPLE)
                                .setType("application/pdf")
                                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                            null,
                        )
                    )
                } else {
                    pending = files
                    save.launch(null)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                failed = true
            } finally {
                busy = false
            }
        }
    }
    if (model.kind == "resume") {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Checkbox(
                checked = includeLetter,
                onCheckedChange = { includeLetter = it },
                enabled = enabled && !busy && pending == null && companionId != null,
            )
            Text(stringResource(R.string.letter_include_selected))
        }
        if (loadingCompanion)
            Text(
                stringResource(R.string.letter_checking_application),
                Modifier.padding(horizontal = 16.dp),
            )
        else if (companionFailed) {
            Text(
                stringResource(R.string.letter_selected_load_failed),
                color = MaterialTheme.colorScheme.error,
            )
            TextButton(onClick = { reloadCompanion++ }) { Text(stringResource(R.string.retry)) }
        } else if (companionId == null) {
            Text(
                stringResource(R.string.letter_link_application_first),
                Modifier.padding(horizontal = 16.dp),
            )
        }
    }
    if ((model.kind == "letter" && draft.document?.get("sourceResumeId").string != null) ||
        (model.kind == "resume" && includeLetter && companionId != null)) {
        ListItem(
            headlineContent = { Text(stringResource(R.string.letter_pair)) },
            supportingContent = { Text(stringResource(R.string.letter_pair_hint)) },
            trailingContent = {
                if (busy) LoadingIndicator()
                else
                    FlowRow {
                        OutlinedButton(
                            enabled = enabled && pending == null,
                            onClick = { run(false) },
                        ) {
                            Text(stringResource(R.string.builder_save_file))
                        }
                        Button(enabled = enabled && pending == null, onClick = { run(true) }) {
                            Text(stringResource(R.string.builder_share_file))
                        }
                    }
            },
        )
    }
    if (failed)
        Text(stringResource(R.string.letter_pair_failed), color = MaterialTheme.colorScheme.error)
}
