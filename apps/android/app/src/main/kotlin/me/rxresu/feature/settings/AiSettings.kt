package me.rxresu.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.rxresu.R
import me.rxresu.core.generated.model.*
import me.rxresu.core.settings.SettingsRepository
import me.rxresu.ui.accessibilityLabel

@Composable
internal fun ProvidersSettings(
    providers: List<ListAiProviders200ResponseInner>?,
    repo: SettingsRepository?,
    enabled: Boolean,
    actions: SettingsActions,
    run: (suspend () -> Unit) -> Unit,
) {
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<ListAiProviders200ResponseInner?>(null) }
    var deleting by remember { mutableStateOf<ListAiProviders200ResponseInner?>(null) }
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    Text(stringResource(R.string.set_ai_intro))
    Text(stringResource(R.string.set_ai_privacy))
    if (providers?.isEmpty() == true)
        Text(
            stringResource(R.string.set_ai_empty),
            style = MaterialTheme.typography.titleLarge,
        )
    if (providers?.none { it.managed } == true) {
        Button(onClick = { adding = true }, enabled = enabled) { Text(stringResource(R.string.set_add_ai_provider)) }
    }
    val default = providers?.firstOrNull { it.enabled && it.testStatus == "success" }?.id
    providers?.forEach { provider ->
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(provider.label, style = MaterialTheme.typography.titleLarge)
                Text("${provider.provider.value} · ${provider.model}")
                Text(
                    if (provider.managed) stringResource(R.string.set_managed_by_server)
                    else stringResource(R.string.set_key_preview, provider.apiKeyPreview.toString())
                )
                val status =
                    stringResource(
                        when {
                            provider.testStatus == "failure" -> R.string.set_needs_attention
                            provider.enabled -> R.string.set_ready
                            else -> R.string.set_off
                        }
                    )
                Text(
                    if (provider.id == default) stringResource(R.string.set_status_default, status)
                    else status
                )
                if (provider.testStatus == "failure")
                    Text(
                        stringResource(R.string.set_provider_test_failed),
                        color = MaterialTheme.colorScheme.error,
                    )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            run {
                                val result = repo!!.testProvider(provider.id)
                                actions.notice =
                                    if (result.testStatus == "success") resources.getString(R.string.set_connection_works)
                                    else resources.getString(R.string.set_test_failed)
                            }
                        },
                        enabled = enabled && !provider.managed,
                    ) {
                        Text(stringResource(R.string.set_test))
                    }
                    if (
                        provider.enabled &&
                            provider.testStatus == "success" &&
                            provider.id != default
                    )
                        TextButton(
                            onClick = { run { repo!!.defaultProvider(provider.id) } },
                            enabled = enabled,
                        ) {
                            Text(stringResource(R.string.set_make_default))
                        }
                    if (!provider.managed) {
                        TextButton(onClick = { editing = provider }, enabled = enabled) {
                            Text(stringResource(R.string.set_edit))
                        }
                        TextButton(onClick = { deleting = provider }, enabled = enabled) {
                            Text(stringResource(R.string.set_delete))
                        }
                    }
                }
                if (!provider.managed) {
                    ListItem(
                        content = { Text(stringResource(R.string.set_use_provider)) },
                        supportingContent = {
                            Text(stringResource(R.string.set_use_provider_hint))
                        },
                        trailingContent = {
                            Switch(
                                modifier = Modifier.accessibilityLabel(stringResource(R.string.set_use_provider)),
                                checked = provider.enabled,
                                onCheckedChange = { value ->
                                    run { repo!!.enableProvider(provider.id, value) }
                                },
                                enabled = enabled && provider.testStatus == "success",
                            )
                        },
                    )
                }
            }
        }
    }
    if (adding || editing != null)
        ProviderEditor(
            repo,
            editing,
            enabled,
            actions,
            onClose = {
                adding = false
                editing = null
            },
        ) { kind, label, model, url, key ->
            val id = editing?.id
            run {
                val saved =
                    repo!!.saveProvider(
                        id,
                        kind,
                        label.trim(),
                        model.trim(),
                        url.trim(),
                        key.trim(),
                    )
                adding = false
                editing = null
                val tested = repo.testProvider(saved)
                actions.notice =
                    if (tested.testStatus == "success") resources.getString(R.string.set_provider_saved_tested)
                    else resources.getString(R.string.set_provider_saved_failed)
            }
        }
    deleting?.let { provider ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.set_delete_provider_title)) },
            text = {
                Text(stringResource(R.string.set_delete_provider_body))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleting = null
                        run { repo!!.deleteProvider(provider.id) }
                    },
                    enabled = enabled,
                ) {
                    Text(stringResource(R.string.set_delete))
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProviderEditor(
    repo: SettingsRepository?,
    provider: ListAiProviders200ResponseInner?,
    enabled: Boolean,
    actions: SettingsActions,
    onClose: () -> Unit,
    save: (String, String, String, String, String) -> Unit,
) {
    var kind by remember { mutableStateOf(provider?.provider?.value ?: "openai") }
    var label by remember { mutableStateOf(provider?.label.orEmpty()) }
    var model by remember {
        mutableStateOf(provider?.model ?: providerDefaults.getValue("openai").first)
    }
    var url by remember {
        mutableStateOf(
            provider?.baseURL
                ?: providerDefaults.getValue(provider?.provider?.value ?: "openai").second
        )
    }
    var suggestions by remember(kind) { mutableStateOf<List<String>>(emptyList()) }
    var suggestionsState by remember(kind) { mutableIntStateOf(R.string.set_suggestions_loading) }
    LaunchedEffect(kind) {
        try {
            suggestions = repo?.modelSuggestions(kind).orEmpty()
            suggestionsState =
                if (suggestions.isEmpty()) R.string.set_suggestions_empty
                else R.string.set_suggestions_ready
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            suggestionsState = R.string.set_suggestions_unavailable
        }
    }
    // Deliberately not saveable: secret must never enter saved-instance state.
    var key by remember { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = { if (!actions.busy) onClose() }) {
        Column(
            Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(24.dp)
                .imePadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                stringResource(
                    if (provider == null) R.string.set_add_ai_provider else R.string.set_edit_ai_provider
                ),
                style = MaterialTheme.typography.headlineSmall,
            )
            Text(stringResource(R.string.set_provider_key_note))
            actions.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (provider == null)
                SettingsChoice(
                    stringResource(R.string.set_provider),
                    kind,
                    CreateAiProviderRequest.Provider.entries.map { it.value },
                    enabled,
                ) {
                    kind = it
                    model = providerDefaults.getValue(it).first
                    url = providerDefaults.getValue(it).second
                    key = ""
                }
            SettingsField(stringResource(R.string.set_name), label, enabled) { label = it }
            SettingsField(
                stringResource(
                    if (provider != null || kind == "ollama") R.string.set_api_key_optional
                    else R.string.set_api_key
                ),
                key,
                enabled,
                secret = true,
            ) {
                key = it
            }
            if (provider != null) Text(stringResource(R.string.set_keep_existing_key))
            SettingsField(stringResource(R.string.set_model), model, enabled) { model = it }
            Text(stringResource(suggestionsState))
            if (suggestions.isNotEmpty())
                SettingsChoice(stringResource(R.string.set_suggested_model), model, suggestions, enabled) { model = it }
            SettingsField(stringResource(R.string.set_base_url_optional), url, enabled) { url = it }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { save(kind, label.ifBlank { kind }, model, url, key) },
                    enabled =
                        enabled &&
                            model.isNotBlank() &&
                            (provider != null || kind == "ollama" || key.isNotBlank()),
                ) {
                    Text(stringResource(R.string.set_save_and_test))
                }
                TextButton(onClick = onClose, enabled = !actions.busy) { Text(stringResource(R.string.cancel)) }
            }
        }
    }
}

