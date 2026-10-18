package me.rxresu.feature.documents

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File
import kotlinx.coroutines.*
import me.rxresu.R
import me.rxresu.core.*

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun NewDocumentSheet(
    model: DocumentsModel,
    onClose: () -> Unit,
    onOpen: (CreatedDocument) -> Unit,
    onCopy: () -> Unit,
    onTemplates: (() -> Unit)? = null,
    onAtsChecker: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val scope = rememberCoroutineScope()
    val state by model.state.collectAsStateWithLifecycle()
    var ai by remember { mutableStateOf<Boolean?>(null) }
    var aiError by remember { mutableStateOf(false) }
    var reading by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<File?>(null) }
    var fileError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(model) {
        try {
            ai = model.repository.hasAi()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            aiError = true
        }
    }
    DisposableEffect(Unit) { onDispose { pending?.delete() } }
    fun import(file: File, consent: Boolean) {
        pending = null
        model.run {
            try {
                val created = model.repository.importFile(file, consent)
                model.notify(resources.getString(R.string.doc_document_imported_a783d))
                onClose()
                onOpen(created)
            } finally {
                file.delete()
            }
        }
    }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null)
                scope.launch {
                    reading = true
                    fileError = null
                    try {
                        val file =
                            withContext(Dispatchers.IO) {
                                val name =
                                    context.contentResolver
                                        .query(
                                            uri,
                                            arrayOf(OpenableColumns.DISPLAY_NAME),
                                            null,
                                            null,
                                            null,
                                        )
                                        ?.use {
                                            if (it.moveToFirst()) it.getString(0) else null
                                        } ?: "resume.json"
                                val extension = name.substringAfterLast(".", "json").lowercase()
                                require(extension in setOf("json", "pdf", "docx")) {
                                    resources.getString(
                                        R.string.doc_choose_a_json_pdf_or_word_docx_file_321f9
                                    )
                                }
                                val temp =
                                    File.createTempFile(
                                        "resume-import-",
                                        ".$extension",
                                        context.cacheDir,
                                    )
                                try {
                                    context.contentResolver.openInputStream(uri)?.use { input ->
                                        temp.outputStream().use { output ->
                                            val buffer = ByteArray(8192)
                                            var total = 0
                                            while (true) {
                                                val size = input.read(buffer)
                                                if (size < 0) break
                                                total += size
                                                require(total <= 10 * 1024 * 1024) {
                                                    resources.getString(
                                                        R.string
                                                            .doc_file_must_be_at_most_10_mib_2484a
                                                    )
                                                }
                                                output.write(buffer, 0, size)
                                            }
                                        }
                                    }
                                        ?: error(
                                            resources.getString(
                                                R.string.doc_could_not_read_the_selected_file_ec63f
                                            )
                                        )
                                    temp
                                } catch (e: Exception) {
                                    temp.delete()
                                    throw e
                                }
                            }
                        if (file.extension == "json") import(file, false)
                        else if (ai == true) import(file, true)
                        else {
                            file.delete()
                            fileError =
                                if (aiError)
                                    resources.getString(
                                        R.string
                                            .doc_could_not_load_ai_connections_try_again_before_i_b203a
                                    )
                                else
                                    resources.getString(
                                        R.string
                                            .doc_pdf_and_word_import_needs_a_working_ai_connectio_c0455
                                    )
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        fileError =
                            if (e is IllegalArgumentException) e.message
                            else
                                resources.getString(
                                    R.string.doc_could_not_read_this_file_choose_another_file_12dfb
                                )
                    } finally {
                        reading = false
                    }
                }
        }
    ModalBottomSheet(
        onDismissRequest = { if (!reading) onClose() },
        modifier = Modifier.dismissOnEscape { if (!reading) onClose() },
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(R.string.doc_new_document_762b8),
                style = MaterialTheme.typography.headlineSmall,
            )
            val busy = state.busy || reading
            if (pending != null) {
                Text(
                    stringResource(R.string.doc_send_this_file_to_your_ai_provider_48a23),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    stringResource(
                        R.string.doc_the_selected_resume_will_be_sent_to_your_configu_a1439
                    )
                )
                Button(onClick = { pending?.let { import(it, true) } }, enabled = !busy) {
                    Text(stringResource(R.string.doc_send_and_import_63302))
                }
                TextButton(
                    onClick = {
                        pending?.delete()
                        pending = null
                    }
                ) {
                    Text(stringResource(R.string.doc_cancel_77dfd))
                }
            } else {
                Button(
                    onClick = {
                        model.run {
                            val created = model.repository.create()
                            onClose()
                            onOpen(created)
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.doc_blank_resume_42f69))
                }
                FilledTonalButton(
                    onClick = {
                        model.run {
                            val created = model.repository.create(true)
                            onClose()
                            onOpen(created)
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.doc_try_a_sample_resume_dfba3))
                }
                FilledTonalButton(
                    onClick = {
                        model.run {
                            val created = model.repository.createLetter()
                            onClose()
                            onOpen(created)
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.doc_new_cover_letter_4c850))
                }
                OutlinedButton(
                    onClick = {
                        picker.launch(
                            arrayOf(
                                "application/json",
                                "application/pdf",
                                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                            )
                        )
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.doc_import_json_pdf_or_word_99bd0))
                }
                Text(
                    if (ai == true)
                        resources.getString(
                            R.string.doc_pdf_and_word_use_your_ai_connection_after_your_c_26396
                        )
                    else if (aiError)
                        resources.getString(
                            R.string.doc_ai_connections_could_not_be_loaded_json_import_r_b2b96
                        )
                    else if (ai == false)
                        resources.getString(
                            R.string.doc_connect_and_test_an_ai_provider_in_settings_to_i_eda16
                        )
                    else resources.getString(R.string.doc_checking_ai_connections_83d2c),
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedButton(
                    onClick = onCopy,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.doc_copy_a_resume_for_a_job_47a50))
                }
                // The web's template gallery and ATS checker, outside search too.
                onTemplates?.let { open ->
                    TextButton(onClick = { onClose(); open() }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.templates_title))
                    }
                }
                onAtsChecker?.let { open ->
                    TextButton(onClick = { onClose(); open() }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.ats_checker))
                    }
                }
            }
            if (busy) LoadingIndicator()
            if (fileError != null) Text(fileError!!, color = MaterialTheme.colorScheme.error)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CopyJobSheet(
    model: DocumentsModel,
    initial: List<Document>,
    copy: Boolean,
    onClose: () -> Unit,
    onOpen: (CreatedDocument) -> Unit,
) {
    val resources = androidx.compose.ui.platform.LocalResources.current
    val state by model.state.collectAsStateWithLifecycle()
    val resumes = state.documents.filter { it.type == "resume" && it.trashedAt == null }
    var sourceId by remember {
        mutableStateOf(initial.firstOrNull()?.id ?: resumes.firstOrNull()?.id)
    }
    val source = if (copy) resumes.find { it.id == sourceId } else initial.firstOrNull()
    var jobs by remember { mutableStateOf<List<JobChoice>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var jobId by remember { mutableStateOf(if (copy) null else source?.applicationId) }
    val job = jobs?.find { it.id == jobId }
    var name by
        remember(sourceId, jobId, jobs) {
            mutableStateOf(
                (source?.name?.substringBefore(" — ")
                    ?: resources.getString(R.string.doc_resume_b3bd0)) +
                    (job?.let { " — ${it.company}" } ?: " (copy)")
            )
        }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(retry) {
        error = null
        try {
            jobs = model.repository.jobs()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            error = resources.getString(R.string.doc_could_not_load_applications_94e28)
        }
    }
    ModalBottomSheet(onDismissRequest = onClose, modifier = Modifier.dismissOnEscape(onClose)) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).imePadding().padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                if (copy) resources.getString(R.string.doc_copy_a_resume_for_a_job_47a50)
                else resources.getString(R.string.doc_link_to_application_664d7),
                style = MaterialTheme.typography.titleLarge,
            )
            if (copy) {
                Text(stringResource(R.string.doc_start_from_62a53))
                if (resumes.isEmpty())
                    Text(stringResource(R.string.doc_create_or_import_a_resume_first_2acce))
                resumes.forEach { doc ->
                    FilterChip(
                        doc.id == sourceId,
                        onClick = { sourceId = doc.id },
                        label = { Text(doc.name) },
                    )
                }
            }
            Text(stringResource(R.string.doc_for_which_job_d4384))
            if (error != null) {
                Text(error!!)
                TextButton(onClick = { retry++ }) { Text(stringResource(R.string.doc_retry_9f5cd)) }
            }
            if (jobs == null && error == null) LoadingIndicator()
            jobs.orEmpty().forEach { option ->
                FilterChip(
                    option.id == jobId,
                    onClick = { jobId = option.id },
                    label = { Text("${option.company} · ${option.role}") },
                )
            }
            FilterChip(
                jobId == null,
                onClick = { jobId = null },
                label = {
                    Text(
                        if (copy) resources.getString(R.string.doc_no_job_yet_4bfaf)
                        else resources.getString(R.string.doc_unlink_0dc29)
                    )
                },
            )
            if (jobs?.isEmpty() == true)
                Text(
                    stringResource(
                        R.string.doc_no_applications_yet_add_one_in_applications_firs_e110f
                    )
                )
            if (copy)
                OutlinedTextField(
                    name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.doc_name_709a2)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            Button(
                enabled = source != null && !state.busy && (!copy || name.trim().length in 1..100),
                onClick = {
                    val doc = source ?: return@Button
                    model.run {
                        if (copy) {
                            val created = model.repository.copyForJob(doc, job, name.trim())
                            onClose()
                            onOpen(created)
                        } else {
                            model.repository.link(doc, jobId)
                            model.notify(
                                resources.getString(R.string.doc_application_link_updated_53b8f)
                            )
                            onClose()
                        }
                    }
                },
            ) {
                Text(
                    if (copy) resources.getString(R.string.doc_create_and_open_da114)
                    else resources.getString(R.string.doc_save_efc00)
                )
            }
        }
    }
}
