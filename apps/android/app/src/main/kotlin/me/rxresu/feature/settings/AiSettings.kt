package me.rxresu.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import me.rxresu.core.generated.model.*
import me.rxresu.core.settings.SettingsRepository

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
    Text(
        "Writing help, tailored suggestions and the assistant. The default provider is used wherever you don't pick another."
    )
    Text(
        "AI sends the context you choose to your provider. Without a connection, nothing is sent to an AI service. Keys are encrypted on the server and never shown again."
    )
    if (providers?.isEmpty() == true)
        Text(
            "No AI providers. Add a connection to get started.",
            style = MaterialTheme.typography.titleLarge,
        )
    if (providers?.none { it.managed } == true) {
        Button(onClick = { adding = true }, enabled = enabled) { Text("Add AI provider") }
    }
    val default = providers?.firstOrNull { it.enabled && it.testStatus == "success" }?.id
    providers?.forEach { provider ->
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(provider.label, style = MaterialTheme.typography.titleLarge)
                Text("${provider.provider.value} · ${provider.model}")
                Text(
                    if (provider.managed) "Managed by your server"
                    else "Key: ${provider.apiKeyPreview}"
                )
                Text(
                    when {
                        provider.testStatus == "failure" -> "Needs attention"
                        provider.enabled -> "Ready"
                        else -> "Off"
                    } + if (provider.id == default) " · Default" else ""
                )
                if (provider.testStatus == "failure")
                    Text(
                        "Connection test failed. Check key, model and base URL.",
                        color = MaterialTheme.colorScheme.error,
                    )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            run {
                                val result = repo!!.testProvider(provider.id)
                                actions.notice =
                                    if (result.testStatus == "success") "Connection works"
                                    else "Test failed. Check key, model and base URL."
                            }
                        },
                        enabled = enabled && !provider.managed,
                    ) {
                        Text("Test")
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
                            Text("Make default")
                        }
                    if (!provider.managed) {
                        TextButton(onClick = { editing = provider }, enabled = enabled) {
                            Text("Edit")
                        }
                        TextButton(onClick = { deleting = provider }, enabled = enabled) {
                            Text("Delete")
                        }
                    }
                }
                if (!provider.managed) {
                    ListItem(
                        content = { Text("Use this provider") },
                        supportingContent = {
                            Text("Only providers that pass their test can be turned on.")
                        },
                        trailingContent = {
                            Switch(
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
                    if (tested.testStatus == "success") "Provider saved and tested."
                    else "Provider saved. Test failed; check key, model and base URL."
            }
        }
    deleting?.let { provider ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete provider?") },
            text = {
                Text("Its saved key is deleted. Conversations using it need another provider.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleting = null
                        run { repo!!.deleteProvider(provider.id) }
                    },
                    enabled = enabled,
                ) {
                    Text("Delete")
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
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
    var suggestionsState by remember(kind) { mutableStateOf("Loading model suggestions…") }
    LaunchedEffect(kind) {
        try {
            suggestions = repo?.modelSuggestions(kind).orEmpty()
            suggestionsState =
                if (suggestions.isEmpty()) "No model suggestions. Enter any supported model ID."
                else "Enter any supported model ID or choose a suggestion."
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            suggestionsState = "Model suggestions unavailable. Enter any supported model ID."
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
                if (provider == null) "Add AI provider" else "Edit AI provider",
                style = MaterialTheme.typography.headlineSmall,
            )
            Text(
                "The key is encrypted on the server and never shown again. Saving tests the connection."
            )
            actions.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (provider == null)
                SettingsChoice(
                    "Provider",
                    kind,
                    CreateAiProviderRequest.Provider.entries.map { it.value },
                    enabled,
                ) {
                    kind = it
                    model = providerDefaults.getValue(it).first
                    url = providerDefaults.getValue(it).second
                    key = ""
                }
            SettingsField("Name", label, enabled) { label = it }
            SettingsField(
                "API key${if (provider != null || kind == "ollama") " (optional)" else ""}",
                key,
                enabled,
                secret = true,
            ) {
                key = it
            }
            if (provider != null) Text("Leave key blank to keep existing key.")
            SettingsField("Model", model, enabled) { model = it }
            Text(suggestionsState)
            if (suggestions.isNotEmpty())
                SettingsChoice("Suggested model", model, suggestions, enabled) { model = it }
            SettingsField("Base URL (optional)", url, enabled) { url = it }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { save(kind, label.ifBlank { kind }, model, url, key) },
                    enabled =
                        enabled &&
                            model.isNotBlank() &&
                            (provider != null || kind == "ollama" || key.isNotBlank()),
                ) {
                    Text("Save and test")
                }
                TextButton(onClick = onClose, enabled = !actions.busy) { Text("Cancel") }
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
    Text("Built-in reader · Active", style = MaterialTheme.typography.titleLarge)
    Text(
        "Reads supported public job pages. No account needed. Saving and preparing jobs works without a connection."
    )
    HorizontalDivider()
    Text("Search and enhanced reading", style = MaterialTheme.typography.titleLarge)
    Text(
        "Search from Applications and the assistant, and read pages the built-in reader can't. One service covers both."
    )
    Text(
        when {
            status.managed ->
                "Provided by your server: ${status.provider?.value}. Ask your administrator about changes."
            status.configured ->
                "${status.provider?.value} · Connection saved · Key stored encrypted"
            else -> "Optional connection"
        }
    )
    if (status.configured) {
        Button(
            onClick = {
                run {
                    val result = repo.testWeb()
                    actions.notice =
                        "Search: ${if(result.search.success) "works" else "failed (${result.search.error ?: "unavailable"})"}. Reading: ${if(result.read.success) "works" else "failed (${result.read.error ?: "unavailable"})"}. Built-in reader remains active. Only this service was tested."
                }
            },
            enabled = enabled,
        ) {
            Text("Test connection")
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
            Text(if (status.configured) "Change connection" else "Connect a service")
        }
        if (status.configured)
            TextButton(onClick = { deleting = true }, enabled = enabled) {
                Text("Remove connection")
            }
        if (editing) {
            SettingsChoice("Provider", provider, listOf("firecrawl", "tavily", "exa"), enabled) {
                provider = it
                key = ""
            }
            SettingsField("API key", key, enabled, secret = true) { key = it.take(2000) }
            Text(
                "Stored encrypted and used only for your requests. Save first, then test; no test runs automatically."
            )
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
                Text("Get a key")
            }
            Button(
                onClick = {
                    run {
                        repo.saveWeb(provider, key.trim())
                        key = ""
                        editing = false
                        actions.notice = "Connection saved. Test search and reading when ready."
                    }
                },
                enabled = enabled && key.isNotBlank(),
            ) {
                Text("Save connection")
            }
            TextButton(
                onClick = {
                    key = ""
                    editing = false
                },
                enabled = enabled,
            ) {
                Text("Cancel")
            }
        }
    } else if (!status.managed)
        Text(
            "Ask your administrator to enable credential encryption or configure a shared connection."
        )
    Text(
        "Assistant requires a tested AI provider. Without an enhanced service, it uses your AI provider's own search where supported and the built-in reader."
    )
    if (deleting)
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Remove connection?") },
            text = {
                Text(
                    "Built-in reader remains active. Search and enhanced reading will use other available capabilities."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleting = false
                        run { repo.deleteWeb() }
                    },
                    enabled = enabled,
                ) {
                    Text("Remove")
                }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } },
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
