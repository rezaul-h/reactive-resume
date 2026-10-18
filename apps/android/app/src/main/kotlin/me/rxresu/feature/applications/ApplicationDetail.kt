package me.rxresu.feature.applications

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import me.rxresu.R
import me.rxresu.app
import me.rxresu.core.CreatedDocument
import me.rxresu.core.applications.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ApplicationDetail(
    model: ApplicationsModel,
    application: Application,
    back: () -> Unit,
    openDocument: (CreatedDocument) -> Unit,
    landing: ApplicationRequest? = null,
    consumeLanding: () -> Unit = {},
) {
    val state by model.state.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable(application.id) { mutableIntStateOf(0) }
    var story by rememberSaveable(application.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(landing) {
        val request = landing ?: return@LaunchedEffect
        request.tab?.let { name ->
            me.rxresu.feature.applications.ai.AI_TABS.indexOf(name).takeIf { it >= 0 }?.let {
                tab = 5 + it
            }
        }
        story = request.story
        consumeLanding()
    }
    var editing by rememberSaveable(application.id) { mutableStateOf(false) }
    var timelineEditor by remember { mutableStateOf(false) }
    var interviewEditor by remember { mutableStateOf(false) }
    var entry by remember { mutableStateOf<JsonObject?>(null) }
    var deleteEntry by remember { mutableStateOf<JsonObject?>(null) }
    var notes by
        rememberSaveable(application.id) {
            mutableStateOf(application.text("notes"))
        }
    var draftConflict by remember { mutableStateOf(false) }
    val appScope = context.app.scope
    LaunchedEffect(application.id) {
        model.repository.noteDraft(application.id)?.let { draft ->
            notes = draft.value
            draftConflict = draft.baseline != application.text("notes")
        }
    }
    var documents by remember { mutableStateOf<List<JsonObject>?>(null) }
    var linking by remember { mutableStateOf<String?>(null) }
    var uploadKind by remember { mutableStateOf("resume") }
    var contactsEditor by remember { mutableStateOf(false) }
    var reminderEnabled by remember { mutableStateOf(false) }
    val reminders =
        remember(model) { ApplicationReminders(context, model.repository.owner.storageKey) }
    LaunchedEffect(application.id, application.data) {
        reminderEnabled = reminders.enabled(application.id)
    }
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted)
                scope.launch {
                    reminders.enable(application, true)
                    reminderEnabled = true
                }
            else
model.message(R.string.app_notifications_denied)
        }
    val upload =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null)
                model.run(R.string.app_pdf_attached) {
                    val file =
                        withContext(Dispatchers.IO) {
                            val bytes =
                                context.contentResolver.openInputStream(uri)?.use { input ->
                                    val output = java.io.ByteArrayOutputStream()
                                    val buffer = ByteArray(8192)
                                    var count: Int
                                    while (input.read(buffer).also { count = it } != -1) {
                                        require(output.size() + count <= 10 * 1024 * 1024) {
                                            model.string(R.string.app_pdf_too_large)
                                        }
                                        output.write(buffer, 0, count)
                                    }
                                    output.toByteArray()
                                } ?: error("Could not read file")
                            require(
                                bytes.take(5).toByteArray().toString(Charsets.US_ASCII) == "%PDF-"
                            ) {
                                model.string(R.string.app_pdf_invalid)
                            }
                            val displayName =
                                context.contentResolver
                                    .query(
                                        uri,
                                        arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                                        null,
                                        null,
                                        null,
                                    )
                                    ?.use { cursor ->
                                        if (cursor.moveToFirst()) cursor.getString(0) else null
                                    }
                                    .orEmpty()
                            val safeName =
                                displayName
                                    .map {
                                        if (it == '/' || it == '\\' || it.isISOControl()) '_'
                                        else it
                                    }
                                    .joinToString("")
                                    .take(120)
                                    .trim()
                                    .ifBlank { "document.pdf" }
                            val directory =
                                java.nio.file.Files.createTempDirectory(
                                        context.cacheDir.toPath(),
                                        "application-upload-",
                                    )
                                    .toFile()
                            java.io
                                .File(
                                    directory,
                                    if (safeName.endsWith(".pdf", true)) safeName
                                    else "$safeName.pdf",
                                )
                                .apply { writeBytes(bytes) }
                        }
                    try {
                        model.repository.attach(application.id, uploadKind, file)
                    } finally {
                        withContext(Dispatchers.IO) {
                            file.delete()
                            file.parentFile?.delete()
                        }
                    }
                }
        }
    val tabs =
        listOf(
            R.string.app_tab_overview,
            R.string.app_tab_timeline,
            R.string.app_tab_interviews,
            R.string.app_notes,
            R.string.documents,
            R.string.ai_tab_fit,
            R.string.ai_tab_apply,
            R.string.ai_tab_prepare,
            R.string.ai_tab_practise,
            R.string.ai_tab_debrief,
            R.string.ai_tab_messages,
            R.string.ai_tab_saved,
        )
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(application.company) },
                navigationIcon = {
                    IconButton(onClick = back) {
                        Icon(
                            painterResource(R.drawable.ic_back),
                            stringResource(R.string.app_back_to_list),
                        )
                    }
                },
                actions = {
                    TextButton(
                        onClick = {
                            model.message(null)
                            editing = true
                        },
                        enabled = !state.busy,
                    ) {
                        Text(stringResource(R.string.app_edit))
                    }
                },
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Text(
                application.role,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            ScrollableTabRow(selectedTabIndex = tab, edgePadding = 0.dp) {
                tabs.forEachIndexed { index, name ->
                    Tab(selected = tab == index, onClick = { tab = index }, text = { Text(stringResource(name)) })
                }
            }
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (state.offline)
                Text(
                    stringResource(R.string.app_offline_cached),
                    modifier = Modifier.padding(16.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            LazyColumn(
                Modifier.weight(1f),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (tab) {
                    0 -> {
                        item {
                            Text(
                                nextStepText(application),
                                style = MaterialTheme.typography.titleMedium,
                            )
                        }
                        item {
                            StageActions(
                                application.status,
                                enabled = !state.busy,
                                move = { stage, reason ->
                                    model.run {
                                        model.repository.update(
                                            application.id,
                                            buildJsonObject {
                                                put("status", stage)
                                                reason?.let { put("closedReason", it) }
                                            },
                                        )
                                    }
                                },
                            )
                        }
                        items(
                            listOf(
                                "location",
                                "salary",
                                "source",
                                "sourceUrl",
                                "appliedAt",
                                "followUpAt",
                                "followUpNote",
                                "jobDescription",
                            )
                        ) { key ->
                            if (application.text(key).isNotBlank()) {
                                Text(
                                    when (key) {
                                        "sourceUrl" -> stringResource(R.string.app_field_source_url)
                                        "appliedAt" -> stringResource(R.string.app_field_applied_at)
                                        "followUpAt" ->
                                            stringResource(R.string.app_field_follow_up_at)
                                        "followUpNote" ->
                                            stringResource(R.string.app_field_follow_up_note)
                                        "jobDescription" ->
                                            stringResource(R.string.app_job_description)
                                        else -> keyLabel(key)
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                Text(
                                    if (key.endsWith("At")) dateLabel(application.text(key))
                                    else application.text(key)
                                )
                            }
                        }
                        item {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                application.tags.forEach {
                                    SuggestionChip(onClick = {}, label = { Text(it) })
                                }
                            }
                        }
                        item {
                            ListItem(
                                headlineContent = { Text(stringResource(R.string.app_reminders)) },
                                supportingContent = {
                                    Text(stringResource(R.string.app_reminders_body))
                                },
                                trailingContent = {
                                    val label = stringResource(R.string.app_reminders)
                                    Switch(
                                        modifier = Modifier.semantics { contentDescription = label },
                                        checked = reminderEnabled,
                                        onCheckedChange = { value ->
                                            if (
                                                value &&
                                                    Build.VERSION.SDK_INT >= 33 &&
                                                    androidx.core.content.ContextCompat
                                                        .checkSelfPermission(
                                                            context,
                                                            Manifest.permission.POST_NOTIFICATIONS,
                                                        ) !=
                                                        android.content.pm.PackageManager
                                                            .PERMISSION_GRANTED
                                            )
                                                permission.launch(
                                                    Manifest.permission.POST_NOTIFICATIONS
                                                )
                                            else
                                                scope.launch {
                                                    reminders.enable(application, value)
                                                    reminderEnabled = value
                                                }
                                        },
                                    )
                                },
                            )
                        }
                        item {
                            Text(
                                stringResource(R.string.app_contacts),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            OutlinedButton(onClick = { contactsEditor = true }) {
                                Text(stringResource(R.string.app_edit_contacts))
                            }
                        }
                        items(application.contacts) { contact ->
                            ListItem(
                                headlineContent = { Text(contact.text("name")) },
                                supportingContent = {
                                    Text(
                                        listOf("role", "type", "email", "phone")
                                            .map { contact.text(it) }
                                            .filter(String::isNotBlank)
                                            .joinToString(" · ")
                                    )
                                },
                            )
                        }
                        item {
                            TextButton(
                                onClick = {
                                    shareApplications(context, listOf(application), "ics", model)
                                }
                            ) {
                                Text(stringResource(R.string.app_share_calendar))
                            }
                        }
                    }
                    1,
                    2 -> {
                        item {
                            FilledTonalButton(
                                onClick = {
                                    model.message(null)
                                    entry = null
                                    if (tab == 2) interviewEditor = true else timelineEditor = true
                                },
                                enabled = !state.busy,
                            ) {
                                Text(
                                    stringResource(
                                        if (tab == 2) R.string.app_schedule_interview
                                        else R.string.app_log_note
                                    )
                                )
                            }
                        }
                        val entries =
                            application.activity
                                .filter { tab != 2 || it.text("type") == "interview" }
                                .sortedByDescending { it.text("at") }
                        if (entries.isEmpty())
                            item {
                                Text(
                                    stringResource(
                                        if (tab == 2) R.string.app_no_interviews
                                        else R.string.app_no_timeline
                                    )
                                )
                            }
                        items(entries, key = { it.text("id") }) { event ->
                            OutlinedCard {
                                Column(
                                    Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        event.text("text").ifBlank {
                                            event.text("stage").ifBlank {
                                                stringResource(
                                                    R.string.app_interview_kind,
                                                    event.text("kind"),
                                                )
                                            }
                                        },
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                    Text(dateLabel(event.text("at")))
                                    if (event.text("type") == "interview")
                                        Text(
                                            stringResource(
                                                R.string.app_interview_details,
                                                event.text("durationMinutes"),
                                                event.text("location"),
                                                event.text("notes"),
                                            )
                                        )
                                    FlowRow {
                                        TextButton(
                                            onClick = {
                                                model.message(null)
                                                entry = event
                                                if (event.text("type") == "interview")
                                                    interviewEditor = true
                                                else timelineEditor = true
                                            }
                                        ) {
                                            Text(stringResource(R.string.app_edit))
                                        }
                                        val currentStage =
                                            application
                                                .stageEntries()
                                                .lastOrNull {
                                                    it.text("stage") == application.status
                                                }
                                                ?.text("id")
                                        if (event.text("id") != currentStage)
                                            TextButton(
                                                onClick = { deleteEntry = event },
                                                enabled = !state.busy,
                                            ) {
                                                Text(stringResource(R.string.app_delete))
                                            }
                                    }
                                }
                            }
                        }
                    }
                    3 ->
                        item {
                            Field(
                                stringResource(R.string.app_notes),
                                notes,
                                { value ->
                                    notes = value
                                    appScope.launch {
                                        try {
                                            model.repository.saveNoteDraft(
                                                application.id,
                                                value,
                                                application.text("notes"),
                                            )
                                        } catch (_: me.rxresu.core.ApiError) {
                                            /* Account change prevents old-account writes. */
                                        }
                                    }
                                },
                                8,
                                enabled = !state.busy,
                            )
                            if (draftConflict)
                                Text(
                                    stringResource(R.string.app_notes_conflict),
                                    color = MaterialTheme.colorScheme.error,
                                )
                            Text(
                                stringResource(R.string.app_notes_local),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Button(
                                onClick = {
                                    model.run {
                                        model.repository.update(
                                            application.id,
                                            buildJsonObject {
                                                put(
                                                    "notes",
                                                    if (notes.isBlank()) JsonNull
                                                    else JsonPrimitive(notes),
                                                )
                                            },
                                        )
                                        model.repository.clearNoteDraft(application.id)
                                        draftConflict = false
                                    }
                                },
                                enabled = !state.busy && notes != application.text("notes"),
                            ) {
                                Text(stringResource(R.string.app_save_notes))
                            }
                        }
                    4 -> {
                        items(listOf("resume" to "resumeId", "cover-letter" to "coverLetterId")) {
                            (kind, key) ->
                            OutlinedCard {
                                Column(
                                    Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        stringResource(
                                            if (kind == "resume") R.string.app_resume
                                            else R.string.app_cover_letter
                                        ),
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                    if (application.text(key).isNotBlank()) {
                                        FilledTonalButton(
                                            onClick = {
                                                openDocument(
                                                    CreatedDocument(application.text(key), kind)
                                                )
                                            }
                                        ) {
                                            Text(stringResource(R.string.app_open_builder))
                                        }
                                        TextButton(
                                            onClick = {
                                                model.run {
                                                    model.repository.update(
                                                        application.id,
                                                        buildJsonObject { put(key, JsonNull) },
                                                    )
                                                }
                                            },
                                            enabled = !state.busy,
                                        ) {
                                            Text(stringResource(R.string.app_unlink))
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            model.run(R.string.app_choose_document) {
                                                documents = model.repository.documents()
                                                linking = key
                                            }
                                        },
                                        enabled = !state.busy,
                                    ) {
                                        Text(stringResource(R.string.app_link_saved))
                                    }
                                    val urlKey =
                                        if (kind == "resume") "resumeFileUrl" else "coverLetterUrl"
                                    val nameKey =
                                        if (kind == "resume") "resumeFileName"
                                        else "coverLetterName"
                                    if (application.text(urlKey).isNotBlank()) {
                                        Text(
                                            application.text(nameKey).ifBlank {
                                                stringResource(R.string.app_attached_pdf)
                                            }
                                        )
                                        TextButton(
                                            onClick = {
                                                model.run {
                                                    model.repository.detach(application.id, kind)
                                                }
                                            },
                                            enabled = !state.busy,
                                        ) {
                                            Text(stringResource(R.string.app_remove_pdf))
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            uploadKind = kind
                                            upload.launch(arrayOf("application/pdf"))
                                        },
                                        enabled = !state.busy,
                                    ) {
                                        Text(stringResource(R.string.app_attach_pdf))
                                    }
                                }
                            }
                        }
                        item {
                            Text(
                                stringResource(R.string.app_sent_documents),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            val missing = stringResource(R.string.app_not_captured)
                            Text(
                                stringResource(
                                    R.string.app_sent_versions,
                                    application.text("sentResumeVersionId").ifBlank { missing },
                                    application.text("sentCoverLetterVersionId").ifBlank { missing },
                                    application.text("sentCheckScore").ifBlank { missing },
                                )
                            )
                        }
                    }
                    else ->
                        item {
                            me.rxresu.feature.applications.ai.ApplicationAiTab(
                                me.rxresu.feature.applications.ai.AI_TABS[tab - 5],
                                application,
                                model.repository.owner,
                                story = story,
                                clearStory = { story = null },
                                openTab = { name ->
                                    tab =
                                        5 + me.rxresu.feature.applications.ai.AI_TABS.indexOf(name)
                                },
                                addInterview = {
                                    entry = null
                                    interviewEditor = true
                                },
                            )
                        }
                }
            }
        }
    }
    if (editing) ApplicationEditor(model, application, { editing = false }, {})
    if (timelineEditor || interviewEditor)
        TimelineEditor(model, application, entry, interviewEditor) {
            timelineEditor = false
            interviewEditor = false
        }
    deleteEntry?.let { event ->
        AlertDialog(
            onDismissRequest = { deleteEntry = null },
            title = { Text(stringResource(R.string.app_delete_entry_title)) },
            text = { Text(stringResource(R.string.app_delete_entry_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        model.run(R.string.app_entry_deleted, done = { deleteEntry = null }) {
                            model.repository.deleteEntry(application.id, event.text("id"))
                        }
                    },
                    enabled = !state.busy,
                ) {
                    Text(stringResource(R.string.app_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteEntry = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    linking?.let { key ->
        ModalBottomSheet(onDismissRequest = { linking = null }) {
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Text(
                        stringResource(
                            if (key == "resumeId") R.string.app_link_resume
                            else R.string.app_link_cover_letter
                        ),
                        style = MaterialTheme.typography.headlineSmall,
                    )
                }
                val choices =
                    documents.orEmpty().filter {
                        it.text("type") == if (key == "resumeId") "resume" else "cover-letter"
                    }
                if (choices.isEmpty())
                    item { Text(stringResource(R.string.app_no_documents)) }
                items(choices) { doc ->
                    FilledTonalButton(
                        onClick = {
                            model.run(done = { linking = null }) {
                                model.repository.update(
                                    application.id,
                                    buildJsonObject { put(key, doc.text("id")) },
                                )
                            }
                        },
                        enabled = !state.busy,
                    ) {
                        Text(doc.text("name"))
                    }
                }
            }
        }
    }
    if (contactsEditor) ContactsEditor(model, application) { contactsEditor = false }
}

@Composable
internal fun StageActions(status: String, enabled: Boolean, move: (String, String?) -> Unit) {
    var closing by remember { mutableStateOf(false) }
    var reason by remember { mutableStateOf("no-response") }
    Choice(stringResource(R.string.app_stage), status, Stages.all) {
        if (enabled) {
            if (it == "closed") closing = true else move(it, null)
        }
    }
    if (closing)
        AlertDialog(
            onDismissRequest = { closing = false },
            title = { Text(stringResource(R.string.app_close_application)) },
            text = {
                Choice(stringResource(R.string.app_reason), reason, Stages.reasons) { reason = it }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        move("closed", reason)
                        closing = false
                    }
                ) {
                    Text(stringResource(R.string.app_close_application))
                }
            },
            dismissButton = {
                TextButton(onClick = { closing = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
}

@Composable
internal fun ContactsEditor(model: ApplicationsModel, application: Application, close: () -> Unit) {
    val state by model.state.collectAsState()
    var contacts by remember { mutableStateOf(application.contacts) }
    EditorSheet(
        stringResource(R.string.app_contacts),
        state.busy,
        state.message,
        close,
        save = {
            model.run(done = close) {
                model.repository.update(
                    application.id,
                    buildJsonObject { put("contacts", JsonArray(contacts)) },
                )
            }
        },
    ) {
        contacts.forEachIndexed { index, contact ->
            OutlinedCard {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("name", "role", "type", "email", "phone").forEach { key ->
                        Field(
                            keyLabel(key),
                            contact.text(key),
                            { value ->
                                contacts = contacts.mapIndexed { i, row ->
                                    if (i == index) JsonObject(row + (key to JsonPrimitive(value)))
                                    else row
                                }
                            },
                        )
                    }
                    TextButton(
                        onClick = { contacts = contacts.filterIndexed { i, _ -> i != index } }
                    ) {
                        Text(stringResource(R.string.app_remove_contact))
                    }
                }
            }
        }
        FilledTonalButton(
            onClick = {
                contacts =
                    contacts +
                        buildJsonObject {
                            listOf("name", "role", "type", "email", "phone").forEach { put(it, "") }
                        }
            }
        ) {
            Text(stringResource(R.string.app_add_contact))
        }
    }
}