@Composable
internal fun WebSettings(
    status: GetWebAccessStatus200Response,
    repo: SettingsRepository,
    enabled: Boolean,
    actions: SettingsActions,
    run: (suspend () -> Unit) -> Unit,
    open: (String) -> Unit,
) {
    var editing by remember { mutableStateOf(false) }
    var provider by
        remember(status.provider) { mutableStateOf(status.provider?.value ?: "firecrawl") }
    var key by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    Text(stringResource(R.string.set_web_builtin), style = MaterialTheme.typography.titleLarge)
    Text(stringResource(R.string.set_web_builtin_body))
    HorizontalDivider()
    Text(stringResource(R.string.set_web_enhanced), style = MaterialTheme.typography.titleLarge)
    Text(stringResource(R.string.set_web_enhanced_body))
    Text(
        when {
            status.managed ->
                stringResource(R.string.set_web_managed, status.provider?.value.toString())
            status.configured ->
                stringResource(R.string.set_web_configured, status.provider?.value.toString())
            else -> stringResource(R.string.set_web_optional)
        }
    )
    if (status.configured) {
        Button(
            onClick = {
                run {
                    val result = repo.testWeb()
                    fun outcome(success: Boolean, error: String?) =
                        if (success) resources.getString(R.string.set_web_works)
                        else
                            resources.getString(
                                R.string.set_web_failed,
                                error ?: resources.getString(R.string.set_web_unavailable),
                            )
                    actions.notice =
                        resources.getString(
                            R.string.set_web_test_result,
                            outcome(result.search.success, result.search.error),
                            outcome(result.read.success, result.read.error),
                        )
                }
            },
            enabled = enabled,
        ) {
            Text(stringResource(R.string.set_test_connection))
        }
    }
    if (!status.managed && status.canSave) {
        OutlinedButton(
            onClick = {
                editing = !editing
                key = ""
            },
            enabled = enabled,
        ) {
            Text(
                stringResource(
                    if (status.configured) R.string.set_change_connection else R.string.set_connect_service
                )
            )
        }
        if (status.configured)
            TextButton(onClick = { deleting = true }, enabled = enabled) {
                Text(stringResource(R.string.set_remove_connection))
            }
        if (editing) {
            SettingsChoice(stringResource(R.string.set_provider), provider, listOf("firecrawl", "tavily", "exa"), enabled) {
                provider = it
                key = ""
            }
            SettingsField(stringResource(R.string.set_api_key), key, enabled, secret = true) { key = it.take(2000) }
            Text(stringResource(R.string.set_web_key_note))
            TextButton(
                onClick = {
                    open(
                        when (provider) {
                            "tavily" -> "https://tavily.com"
                            "exa" -> "https://exa.ai"
                            else -> "https://firecrawl.dev"
                        }
                    )
                }
            ) {
                Text(stringResource(R.string.set_get_key))
            }
            Button(
                onClick = {
                    run {
                        repo.saveWeb(provider, key.trim())
                        key = ""
                        editing = false
                        actions.notice = resources.getString(R.string.set_web_saved)
                    }
                },
                enabled = enabled && key.isNotBlank(),
            ) {
                Text(stringResource(R.string.set_save_connection))
            }
            TextButton(
                onClick = {
                    key = ""
                    editing = false
                },
                enabled = enabled,
            ) {
                Text(stringResource(R.string.cancel))
            }
        }
    } else if (!status.managed)
        Text(stringResource(R.string.set_web_admin))
    Text(stringResource(R.string.set_web_assistant_note))
    if (deleting)
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(R.string.set_remove_connection_title)) },
            text = {
                Text(stringResource(R.string.set_remove_connection_body))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleting = false
                        run { repo.deleteWeb() }
                    },
                    enabled = enabled,
                ) {
                    Text(stringResource(R.string.set_remove))
                }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.cancel)) } },
        )
}

