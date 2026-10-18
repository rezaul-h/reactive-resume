package me.rxresu.feature.settings

import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.*
import androidx.navigation3.ui.NavDisplay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import me.rxresu.R
import me.rxresu.app
import me.rxresu.core.*
import me.rxresu.core.generated.model.*
import me.rxresu.core.settings.SettingsRepository

@Serializable private data object SettingsHome : NavKey

@Serializable private data class SettingsPage(val title: String) : NavKey

@Composable
fun SettingsScreen(
    account: Account,
    origin: String,
    open: (String) -> Unit,
    placeholder: (String) -> Unit,
    signOut: () -> Unit,
    auth: AuthRepository,
    openPage: String? = null,
    consumeOpenPage: () -> Unit = {},
) {
    val profileLabel = stringResource(R.string.profile)
    val preferencesLabel = stringResource(R.string.preferences)
    val licencesLabel = stringResource(R.string.licences)
    val session by auth.session.collectAsStateWithLifecycle()
    val repository = remember(session?.sessionId) { session?.let { SettingsRepository(auth, it) } }
    val freshProfile by
        (repository?.currentProfile
                ?: remember {
                    kotlinx.coroutines.flow.MutableStateFlow<GetProfile200Response?>(null)
                })
            .collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Sign-out deletes this device's drafts; null while the dialog is closed, else the unsent count.
    var confirmSignOut by remember { mutableStateOf<Int?>(null) }
    val askSignOut: () -> Unit = {
        scope.launch {
            confirmSignOut =
                session?.let {
                    runCatching {
                            Drafts(auth, it, context.app.documentCache).pendingCount()
                        }
                        .getOrDefault(0)
                } ?: 0
        }
    }
    confirmSignOut?.let { unsent ->
        AlertDialog(
            onDismissRequest = { confirmSignOut = null },
            title = { Text(stringResource(R.string.sign_out_title)) },
            text =
                if (unsent > 0) {
                    { Text(pluralStringResource(R.plurals.sign_out_unsent, unsent, unsent)) }
                } else null,
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmSignOut = null
                        signOut()
                    }
                ) {
                    Text(stringResource(R.string.sign_out))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmSignOut = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
    val stack = rememberNavBackStack(SettingsHome)
    // Global search jumps to a settings page.
    LaunchedEffect(openPage) {
        openPage?.let {
            consumeOpenPage()
            while (stack.size > 1) stack.removeAt(stack.lastIndex)
            stack.add(SettingsPage(it))
        }
    }
    NavDisplay(
        backStack = stack,
        onBack = { if (stack.size > 1) stack.removeAt(stack.lastIndex) },
        entryProvider =
            entryProvider {
                entry<SettingsHome> {
                    SettingsRoot(
                        freshProfile?.let { Account(it.id, it.name, it.email, it.image) }
                            ?: account,
                        origin,
                        open,
                        { rawTitle ->
                            val title =
                                when (rawTitle) {
                                    profileLabel -> "Profile"
                                    preferencesLabel -> "Preferences"
                                    licencesLabel -> "Licences"
                                    else -> rawTitle
                                }
                            if (
                                title in
                                    listOf(
                                        "Profile",
                                        "Preferences",
                                        "Account data",
                                        "AI providers",
                                        "API keys",
                                        "Connected applications",
                                        "MCP server",
                                        "Web access",
                                        "Report AI content",
                                        "Blocked authors",
                                        "Licences",
                                    )
                            )
                                stack.add(SettingsPage(title))
                            else placeholder(title)
                        },
                        askSignOut,
                    )
                }
                entry<SettingsPage> { page ->
                    if (page.title == "Licences") LicencesPage { stack.removeAt(stack.lastIndex) }
                    else if (page.title == "Report AI content")
                        me.rxresu.feature.safety.ReportPage { stack.removeAt(stack.lastIndex) }
                    else if (page.title == "Blocked authors")
                        me.rxresu.feature.safety.BlockedAuthorsPage {
                            stack.removeAt(stack.lastIndex)
                        }
                    else
                        SettingsDetail(page.title, repository, origin, open) {
                            stack.removeAt(stack.lastIndex)
                        }
                }
            },
    )
}

internal class SettingsActions {
    var busy by mutableStateOf(false)
    var notice by mutableStateOf<String?>(null)
    var error by mutableStateOf<String?>(null)
    var revision by mutableIntStateOf(0)
}

@Composable
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
private fun SettingsDetail(
    title: String,
    repo: SettingsRepository?,
    origin: String,
    open: (String) -> Unit,
    back: () -> Unit,
) {
    val actions = remember { SettingsActions() }
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf(repo?.cached(title)) }
    var loading by remember { mutableStateOf(data == null) }
    var offline by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val run: (suspend () -> Unit) -> Unit = { operation ->
        if (!actions.busy)
            scope.launch {
                actions.busy = true
                actions.error = null
                actions.notice = null
                try {
                    operation()
                    if (actions.notice == null) actions.notice = resources.getString(R.string.set_changes_saved)
                    actions.revision++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    actions.error = settingsError(context, e)
                } finally {
                    actions.busy = false
                }
            }
    }
    LaunchedEffect(repo, actions.revision) {
        if (repo == null) {
            loading = false
            actions.error = resources.getString(R.string.set_sign_in_required)
            return@LaunchedEffect
        }
        try {
            data = repo.load(title)
            offline = false
            actions.error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            offline = e is ApiError.Offline
            actions.error = settingsError(context, e)
        } finally {
            loading = false
        }
    }
    val export =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/zip")
        ) { uri ->
            if (uri != null && repo != null)
                run {
                    repo.export {
                        context.contentResolver.openOutputStream(uri)
                            ?: error("Cannot open destination.")
                    }
                    actions.notice = resources.getString(R.string.set_export_saved)
                }
        }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(settingsPageTitle(title)) },
                navigationIcon = {
                    IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) }
                },
            )
        }
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = loading && data != null,
            onRefresh = {
                loading = true
                actions.revision++
            },
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            Column(
                Modifier.align(androidx.compose.ui.Alignment.TopCenter)
                    .widthIn(max = 720.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (loading) LoadingIndicator()
                if (actions.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (offline && data != null)
                    AssistChip(
                        onClick = { actions.revision++ },
                        label = { Text(stringResource(R.string.set_offline_chip)) },
                    )
                actions.error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { actions.revision++ }, enabled = !actions.busy) {
                        Text(stringResource(R.string.retry))
                    }
                }
                actions.notice?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
                val enabled = !actions.busy && !offline && repo != null
                when (title) {
                    "Profile" ->
                        (data as? GetProfile200Response)?.let {
                            ProfileSettings(it, repo!!, enabled, run, open, origin)
                        }
                    "Preferences" -> {
                        AppearanceSettings(open)
                        (data as? GetProfile200Response)?.let { profile ->
                            var timezone by
                                remember(profile.timezone) { mutableStateOf(profile.timezone) }
                            SettingsChoice(
                                stringResource(R.string.set_timezone),
                                timezone,
                                java.time.ZoneId.getAvailableZoneIds().sorted(),
                                enabled,
                            ) {
                                timezone = it
                            }
                            Text(stringResource(R.string.set_timezone_hint))
                            Button(
                                onClick = {
                                    run {
                                        repo!!.profile(timezone = timezone)
                                        actions.notice = resources.getString(R.string.set_timezone_saved)
                                    }
                                },
                                enabled = enabled,
                            ) {
                                Text(stringResource(R.string.set_save_timezone))
                            }
                            TextButton(
                                onClick = { timezone = java.time.ZoneId.systemDefault().id },
                                enabled = enabled,
                            ) {
                                Text(stringResource(R.string.set_use_device_timezone))
                            }
                        }
                    }
                    "Account data" -> {
                        Text(stringResource(R.string.set_export_everything), style = MaterialTheme.typography.titleLarge)
                        Text(stringResource(R.string.set_export_body))
                        Button(
                            onClick = {
                                export.launch("reactive-resume-${java.time.LocalDate.now()}.zip")
                            },
                            enabled = enabled,
                        ) {
                            Text(stringResource(R.string.set_export))
                        }
                        Text(stringResource(R.string.set_delete_warning))
                        OutlinedButton(onClick = { open("$origin/dashboard/settings/account") }) {
                            Text(stringResource(R.string.set_delete_account_browser))
                        }
                    }
                    "AI providers" ->
                        ProvidersSettings(
                            (data as? List<*>)?.filterIsInstance<ListAiProviders200ResponseInner>(),
                            repo,
                            enabled,
                            actions,
                            run,
                        )
                    "API keys" ->
                        ApiKeysSettings(
                            (data as? List<*>)?.filterIsInstance<
                                ListApiKeys200ResponseApiKeysInner
                            >(),
                            repo,
                            enabled,
                            run,
                            open,
                            origin,
                        )
                    "Web access" ->
                        (data as? GetWebAccessStatus200Response)?.let {
                            WebSettings(it, repo!!, enabled, actions, run, open)
                        }
                    "Connected applications" -> {
                        Text(stringResource(R.string.set_connected_revoke))
                        Text(stringResource(R.string.set_connected_browser))
                        Button(onClick = { open("$origin/dashboard/settings/ai") }) {
                            Text(stringResource(R.string.set_connected_manage))
                        }
                    }
                    "MCP server" -> {
                        Text(stringResource(R.string.set_mcp_body))
                        Text("$origin/mcp", style = MaterialTheme.typography.bodyLarge)
                        Button(
                            onClick = {
                                context
                                    .getSystemService(android.content.ClipboardManager::class.java)
                                    .setPrimaryClip(
                                        android.content.ClipData.newPlainText(
                                            resources.getString(R.string.set_page_mcp_server),
                                            "$origin/mcp",
                                        )
                                    )
                                actions.notice = resources.getString(R.string.set_copied)
                            }
                        ) {
                            Text(stringResource(R.string.set_copy_address))
                        }
                        OutlinedButton(
                            onClick = { open("https://docs.rxresu.me/guides/using-the-mcp-server") }
                        ) {
                            Text(stringResource(R.string.set_setup_guide))
                        }
                    }
                }
            }
        }
    }
}

