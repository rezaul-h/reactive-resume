package me.rxresu.feature.applications

import android.content.ClipData
import android.content.ClipDescription
import androidx.compose.foundation.draganddrop.dragAndDropSource
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import java.time.*
import kotlinx.serialization.json.*
import me.rxresu.R
import me.rxresu.core.applications.*

@Composable
internal fun ApplicationBoard(
    rows: List<Application>,
    expanded: Boolean,
    stage: String,
    choose: (String) -> Unit,
    selected: List<String>,
    select: (String) -> Unit,
    open: (Application) -> Unit,
    model: ApplicationsModel,
) {
    var closingId by remember { mutableStateOf<String?>(null) }
    var closingReason by remember { mutableStateOf("no-response") }
    Column {
        if (!expanded)
            ScrollableTabRow(selectedTabIndex = Stages.all.indexOf(stage), edgePadding = 0.dp) {
                Stages.all.forEach { name ->
                    Tab(
                        selected = stage == name,
                        onClick = { choose(name) },
                        text = { Text(keyLabel(name)) },
                    )
                }
            }
        LazyRow(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            items(if (expanded) Stages.all else listOf(stage)) { column ->
                val target =
                    remember(column, model) {
                        object : DragAndDropTarget {
                            override fun onDrop(event: DragAndDropEvent): Boolean {
                                val id =
                                    event
                                        .toAndroidDragEvent()
                                        .clipData
                                        ?.getItemAt(0)
                                        ?.text
                                        ?.toString() ?: return false
                                if (
                                    model.state.value.rows.none { it.id == id } ||
                                        model.state.value.busy
                                )
                                    return false
                                if (column == "closed") {
                                    closingId = id
                                    return true
                                }
                                model.run {
                                    model.repository.update(
                                        id,
                                        buildJsonObject {
                                            put("status", column)
                                            if (column == "closed")
                                                put("closedReason", "no-response")
                                        },
                                    )
                                }
                                return true
                            }
                        }
                    }
                OutlinedCard(
                    Modifier.width(if (expanded) 300.dp else 320.dp)
                        .fillMaxHeight()
                        .dragAndDropTarget(
                            shouldStartDragAndDrop = { event ->
                                expanded &&
                                    event.mimeTypes().contains(ClipDescription.MIMETYPE_TEXT_PLAIN)
                            },
                            target = target,
                        )
                ) {
                    Text(
                        "${keyLabel(column)} · ${rows.count { it.status == column }}",
                        Modifier.padding(16.dp),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    LazyColumn(
                        contentPadding = PaddingValues(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(rows.filter { it.status == column }, key = { it.id }) { application ->
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                ApplicationCard(
                                    application,
                                    application.id in selected,
                                    selected.isNotEmpty(),
                                    { select(application.id) },
                                    { open(application) },
                                    model,
                                )
                                if (expanded)
                                    TextButton(
                                        onClick = {},
                                        modifier =
                                            Modifier.dragAndDropSource(
                                                transferData = { _ ->
                                                    DragAndDropTransferData(
                                                        ClipData.newPlainText(
                                                            "Application",
                                                            application.id,
                                                        )
                                                    )
                                                }
                                            ),
                                    ) {
                                        Text(stringResource(R.string.app_hold_drag))
                                    }
                            }
                        }
                    }
                }
            }
        }
    }
    closingId?.let { id ->
        AlertDialog(
            onDismissRequest = { closingId = null },
            title = { Text(stringResource(R.string.app_close_application)) },
            text = {
                Choice(stringResource(R.string.app_reason), closingReason, Stages.reasons) {
                    closingReason = it
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        model.run(done = { closingId = null }) {
                            model.repository.update(
                                id,
                                buildJsonObject {
                                    put("status", "closed")
                                    put("closedReason", closingReason)
                                },
                            )
                        }
                    }
                ) {
                    Text(stringResource(R.string.app_close_application))
                }
            },
            dismissButton = {
                TextButton(onClick = { closingId = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
internal fun ApplicationCalendar(rows: List<Application>, open: (Application) -> Unit) {
    var monthText by rememberSaveable { mutableStateOf(YearMonth.now().toString()) }
    var selected by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }
    val month = YearMonth.parse(monthText)
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val events =
        rows
            .flatMap { app ->
                app.events().mapNotNull { event ->
                    instant(event.text("at"))?.let {
                        Triple(
                            it.atZone(ZoneId.systemDefault()).toLocalDate().toString(),
                            app,
                            "${resources.getString(R.string.app_interview_kind, event.text("kind"))} · ${dateLabel(event.text("at"))}",
                        )
                    }
                } +
                    listOfNotNull(
                        instant(app.text("followUpAt"))?.let {
                            Triple(
                                it.atZone(ZoneId.systemDefault()).toLocalDate().toString(),
                                app,
                                "${resources.getString(R.string.app_follow_up)} · ${app.text("followUpNote")}",
                            )
                        }
                    )
            }
            .sortedBy { it.first }
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { monthText = month.minusMonths(1).toString() }) {
                    Text(stringResource(R.string.app_previous_month))
                }
                Text(
                    month.month.name.lowercase().replaceFirstChar { it.uppercase() } +
                        " " +
                        month.year,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(12.dp),
                )
                OutlinedButton(onClick = { monthText = month.plusMonths(1).toString() }) {
                    Text(stringResource(R.string.app_next_month))
                }
            }
        }
        item {
            val first = month.atDay(1)
            val start = first.minusDays((first.dayOfWeek.value % 7).toLong())
            Column {
                Row(Modifier.fillMaxWidth()) {
                    stringArrayResource(R.array.app_weekdays).forEach {
                        Text(
                            it,
                            modifier = Modifier.weight(1f).padding(4.dp),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
                repeat(6) { week ->
                    Row(Modifier.fillMaxWidth()) {
                        repeat(7) { weekday ->
                            val day = start.plusDays((week * 7 + weekday).toLong())
                            val count = events.count { it.first == day.toString() }
                            val description =
                                pluralStringResource(
                                    R.plurals.app_day_events,
                                    count,
                                    day.toString(),
                                    count,
                                )
                            // Stock text buttons keep calendar cells operable with TalkBack and
                            // large fonts.
                            TextButton(
                                onClick = { selected = day.toString() },
                                modifier =
                                    Modifier.weight(1f).semantics {
                                        contentDescription = description
                                    },
                                contentPadding = PaddingValues(0.dp),
                                colors =
                                    ButtonDefaults.textButtonColors(
                                        contentColor =
                                            if (selected == day.toString())
                                                MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.onSurface
                                    ),
                            ) {
                                Column {
                                    Text(
                                        day.dayOfMonth.toString(),
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                    if (count > 0)
                                        Text("·$count", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
        }
        item {
            Text(
                "$selected · ${ZoneId.systemDefault().id}",
                style = MaterialTheme.typography.titleMedium,
            )
        }
        val dayEvents = events.filter { it.first == selected }
        if (dayEvents.isEmpty()) item { Text(stringResource(R.string.app_no_events_day)) }
        items(dayEvents) { (_, app, title) ->
            OutlinedCard(onClick = { open(app) }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(app.company, style = MaterialTheme.typography.titleMedium)
                    Text(app.role)
                    Text(title)
                }
            }
        }
        item { Text(stringResource(R.string.app_upcoming), style = MaterialTheme.typography.titleMedium) }
        items(events.filter { it.first >= LocalDate.now().toString() }.take(20)) { (day, app, title)
            ->
            ListItem(
                headlineContent = { Text("$day · ${app.company}") },
                supportingContent = { Text(title) },
                trailingContent = {
                    TextButton(
                        onClick = {
                            selected = day
                            monthText = day.take(7)
                            open(app)
                        }
                    ) {
                        Text(stringResource(R.string.app_open))
                    }
                },
            )
        }
    }
}

@Composable
internal fun InsightsView(model: ApplicationsModel, rows: List<Application>) {
    val insights = remember(rows) { ApplicationInsights(rows) }
    val context = LocalContext.current
    var documents by remember { mutableStateOf<List<JsonObject>?>(null) }
    LaunchedEffect(rows) {
        try {
            documents = model.repository.documents()
        } catch (_: Exception) {
            /* Aggregate metrics remain available offline. */
        }
    }
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Text(
                stringResource(R.string.app_insights_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                stringResource(R.string.app_insights_note),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        items(insights.reached) { (stage, count) ->
            MetricBar(keyLabel(stage), count, insights.sent.size)
        }
        item {
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.app_heard_back, insights.responseRate),
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    val median =
                        insights.medianDays?.let { stringResource(R.string.app_days, "$it") }
                            ?: "—"
                    Text(stringResource(R.string.app_median_reply, median))
                    Text(
                        stringResource(
                            R.string.app_sent_replies,
                            insights.sent.size,
                            insights.replied.size,
                        )
                    )
                }
            }
        }
        item {
            Text(
                stringResource(R.string.app_tailored_title),
                style = MaterialTheme.typography.titleMedium,
            )
            if (documents == null) Text(stringResource(R.string.app_comparison_offline))
            else {
                val tailored =
                    documents.orEmpty().associate {
                        it.text("id") to (it["application"] as? JsonObject)?.text("id")
                    }
                val groups =
                    listOf(true, false).map { isTailored ->
                        insights.sent.filter {
                            it.text("resumeId").isNotBlank() &&
                                (tailored[it.text("resumeId")] == it.id) == isTailored
                        }
                    }
                Text(
                    stringResource(
                        R.string.app_tailored_summary,
                        groups[0].count { it.replyAt() != null },
                        groups[0].size,
                        groups[1].count { it.replyAt() != null },
                        groups[1].size,
                    )
                )
                if (groups.sumOf { it.size } < 10)
                    Text(
                        stringResource(R.string.app_small_numbers),
                        style = MaterialTheme.typography.bodySmall,
                    )
            }
        }
        item { Text(stringResource(R.string.app_active_pipeline), style = MaterialTheme.typography.titleMedium) }
        val active = rows.count { it.status != "closed" }
        items(Stages.pipeline) { stage ->
            val count = rows.count { it.status == stage }
            MetricBar(keyLabel(stage).lowercase(), count, active)
        }
        item {
            Text(
                stringResource(R.string.app_closed_count, rows.count { it.status == "closed" }),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        item {
            Text(
                stringResource(R.string.app_weekly),
                style = MaterialTheme.typography.titleMedium,
            )
        }
        val weeks = insights.weeks()
        val maximum = weeks.maxOfOrNull { it.second } ?: 1
        items(weeks) { (week, count) -> MetricBar(week, count, maximum) }
        item { Text(stringResource(R.string.app_sources_title), style = MaterialTheme.typography.titleMedium) }
        items(insights.sources) { (source, count) -> MetricBar(source, count, rows.size) }
        item {
            Button(onClick = { shareApplications(context, rows, "png", model) }) {
                Text(stringResource(R.string.app_share_image))
            }
        }
    }
}

@Composable
private fun MetricBar(label: String, count: Int, total: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("$label · $count", style = MaterialTheme.typography.bodyMedium)
        LinearProgressIndicator(
            progress = { if (total == 0) 0f else (count.toFloat() / total).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