private val providerDefaults =
    mapOf(
        "openai" to ("gpt-4.1" to "https://api.openai.com/v1"),
        "anthropic" to ("claude-3-5-sonnet-latest" to "https://api.anthropic.com/v1"),
        "gemini" to ("gemini-2.0-flash" to "https://generativelanguage.googleapis.com/v1beta"),
        "vercel-ai-gateway" to ("openai/gpt-4.1" to "https://ai-gateway.vercel.sh/v3/ai"),
        "openrouter" to ("openai/gpt-4.1" to "https://openrouter.ai/api/v1"),
        "mistral" to ("mistral-large-latest" to "https://api.mistral.ai/v1"),
        "cohere" to ("command-a-03-2025" to "https://api.cohere.com/v2"),
        "xai" to ("grok-4" to "https://api.x.ai/v1"),
        "groq" to ("llama-3.3-70b-versatile" to "https://api.groq.com/openai/v1"),
        "deepseek" to ("deepseek-chat" to "https://api.deepseek.com/v1"),
        "togetherai" to
            ("meta-llama/Meta-Llama-3.3-70B-Instruct-Turbo" to "https://api.together.xyz/v1"),
        "fireworks" to
            ("accounts/fireworks/models/llama-v3p3-70b-instruct" to
                "https://api.fireworks.ai/inference/v1"),
        "cerebras" to ("llama3.3-70b" to "https://api.cerebras.ai/v1"),
        "perplexity" to ("sonar-pro" to "https://api.perplexity.ai"),
        "ollama" to ("llama3.1" to "https://ollama.com/api"),
        "openai-compatible" to ("" to ""),
    )
