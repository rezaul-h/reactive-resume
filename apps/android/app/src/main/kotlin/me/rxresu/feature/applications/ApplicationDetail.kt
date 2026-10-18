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
                model.message(
                    "Notifications denied. Calendar export remains available; enable notifications in system settings to receive reminders."
                )
        }
    val upload =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null)
                model.run("PDF attached") {
                    val file =
                        withContext(Dispatchers.IO) {
                            val bytes =
                                context.contentResolver.openInputStream(uri)?.use { input ->
                                    val output = java.io.ByteArrayOutputStream()
                                    val buffer = ByteArray(8192)
                                    var count: Int
                                    while (input.read(buffer).also { count = it } != -1) {
                                        require(output.size() + count <= 10 * 1024 * 1024) {
                                            "Choose a PDF up to 10 MiB."
                                        }
                                        output.write(buffer, 0, count)
                                    }
                                    output.toByteArray()
                                } ?: error("Could not read file")
                            require(
                                bytes.take(5).toByteArray().toString(Charsets.US_ASCII) == "%PDF-"
                            ) {
                                "Choose a PDF."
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
            "Overview",
            "Timeline",
            "Interviews",
            "Notes",
            "Documents",
            "Fit",
            "Apply",
            "Prepare",
            "Practise",
            "Debrief",
            "Messages",
            "Saved",
        )
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(application.company) },
                navigationIcon = {
                    IconButton(onClick = back) {
                        Icon(painterResource(R.drawable.ic_back), "Back to applications")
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
                        Text("Edit")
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
                    Tab(selected = tab == index, onClick = { tab = index }, text = { Text(name) })
                }
            }
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (state.offline)
                Text(
                    "Offline · cached application",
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
                                    key.replace(Regex("([a-z])([A-Z])"), "$1 $2").replaceFirstChar {
                                        it.uppercase()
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
                                headlineContent = { Text("Local reminders") },
                                supportingContent = {
                                    Text(
                                        "Approximately 15 minutes before interviews and follow-up deadlines. Delivery may be delayed by battery settings."
                                    )
                                },
                                trailingContent = {
                                    Switch(
                                        modifier =
                                            Modifier.semantics {
                                                contentDescription = "Local reminders"
                                            },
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
                            Text("Contacts", style = MaterialTheme.typography.titleMedium)
                            OutlinedButton(onClick = { contactsEditor = true }) {
                                Text("Edit contacts")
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
                                Text("Share calendar (.ics)")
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
                                Text(if (tab == 2) "Schedule interview" else "Log a note")
                            }
                        }
                        val entries =
                            application.activity
                                .filter { tab != 2 || it.text("type") == "interview" }
                                .sortedByDescending { it.text("at") }
                        if (entries.isEmpty())
                            item {
                                Text(
                                    if (tab == 2) "No interviews scheduled."
                                    else "No timeline entries."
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
                                                event.text("kind") + " interview"
                                            }
                                        },
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                    Text(dateLabel(event.text("at")))
                                    if (event.text("type") == "interview")
                                        Text(
                                            "${event.text("durationMinutes")} min · ${event.text("location")}\n${event.text("notes")}"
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
                                            Text("Edit")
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
                                                Text("Delete")
                                            }
                                    }
                                }
                            }
                        }
                    }
                    3 ->
                        item {
                            Field(
                                "Notes",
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
                                    "Server notes changed since this draft. Review before saving; Save replaces the server notes.",
                                    color = MaterialTheme.colorScheme.error,
                                )
                            Text(
                                "Unsaved notes stay on this device until you save them.",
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
                                Text("Save notes")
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
                                        if (kind == "resume") "Resume" else "Cover letter",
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
                                            Text("Open in builder")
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
                                            Text("Unlink document")
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            model.run("Choose a document") {
                                                documents = model.repository.documents()
                                                linking = key
                                            }
                                        },
                                        enabled = !state.busy,
                                    ) {
                                        Text("Link saved document")
                                    }
                                    val urlKey =
                                        if (kind == "resume") "resumeFileUrl" else "coverLetterUrl"
                                    val nameKey =
                                        if (kind == "resume") "resumeFileName"
                                        else "coverLetterName"
                                    if (application.text(urlKey).isNotBlank()) {
                                        Text(application.text(nameKey).ifBlank { "Attached PDF" })
                                        TextButton(
                                            onClick = {
                                                model.run {
                                                    model.repository.detach(application.id, kind)
                                                }
                                            },
                                            enabled = !state.busy,
                                        ) {
                                            Text("Remove PDF")
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            uploadKind = kind
                                            upload.launch(arrayOf("application/pdf"))
                                        },
                                        enabled = !state.busy,
                                    ) {
                                        Text("Attach PDF")
                                    }
                                }
                            }
                        }
                        item {
                            Text("Sent documents", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Resume version: ${application.text("sentResumeVersionId").ifBlank { "Not captured" }}\nLetter version: ${application.text("sentCoverLetterVersionId").ifBlank { "Not captured" }}\nCheck score at send: ${application.text("sentCheckScore").ifBlank { "Not captured" }}"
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
            title = { Text("Delete timeline entry?") },
            text = { Text("This permanently removes the entry.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        model.run("Entry deleted", done = { deleteEntry = null }) {
                            model.repository.deleteEntry(application.id, event.text("id"))
                        }
                    },
                    enabled = !state.busy,
                ) {
                    Text("Delete")
                }
            },
            dismissButton = { TextButton(onClick = { deleteEntry = null }) { Text("Cancel") } },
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
                        "Link ${if (key == "resumeId") "resume" else "cover letter"}",
                        style = MaterialTheme.typography.headlineSmall,
                    )
                }
                val choices =
                    documents.orEmpty().filter {
                        it.text("type") == if (key == "resumeId") "resume" else "cover-letter"
                    }
                if (choices.isEmpty())
                    item { Text("No saved documents of this type. Create one in Documents first.") }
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
    Choice("Stage", status, Stages.all) {
        if (enabled) {
            if (it == "closed") closing = true else move(it, null)
        }
    }
    if (closing)
        AlertDialog(
            onDismissRequest = { closing = false },
            title = { Text("Close application") },
            text = { Choice("Reason", reason, Stages.reasons) { reason = it } },
            confirmButton = {
                TextButton(
                    onClick = {
                        move("closed", reason)
                        closing = false
                    }
                ) {
                    Text("Close application")
                }
            },
            dismissButton = { TextButton(onClick = { closing = false }) { Text("Cancel") } },
        )
}

@Composable
internal fun ContactsEditor(model: ApplicationsModel, application: Application, close: () -> Unit) {
    val state by model.state.collectAsState()
    var contacts by remember { mutableStateOf(application.contacts) }
    EditorSheet(
        "Contacts",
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
                            key.replaceFirstChar { it.uppercase() },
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
                        Text("Remove contact")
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
            Text("Add contact")
        }
    }
}
