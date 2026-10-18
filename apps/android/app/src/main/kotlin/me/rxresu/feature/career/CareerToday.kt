package me.rxresu.feature.career

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Locale
import kotlinx.serialization.json.*
import me.rxresu.R
import me.rxresu.core.safety.ReportSource
import me.rxresu.feature.safety.ReportAiButton

internal data class Interview(
    val id: String,
    val at: Instant,
    val kind: String,
    val company: String,
    val role: String,
    val applicationId: String,
)

/** Upcoming interviews from every open application's activity. */
internal fun interviews(
    applications: List<JsonObject>,
    now: Instant = Instant.now(),
): List<Interview> =
    applications
        .filter { it.str("status") != "closed" }
        .flatMap { app ->
            app["activity"]
                .objects()
                .filter { it.str("type") == "interview" }
                .mapNotNull { entry ->
                    val at = instantOf(entry.str("at")) ?: return@mapNotNull null
                    Interview(
                        entry.str("id"),
                        at,
                        entry.str("kind"),
                        app.str("company"),
                        app.str("role"),
                        app.str("id"),
                    )
                }
        }
        .filter { it.at.isAfter(now.minusSeconds(3600)) }
        .sortedBy { it.at }

private suspend fun me.rxresu.core.agent.AgentRepository.list(path: String) =
    call("GET", path).objects()

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun TodayPage(
    career: CareerScope,
    openApplication: (me.rxresu.feature.applications.ApplicationRequest) -> Unit,
    openSchedule: (JsonObject?) -> Unit,
) {
    val repo = career.repo
    val notices = rememberLoaded(career.revision) { repo.list("/career/notifications") }
    val roles = rememberLoaded(career.revision) { repo.list("/career/opportunities") }
    val schedules = rememberLoaded(career.revision) { repo.list("/career/schedules") }
    val applications = rememberLoaded(career.revision) { repo.list("/applications") }
    val briefings = rememberLoaded(career.revision) { repo.list("/career/saved?kind=briefing") }
    var showRead by remember { mutableStateOf(false) }
    val hidden = remember { mutableStateListOf<String>() }
    val read = remember { mutableStateListOf<String>() }
    val tracked = remember { mutableStateMapOf<String, String>() }
    val uri = LocalUriHandler.current
    val hiddenMessage = stringResource(R.string.cr_role_hidden)
    val readMessage = stringResource(R.string.cr_marked_read)
    val savedTo = stringResource(R.string.cr_saved_to_applications)
    val list = rememberLazyListState()
    val listScope = rememberCoroutineScope()
    // A notice's action, like the web: new roles scroll to the list; in-app links open their place.
    fun act(row: JsonObject) {
        if (row.obj("notice")?.str("type") == "opportunities") {
            listScope.launch { list.animateScrollToItem(2) }
            return
        }
        when (val route = noticeRoute(row.str("url"))) {
            is NoticeRoute.Application -> openApplication(route.request)
            is NoticeRoute.Schedule ->
                schedules.data?.firstOrNull { it.str("id") == route.id }?.let(openSchedule)
            null -> {}
        }
    }
    PullToRefreshBox(
        isRefreshing = notices.loading && notices.data != null,
        onRefresh = { career.revision++ },
        modifier = Modifier.fillMaxSize(),
    ) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = list,
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { SectionTitle(stringResource(R.string.cr_needs_you)) }
            item {
                LoadBox(notices) { rows ->
                    val unread = rows.filter { it.str("readAt").isEmpty() && it.str("id") !in read }
                    val earlier = rows.filter { it !in unread }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (unread.isEmpty()) {
                            Text(
                                stringResource(R.string.cr_up_to_date),
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                stringResource(R.string.cr_up_to_date_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        unread.forEach { row ->
                            Notice(career, row, unread = true, act = { act(row) }) {
                                val id = row.str("id")
                                read += id
                                career.withUndo(readMessage, undo = { read -= id }) {
                                    repo.call("POST", "/career/notifications/$id/read")
                                }
                            }
                        }
                        if (earlier.isNotEmpty())
                            TextButton(onClick = { showRead = !showRead }) {
                                Text(stringResource(R.string.cr_show_read, earlier.size))
                            }
                        if (showRead)
                            earlier.forEach { row ->
                                Notice(career, row, unread = false, act = { act(row) }) {}
                            }
                    }
                }
            }
            item {
                SectionTitle(
                    stringResource(R.string.cr_new_roles),
                    stringResource(R.string.cr_new_roles_note),
                )
            }
            item {
                LoadBox(roles) { rows ->
                    val visible = rows.filter {
                        it.str("dismissedAt").isEmpty() && it.str("id") !in hidden
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (visible.isEmpty()) {
                            val discovery =
                                schedules.data?.firstOrNull { it.str("kind") == "discovery" }
                            Text(
                                when {
                                    discovery == null -> stringResource(R.string.cr_no_roles_setup)
                                    discovery["enabled"]?.jsonPrimitive?.booleanOrNull != true ->
                                        stringResource(R.string.cr_no_roles_paused)
                                    else ->
                                        stringResource(
                                            R.string.cr_no_roles_next,
                                            dateTime(discovery.str("nextRunAt")),
                                        )
                                },
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            FilledTonalButton(
                                onClick = {
                                    openSchedule(
                                        discovery ?: buildJsonObject { put("kind", "discovery") }
                                    )
                                }
                            ) {
                                Text(
                                    stringResource(
                                        if (discovery == null) R.string.cr_setup_discovery
                                        else R.string.cr_open_schedule
                                    )
                                )
                            }
                        }
                        visible.forEach { row ->
                            val id = row.str("id")
                            OutlinedCard(Modifier.fillMaxWidth()) {
                                Column(
                                    Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        row.str("role"),
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                    Text(
                                        listOf(row.str("company"), row.str("location"))
                                            .filter { it.isNotBlank() }
                                            .joinToString(" · "),
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    Text(
                                        stringResource(
                                            R.string.cr_found,
                                            date(row.str("firstSeenAt")),
                                        ),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (row.str("snippet").isNotBlank())
                                        Text(
                                            row.str("snippet"),
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 4,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    val unknowns =
                                        row.strings("unknowns").map {
                                            stringResource(
                                                if (it == "salary") R.string.cr_salary_unlisted
                                                else R.string.cr_office_unstated
                                            )
                                        }
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        (row.strings("matches") + unknowns).forEach { label ->
                                            AssistChip(onClick = {}, label = { Text(label) })
                                        }
                                    }
                                    val trackedId =
                                        tracked[id]
                                            ?: row.str("trackedApplicationId").ifBlank { null }
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (trackedId != null) {
                                            Text(
                                                stringResource(R.string.cr_tracked),
                                                Modifier.align(Alignment.CenterVertically),
                                            )
                                            TextButton(
                                                onClick = {
                                                    career.run(R.string.cr_change_failed) {
                                                        repo.call(
                                                            "DELETE",
                                                            "/applications/$trackedId",
                                                        )
                                                        tracked.remove(id)
                                                        roles.reload()
                                                    }
                                                }
                                            ) {
                                                Text(stringResource(R.string.cr_undo))
                                            }
                                        } else
                                            Button(
                                                onClick = {
                                                    career.run(R.string.cr_track_failed) {
                                                        val result =
                                                            repo.call(
                                                                "POST",
                                                                "/career/opportunities/$id/track",
                                                            ) as? JsonObject
                                                        result?.str("applicationId")?.let {
                                                            tracked[id] = it
                                                        }
                                                        career.snackbar.showSnackbar(savedTo)
                                                    }
                                                }
                                            ) {
                                                Text(stringResource(R.string.cr_track))
                                            }
                                        OutlinedButton(
                                            onClick = {
                                                runCatching { uri.openUri(row.str("url")) }
                                            }
                                        ) {
                                            Text(stringResource(R.string.cr_read_posting))
                                        }
                                        TextButton(
                                            onClick = {
                                                hidden += id
                                                career.withUndo(
                                                    hiddenMessage,
                                                    undo = { hidden -= id },
                                                ) {
                                                    repo.call("DELETE", "/career/opportunities/$id")
                                                }
                                            }
                                        ) {
                                            Text(stringResource(R.string.cr_not_for_me))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item { SectionTitle(stringResource(R.string.cr_coming_up)) }
            item {
                LoadBox(applications) { rows ->
                    val upcoming = interviews(rows).take(5)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (upcoming.isEmpty())
                            Text(
                                stringResource(R.string.cr_nothing_coming),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        upcoming.forEach { interview ->
                            val ready =
                                briefings.data?.any { it.str("interviewId") == interview.id } ==
                                    true
                            ListItem(
                                headlineContent = {
                                    Text("${interview.company} · ${interview.role}")
                                },
                                supportingContent = {
                                    Text(
                                        listOfNotNull(
                                                interview.kind.ifBlank { null },
                                                dateTime(interview.at.toString()),
                                                if (ready)
                                                    stringResource(R.string.cr_briefing_ready)
                                                else null,
                                            )
                                            .joinToString(" · ")
                                    )
                                },
                                leadingContent = {
                                    Icon(painterResource(R.drawable.ic_event), null)
                                },
                            )
                        }
                    }
                }
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { SectionTitle(stringResource(R.string.cr_schedules)) }
                    TextButton(onClick = { openSchedule(null) }) {
                        Icon(painterResource(R.drawable.ic_add), null)
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.cr_add))
                    }
                }
            }
            item {
                LoadBox(schedules) { rows ->
                    Column {
                        if (rows.isEmpty())
                            Text(
                                stringResource(R.string.cr_nothing_scheduled),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        rows.forEach { row ->
                            val enabled = row["enabled"]?.jsonPrimitive?.booleanOrNull == true
                            ListItem(
                                headlineContent = {
                                    Text(stringResource(kindTitle(row.str("kind"))))
                                },
                                supportingContent = {
                                    Text(scheduleStatus(row, applications.data.orEmpty()))
                                },
                                leadingContent = {
                                    Icon(painterResource(R.drawable.ic_schedule), null)
                                },
                                trailingContent = {
                                    Switch(
                                        checked = enabled,
                                        onCheckedChange = { on ->
                                            career.run(R.string.cr_change_failed) {
                                                repo.call(
                                                    "POST",
                                                    "/career/schedules",
                                                    scheduleBody(row, enabled = on),
                                                )
                                                schedules.reload()
                                            }
                                        },
                                    )
                                },
                                modifier = Modifier.clickable { openSchedule(row) },
                            )
                        }
                        Text(
                            stringResource(R.string.cr_schedules_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Notice(
    career: CareerScope,
    row: JsonObject,
    unread: Boolean,
    act: () -> Unit,
    markRead: () -> Unit,
) {
    val type = row.obj("notice")?.str("type").orEmpty()
    val actionable = type == "opportunities" || noticeRoute(row.str("url")) != null
    val label =
        stringResource(
            when (type) {
                "opportunities" -> R.string.cr_kind_discovery
                "briefing" -> R.string.cr_kind_prepare
                "followup" -> R.string.cr_kind_follow_up
                else -> R.string.cr_kind_notice
            }
        )
    Card(
        Modifier.fillMaxWidth(),
        colors =
            CardDefaults.cardColors(
                containerColor =
                    if (unread) MaterialTheme.colorScheme.secondaryContainer
                    else MaterialTheme.colorScheme.surfaceContainer
            ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "$label · ${dateTime(row.str("createdAt"))}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(row.str("title"), style = MaterialTheme.typography.titleSmall)
            if (row.str("body").isNotBlank())
                Text(row.str("body"), style = MaterialTheme.typography.bodyMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                // Briefings and follow-up drafts are written by the AI.
                if (type == "briefing" || type == "followup" || type == "opportunities")
                    ReportAiButton(
                        ReportSource.Career,
                        listOf(row.str("title"), row.str("body")).joinToString("\n\n"),
                    )
                Spacer(Modifier.weight(1f))
                if (actionable)
                    FilledTonalButton(onClick = act) {
                        Text(
                            stringResource(
                                when (type) {
                                    "opportunities" -> R.string.cr_notice_review
                                    "followup" -> R.string.cr_notice_review_draft
                                    "briefing" -> R.string.cr_notice_open_briefing
                                    else -> R.string.cr_notice_open
                                }
                            )
                        )
                    }
                if (unread)
                    TextButton(onClick = markRead) { Text(stringResource(R.string.cr_mark_read)) }
            }
        }
    }
}

internal fun kindTitle(kind: String) =
    when (kind) {
        "prepare" -> R.string.cr_kind_prepare
        "follow-up" -> R.string.cr_kind_follow_up
        else -> R.string.cr_kind_discovery
    }

@Composable
private fun scheduleStatus(row: JsonObject, applications: List<JsonObject>): String {
    val next = dateTime(row.str("nextRunAt"))
    val days = row.num("intervalDays")?.toInt()
    val company =
        applications.firstOrNull { it.str("id") == row.str("applicationId") }?.str("company")
    val line =
        when {
            days == null && row.str("lastQueuedAt").isNotEmpty() ->
                stringResource(R.string.cr_schedule_done, next)
            row.str("kind") == "discovery" && days != null ->
                when (days) {
                    1 -> stringResource(R.string.cr_schedule_daily, next)
                    7 -> stringResource(R.string.cr_schedule_weekly, next)
                    else -> stringResource(R.string.cr_schedule_every, days, next)
                }
            else -> stringResource(R.string.cr_schedule_next, next)
        }
    val text = listOfNotNull(row.str("query").ifBlank { null }, company, line).joinToString(" · ")
    return if (row["enabled"]?.jsonPrimitive?.booleanOrNull == true) text
    else stringResource(R.string.cr_paused, text)
}

/** A schedule's full save body (the server replaces every field). */
private fun scheduleBody(row: JsonObject, enabled: Boolean): JsonObject = buildJsonObject {
    put("id", row.str("id"))
    put("kind", row.str("kind"))
    put("applicationId", row["applicationId"] ?: JsonNull)
    put("query", row.str("query"))
    put("interviewId", row["interviewId"] ?: JsonNull)
    put("lead", row["lead"] ?: JsonNull)
    put("enabled", enabled)
    put("email", row["email"] ?: JsonPrimitive(false))
    put("nextRunAt", nextRun(row))
    put("timezone", row.str("timezone").ifBlank { ZoneId.systemDefault().id })
    put("locale", row.str("locale").ifBlank { Locale.getDefault().toLanguageTag() })
    put("intervalDays", row["intervalDays"] ?: JsonNull)
    put("aiProviderId", row["aiProviderId"] ?: JsonNull)
}

/** A repeating schedule whose time passed rolls forward by whole intervals, as the web does. */
private fun nextRun(row: JsonObject): String {
    val at = instantOf(row.str("nextRunAt")) ?: return Instant.now().toString()
    val days = row.num("intervalDays")?.toLong() ?: return at.toString()
    var next = at.atZone(ZoneId.of(row.str("timezone").ifBlank { ZoneId.systemDefault().id }))
    val now = ZonedDateTime.now(next.zone)
    while (!next.isAfter(now)) next = next.plusDays(days)
    return next.toInstant().toString()
}

/**
 * New or edit schedule: what runs (find roles, prepare a briefing, remind me), when, and whether
 * it's on. Saving an enabled schedule asks for AI consent through the shared gate.
 */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun ScheduleSheet(career: CareerScope, existing: JsonObject?, onClose: () -> Unit) {
    val repo = career.repo
    val zone = ZoneId.systemDefault()
    val saved = existing?.takeIf { it.str("id").isNotEmpty() }
    val applications = rememberLoaded(Unit) { repo.list("/applications") }
    var kind by remember { mutableStateOf(existing?.str("kind")?.ifBlank { null } ?: "discovery") }
    var query by remember { mutableStateOf(existing?.str("query").orEmpty()) }
    var every by remember { mutableIntStateOf(existing?.num("intervalDays")?.toInt() ?: 1) }
    val start =
        instantOf(existing?.str("nextRunAt").orEmpty())?.atZone(zone)
            ?: ZonedDateTime.now(zone).plusHours(1).withMinute(0)
    var day by remember { mutableStateOf(start.toLocalDate()) }
    var time by remember { mutableStateOf(start.toLocalTime().withSecond(0).withNano(0)) }
    var interviewId by remember { mutableStateOf(existing?.str("interviewId").orEmpty()) }
    var lead by remember { mutableStateOf(existing?.str("lead")?.ifBlank { null } ?: "24h") }
    var applicationId by remember { mutableStateOf(existing?.str("applicationId").orEmpty()) }
    var enabled by remember {
        mutableStateOf(existing?.get("enabled")?.jsonPrimitive?.booleanOrNull ?: true)
    }
    var email by remember {
        mutableStateOf(existing?.get("email")?.jsonPrimitive?.booleanOrNull ?: false)
    }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pickDate by remember { mutableStateOf(false) }
    var pickTime by remember { mutableStateOf(false) }
    val needsQuery = stringResource(R.string.cr_schedule_needs_query)
    val needsFuture = stringResource(R.string.cr_schedule_needs_future)
    val needsInterview = stringResource(R.string.cr_schedule_needs_interview)
    val needsApplication = stringResource(R.string.cr_schedule_needs_application)
    val savedMessage = stringResource(R.string.cr_schedule_saved)
    ModalBottomSheet(onDismissRequest = onClose) {
        Column(
            Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(
                    if (saved != null) R.string.cr_edit_schedule else R.string.cr_new_schedule
                ),
                style = MaterialTheme.typography.titleLarge,
            )
            Text(stringResource(R.string.cr_what_runs), style = MaterialTheme.typography.labelLarge)
            val kinds =
                listOf(
                    "discovery" to R.string.cr_find_roles,
                    "prepare" to R.string.cr_prepare,
                    "follow-up" to R.string.cr_remind_me,
                )
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                kinds.forEachIndexed { index, (value, label) ->
                    SegmentedButton(
                        selected = kind == value,
                        onClick = { kind = value },
                        shape = SegmentedButtonDefaults.itemShape(index, kinds.size),
                    ) {
                        Text(stringResource(label), maxLines = 1)
                    }
                }
            }
            val upcoming = interviews(applications.data.orEmpty())
            when (kind) {
                "discovery" -> {
                    OutlinedTextField(
                        query,
                        { query = it.take(500) },
                        Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.cr_look_for)) },
                        supportingText = { Text(stringResource(R.string.cr_look_for_hint)) },
                    )
                    Text(
                        stringResource(R.string.cr_how_often),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    val options =
                        listOf(
                            1 to R.string.cr_every_day,
                            3 to R.string.cr_every_3_days,
                            7 to R.string.cr_every_week,
                        )
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        options.forEachIndexed { index, (value, label) ->
                            SegmentedButton(
                                selected = every == value,
                                onClick = { every = value },
                                shape = SegmentedButtonDefaults.itemShape(index, options.size),
                            ) {
                                Text(stringResource(label), maxLines = 1)
                            }
                        }
                    }
                }
                "prepare" -> {
                    Text(
                        stringResource(R.string.cr_interview),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    if (upcoming.isEmpty()) Text(stringResource(R.string.cr_add_interview_first))
                    upcoming.forEach { interview ->
                        Row(
                            Modifier.fillMaxWidth().clickable { interviewId = interview.id },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = interviewId == interview.id,
                                onClick = { interviewId = interview.id },
                            )
                            Text("${interview.company} · ${dateTime(interview.at.toString())}")
                        }
                    }
                    Text(
                        stringResource(R.string.cr_prepare_briefing),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    val leads =
                        listOf(
                            "24h" to R.string.cr_lead_24h,
                            "2h" to R.string.cr_lead_2h,
                            "morning" to R.string.cr_lead_morning,
                        )
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        leads.forEachIndexed { index, (value, label) ->
                            SegmentedButton(
                                selected = lead == value,
                                onClick = { lead = value },
                                shape = SegmentedButtonDefaults.itemShape(index, leads.size),
                            ) {
                                Text(stringResource(label), maxLines = 1)
                            }
                        }
                    }
                }
                else -> {
                    Text(
                        stringResource(R.string.cr_application),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    val open = applications.data.orEmpty().filter { it.str("status") != "closed" }
                    if (open.isEmpty()) Text(stringResource(R.string.cr_add_application_first))
                    open.forEach { app ->
                        Row(
                            Modifier.fillMaxWidth().clickable { applicationId = app.str("id") },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = applicationId == app.str("id"),
                                onClick = { applicationId = app.str("id") },
                            )
                            Text("${app.str("company")} · ${app.str("role")}")
                        }
                    }
                }
            }
            if (kind != "prepare") {
                Text(
                    stringResource(
                        if (kind == "follow-up") R.string.cr_remind_on else R.string.cr_first_run
                    ) + " · " + zone.id,
                    style = MaterialTheme.typography.labelLarge,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { pickDate = true }) {
                        Text(date(day.atStartOfDay(zone).toInstant().toString()))
                    }
                    OutlinedButton(onClick = { pickTime = true }) { Text(time.toString()) }
                }
            }
            ListItem(
                headlineContent = { Text(stringResource(R.string.cr_turn_on)) },
                supportingContent = { Text(stringResource(R.string.cr_turn_on_hint)) },
                trailingContent = { Switch(checked = enabled, onCheckedChange = { enabled = it }) },
            )
            ListItem(
                headlineContent = { Text(stringResource(R.string.cr_also_email)) },
                supportingContent = { Text(stringResource(R.string.cr_also_email_hint)) },
                trailingContent = { Switch(checked = email, onCheckedChange = { email = it }) },
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (saved != null)
                    TextButton(
                        onClick = {
                            busy = true
                            career.run(R.string.cr_change_failed) {
                                try {
                                    repo.call("DELETE", "/career/schedules/${saved.str("id")}")
                                    career.revision++
                                    onClose()
                                } finally {
                                    busy = false
                                }
                            }
                        },
                        enabled = !busy,
                    ) {
                        Text(stringResource(R.string.cr_delete))
                    }
                Spacer(Modifier.weight(1f))
                Button(
                    enabled = !busy,
                    onClick = {
                        val interview = upcoming.firstOrNull { it.id == interviewId }
                        val runAt: Instant? =
                            when (kind) {
                                "prepare" ->
                                    interview?.let {
                                        val at =
                                            if (lead == "morning")
                                                it.at
                                                    .atZone(zone)
                                                    .toLocalDate()
                                                    .atTime(8, 0)
                                                    .atZone(zone)
                                                    .toInstant()
                                            else
                                                it.at.minusSeconds(
                                                    if (lead == "24h") 86_400 else 7_200
                                                )
                                        maxOf(at, Instant.now().plusSeconds(60))
                                    }
                                else -> day.atTime(time).atZone(zone).toInstant()
                            }
                        error =
                            when {
                                kind == "discovery" && query.trim().length < 3 -> needsQuery
                                kind == "prepare" && interview == null -> needsInterview
                                kind == "follow-up" && applicationId.isBlank() -> needsApplication
                                kind != "prepare" &&
                                    runAt != null &&
                                    !runAt.isAfter(Instant.now()) -> needsFuture
                                else -> null
                            }
                        if (error != null || runAt == null) return@Button
                        busy = true
                        val body = buildJsonObject {
                            saved?.let { put("id", it.str("id")) }
                            put("kind", kind)
                            put(
                                "applicationId",
                                when (kind) {
                                    "prepare" -> JsonPrimitive(interview?.applicationId)
                                    "follow-up" -> JsonPrimitive(applicationId)
                                    else -> JsonNull
                                },
                            )
                            put("query", if (kind == "discovery") query.trim() else "")
                            put(
                                "interviewId",
                                if (kind == "prepare") JsonPrimitive(interviewId) else JsonNull,
                            )
                            put("lead", if (kind == "prepare") JsonPrimitive(lead) else JsonNull)
                            put("enabled", enabled)
                            put("email", email)
                            put("nextRunAt", runAt.atOffset(ZoneOffset.UTC).toString())
                            put("timezone", zone.id)
                            put("locale", Locale.getDefault().toLanguageTag())
                            put(
                                "intervalDays",
                                if (kind == "discovery") JsonPrimitive(every) else JsonNull,
                            )
                            put("aiProviderId", saved?.get("aiProviderId") ?: JsonNull)
                        }
                        career.run(R.string.cr_schedule_failed) {
                            try {
                                repo.call("POST", "/career/schedules", body)
                                career.revision++
                                career.snackbar.showSnackbar(savedMessage)
                                onClose()
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) {
                    Text(stringResource(R.string.cr_save_schedule))
                }
            }
        }
    }
    if (pickDate) {
        val picker =
            rememberDatePickerState(
                initialSelectedDateMillis =
                    day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            )
        DatePickerDialog(
            onDismissRequest = { pickDate = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        picker.selectedDateMillis?.let {
                            day = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()
                        }
                        pickDate = false
                    }
                ) {
                    Text(stringResource(R.string.cr_ok))
                }
            },
            dismissButton = {
                TextButton(onClick = { pickDate = false }) { Text(stringResource(R.string.cancel)) }
            },
        ) {
            DatePicker(picker)
        }
    }
    if (pickTime) {
        val picker = rememberTimePickerState(time.hour, time.minute)
        AlertDialog(
            onDismissRequest = { pickTime = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        time = LocalTime.of(picker.hour, picker.minute)
                        pickTime = false
                    }
                ) {
                    Text(stringResource(R.string.cr_ok))
                }
            },
            dismissButton = {
                TextButton(onClick = { pickTime = false }) { Text(stringResource(R.string.cancel)) }
            },
            text = { TimeInput(picker) },
        )
    }
}

private sealed interface NoticeRoute {
    data class Application(val request: me.rxresu.feature.applications.ApplicationRequest) :
        NoticeRoute

    data class Schedule(val id: String) : NoticeRoute
}

/**
 * Where a notice's in-app link leads (`/dashboard/applications/{id}[/{tab}]`,
 * `/dashboard/career?schedule={id}`). Only in-app paths act, like the web.
 */
private fun noticeRoute(url: String): NoticeRoute? {
    if (!url.startsWith("/") || url.startsWith("//")) return null
    val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return null
    val parts = uri.path.orEmpty().trim('/').split('/').map { java.net.URLDecoder.decode(it, "UTF-8") }
    return when {
        parts.size in 3..4 && parts[0] == "dashboard" && parts[1] == "applications" ->
            NoticeRoute.Application(
                me.rxresu.feature.applications.ApplicationRequest(parts[2], parts.getOrNull(3))
            )
        parts == listOf("dashboard", "career") ->
            uri.query
                ?.split('&')
                ?.firstOrNull { it.startsWith("schedule=") }
                ?.removePrefix("schedule=")
                ?.let { NoticeRoute.Schedule(java.net.URLDecoder.decode(it, "UTF-8")) }
        else -> null
    }
}
