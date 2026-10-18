package me.rxresu.feature.career

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import me.rxresu.R
import me.rxresu.core.ApiError
import me.rxresu.core.AuthRepository
import me.rxresu.core.agent.AgentRepository
import me.rxresu.feature.assistant.aiErrorText

/** What the Career tab shows on top of its four places (a conversation, a story, a schedule). */
internal sealed interface CareerDetail {
    data class Thread(val id: String?, val offerIds: List<String> = emptyList()) : CareerDetail

    data class Story(val story: JsonObject?) : CareerDetail
}

/** Shared by every Career place: one sign-in's API, snackbar and "run this, explain failures". */
@Stable
internal class CareerScope(
    val repo: AgentRepository,
    val snackbar: SnackbarHostState,
    val scope: CoroutineScope,
    private val context: android.content.Context,
) {
    /** Bumped after writes that other places read (facts → stories, offers → coach). */
    var revision by mutableIntStateOf(0)

    fun run(failure: Int, block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                snackbar.showSnackbar(
                    if (
                        e is ApiError.Server ||
                            e is ApiError.ConsentDeclined ||
                            e is ApiError.NoAiProvider
                    )
                        aiErrorText(context, e)
                    else context.getString(failure)
                )
            }
        }
    }

    /** Hides first and commits once the Undo snackbar passes, like the web's toasts. */
    fun withUndo(message: String, undo: () -> Unit, commit: suspend () -> Unit) {
        scope.launch {
            val result =
                snackbar.showSnackbar(
                    message,
                    context.getString(R.string.cr_undo),
                    duration = SnackbarDuration.Short,
                )
            if (result == SnackbarResult.ActionPerformed) undo()
            else
                try {
                    commit()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    undo()
                    snackbar.showSnackbar(context.getString(R.string.cr_change_failed))
                }
        }
    }
}

/** A server read: cached result, loading and failure, reloaded on [CareerScope.revision]. */
@Stable
internal class Loaded<T> {
    var data by mutableStateOf<T?>(null)
    var error by mutableStateOf<Throwable?>(null)
    var loading by mutableStateOf(true)
    var revision by mutableIntStateOf(0)

    fun reload() {
        revision++
    }
}

@Composable
internal fun <T> rememberLoaded(vararg keys: Any?, block: suspend () -> T): Loaded<T> {
    val state = remember(*keys) { Loaded<T>() }
    LaunchedEffect(state, state.revision) {
        state.loading = true
        try {
            state.data = block()
            state.error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            state.error = e
        } finally {
            state.loading = false
        }
    }
    return state
}

/** First load, failure with Retry, or the content. */
@Composable
internal fun <T> LoadBox(state: Loaded<T>, content: @Composable (T) -> Unit) {
    val data = state.data
    when {
        data != null -> content(data)
        state.error != null ->
            Column(
                Modifier.fillMaxWidth().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    stringResource(R.string.cr_load_failed),
                    color = MaterialTheme.colorScheme.error,
                )
                FilledTonalButton(onClick = state::reload) { Text(stringResource(R.string.retry)) }
            }
        else ->
            Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                @OptIn(ExperimentalMaterial3ExpressiveApi::class) LoadingIndicator()
            }
    }
}

@Composable
internal fun SectionTitle(text: String, note: String? = null) {
    Column(Modifier.padding(top = 8.dp)) {
        Text(
            text,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        note?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

internal fun JsonObject.str(key: String): String =
    (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

internal fun JsonElement?.objects(): List<JsonObject> =
    (this as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()

internal fun JsonObject.strings(key: String): List<String> =
    (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()

internal fun JsonObject.num(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull

internal fun instantOf(value: String): Instant? = runCatching { Instant.parse(value) }.getOrNull()

internal fun dateTime(value: String): String =
    instantOf(value)?.let {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withZone(ZoneId.systemDefault())
            .format(it)
    } ?: value

internal fun date(value: String): String =
    instantOf(value)?.let {
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
            .withZone(ZoneId.systemDefault())
            .format(it)
    } ?: value

/**
 * Career: Today, Coach, Knowledge and Offers. A conversation or story opens over the place it came
 * from; Back returns to it.
 */
@Composable
fun CareerScreen(
    auth: AuthRepository,
    openApplication: (me.rxresu.feature.applications.ApplicationRequest) -> Unit = {},
) {
    val session by auth.session.collectAsStateWithLifecycle()
    val owner = session ?: return
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val career =
        remember(owner.sessionId) {
            CareerScope(AgentRepository(auth, owner), snackbar, scope, context)
        }
    var place by rememberSaveable { mutableIntStateOf(0) }
    var detail by remember(owner.sessionId) { mutableStateOf<CareerDetail?>(null) }
    var schedule by remember(owner.sessionId) { mutableStateOf<JsonObject?>(null) }
    var scheduleOpen by remember(owner.sessionId) { mutableStateOf(false) }
    val places =
        listOf(
            R.string.cr_today to R.drawable.ic_today,
            R.string.cr_coach to R.drawable.ic_chat,
            R.string.cr_knowledge to R.drawable.ic_school,
            R.string.cr_offers to R.drawable.ic_compare,
        )
    PredictiveBackHandler(enabled = detail != null) { progress ->
        try {
            progress.collect {}
            detail = null
        } catch (e: CancellationException) {
            throw e
        }
    }
    Box(Modifier.fillMaxSize()) {
        when (val open = detail) {
            is CareerDetail.Thread ->
                CoachThread(career, open.id, open.offerIds, onBack = { detail = null })
            is CareerDetail.Story -> StoryEditor(career, open.story) { detail = null }
            null ->
                Column(Modifier.fillMaxSize()) {
                    PrimaryScrollableTabRow(selectedTabIndex = place, edgePadding = 16.dp) {
                        places.forEachIndexed { index, (label, icon) ->
                            Tab(
                                selected = place == index,
                                onClick = { place = index },
                                text = { Text(stringResource(label)) },
                                icon = { Icon(painterResource(icon), null) },
                            )
                        }
                    }
                    Box(Modifier.weight(1f)) {
                        when (place) {
                            0 ->
                                TodayPage(career, openApplication) {
                                    schedule = it
                                    scheduleOpen = true
                                }
                            1 -> CoachList(career) { detail = CareerDetail.Thread(it) }
                            2 ->
                                KnowledgePage(career, openApplication) {
                                    detail = CareerDetail.Story(it)
                                }
                            else ->
                                OffersPage(career) { ids ->
                                    detail = CareerDetail.Thread(null, ids)
                                }
                        }
                    }
                }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
    }
    if (scheduleOpen)
        ScheduleSheet(career, schedule) {
            scheduleOpen = false
            schedule = null
        }
}