internal fun settingsError(context: Context, error: Exception): String =
    when (error) {
        is ApiError.Offline -> context.getString(R.string.set_error_offline)
        is ApiError.SessionExpired -> context.getString(R.string.set_error_session)
        is ApiError.Server ->
            when (error.code) {
                "PRECONDITION_FAILED" -> context.getString(R.string.set_error_encryption)
                "BAD_REQUEST" -> context.getString(R.string.set_error_bad_request)
                "CONFLICT",
                "USERNAME_IS_ALREADY_TAKEN" -> context.getString(R.string.set_error_username_taken)
                else -> context.getString(R.string.set_error_status, error.status)
            }
        is IllegalArgumentException ->
            error.message ?: context.getString(R.string.set_error_check_values)
        else -> context.getString(R.string.set_error_generic)
    }

/** Display title for a settings page; [key] stays English because navigation and search use it. */
@Composable
internal fun settingsPageTitle(key: String): String =
    when (key) {
        "Profile" -> stringResource(R.string.profile)
        "Preferences" -> stringResource(R.string.preferences)
        "Account data" -> stringResource(R.string.set_page_account_data)
        "AI providers" -> stringResource(R.string.set_page_ai_providers)
        "API keys" -> stringResource(R.string.api_keys)
        "Connected applications" -> stringResource(R.string.set_page_connected_apps)
        "MCP server" -> stringResource(R.string.set_page_mcp_server)
        "Web access" -> stringResource(R.string.set_page_web_access)
        "Report AI content" -> stringResource(R.string.set_page_report_ai)
        "Blocked authors" -> stringResource(R.string.set_page_blocked_authors)
        else -> key
    }

