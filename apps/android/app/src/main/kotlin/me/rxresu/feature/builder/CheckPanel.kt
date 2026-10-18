@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package me.rxresu.feature.builder

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import me.rxresu.R
import me.rxresu.app
import me.rxresu.core.*

private enum class CheckTab(val label: Int) {
    Issues(R.string.check_issues),
    Match(R.string.check_job_match),
    Parser(R.string.check_parser),
    Writing(R.string.writing_tab),
}

/** The live checks on the draft (`ats.lint`, on device), debounced so typing stays smooth. */
@Composable
private fun rememberLint(model: BuilderModel, data: JsonElement): Pair<AtsReport, List<AtsIssue>>? {
    var result by remember { mutableStateOf<Pair<AtsReport, List<AtsIssue>>?>(null) }
    LaunchedEffect(data) {
        if (result != null) delay(300)
        result =
            runCatching {
                val report =
                    AtsReport(
                        model.core("ats.lint", buildJsonObject { put("data", data) }).jsonObject
                    )
                report to buildIssues(report, data)
            }
                .getOrNull() ?: result
    }
    return result
}

/**
 * Check: the score over the live checks, then Issues, Job match (terms from a posting) and what a
 * parser reads from the PDF. Everything runs in the native core, so it works offline.
 */
@Composable
fun CheckPanel(
    model: BuilderModel,
    document: JsonObject,
    locked: Boolean,
    openWrite: (String?) -> Unit,
    openPage: (() -> Unit)? = null,
) {
    val data = document["data"] ?: return
    val lint = rememberLint(model, data)
    var tab by rememberSaveable { mutableStateOf(CheckTab.Issues) }
    Column(Modifier.fillMaxSize()) {
        PrimaryTabRow(selectedTabIndex = tab.ordinal) {
            CheckTab.entries.forEach { entry ->
                Tab(
                    selected = tab == entry,
                    onClick = { tab = entry },
                    text = {
                        Text(
                            if (entry == CheckTab.Issues && lint != null)
                                "${stringResource(entry.label)} ${lint.second.size}"
                            else stringResource(entry.label),
                            maxLines = 1,
                        )
                    },
                )
            }
        }
        PanelColumn {
            if (lint == null) {
                Box(Modifier.fillMaxWidth(), Alignment.Center) { LoadingIndicator() }
                return@PanelColumn
            }
            val (report, issues) = lint
            when (tab) {
                CheckTab.Issues -> {
                    ScoreSummary(report)
                    IssuesList(model, data, report, issues, locked, openWrite, openPage)
                }
                CheckTab.Match -> JobMatch(model, document, data, locked)
                CheckTab.Parser -> ParserView(model, issues)
                CheckTab.Writing ->
                    me.rxresu.feature.assistant.WritingTab(
                        model,
                        data,
                        report.findings.map { finding ->
                            buildJsonObject {
                                put("code", finding["code"] ?: JsonPrimitive(""))
                                put("severity", finding["severity"] ?: JsonPrimitive(""))
                                put("message", finding["code"] ?: JsonPrimitive(""))
                            }
                        },
                        locked,
                    )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ScoreSummary(report: AtsReport) {
    val open = report.findings.size
    val description = stringResource(R.string.check_score_label, report.score)
    OutlinedCard(Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(84.dp).semantics(mergeDescendants = true) {
                    contentDescription = description
                },
                contentAlignment = Alignment.Center,
            ) {
                CircularWavyProgressIndicator(
                    progress = { report.score / 100f },
                    modifier = Modifier.fillMaxSize(),
                    color =
                        if (report.score >= 80) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.tertiary,
                )
                Text("${report.score}", style = MaterialTheme.typography.headlineSmallEmphasized)
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(
                        when {
                            report.score >= 80 -> R.string.check_verdict_clean
                            report.score >= 50 -> R.string.check_verdict_mostly
                            else -> R.string.check_verdict_hard
                        }
                    ),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    stringResource(
                        R.string.check_rules_pass,
                        report.passedRules,
                        report.totalRules,
                    ) +
                        " " +
                        if (open > 0) pluralStringResource(R.plurals.check_to_review, open, open)
                        else stringResource(R.string.check_nothing_to_review),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Hint(stringResource(R.string.check_live))
            }
        }
    }
}

@Composable
private fun IssuesList(
    model: BuilderModel,
    data: JsonElement,
    report: AtsReport,
    issues: List<AtsIssue>,
    locked: Boolean,
    openWrite: (String?) -> Unit,
    openPage: (() -> Unit)?,
) {
    val undo = rememberUndo()
    val scope = rememberCoroutineScope()
    val snackbar = LocalBuilderSnackbar.current
    val notYet = stringResource(R.string.check_write_soon)
    val ignored = stringResource(R.string.check_ignored)
    val kept = stringResource(R.string.check_kept)
    val restored = stringResource(R.string.check_ignored_back)
    if (issues.isEmpty())
        Notice(stringResource(R.string.check_all_pass), icon = R.drawable.ic_check_circle)
    issues.forEach { issue ->
        val text = describe(issue, data)
        val resolved = stringResource(R.string.check_resolved, text.done)
        IssueCard(
            issue,
            text,
            locked,
            onFix = {
                val apply = issue.apply
                when {
                    apply != null -> {
                        model.store.update(newStep = true, edit = apply)
                        undo(resolved, model.store::undo)
                    }
                    issue.basicsField != null || issue.target?.header == true ->
                        openWrite(issue.basicsField)
                    // Sections and entries open in Write on the entry to edit.
                    else ->
                        issue.target?.let { writePath(data, it) }?.let(model::focusWriteField)
                            ?: scope.launch { snackbar.showSnackbar(notYet) }
                }
            },
            // Outlines the section or entry on the page (phones switch to the page).
            onShow =
                issue.target?.let { target ->
                    {
                        model.pin.value = target
                        openPage?.invoke()
                    }
                },
            onIgnore = {
                model.store.update(newStep = true) {
                    it.editCheck("ignored") { keys ->
                        if (issue.key in keys) keys else keys + issue.key
                    }
                }
                undo(if (issue.keep) kept else ignored, model.store::undo)
            },
        )
    }
    CategoryRows(report)
    Hint(stringResource(R.string.check_score_hint))
    if (report.ignoredCount > 0)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Hint(
                pluralStringResource(
                    R.plurals.check_ignored_count,
                    report.ignoredCount,
                    report.ignoredCount,
                ),
                Modifier.weight(1f),
            )
            TextButton(
                onClick = {
                    model.store.update(newStep = true) { it.editCheck("ignored") { emptyList() } }
                    undo(restored, model.store::undo)
                },
                enabled = !locked,
            ) {
                Text(stringResource(R.string.check_show_again))
            }
        }
}

private class IssueText(val title: String, val body: String, val fix: String, val done: String)

@Composable
private fun describe(issue: AtsIssue, data: JsonElement): IssueText {
    val value = issue.param("value")
    val minimum = issue.param("minimum")
    val entry =
        entryTitle(data, issue.target)?.let { "“$it”" } ?: stringResource(R.string.check_this_entry)
    @Composable
    fun section(id: String = issue.param("section")): String {
        val title = sectionObject(data, id)?.at("title").string
        return if (!title.isNullOrBlank()) title
        else sectionTypeName(sectionType(data, id) ?: id) ?: id
    }
    @Composable
    fun text(
        title: Int,
        body: Int,
        fix: Int,
        done: Int = fix,
        args: Array<out Any> = emptyArray(),
    ) =
        IssueText(
            stringResource(title, *args),
            stringResource(body, *args),
            stringResource(fix, *args),
            stringResource(done, *args),
        )
    return when (issue.code) {
        "MISSING_NAME" ->
            text(
                R.string.ats_missing_name,
                R.string.ats_missing_name_body,
                R.string.ats_missing_name_fix,
            )
        "MISSING_EMAIL" ->
            text(
                R.string.ats_missing_email,
                R.string.ats_missing_email_body,
                R.string.ats_missing_email_fix,
            )
        "MALFORMED_EMAIL" ->
            text(
                R.string.ats_malformed_email,
                R.string.ats_malformed_email_body,
                R.string.ats_malformed_email_fix,
                args = arrayOf(value),
            )
        "MISSING_PHONE" ->
            text(
                R.string.ats_missing_phone,
                R.string.ats_missing_phone_body,
                R.string.ats_missing_phone_fix,
            )
        "MISSING_LOCATION" ->
            text(
                R.string.ats_missing_location,
                R.string.ats_missing_location_body,
                R.string.ats_missing_location_fix,
            )
        "MALFORMED_URL" ->
            if (issue.apply != null)
                text(
                    R.string.ats_malformed_url,
                    R.string.ats_malformed_url_body,
                    R.string.ats_malformed_url_use,
                    R.string.ats_link_updated,
                    args = arrayOf(value, "https://$value"),
                )
            else
                text(
                    R.string.ats_malformed_url,
                    R.string.ats_malformed_url_body,
                    R.string.ats_malformed_url_edit,
                    args = arrayOf(value, value),
                )
        "PICTURE_PRESENT" ->
            text(
                R.string.ats_picture,
                R.string.ats_picture_body,
                R.string.ats_picture_fix,
                R.string.ats_picture_done,
            )
        "EMPTY_PERIOD" ->
            text(
                R.string.ats_empty_period,
                R.string.ats_empty_period_body,
                R.string.ats_add_dates,
                args = arrayOf(entry),
            )
        "UNPARSEABLE_PERIOD" ->
            text(
                R.string.ats_unparseable_period,
                R.string.ats_unparseable_period_body,
                R.string.ats_fix_dates,
                args = arrayOf(value),
            )
        "UNPARSEABLE_DATE" ->
            text(
                R.string.ats_unparseable_date,
                R.string.ats_unparseable_date_body,
                R.string.ats_fix_date,
                args = arrayOf(value),
            )
        "REVERSED_PERIOD" ->
            text(
                R.string.ats_reversed,
                R.string.ats_reversed_body,
                R.string.ats_fix_dates,
                args = arrayOf(value),
            )
        "FUTURE_DATED_PERIOD" ->
            text(
                R.string.ats_future,
                R.string.ats_future_body,
                R.string.ats_fix_dates,
                args = arrayOf(value),
            )
        "SECTION_MISSING_FROM_LAYOUT" ->
            text(
                R.string.ats_missing_layout,
                R.string.ats_missing_layout_body,
                R.string.ats_missing_layout_fix,
                R.string.ats_missing_layout_done,
                args = arrayOf(section()),
            )
        "NO_VISIBLE_EXPERIENCE" ->
            text(
                R.string.ats_no_experience,
                R.string.ats_no_experience_body,
                R.string.ats_no_experience_fix,
            )
        "MISSING_EXPERIENCE_DESCRIPTION" ->
            text(
                R.string.ats_no_description,
                R.string.ats_no_description_body,
                R.string.ats_no_description_fix,
                args = arrayOf(entry),
            )
        "NON_STANDARD_SECTION_TITLE" ->
            text(
                R.string.ats_heading,
                R.string.ats_heading_body,
                R.string.ats_heading_fix,
                R.string.ats_heading_done,
                args = arrayOf(issue.param("title")),
            )
        "MULTI_COLUMN_PROSE_SECTION" ->
            text(
                R.string.ats_columns,
                R.string.ats_columns_body,
                R.string.ats_one_column,
                R.string.ats_columns_done,
                args = arrayOf(section(), issue.param("columns").ifEmpty { "2" }),
            )
        "PROSE_SECTION_IN_SIDEBAR" ->
            text(
                R.string.ats_sidebar,
                R.string.ats_sidebar_body,
                R.string.ats_sidebar_fix,
                R.string.ats_sidebar_done,
                args = arrayOf(section()),
            )
        "TWO_COLUMN_LAYOUT" -> {
            val names =
                issue
                    .param("sections")
                    .split(",")
                    .filter { it.isNotBlank() }
                    .map { section(it) }
                    .joinToString(", ")
            text(
                R.string.ats_two_column,
                R.string.ats_two_column_body,
                R.string.ats_two_column_fix,
                R.string.ats_two_column_done,
                args = arrayOf(names),
            )
        }
        "SMALL_BODY_FONT" ->
            text(
                R.string.ats_small_font,
                R.string.ats_small_font_body,
                R.string.ats_small_font_fix,
                R.string.ats_small_font_done,
                args = arrayOf(minimum),
            )
        "TIGHT_LINE_HEIGHT" ->
            text(
                R.string.ats_line_height,
                R.string.ats_line_height_body,
                R.string.ats_line_height_fix,
                R.string.ats_line_height_done,
                args = arrayOf(minimum),
            )
        "TIGHT_PAGE_MARGINS" ->
            text(
                R.string.ats_margins,
                R.string.ats_margins_body,
                R.string.ats_margins_fix,
                R.string.ats_margins_done,
                args = arrayOf(minimum),
            )
        else -> IssueText(issue.code, "", stringResource(R.string.check_edit), "")
    }
}

private val CATEGORY_NAMES =
    mapOf(
        "contact" to (R.string.check_category_contact to R.string.check_category_contact_body),
        "dates" to (R.string.check_category_dates to R.string.check_category_dates_body),
        "layout" to (R.string.check_category_layout to R.string.check_category_layout_body),
        "headings" to (R.string.check_category_headings to R.string.check_category_headings_body),
        "writing" to (R.string.check_category_writing to R.string.check_category_writing_body),
    )

@Composable
private fun IssueCard(
    issue: AtsIssue,
    text: IssueText,
    locked: Boolean,
    onFix: () -> Unit,
    onShow: (() -> Unit)?,
    onIgnore: () -> Unit,
) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    modifier = Modifier.size(24.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            "${issue.number}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        stringResource(
                                CATEGORY_NAMES[issue.category]?.first
                                    ?: R.string.check_category_layout
                            )
                            .uppercase(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(text.title, style = MaterialTheme.typography.titleSmall)
                    Text(
                        text.body,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(
                Modifier.padding(start = 36.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (issue.apply != null)
                    Button(onClick = onFix, enabled = !locked) { Text(text.fix) }
                else
                    FilledTonalButton(onClick = onFix) {
                        Icon(painterResource(R.drawable.ic_edit), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(text.fix)
                    }
                onShow?.let {
                    TextButton(onClick = it) { Text(stringResource(R.string.check_show_on_page)) }
                }
                TextButton(onClick = onIgnore, enabled = !locked) {
                    Text(
                        stringResource(
                            if (issue.keep) R.string.check_keep else R.string.check_ignore
                        )
                    )
                }
            }
        }
    }
}

@Composable
private fun CategoryRows(report: AtsReport) {
    PanelTitle(stringResource(R.string.check_by_category))
    OutlinedCard(Modifier.fillMaxWidth()) {
        report.categories.forEachIndexed { index, (category, passed, total) ->
            if (index > 0) HorizontalDivider()
            val failing = total - passed
            var open by rememberSaveable(category) { mutableStateOf(failing > 0) }
            val (name, body) = CATEGORY_NAMES.getValue(category)
            ListItem(
                leadingContent = {
                    Icon(
                        painterResource(
                            if (failing > 0) R.drawable.ic_warning else R.drawable.ic_check_circle
                        ),
                        null,
                        tint =
                            if (failing > 0) MaterialTheme.colorScheme.tertiary
                            else MaterialTheme.colorScheme.primary,
                    )
                },
                headlineContent = { Text(stringResource(name)) },
                supportingContent = if (open) ({ Text(stringResource(body)) }) else null,
                trailingContent = {
                    Text(
                        if (failing > 0)
                            pluralStringResource(R.plurals.check_category_review, failing, failing)
                        else stringResource(R.string.check_category_passed, passed, total),
                        style = MaterialTheme.typography.labelMedium,
                    )
                },
                modifier = Modifier.clickable { open = !open },
            )
        }
    }
}

// Job match ---------------------------------------------------------------------------------------

private class Term(val term: String, val label: String, val jdCount: Int, val found: Boolean)

/** A pasted posting stays for this visit, as on the web. */
private val pastedPostings = mutableMapOf<String, String>()

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun JobMatch(
    model: BuilderModel,
    document: JsonObject,
    data: JsonElement,
    locked: Boolean,
) {
    val applicationId = document["applicationId"].string
    var application by remember { mutableStateOf<JsonObject?>(null) }
    var pasted by rememberSaveable { mutableStateOf(pastedPostings[model.id].orEmpty()) }
    LaunchedEffect(applicationId) {
        application = applicationId?.let { id ->
            runCatching { model.api { send("GET", "/applications/$id") } }.getOrNull()
        }
    }
    val posting = (application?.get("jobDescription").string ?: pasted).trim()
    val hidden = data.at("metadata", "check", "hiddenTerms").strings
    var terms by remember { mutableStateOf<List<Term>?>(null) }
    LaunchedEffect(posting, data) {
        if (posting.isEmpty()) {
            terms = null
            return@LaunchedEffect
        }
        delay(300)
        terms =
            runCatching {
                val resumeText =
                    model
                        .core("resume.markdown", buildJsonObject { put("data", data) })
                        .string
                        .orEmpty()
                val result =
                    model.core(
                        "ats.match",
                        buildJsonObject {
                            put("jobDescription", posting)
                            put("resumeText", resumeText)
                        },
                    )
                (result.at("terms") as? JsonArray).orEmpty().map { term ->
                    val name = term.at("term").string.orEmpty()
                    val forms =
                        model
                            .core("ats.surfaceForms", buildJsonObject { put("term", name) })
                            .strings
                    val label =
                        forms.firstNotNullOfOrNull { form ->
                            Regex(Regex.escape(form), RegexOption.IGNORE_CASE).find(posting)?.value
                        } ?: name
                    Term(
                        name,
                        label,
                        term.at("jdCount").number?.toInt() ?: 0,
                        (term.at("resumeCount").number ?: 0.0) > 0,
                    )
                }
            }
                .getOrNull()
    }
    val undo = rememberUndo()
    val addedText = stringResource(R.string.match_added)
    val hiddenText = stringResource(R.string.match_hidden_done)
    val backText = stringResource(R.string.match_hidden_back)

    if (application != null)
        OutlinedCard(Modifier.fillMaxWidth()) {
            ListItem(
                overlineContent = { Text(stringResource(R.string.match_from_application)) },
                headlineContent = {
                    Text(
                        listOfNotNull(
                                application?.get("role").string,
                                application?.get("company").string,
                            )
                            .joinToString(" · ")
                    )
                },
            )
        }
    else {
        OutlinedTextField(
            value = pasted,
            onValueChange = {
                pasted = it.take(20_000)
                pastedPostings[model.id] = pasted
            },
            label = { Text(stringResource(R.string.match_paste)) },
            supportingText = { Text(stringResource(R.string.match_paste_hint)) },
            minLines = 4,
            maxLines = 10,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    if (posting.isEmpty()) return
    val shown = terms?.filter { it.term !in hidden }
    when {
        shown == null -> Box(Modifier.fillMaxWidth(), Alignment.Center) { LoadingIndicator() }
        shown.isEmpty() -> Hint(stringResource(R.string.match_none))
        else -> {
            val found = shown.filter { it.found }
            val missing = shown.filter { !it.found }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.match_summary, found.size, shown.size),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                )
                Hint(stringResource(R.string.match_not_scored))
            }
            LinearWavyProgressIndicator(
                progress = { found.size.toFloat() / shown.size },
                modifier = Modifier.fillMaxWidth(),
            )
            if (missing.isNotEmpty()) {
                Text(
                    stringResource(R.string.match_missing),
                    style = MaterialTheme.typography.labelLarge,
                )
                var open by remember { mutableStateOf<String?>(null) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    missing.forEach { term ->
                        FilterChip(
                            selected = open == term.term,
                            onClick = { open = if (open == term.term) null else term.term },
                            leadingIcon = {
                                Icon(painterResource(R.drawable.ic_add), null, Modifier.size(18.dp))
                            },
                            label = { Text(term.label) },
                        )
                    }
                }
                missing
                    .firstOrNull { it.term == open }
                    ?.let { term ->
                        OutlinedCard(Modifier.fillMaxWidth()) {
                            Column(
                                Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    pluralStringResource(
                                        R.plurals.match_appears,
                                        term.jdCount,
                                        term.label,
                                        term.jdCount,
                                    ) + " " + stringResource(R.string.match_if_true),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Button(
                                    onClick = {
                                        model.store.update(newStep = true) { current ->
                                            current.edit(listOf("sections", "skills", "items")) {
                                                items ->
                                                JsonArray(
                                                    (items as? JsonArray).orEmpty() +
                                                        newSkill(term.label)
                                                )
                                            }
                                        }
                                        open = null
                                        undo(addedText.format(term.label), model.store::undo)
                                    },
                                    enabled = !locked,
                                ) {
                                    Text(stringResource(R.string.match_add_skill))
                                }
                                TextButton(
                                    onClick = {
                                        model.store.update(newStep = true) {
                                            it.editCheck("hiddenTerms") { list ->
                                                if (term.term in list) list else list + term.term
                                            }
                                        }
                                        open = null
                                        undo(hiddenText.format(term.label), model.store::undo)
                                    },
                                    enabled = !locked,
                                ) {
                                    Text(stringResource(R.string.match_hide))
                                }
                            }
                        }
                    }
            }
            if (found.isNotEmpty()) {
                Text(
                    stringResource(R.string.match_found),
                    style = MaterialTheme.typography.labelLarge,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    found.forEach { term ->
                        AssistChip(
                            onClick = {},
                            leadingIcon = {
                                Icon(
                                    painterResource(R.drawable.ic_check),
                                    null,
                                    Modifier.size(18.dp),
                                )
                            },
                            label = { Text(term.label) },
                        )
                    }
                }
            }
        }
    }
    if (hidden.isNotEmpty())
        Row(verticalAlignment = Alignment.CenterVertically) {
            Hint(
                stringResource(R.string.match_hidden, hidden.joinToString(", ")),
                Modifier.weight(1f),
            )
            TextButton(
                onClick = {
                    model.store.update(newStep = true) {
                        it.editCheck("hiddenTerms") { emptyList() }
                    }
                    undo(backText, model.store::undo)
                },
                enabled = !locked,
            ) {
                Text(stringResource(R.string.check_show_again))
            }
        }
}

private fun newSkill(name: String) = buildJsonObject {
    put("id", UUID.randomUUID().toString())
    put("hidden", false)
    put("icon", "")
    put("iconColor", "")
    put("name", name)
    put("proficiency", "")
    put("level", 0)
    put("keywords", JsonArray(emptyList()))
}

// Parser view -------------------------------------------------------------------------------------

/** Which live checks each field of the parser view reflects (parser-view.tsx `FIELD_CODES`). */
private val FIELD_CODES =
    mapOf(
        "name" to listOf("MISSING_NAME"),
        "email" to listOf("MISSING_EMAIL", "MALFORMED_EMAIL"),
        "phone" to listOf("MISSING_PHONE"),
        "location" to listOf("MISSING_LOCATION"),
        "links" to listOf("MALFORMED_URL"),
        "sections" to
            listOf(
                "NON_STANDARD_SECTION_TITLE",
                "NO_VISIBLE_EXPERIENCE",
                "SECTION_MISSING_FROM_LAYOUT",
            ),
        "dates" to
            listOf(
                "EMPTY_PERIOD",
                "UNPARSEABLE_PERIOD",
                "UNPARSEABLE_DATE",
                "REVERSED_PERIOD",
                "FUTURE_DATED_PERIOD",
            ),
    )

/** What an ATS reads: the PDF's text in reading order and the fields it recognises (on device). */
@Composable
private fun ParserView(model: BuilderModel, issues: List<AtsIssue>) {
    val context = LocalContext.current
    val state by model.store.state.collectAsStateWithLifecycle()
    val document = state.document
    var parsed by remember { mutableStateOf<JsonElement?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(document) {
        delay(if (parsed == null) 0 else 600)
        try {
            // The web parser view's reading: pdf.js text layer only (no operator pass), on the
            // PDF-check core so it never holds up a preview render.
            val engine = context.app.atsEngine
            val raw =
                engine
                    .call(
                        "ats.extractPdf",
                        buildJsonObject { put("operatorBudgetMs", 0) }.toString(),
                        mapOf("pdf" to model.renderPdf()),
                    )
                    .json
                    ?.let { Json.parseToJsonElement(it).jsonObject }
            if (raw == null || "error" in raw) {
                failed = true
                return@LaunchedEffect
            }
            parsed =
                Json.parseToJsonElement(
                    engine.call("ats.parse", buildJsonObject { put("raw", raw) }.toString()).json
                        ?: "null"
                )
            failed = false
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            android.util.Log.w("RR", "parser view failed: ${error.message?.take(300)}")
            failed = true
        }
    }
    Hint(stringResource(R.string.parser_intro))
    val result = parsed
    when {
        failed && result == null -> Notice(stringResource(R.string.parser_failed))
        result == null -> Box(Modifier.fillMaxWidth(), Alignment.Center) { LoadingIndicator() }
        (result.at("charCount").number ?: 0.0) == 0.0 ->
            Notice(stringResource(R.string.parser_no_text))
        else -> ParsedText(result, issues)
    }
}

@Composable
private fun ParsedText(result: JsonElement, issues: List<AtsIssue>) {
    val contact = result.at("contact")
    val notFound = stringResource(R.string.parser_not_found)
    val dates = result.at("dates")
    val total = dates.at("total").number?.toInt() ?: 0
    val unreadable = dates.at("unreadable").number?.toInt() ?: 0
    val headings = (result.at("headings") as? JsonArray).orEmpty()
    val fields =
        listOf(
            "name" to (R.string.builder_name to contact.at("nameLine").string.orEmpty()),
            "email" to (R.string.builder_email to contact.at("emails").strings.joinToString(", ")),
            "phone" to (R.string.builder_phone to contact.at("phones").strings.joinToString(", ")),
            "location" to
                (R.string.builder_location to contact.at("locationLine").string.orEmpty()),
            "links" to (R.string.parser_links to contact.at("links").strings.joinToString(", ")),
            "sections" to
                (R.string.parser_sections to
                    headings.joinToString(", ") { it.at("text").string.orEmpty() }),
            "dates" to
                (R.string.parser_dates to
                    when {
                        total == 0 -> ""
                        unreadable > 0 ->
                            stringResource(R.string.parser_dates_unreadable, total, unreadable)
                        else -> stringResource(R.string.parser_dates_found, total)
                    }),
        )
    val mono = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Hint(
                stringResource(R.string.parser_header) +
                    " · " +
                    stringResource(
                        if ((result.at("columns").number ?: 1.0) > 1) R.string.parser_two_columns
                        else R.string.parser_one_column
                    )
            )
            fields.forEach { (id, entry) ->
                val (label, value) = entry
                val issue = issues.firstOrNull { it.code in FIELD_CODES.getValue(id) }
                val warn = issue != null || value.isEmpty()
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        stringResource(label).uppercase(),
                        Modifier.width(96.dp),
                        style = mono,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        value.ifEmpty { notFound } +
                            (issue?.let {
                                "  · " + stringResource(R.string.parser_issue, it.number)
                            } ?: ""),
                        Modifier.weight(1f),
                        style = mono,
                        color =
                            if (warn) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            val headingAt = headings.associate {
                (it.at("lineIndex").number?.toInt() ?: -1) to it.at("text").string.orEmpty()
            }
            (result.at("lines") as? JsonArray).orEmpty().forEachIndexed { index, line ->
                val text = line.string.orEmpty()
                val heading = headingAt[index]
                if (heading != null)
                    Text(
                        "▸ " + heading.uppercase(),
                        Modifier.padding(top = 8.dp),
                        style = mono,
                        color = MaterialTheme.colorScheme.primary,
                    )
                else {
                    val issue = issues.firstOrNull { issue ->
                        issue.param("value").let { it.length > 2 && text.contains(it) }
                    }
                    Text(
                        text +
                            (issue?.let {
                                "  · " + stringResource(R.string.parser_issue, it.number)
                            } ?: ""),
                        Modifier.padding(start = 12.dp),
                        style = mono,
                        color =
                            if (issue != null) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** Write's focus path for a finding's section or entry (`sections.experience.items.2`, …). */
private fun writePath(data: JsonElement, target: IssueTarget): String? {
    val section = target.sectionId ?: return null
    val path =
        when {
            section == "summary" -> return "summary"
            data.at("sections", section) != null -> listOf("sections", section)
            else ->
                (data.at("customSections") as? JsonArray)
                    ?.indexOfFirst { it.at("id").string == section }
                    ?.takeIf { it >= 0 }
                    ?.let { listOf("customSections", "$it") } ?: return null
        }
    val item =
        target.itemId?.let { id ->
            (data.at(path + "items") as? JsonArray)
                ?.indexOfFirst { it.at("id").string == id }
                ?.takeIf { it >= 0 }
        }
    return (path + listOfNotNull(item?.let { "items" }, item?.toString())).joinToString(".")
}
