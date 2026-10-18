package me.rxresu.feature.safety

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.rxresu.R
import me.rxresu.core.safety.*

/**
 * Store-review safety: the per-operation disclosure for [AiConsent]. Mounted once at the app root;
 * dismissing or Back declines, and nothing is sent.
 */
@Composable
fun AiConsentHost() {
    val request by AiConsent.request.collectAsStateWithLifecycle()
    val question = request ?: return
    val data =
        stringResource(
            when (question.kind) {
                AiDataKind.ConnectionTest -> R.string.consent_data_test
                AiDataKind.Recording -> R.string.consent_data_recording
                AiDataKind.Speech -> R.string.consent_data_speech
                AiDataKind.Content -> R.string.consent_data_content
            }
        )
    AlertDialog(
        onDismissRequest = question::decline,
        icon = { Icon(painterResource(R.drawable.ic_auto_awesome), null) },
        title = { Text(stringResource(R.string.consent_title, question.providerLabel)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.consent_server, question.server))
                Text(stringResource(R.string.consent_provider, question.destination))
                Text(data)
                question.webService?.let { Text(stringResource(R.string.consent_web, it)) }
                if (question.scheduled) Text(stringResource(R.string.consent_schedule))
                Text(
                    stringResource(R.string.consent_retention),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = question::allow) {
                Text(
                    stringResource(
                        if (question.scheduled) R.string.consent_allow_schedule
                        else R.string.consent_allow
                    )
                )
            }
        },
        dismissButton = {
            TextButton(onClick = question::decline) {
                Text(stringResource(R.string.consent_decline))
            }
        },
    )
}

private val reasons =
    listOf(
        ReportReason.Hate to R.string.report_reason_hate,
        ReportReason.Sexual to R.string.report_reason_sexual,
        ReportReason.Violence to R.string.report_reason_violence,
        ReportReason.Dangerous to R.string.report_reason_dangerous,
        ReportReason.Other to R.string.report_reason_other,
    )

/**
 * Private report to the server operator. `source`: assistant, writing, letter, career, import,
 * public-resume or other. The text stays editable until the server confirms receipt.
 */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun ReportSheet(source: ReportSource, initial: String, onDismiss: () -> Unit) {
    val repo = rememberContentReports() ?: return
    var content by remember { mutableStateOf(initial.take(20_000)) }
    var note by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf(ReportReason.Other) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var sent by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(
                    if (source == ReportSource.PublicResume) R.string.report_resume
                    else R.string.report_ai_content
                ),
                style = MaterialTheme.typography.titleLarge,
            )
            if (sent) {
                Text(stringResource(R.string.report_received))
                Button(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                    Text(stringResource(R.string.close))
                }
                return@Column
            }
            Text(
                stringResource(R.string.report_disclosure, repo.server),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                content,
                { content = it.take(20_000) },
                Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.report_content)) },
                enabled = !busy,
                minLines = 3,
                maxLines = 10,
            )
            Text(
                stringResource(R.string.report_reason),
                style = MaterialTheme.typography.labelLarge,
            )
            reasons.forEach { (value, label) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(
                        selected = reason == value,
                        onClick = { reason = value },
                        enabled = !busy,
                    )
                    Text(stringResource(label))
                }
            }
            OutlinedTextField(
                note,
                { note = it.take(1_000) },
                Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.report_note)) },
                enabled = !busy,
                maxLines = 4,
            )
            if (failed)
                Text(
                    stringResource(R.string.report_failed),
                    color = MaterialTheme.colorScheme.error,
                )
            Button(
                onClick = {
                    busy = true
                    failed = false
                    scope.launch {
                        try {
                            repo.report(source, reason, content, note)
                            sent = true
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            failed = true
                        } finally {
                            busy = false
                        }
                    }
                },
                enabled = !busy && content.isNotBlank(),
                modifier = Modifier.align(Alignment.End),
            ) {
                Text(stringResource(if (busy) R.string.report_sending else R.string.report_send))
            }
        }
    }
}

/** A small "Report AI content" action for AI output shown outside the assistant. */
@Composable
fun ReportAiButton(source: ReportSource, text: String) {
    var open by remember { mutableStateOf(false) }
    if (text.isBlank()) return
    TextButton(onClick = { open = true }, contentPadding = PaddingValues(horizontal = 0.dp)) {
        Icon(painterResource(R.drawable.ic_flag), null, Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(
            stringResource(R.string.report_ai_content),
            style = MaterialTheme.typography.labelMedium,
        )
    }
    if (open) ReportSheet(source, text) { open = false }
}

/** Settings → Report AI content: report anything the AI produced, with no message preselected. */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun ReportPage(back: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.report_ai_content)) },
                navigationIcon = {
                    IconButton(onClick = back) {
                        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
                    }
                },
            )
        }
    ) { padding ->
        Column(
            Modifier.padding(padding).padding(24.dp).widthIn(max = 720.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(R.string.report_settings_body))
            Button(onClick = { open = true }) {
                Text(stringResource(R.string.report_ai_content))
            }
        }
    }
    if (open) ReportSheet(ReportSource.Other, "") { open = false }
}

@Composable
private fun rememberContentReports(): ContentReports? {
    val app = LocalContext.current.applicationContext as me.rxresu.App
    val session by app.auth.session.collectAsStateWithLifecycle()
    return remember(session?.sessionId) { session?.let { ContentReports(app.auth, it) } }
}

/** Confirms blocking a shared-resume author; [onBlocked] runs after the block is stored. */
@Composable
fun BlockAuthorDialog(username: String, onDismiss: () -> Unit, onBlocked: () -> Unit) {
    val app = LocalContext.current.applicationContext as me.rxresu.App
    val session by app.auth.session.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(painterResource(R.drawable.ic_block), null) },
        title = { Text(stringResource(R.string.block_author, username)) },
        text = { Text(stringResource(R.string.block_author_body, username)) },
        confirmButton = {
            TextButton(
                onClick = {
                    val owner = session ?: return@TextButton onDismiss()
                    scope.launch {
                        app.blockedAuthors.block(owner, username)
                        onBlocked()
                    }
                }
            ) {
                Text(stringResource(R.string.block_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/**
 * Settings → Blocked authors: the shared-resume authors blocked for this account on this server.
 */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun BlockedAuthorsPage(back: () -> Unit) {
    val app = LocalContext.current.applicationContext as me.rxresu.App
    val session by app.auth.session.collectAsStateWithLifecycle()
    val owner = session
    val blocked by
        remember(owner?.sessionId) {
                owner?.let { app.blockedAuthors.blocked(it) }
                    ?: kotlinx.coroutines.flow.flowOf(emptySet())
            }
            .collectAsStateWithLifecycle(emptySet())
    val scope = rememberCoroutineScope()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.blocked_authors)) },
                navigationIcon = {
                    IconButton(onClick = back) {
                        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
                    }
                },
            )
        }
    ) { padding ->
        Column(Modifier.padding(padding).widthIn(max = 720.dp)) {
            Text(
                stringResource(R.string.blocked_authors_body),
                Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (blocked.isEmpty())
                Text(
                    stringResource(R.string.blocked_authors_empty),
                    Modifier.padding(horizontal = 24.dp),
                )
            blocked.sorted().forEach { username ->
                ListItem(
                    content = { Text(username) },
                    trailingContent = {
                        TextButton(
                            onClick = {
                                owner?.let {
                                    scope.launch { app.blockedAuthors.unblock(it, username) }
                                }
                            }
                        ) {
                            Text(stringResource(R.string.unblock_author))
                        }
                    },
                )
            }
        }
    }
}