@Composable
internal fun SettingsField(
    label: String,
    value: String,
    enabled: Boolean = true,
    secret: Boolean = false,
    change: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = change,
        label = { Text(label) },
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        visualTransformation =
            if (secret) androidx.compose.ui.text.input.PasswordVisualTransformation()
            else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions =
            androidx.compose.foundation.text.KeyboardOptions(
                keyboardType =
                    if (secret) androidx.compose.ui.text.input.KeyboardType.Password
                    else androidx.compose.ui.text.input.KeyboardType.Text,
                autoCorrectEnabled = !secret,
            ),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsChoice(
    label: String,
    value: String,
    values: List<String>,
    enabled: Boolean = true,
    display: (String) -> String = { it },
    select: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    Column {
        OutlinedButton(
            onClick = { expanded = true },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.set_choice_value, label, display(value)))
        }
        if (expanded)
            ModalBottomSheet(onDismissRequest = { expanded = false }) {
                Column(Modifier.padding(horizontal = 24.dp)) {
                    SettingsField(stringResource(R.string.set_choice_search, label), query) { query = it }
                    androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 420.dp)) {
                        items(values.size) { index ->
                            val option = values[index]
                            if (option.contains(query, true))
                                TextButton(
                                    onClick = {
                                        select(option)
                                        expanded = false
                                        query = ""
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(display(option))
                                }
                        }
                    }
                }
            }
    }
}

