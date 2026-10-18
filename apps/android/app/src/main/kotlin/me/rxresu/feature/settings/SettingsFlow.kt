package me.rxresu.feature.settings

import android.app.UiModeManager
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
    val session by auth.session.collectAsStateWithLifecycle()
    val repository = remember(session?.sessionId) { session?.let { SettingsRepository(auth, it) } }
    val freshProfile by
        (repository?.currentProfile
                ?: remember {
                    kotlinx.coroutines.flow.MutableStateFlow<GetProfile200Response?>(null)
                })
            .collectAsStateWithLifecycle()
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
                                    )
                            )
                                stack.add(SettingsPage(title))
                            else placeholder(title)
                        },
                        signOut,
                    )
                }
                entry<SettingsPage> { page ->
                    if (page.title == "Report AI content")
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
    val run: (suspend () -> Unit) -> Unit = { operation ->
        if (!actions.busy)
            scope.launch {
                actions.busy = true
                actions.error = null
                actions.notice = null
                try {
                    operation()
                    if (actions.notice == null) actions.notice = "Changes saved."
                    actions.revision++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    actions.error = settingsError(e)
                } finally {
                    actions.busy = false
                }
            }
    }
    LaunchedEffect(repo, actions.revision) {
        if (repo == null) {
            loading = false
            actions.error = "Sign in to load account settings."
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
            actions.error = settingsError(e)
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
                    actions.notice = "Account export saved. Attachments remain references."
                }
        }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_back), "Back") }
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
                        label = { Text("Offline · showing last fetched settings") },
                    )
                actions.error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { actions.revision++ }, enabled = !actions.busy) {
                        Text("Retry")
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
                                "Timezone",
                                timezone,
                                java.time.ZoneId.getAvailableZoneIds().sorted(),
                                enabled,
                            ) {
                                timezone = it
                            }
                            Text("Interview times, reminders and schedules in Career use it.")
                            Button(
                                onClick = {
                                    run {
                                        repo!!.profile(timezone = timezone)
                                        actions.notice = "Timezone saved."
                                    }
                                },
                                enabled = enabled,
                            ) {
                                Text("Save timezone")
                            }
                            TextButton(
                                onClick = { timezone = java.time.ZoneId.systemDefault().id },
                                enabled = enabled,
                            ) {
                                Text("Use device timezone")
                            }
                        }
                    }
                    "Account data" -> {
                        Text("Export everything", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "All documents, applications and career records as JSON, in one ZIP. Attachments remain references."
                        )
                        Button(
                            onClick = {
                                export.launch("reactive-resume-${java.time.LocalDate.now()}.zip")
                            },
                            enabled = enabled,
                        ) {
                            Text("Export")
                        }
                        Text("Permanently removes everything. Export first if you want a copy.")
                        OutlinedButton(onClick = { open("$origin/dashboard/settings/account") }) {
                            Text("Delete account · opens browser")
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
                        Text("Revoke an application's access to your account.")
                        Text("Connected applications use browser sign-in settings on this server.")
                        Button(onClick = { open("$origin/dashboard/settings/ai") }) {
                            Text("Manage connected applications")
                        }
                    }
                    "MCP server" -> {
                        Text(
                            "Let AI clients like Claude or Cursor read and edit your resumes, using an API key."
                        )
                        Text("$origin/mcp", style = MaterialTheme.typography.bodyLarge)
                        Button(
                            onClick = {
                                context
                                    .getSystemService(android.content.ClipboardManager::class.java)
                                    .setPrimaryClip(
                                        android.content.ClipData.newPlainText(
                                            "MCP server",
                                            "$origin/mcp",
                                        )
                                    )
                                actions.notice = "Copied"
                            }
                        ) {
                            Text("Copy address")
                        }
                        OutlinedButton(
                            onClick = { open("https://docs.rxresu.me/guides/using-the-mcp-server") }
                        ) {
                            Text("Setup guide")
                        }
                    }
                }
            }
        }
    }
}

internal fun settingsError(error: Exception): String =
    when (error) {
        is ApiError.Offline -> "Cannot reach server. Reconnect to edit settings."
        is ApiError.SessionExpired -> "Session expired. Sign in again."
        is ApiError.Server ->
            when (error.code) {
                "PRECONDITION_FAILED" ->
                    "Credential encryption is not configured on this server. Contact your administrator."
                "BAD_REQUEST" -> "Check the entered values and try again."
                "CONFLICT",
                "USERNAME_IS_ALREADY_TAKEN" -> "That username is unavailable."
                else -> "Request failed (${error.status}). Try again."
            }
        is IllegalArgumentException -> error.message ?: "Check entered values."
        else -> "Couldn't complete this request. Try again."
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
            Text("$label: $value")
        }
        if (expanded)
            ModalBottomSheet(onDismissRequest = { expanded = false }) {
                Column(Modifier.padding(horizontal = 24.dp)) {
                    SettingsField("Search $label", query) { query = it }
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
                                    Text(option)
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
    Text("Appearance", style = MaterialTheme.typography.titleLarge)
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
        SettingsChoice("Theme", theme, listOf("System", "Light", "Dark")) { next ->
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
        Text("Theme follows your device. Change appearance in Android Display settings.")
    }
    Text("Resumes always render on white paper, whatever the theme.")
    Text("Interface language", style = MaterialTheme.typography.titleLarge)
    Text(
        "Native Settings currently supports English. Android manages interface language preferences. Each resume sets its own language in Design."
    )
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
        Text("Language settings")
    }
    TextButton(onClick = { open("https://crowdin.com/project/reactive-resume") }) {
        Text("Help translate")
    }
}
