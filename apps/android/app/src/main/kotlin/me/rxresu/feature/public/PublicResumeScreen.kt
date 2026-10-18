package me.rxresu.feature.publicresume

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import me.rxresu.R
import me.rxresu.app
import me.rxresu.core.*
import me.rxresu.feature.builder.PdfPages
import me.rxresu.feature.builder.rasterize

private sealed interface Load {
    data object Loading : Load

    data object Locked : Load

    data object Unavailable : Load

    data object Offline : Load

    data class Ready(
        val resume: JsonObject,
        val blocks: List<ReflowBlock>,
        val titles: Map<String, String>,
    ) : Load
}

private val SAFE_LINK = Regex("^(https?:|mailto:|tel:)", RegexOption.IGNORE_CASE)

/**
 * A shared resume opened from an App Link, read from the link's server. Recruiter view: the owner's
 * name leads, the resume reflows as native text (or the exact pages), and Download PDF is the one
 * action. Works signed out, like the web; report and block ask to sign in when used. Password links
 * ask first; off, unknown or trashed links read the same.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PublicResumeScreen(
    origin: String,
    username: String,
    initialSlug: String,
    auth: AuthRepository,
    back: () -> Unit,
) {
    val session by auth.session.collectAsStateWithLifecycle()
    // The account counts only on the server that hosts the resume.
    val owner = session?.takeIf { originOf(it.origin) == originOf(origin) }
    val context = LocalContext.current
    val api = remember(origin, owner?.sessionId) { DiscoverApi(auth, owner, origin) }
    val safety: PublicSafetyActions = remember(api) { LocalPublicSafety(context, api) }
    var slug by rememberSaveable { mutableStateOf(initialSlug) }
    var attempt by remember { mutableIntStateOf(0) }
    var blocked by remember { mutableStateOf<Boolean?>(null) }
    var state by remember { mutableStateOf<Load>(Load.Loading) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val blockFailed = stringResource(R.string.public_block_failed)

    LaunchedEffect(attempt) { blocked = runCatching { safety.isBlocked(username) }.getOrNull() }
    LaunchedEffect(attempt, blocked) {
        if (blocked != false) return@LaunchedEffect
        state = Load.Loading
        state =
            try {
                val resume = api.get(username, slug)
                // A renamed resume's old address still finds it for 30 days; use the current one.
                resume["slug"]?.jsonPrimitive?.contentOrNull?.let { slug = it }
                val data = resume.getValue("data").jsonObject
                val order = reflowOrder(context.app.engine, data)
                val blocks = Reflow.blocks(data, order)
                val titles = blocks.associate { block ->
                    block.sectionId to
                        (runCatching {
                            context.app.engine
                                .call(
                                    "resume.sectionTitle",
                                    buildJsonObject {
                                        put("data", data)
                                        put("sectionId", block.sectionId)
                                    }
                                        .toString(),
                                )
                                .json
                                ?.let { Json.parseToJsonElement(it).string }
                        }
                            .getOrNull() ?: block.sectionId)
                }
                Load.Ready(resume, blocks, titles)
            } catch (error: CancellationException) {
                throw error
            } catch (error: ApiError.Server) {
                if (error.code == "NEED_PASSWORD") Load.Locked else Load.Unavailable
            } catch (_: ApiError.Offline) {
                Load.Offline
            } catch (_: Exception) {
                Load.Unavailable
            }
    }

    val setBlocked: (Boolean) -> Unit = { value ->
        try {
            safety.block(username, value)
            blocked = value
        } catch (_: Exception) {
            scope.launch { snackbar.showSnackbar(blockFailed) }
        }
    }

    when {
        blocked == null ->
            Unavailable(
                R.string.public_safety_unreadable,
                R.string.public_blocked_body,
                R.string.retry,
                { attempt++ },
                back,
            )
        blocked == true ->
            Unavailable(
                R.string.public_blocked,
                R.string.public_blocked_body,
                R.string.public_unblock,
                { setBlocked(false) },
                back,
            )
        else ->
            when (val current = state) {
                Load.Loading ->
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        @OptIn(ExperimentalMaterial3ExpressiveApi::class) LoadingIndicator()
                    }
                Load.Locked ->
                    PasswordPrompt(api, username, slug, back) {
                        state = Load.Loading
                        attempt++
                    }
                Load.Unavailable ->
                    Unavailable(
                        R.string.public_unavailable,
                        R.string.public_unavailable_body,
                        R.string.close,
                        back,
                        back,
                    )
                Load.Offline ->
                    Unavailable(R.string.public_offline, null, R.string.retry, { attempt++ }, back)
                is Load.Ready ->
                    Viewer(
                        api,
                        safety,
                        username,
                        slug,
                        current,
                        snackbar,
                        session == null,
                        back,
                        { state = Load.Locked },
                    ) {
                        setBlocked(true)
                    }
            }
    }
}

/** Section order the PDF prints, page by page, from native-core's semantic tree. */
private suspend fun reflowOrder(engine: NativeCoreEngine, data: JsonObject): List<ReflowSection> {
    val pages = data.at("metadata", "layout", "pages") as? JsonArray ?: return emptyList()
    val template = data.at("metadata", "template") ?: JsonPrimitive("azurill")
    val into = mutableListOf<ReflowSection>()
    pages.forEachIndexed { index, page ->
        suspend fun tree(showHeader: Boolean?) =
            Json.parseToJsonElement(
                    engine
                        .call(
                            "resume.semanticTree",
                            buildJsonObject {
                                put("data", data)
                                put("template", template)
                                put("page", page)
                                put("pageNumber", index + 1)
                                showHeader?.let { put("showHeader", it) }
                            }
                                .toString(),
                        )
                        .json ?: "{}"
                )
                .jsonObject
        // The core reports whether this page shows the header; rebuild with it when it does.
        var result = tree(null)
        if (result["showHeader"].bool == true) result = tree(true)
        Reflow.collect(result["tree"], into)
    }
    return into
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Viewer(
    api: DiscoverApi,
    safety: PublicSafetyActions,
    username: String,
    slug: String,
    ready: Load.Ready,
    snackbar: SnackbarHostState,
    signedOut: Boolean,
    back: () -> Unit,
    relock: () -> Unit,
    block: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val data = ready.resume.getValue("data").jsonObject
    val basics = data["basics"]
    val name =
        basics.at("name").string?.takeIf { it.isNotBlank() }
            ?: ready.resume["name"].string.orEmpty()
    val downloads = ready.resume["showDownloadButtons"].bool != false
    var pagesView by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var reporting by remember { mutableStateOf(false) }
    var confirmBlock by remember { mutableStateOf(false) }
    var signIn by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    val url = api.url(username, slug)
    val shareLabel = stringResource(R.string.public_share)
    val sentText = stringResource(R.string.report_sent)
    val failedText = stringResource(R.string.report_failed)
    val offlineText = stringResource(R.string.public_download_offline)
    val downloadFailed = stringResource(R.string.public_download_failed)
    val retry = stringResource(R.string.retry)
    val fallbackName = stringResource(R.string.public_resume)

    fun share() =
        context.startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url),
                shareLabel,
            )
        )

    fun download() {
        if (downloading) return
        downloading = true
        scope.launch {
            try {
                val pdf = api.pdf(username, slug, name.ifBlank { fallbackName })
                val file =
                    withContext(Dispatchers.IO) {
                        val dir = File(context.cacheDir, "exports/public").apply { mkdirs() }
                        dir.listFiles()?.forEach { it.delete() }
                        File(dir, pdf.filename).apply { writeBytes(pdf.bytes) }
                    }
                val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
                context.startActivity(
                    Intent.createChooser(
                        Intent(Intent.ACTION_SEND)
                            .setType("application/pdf")
                            .putExtra(Intent.EXTRA_STREAM, uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                        fallbackName,
                    )
                )
                api.recordDownload(username, slug)
            } catch (error: CancellationException) {
                throw error
            } catch (error: ApiError.Server) {
                // The password unlock lasts 10 minutes; past that the server asks again.
                if (error.code == "NEED_PASSWORD") relock()
                else if (
                    snackbar.showSnackbar(downloadFailed, retry) == SnackbarResult.ActionPerformed
                )
                    download()
            } catch (error: Exception) {
                val text = if (error is ApiError.Offline) offlineText else downloadFailed
                if (snackbar.showSnackbar(text, retry) == SnackbarResult.ActionPerformed) download()
            } finally {
                downloading = false
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(name, maxLines = 1)
                        val subtitle =
                            listOfNotNull(
                                    basics.at("headline").string,
                                    basics.at("location").string,
                                )
                                .filter { it.isNotBlank() }
                                .joinToString(" · ")
                        if (subtitle.isNotEmpty())
                            Text(subtitle, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = back) {
                        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
                    }
                },
                actions = {
                    IconButton(onClick = ::share) {
                        Icon(painterResource(R.drawable.ic_share), shareLabel)
                    }
                    Box {
                        IconButton(onClick = { menu = true }) {
                            Icon(
                                painterResource(R.drawable.ic_more),
                                stringResource(R.string.public_more),
                            )
                        }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.public_report)) },
                                leadingIcon = { Icon(painterResource(R.drawable.ic_flag), null) },
                                onClick = {
                                    menu = false
                                    if (api.owner == null) signIn = true else reporting = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.public_block)) },
                                leadingIcon = { Icon(painterResource(R.drawable.ic_block), null) },
                                onClick = {
                                    menu = false
                                    if (api.owner == null) signIn = true else confirmBlock = true
                                },
                            )
                        }
                    }
                },
            )
        },
        bottomBar = {
            if (downloads)
                BottomAppBar {
                    Button(
                        onClick = ::download,
                        enabled = !downloading,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_download), null)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(
                                if (downloading) R.string.public_downloading
                                else R.string.public_download
                            )
                        )
                    }
                }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            SingleChoiceSegmentedButtonRow(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                listOf(R.string.public_view_text, R.string.public_view_pages).forEachIndexed {
                    index,
                    label ->
                    SegmentedButton(
                        selected = pagesView == (index == 1),
                        onClick = { pagesView = index == 1 },
                        shape = SegmentedButtonDefaults.itemShape(index, 2),
                    ) {
                        Text(stringResource(label))
                    }
                }
            }
            if (pagesView) Pages(api, username, slug, data, fallbackName)
            else ReflowText(data, ready)
        }
    }

    if (reporting)
        ReportSheet(api.origin, url, safety, onDismiss = { reporting = false }) { sent ->
            if (sent) reporting = false
            scope.launch { snackbar.showSnackbar(if (sent) sentText else failedText) }
        }
    if (signIn)
        AlertDialog(
            onDismissRequest = { signIn = false },
            title = { Text(stringResource(R.string.public_sign_in)) },
            text = {
                Text(stringResource(R.string.public_sign_in_body, api.origin.substringAfter("://")))
            },
            confirmButton = {
                // Signed out, leaving the viewer shows sign-in; signed in elsewhere, it just
                // closes.
                if (signedOut)
                    TextButton(
                        onClick = {
                            signIn = false
                            back()
                        }
                    ) {
                        Text(stringResource(R.string.public_sign_in_action))
                    }
            },
            dismissButton = {
                TextButton(onClick = { signIn = false }) {
                    Text(stringResource(if (signedOut) R.string.cancel else R.string.close))
                }
            },
        )
    if (confirmBlock)
        AlertDialog(
            onDismissRequest = { confirmBlock = false },
            title = { Text(stringResource(R.string.public_block_title, username)) },
            text = { Text(stringResource(R.string.public_block_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmBlock = false
                        block()
                    }
                ) {
                    Text(stringResource(R.string.public_block))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmBlock = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
}

/** Paper colours on purpose: the reflow is the resume, not app chrome (web uses white too). */
@Composable
private fun ReflowText(data: JsonObject, ready: Load.Ready) {
    val basics = data["basics"]
    val uri = LocalUriHandler.current
    val ink = Color(0xFF1A1A1A)
    val muted = Color(0xFF555555)
    val accent = readableAccent(data.at("metadata", "design", "colors", "primary").string)
    val body = MaterialTheme.typography.bodyLarge.copy(color = ink, fontSize = 15.sp)
    val open: (String) -> Unit = {
        if (SAFE_LINK.containsMatchIn(it)) runCatching { uri.openUri(it) }
    }
    @Composable
    fun Rich(html: String) {
        if (html.isBlank()) return
        val text =
            remember(html) {
                androidx.compose.ui.text.AnnotatedString.fromHtml(
                    html,
                    linkInteractionListener = { link ->
                        (link as? LinkAnnotation.Url)?.url?.let(open)
                    },
                )
            }
        Text(text, style = body)
    }
    LazyColumn(
        Modifier.fillMaxSize().background(Color.White),
        contentPadding = PaddingValues(20.dp, 24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    basics.at("name").string.orEmpty(),
                    fontSize = 26.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ink,
                    modifier = Modifier.semantics { heading() },
                )
                listOfNotNull(basics.at("headline").string, basics.at("location").string)
                    .filter { it.isNotBlank() }
                    .takeIf { it.isNotEmpty() }
                    ?.let { Text(it.joinToString(" · "), color = muted) }
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Reflow.contacts(basics).forEach { contact ->
                        val icon =
                            when (contact.kind) {
                                "email" -> R.drawable.ic_mail
                                "phone" -> R.drawable.ic_call
                                else -> R.drawable.ic_link
                            }
                        AssistChip(
                            onClick = { contact.href?.let(open) },
                            enabled = contact.href != null,
                            label = { Text(contact.label, maxLines = 1, color = ink) },
                            leadingIcon = { Icon(painterResource(icon), null, tint = ink) },
                            border = BorderStroke(1.dp, Color(0xFFDDDDDD)),
                            colors =
                                AssistChipDefaults.assistChipColors(
                                    containerColor = Color.White,
                                    disabledContainerColor = Color.White,
                                ),
                        )
                    }
                }
            }
        }
        items(ready.blocks, key = { it.sectionId }) { block ->
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    ready.titles[block.sectionId].orEmpty(),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = accent,
                    modifier = Modifier.semantics { heading() },
                )
                HorizontalDivider(color = accent)
                block.entries.forEach { entry ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (entry.title.isNotEmpty())
                            Text(entry.title, style = body, fontWeight = FontWeight.SemiBold)
                        if (entry.detail.isNotEmpty())
                            Text(entry.detail, color = muted, fontSize = 14.sp)
                        entry.link?.let { link ->
                            TextButton(
                                onClick = { open(link.url) },
                                contentPadding = PaddingValues(0.dp),
                            ) {
                                Text(link.label, fontSize = 14.sp)
                            }
                        }
                        if (entry.keywords.isNotEmpty())
                            Text(entry.keywords, color = muted, fontSize = 14.sp)
                        if (entry.phone.isNotEmpty())
                            TextButton(
                                onClick = { open("tel:" + entry.phone.replace(Regex("\\s+"), "")) },
                                contentPadding = PaddingValues(0.dp),
                            ) {
                                Text(entry.phone, fontSize = 14.sp)
                            }
                        Rich(entry.html)
                        entry.roles.forEach { role ->
                            Spacer(Modifier.height(4.dp))
                            Text(role.position, style = body, fontWeight = FontWeight.Medium)
                            if (role.period.isNotEmpty())
                                Text(role.period, color = muted, fontSize = 14.sp)
                            Rich(role.html)
                        }
                    }
                }
            }
        }
        item {
            Text(
                stringResource(R.string.public_credit),
                color = muted,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
            )
        }
    }
}