@Composable
private fun AppearanceSettings(open: (String) -> Unit) {
    val context = LocalContext.current
    Text(stringResource(R.string.set_appearance), style = MaterialTheme.typography.titleLarge)
    if (Build.VERSION.SDK_INT >= 31) {
        val manager = context.getSystemService(UiModeManager::class.java)
        val scope = rememberCoroutineScope()
        var theme by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("System") }
        LaunchedEffect(context) {
            theme =
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    context
                        .getSharedPreferences(
                            "native_appearance",
                            android.content.Context.MODE_PRIVATE,
                        )
                        .getString("theme", "System") ?: "System"
                }
        }
        val themeLabels =
            mapOf(
                "System" to stringResource(R.string.set_theme_system),
                "Light" to stringResource(R.string.set_theme_light),
                "Dark" to stringResource(R.string.set_theme_dark),
            )
        SettingsChoice(
            stringResource(R.string.set_theme),
            theme,
            listOf("System", "Light", "Dark"),
            display = { themeLabels[it] ?: it },
        ) { next ->
            scope.launch {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    context
                        .getSharedPreferences(
                            "native_appearance",
                            android.content.Context.MODE_PRIVATE,
                        )
                        .edit()
                        .putString("theme", next)
                        .apply()
                }
                theme = next
                manager.setApplicationNightMode(
                    when (next) {
                        "Dark" -> UiModeManager.MODE_NIGHT_YES
                        "Light" -> UiModeManager.MODE_NIGHT_NO
                        else -> UiModeManager.MODE_NIGHT_AUTO
                    }
                )
            }
        }
    } else {
        Text(stringResource(R.string.set_theme_follows_device))
    }
    Text(stringResource(R.string.set_paper_white))
    Text(stringResource(R.string.set_interface_language), style = MaterialTheme.typography.titleLarge)
    Text(stringResource(R.string.set_interface_language_body))
    OutlinedButton(
        onClick = {
            val intent =
                if (Build.VERSION.SDK_INT >= 33)
                    Intent(
                        Settings.ACTION_APP_LOCALE_SETTINGS,
                        "package:${context.packageName}".toUri(),
                    )
                else Intent(Settings.ACTION_LOCALE_SETTINGS)
            context.startActivity(intent)
        }
    ) {
        Text(stringResource(R.string.set_language_settings))
    }
    TextButton(onClick = { open("https://crowdin.com/project/reactive-resume") }) {
        Text(stringResource(R.string.set_help_translate))
    }
}
