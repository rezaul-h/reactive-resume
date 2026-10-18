package me.rxresu.feature.publicresume

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.rxresu.R
import me.rxresu.core.DiscoverApi

/**
 * Report and block for shared resumes (store-review safety). Placeholder seam: the coordinator
 * swaps the implementation for AND-W5's shared safety layer at merge.
 */
interface PublicSafetyActions {
    /** Throws when the device setting can't be read; callers show that instead of the resume. */
    fun isBlocked(author: String): Boolean

    fun block(author: String, blocked: Boolean)

    suspend fun report(reason: String, content: String, note: String)
}

/**
 * Device-only blocks scoped to account and server (old app `safety.ts`); reports go to the server's
 * private `POST /ai/content-reports` queue as `public-resume`.
 */
class LocalPublicSafety(context: Context, private val api: DiscoverApi) : PublicSafetyActions {
    private val prefs = context.getSharedPreferences("public-resume-blocks", Context.MODE_PRIVATE)

    /** Null when signed out: blocks belong to an account, so there is nothing to read. */
    private fun key(author: String) = api.owner?.let { "${it.storageKey}:${author.lowercase()}" }

    override fun isBlocked(author: String) =
        key(author)?.let { prefs.getBoolean(it, false) } == true

    override fun block(author: String, blocked: Boolean) {
        val key = checkNotNull(key(author)) { "Sign in to block authors." }
        val saved =
            prefs.edit().run { if (blocked) putBoolean(key, true) else remove(key) }.commit()
        check(saved) { "Blocked-author setting not saved." }
    }

    override suspend fun report(reason: String, content: String, note: String) =
        api.report("public-resume", reason, content, note)
}

private val REASONS =
    listOf(
        "hate" to R.string.report_reason_hate,
        "sexual" to R.string.report_reason_sexual,
        "violence" to R.string.report_reason_violence,
        "dangerous" to R.string.report_reason_dangerous,
        "other" to R.string.report_reason_other,
    )

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReportSheet(
    origin: String,
    initialContent: String,
    safety: PublicSafetyActions,
    onDismiss: () -> Unit,
    onSent: (Boolean) -> Unit,
) {
    var content by rememberSaveable { mutableStateOf(initialContent.take(20_000)) }
    var note by rememberSaveable { mutableStateOf("") }
    var reason by rememberSaveable { mutableStateOf("other") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    ModalBottomSheet(onDismissRequest = { if (!busy) onDismiss() }) {
        Column(
            Modifier.verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(R.string.public_report),
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                stringResource(R.string.report_disclosure, origin),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                content,
                { content = it.take(20_000) },
                label = { Text(stringResource(R.string.report_content)) },
                enabled = !busy,
                minLines = 2,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                stringResource(R.string.report_reason),
                style = MaterialTheme.typography.labelLarge,
            )
            Column {
                REASONS.forEach { (value, label) ->
                    Row(
                        Modifier.fillMaxWidth()
                            .selectable(reason == value, !busy, Role.RadioButton) { reason = value }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(reason == value, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(stringResource(label))
                    }
                }
            }
            OutlinedTextField(
                note,
                { note = it.take(1_000) },
                label = { Text(stringResource(R.string.report_note)) },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = {
                    busy = true
                    scope.launch {
                        val sent = runCatching { safety.report(reason, content, note) }.isSuccess
                        busy = false
                        onSent(sent)
                    }
                },
                enabled = !busy && content.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(if (busy) R.string.report_sending else R.string.report_send))
            }
        }
    }
}