/** Web `contrastOnWhite(primary) >= 4.5 ? primary : 70% toward black`. */
private fun readableAccent(value: String?): Color {
    val parsed =
        runCatching { Color(android.graphics.Color.parseColor(value?.trim())) }.getOrNull()
            ?: return Color(0xFF1A1A1A)
    fun channel(c: Float) =
        if (c <= 0.03928f) c / 12.92f
        else Math.pow(((c + 0.055f) / 1.055f).toDouble(), 2.4).toFloat()
    val luminance =
        0.2126f * channel(parsed.red) +
            0.7152f * channel(parsed.green) +
            0.0722f * channel(parsed.blue)
    return if (1.05f / (luminance + 0.05f) >= 4.5f) parsed
    else Color(parsed.red * 0.7f, parsed.green * 0.7f, parsed.blue * 0.7f)
}

/** The exact pages: rendered on the device, else the server PDF. */
@Composable
private fun Pages(
    api: DiscoverApi,
    username: String,
    slug: String,
    data: JsonObject,
    fallbackName: String,
) {
    val context = LocalContext.current
    val width = LocalWindowInfo.current.containerSize.width
    var pages by remember { mutableStateOf<PdfPages?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(data, width) {
        val pdf = runCatching {
            context.app.renderer.render("pdf", buildJsonObject { put("data", data) }).pdf
        }
            .recoverCatching { api.pdf(username, slug, fallbackName).bytes }
            .getOrNull()
        if (pdf == null) failed = true
        else
            pages =
                runCatching { rasterize(context.cacheDir, pdf, width.coerceAtMost(1600)) }
                    .getOrNull()
                    .also { failed = it == null }
    }
    val current = pages
    when {
        current != null ->
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(current.bitmaps) { page ->
                    Image(
                        page,
                        null,
                        contentScale = ContentScale.FillWidth,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        failed ->
            Text(
                stringResource(R.string.public_pages_failed),
                Modifier.padding(24.dp),
                color = MaterialTheme.colorScheme.error,
            )
        else ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                @OptIn(ExperimentalMaterial3ExpressiveApi::class) LoadingIndicator()
            }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PasswordPrompt(
    api: DiscoverApi,
    username: String,
    slug: String,
    back: () -> Unit,
    unlocked: () -> Unit,
) {
    val password = rememberTextFieldState()
    var error by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val submit = {
        if (!busy && password.text.isNotEmpty()) {
            busy = true
            error = null
            scope.launch {
                try {
                    api.verify(username, slug, password.text.toString())
                    unlocked()
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: ApiError.Server) {
                    error =
                        if (failure.code == "INVALID_PASSWORD") R.string.public_password_wrong
                        else R.string.public_password_failed
                } catch (_: Exception) {
                    error = R.string.public_password_failed
                } finally {
                    busy = false
                }
            }
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    IconButton(onClick = back) {
                        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
                    }
                },
            )
        }
    ) { padding ->
        Column(
            Modifier.padding(padding).padding(24.dp).widthIn(max = 480.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Icon(
                painterResource(R.drawable.ic_lock),
                null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Text(
                stringResource(R.string.public_password_title),
                style = MaterialTheme.typography.headlineSmall,
            )
            Text(
                stringResource(R.string.public_password_body),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedSecureTextField(
                password,
                label = { Text(stringResource(R.string.public_password)) },
                isError = error != null,
                supportingText = error?.let { { Text(stringResource(it)) } },
                enabled = !busy,
                keyboardOptions =
                    androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = KeyboardType.Password
                    ),
                onKeyboardAction = { submit() },
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = { submit() },
                enabled = !busy && password.text.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.public_unlock))
            }
        }
    }
}

@Composable
private fun Unavailable(
    title: Int,
    body: Int?,
    action: Int,
    onAction: () -> Unit,
    back: () -> Unit,
) {
    @OptIn(ExperimentalMaterial3Api::class)
    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    IconButton(onClick = back) {
                        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
                    }
                },
            )
        }
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        ) {
            Icon(
                painterResource(R.drawable.ic_link),
                null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(stringResource(title), style = MaterialTheme.typography.titleLarge)
            body?.let {
                Text(
                    stringResource(it),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FilledTonalButton(onClick = onAction) { Text(stringResource(action)) }
        }
    }
}
