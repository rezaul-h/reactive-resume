package me.rxresu.feature.career

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.text.NumberFormat
import java.text.ParsePosition
import java.util.UUID
import kotlinx.serialization.json.*
import me.rxresu.R

private val categories =
    listOf(
        "accomplishment" to R.string.cr_cat_accomplishment,
        "experience" to R.string.cr_cat_experience,
        "skill" to R.string.cr_cat_skill,
        "preference" to R.string.cr_cat_preference,
    )

/** Knowledge: facts, stories and preferences. */
@Composable
internal fun KnowledgePage(
    career: CareerScope,
    openApplication: (me.rxresu.feature.applications.ApplicationRequest) -> Unit,
    openStory: (JsonObject?) -> Unit,
) {
    var section by rememberSaveable { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        val sections = listOf(R.string.cr_facts, R.string.cr_stories, R.string.cr_preferences)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(16.dp)) {
            sections.forEachIndexed { index, label ->
                SegmentedButton(
                    selected = section == index,
                    onClick = { section = index },
                    shape = SegmentedButtonDefaults.itemShape(index, sections.size),
                ) {
                    Text(stringResource(label), maxLines = 1)
                }
            }
        }
        when (section) {
            0 -> FactsPage(career)
            1 -> StoriesPage(career, openApplication, openStory)
            else -> PreferencesPage(career)
        }
    }
}

internal suspend fun CareerScope.facts() =
    repo.call("GET", "/career/facts?all=true").objects().filter { it.str("status") != "forgotten" }

internal suspend fun CareerScope.profile() =
    repo.call("GET", "/career/profile") as? JsonObject ?: JsonObject(emptyMap())

@Composable
private fun FactsPage(career: CareerScope) {
    val facts = rememberLoaded(career.revision) { career.facts() }
    val profile = rememberLoaded(career.revision) { career.profile() }
    var query by rememberSaveable { mutableStateOf("") }
    var type by rememberSaveable { mutableStateOf<String?>(null) }
    var text by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf("accomplishment") }
    val hidden = remember { mutableStateListOf<String>() }
    var correcting by remember { mutableStateOf<JsonObject?>(null) }
    val forgotten = stringResource(R.string.cr_fact_forgotten)
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            profile.data?.let { current ->
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            stringResource(R.string.cr_memory_title),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        val mode = current.str("memoryMode").ifBlank { "ask" }
                        val modes =
                            listOf(
                                "ask" to R.string.cr_memory_ask,
                                "auto" to R.string.cr_memory_auto,
                                "off" to R.string.cr_memory_off,
                            )
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                            modes.forEachIndexed { index, (value, label) ->
                                SegmentedButton(
                                    selected = mode == value,
                                    onClick = {
                                        career.run(R.string.cr_change_failed) {
                                            career.repo.call(
                                                "PUT",
                                                "/career/profile",
                                                JsonObject(
                                                    current + ("memoryMode" to JsonPrimitive(value))
                                                ),
                                            )
                                            profile.reload()
                                        }
                                    },
                                    shape = SegmentedButtonDefaults.itemShape(index, modes.size),
                                ) {
                                    Text(stringResource(label), maxLines = 1)
                                }
                            }
                        }
                        Text(
                            stringResource(
                                when (mode) {
                                    "auto" -> R.string.cr_memory_auto_hint
                                    "off" -> R.string.cr_memory_off_hint
                                    else -> R.string.cr_memory_ask_hint
                                }
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    text,
                    { text = it.take(2000) },
                    Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.cr_new_fact)) },
                    placeholder = { Text(stringResource(R.string.cr_new_fact_hint)) },
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    categories.forEach { (value, label) ->
                        FilterChip(
                            selected = category == value,
                            onClick = { category = value },
                            label = { Text(stringResource(label)) },
                        )
                    }
                    Button(
                        enabled = text.trim().length >= 4,
                        onClick = {
                            val value = text.trim()
                            career.run(R.string.cr_add_fact_failed) {
                                career.repo.call(
                                    "POST",
                                    "/career/facts",
                                    buildJsonObject {
                                        put("applicationId", JsonNull)
                                        put("text", value)
                                        put("category", category)
                                        putJsonObject("source") {
                                            put("kind", "manual")
                                            put("id", UUID.randomUUID().toString())
                                            put("quote", value)
                                        }
                                    },
                                )
                                text = ""
                                query = ""
                                type = null
                                career.revision++
                            }
                        },
                    ) {
                        Text(stringResource(R.string.cr_add))
                    }
                }
            }
        }
        item {
            OutlinedTextField(
                query,
                { query = it },
                Modifier.fillMaxWidth(),
                singleLine = true,
                leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
                placeholder = { Text(stringResource(R.string.cr_search_facts)) },
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = type == null,
                    onClick = { type = null },
                    label = { Text(stringResource(R.string.cr_all)) },
                )
                categories.forEach { (value, label) ->
                    FilterChip(
                        selected = type == value,
                        onClick = { type = if (type == value) null else value },
                        label = { Text(stringResource(label)) },
                    )
                }
            }
        }
        item { LoadBox(facts) {} }
        val shown =
            facts.data.orEmpty().filter {
                it.str("id") !in hidden &&
                    (type == null || it.str("category") == type) &&
                    (query.isBlank() || it.str("text").contains(query.trim(), ignoreCase = true))
            }
        if (facts.data != null && shown.isEmpty())
            item {
                Text(
                    stringResource(
                        if (facts.data.isNullOrEmpty()) R.string.cr_no_facts
                        else R.string.cr_no_facts_match
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        items(shown, key = { it.str("id") }) { fact ->
            FactRow(
                career,
                fact,
                onCorrect = { correcting = fact },
                onForget = {
                    val id = fact.str("id")
                    hidden += id
                    career.withUndo(forgotten, undo = { hidden -= id }) {
                        career.repo.call("DELETE", "/career/facts/$id")
                    }
                },
                onChanged = facts::reload,
            )
        }
    }
    correcting?.let { fact ->
        var value by remember(fact) { mutableStateOf(fact.str("text")) }
        AlertDialog(
            onDismissRequest = { correcting = null },
            title = { Text(stringResource(R.string.cr_correct_fact)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value, { value = it.take(2000) }, Modifier.fillMaxWidth())
                    Text(
                        stringResource(R.string.cr_original_kept),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = value.isNotBlank(),
                    onClick = {
                        correcting = null
                        career.run(R.string.cr_change_failed) {
                            career.repo.call(
                                "PATCH",
                                "/career/facts/${fact.str("id")}",
                                buildJsonObject { put("text", value.trim()) },
                            )
                            facts.reload()
                        }
                    },
                ) {
                    Text(stringResource(R.string.cr_save_correction))
                }
            },
            dismissButton = {
                TextButton(onClick = { correcting = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun FactRow(
    career: CareerScope,
    fact: JsonObject,
    onCorrect: () -> Unit,
    onForget: () -> Unit,
    onChanged: () -> Unit,
) {
    val id = fact.str("id")
    val on = fact.str("status") == "active"
    val company = fact.str("company").ifBlank { null }
    var menu by remember { mutableStateOf(false) }
    val source =
        stringResource(
            when (fact.obj("source")?.str("kind")) {
                "manual" -> R.string.cr_source_manual
                "user-message" -> R.string.cr_source_message
                "resume",
                "resume-version" -> R.string.cr_source_resume
                "letter",
                "letter-version" -> R.string.cr_source_letter
                "attachment" -> R.string.cr_source_attachment
                else -> R.string.cr_source_debrief
            }
        )
    val label = categories.firstOrNull { it.first == fact.str("category") }?.second
    val used = fact.obj("usedBy")
    val stories = used?.num("stories")?.toInt() ?: 0
    val saved = used?.num("savedItems")?.toInt() ?: 0
    ListItem(
        headlineContent = { Text(fact.str("text")) },
        overlineContent = {
            Text(
                listOfNotNull(
                        label?.let { stringResource(it) },
                        source,
                        company?.let { stringResource(R.string.cr_company_only, it) }
                            ?: stringResource(R.string.cr_all_applications),
                    )
                    .joinToString(" · ")
            )
        },
        supportingContent = {
            Text(
                if (stories + saved == 0) stringResource(R.string.cr_not_used_yet)
                else stringResource(R.string.cr_used_in, stories, saved)
            )
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(
                    checked = on,
                    onCheckedChange = { next ->
                        career.run(R.string.cr_change_failed) {
                            career.repo.call(
                                "PATCH",
                                "/career/facts/$id",
                                buildJsonObject {
                                    put("status", if (next) "active" else "excluded")
                                },
                            )
                            onChanged()
                        }
                    },
                )
                Box {
                    IconButton(onClick = { menu = true }) {
                        Icon(painterResource(R.drawable.ic_more), stringResource(R.string.cr_more))
                    }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.cr_correct)) },
                            onClick = {
                                menu = false
                                onCorrect()
                            },
                        )
                        if (company != null)
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.cr_share_all)) },
                                onClick = {
                                    menu = false
                                    career.run(R.string.cr_change_failed) {
                                        career.repo.call(
                                            "PATCH",
                                            "/career/facts/$id",
                                            buildJsonObject { put("share", true) },
                                        )
                                        onChanged()
                                    }
                                },
                            )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.cr_forget)) },
                            onClick = {
                                menu = false
                                onForget()
                            },
                        )
                    }
                }
            }
        },
    )
}

@Composable
private fun StoriesPage(
    career: CareerScope,
    openApplication: (me.rxresu.feature.applications.ApplicationRequest) -> Unit,
    open: (JsonObject?) -> Unit,
) {
    val stories =
        rememberLoaded(career.revision) { career.repo.call("GET", "/career/stories").objects() }
    // "Practise aloud" picks the application to rehearse in (iOS); a story tied to one application
    // offers only that one. Practise then opens spoken, asking about the story.
    val applications =
        rememberLoaded(career.revision) { career.repo.call("GET", "/applications").objects() }
    var practising by remember { mutableStateOf<JsonObject?>(null) }
    practising?.let { story ->
        val scoped = story.str("applicationId")
        val choices =
            applications.data.orEmpty().filter { scoped.isEmpty() || it.str("id") == scoped }
        AlertDialog(
            onDismissRequest = { practising = null },
            title = { Text(stringResource(R.string.cr_story_choose_application)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (choices.isEmpty())
                        Text(stringResource(R.string.cr_story_practise_needs_application))
                    choices.forEach { app ->
                        ListItem(
                            headlineContent = { Text(app.str("company")) },
                            supportingContent = { Text(app.str("role")) },
                            modifier =
                                Modifier.clickable {
                                    practising = null
                                    openApplication(
                                        me.rxresu.feature.applications.ApplicationRequest(
                                            app.str("id"),
                                            "practise",
                                            story.str("id"),
                                        )
                                    )
                                },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { practising = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
    ) {
        item {
            Button(onClick = { open(null) }) {
                Icon(painterResource(R.drawable.ic_add), null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.cr_new_story))
            }
        }
        item {
            LoadBox(stories) {
                if (it.isEmpty())
                    Text(stringResource(R.string.cr_no_stories), Modifier.padding(vertical = 16.dp))
            }
        }
        items(stories.data.orEmpty(), key = { it.str("id") }) { story ->
            val data = story.obj("data") ?: JsonObject(emptyMap())
            ListItem(
                headlineContent = { Text(data.str("title")) },
                supportingContent = {
                    Column {
                        Text(data.str("situation"), maxLines = 2)
                        TextButton(onClick = { practising = story }) {
                            Icon(painterResource(R.drawable.ic_mic), null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.cr_story_practise))
                        }
                    }
                },
                modifier = Modifier.clickable { open(story) },
            )
        }
    }
}

/** A STARR story: Situation, Task, Action, Result, Reflection, grounded in facts. */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun StoryEditor(career: CareerScope, story: JsonObject?, close: () -> Unit) {
    val data = story?.obj("data") ?: JsonObject(emptyMap())
    val fields =
        listOf(
            "title" to R.string.cr_story_title,
            "situation" to R.string.cr_story_situation,
            "task" to R.string.cr_story_task,
            "action" to R.string.cr_story_action,
            "result" to R.string.cr_story_result,
            "reflection" to R.string.cr_story_reflection,
        )
    val values =
        remember(story) {
            mutableStateMapOf<String, String>().apply {
                fields.forEach { (key, _) -> put(key, data.str(key)) }
            }
        }
    var tags by remember(story) { mutableStateOf(data.strings("tags").joinToString(", ")) }
    val factIds =
        remember(story) { mutableStateListOf<String>().apply { addAll(data.strings("factIds")) } }
    val facts = rememberLoaded(Unit) { career.facts().filter { it.str("status") == "active" } }
    var busy by remember { mutableStateOf(false) }
    val required =
        listOf("title", "situation", "task", "action").all { values[it].orEmpty().isNotBlank() }
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Text(
                    stringResource(
                        if (story == null) R.string.cr_new_story else R.string.cr_edit_story
                    )
                )
            },
            navigationIcon = {
                IconButton(onClick = close) {
                    Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
                }
            },
            actions = {
                if (story != null)
                    IconButton(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            career.run(R.string.cr_change_failed) {
                                try {
                                    career.repo.call("DELETE", "/career/stories/${story.str("id")}")
                                    career.revision++
                                    close()
                                } finally {
                                    busy = false
                                }
                            }
                        },
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_delete),
                            stringResource(R.string.cr_delete),
                        )
                    }
                TextButton(
                    enabled = required && !busy,
                    onClick = {
                        busy = true
                        career.run(R.string.cr_change_failed) {
                            try {
                                career.repo.call(
                                    "POST",
                                    "/career/stories",
                                    buildJsonObject {
                                        story?.let { put("id", it.str("id")) }
                                        put(
                                            "applicationId",
                                            story?.get("applicationId") ?: JsonNull,
                                        )
                                        fields.forEach { (key, _) ->
                                            put(key, values[key].orEmpty().trim())
                                        }
                                        put("factIds", JsonArray(factIds.map(::JsonPrimitive)))
                                        put(
                                            "tags",
                                            JsonArray(
                                                tags
                                                    .split(',')
                                                    .map { it.trim() }
                                                    .filter { it.isNotEmpty() }
                                                    .map(::JsonPrimitive)
                                            ),
                                        )
                                    },
                                )
                                career.revision++
                                close()
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) {
                    Text(stringResource(R.string.cr_save))
                }
            },
        )
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(16.dp).imePadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            fields.forEach { (key, label) ->
                OutlinedTextField(
                    values[key].orEmpty(),
                    {
                        values[key] =
                            it.take(
                                if (key == "title") 200 else if (key == "action") 6000 else 4000
                            )
                    },
                    Modifier.fillMaxWidth(),
                    label = { Text(stringResource(label)) },
                    singleLine = key == "title",
                    minLines = if (key == "title") 1 else 2,
                )
            }
            OutlinedTextField(
                tags,
                { tags = it },
                Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.cr_tags)) },
                singleLine = true,
            )
            Text(
                stringResource(R.string.cr_story_facts),
                style = MaterialTheme.typography.labelLarge,
            )
            LoadBox(facts) { list ->
                Column {
                    if (list.isEmpty()) Text(stringResource(R.string.cr_no_facts))
                    list.forEach { fact ->
                        val id = fact.str("id")
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                if (id in factIds) factIds -= id else factIds += id
                            },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = id in factIds,
                                onCheckedChange = { if (it) factIds += id else factIds -= id },
                            )
                            Text(fact.str("text"))
                        }
                    }
                }
            }
        }
    }
}

/** Parse a complete nonnegative amount in the device locale; null when blank, NaN when invalid. */
internal fun parseAmount(input: String): Double? {
    val text = input.trim()
    if (text.isEmpty()) return null
    val position = ParsePosition(0)
    val value = NumberFormat.getNumberInstance().parse(text, position)?.toDouble()
    return if (value == null || position.index != text.length || value < 0) Double.NaN else value
}

@Composable
private fun PreferencesPage(career: CareerScope) {
    val profile = rememberLoaded(career.revision) { career.profile() }
    LoadBox(profile) { current ->
        val base = current.obj("minBase")
        var roles by
            remember(current) { mutableStateOf(current.strings("targetRoles").joinToString(", ")) }
        var places by
            remember(current) { mutableStateOf(current.strings("locations").joinToString(", ")) }
        var priorities by remember(current) { mutableStateOf(current.str("priorities")) }
        var amount by
            remember(current) {
                mutableStateOf(
                    base
                        ?.num("amount")
                        ?.let { NumberFormat.getNumberInstance().format(it) }
                        .orEmpty()
                )
            }
        var currency by
            remember(current) { mutableStateOf(base?.str("currency")?.ifBlank { null } ?: "USD") }
        var period by
            remember(current) { mutableStateOf(base?.str("period")?.ifBlank { null } ?: "year") }
        var office by remember(current) { mutableStateOf(current.num("maxOfficeDays")?.toInt()) }
        var notice by
            remember(current) {
                mutableStateOf(current.num("noticeWeeks")?.toInt()?.toString().orEmpty())
            }
        var busy by remember { mutableStateOf(false) }
        val parsed = parseAmount(amount)
        val noticeWeeks = notice.trim().toIntOrNull()
        val valid =
            parsed?.isNaN() != true &&
                currency.matches(Regex("^[A-Z]{3}$")) &&
                (notice.isBlank() || noticeWeeks in 0..52)
        val savedMessage = stringResource(R.string.cr_preferences_saved)
        fun list(value: String) =
            JsonArray(
                value
                    .split(',')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .take(20)
                    .map { JsonPrimitive(it.take(200)) }
            )
        Column(
            Modifier.fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
                .imePadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                roles,
                { roles = it },
                Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.cr_target_roles)) },
                supportingText = { Text(stringResource(R.string.cr_comma_hint)) },
            )
            OutlinedTextField(
                places,
                { places = it },
                Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.cr_locations)) },
                supportingText = { Text(stringResource(R.string.cr_comma_hint)) },
            )
            OutlinedTextField(
                priorities,
                { priorities = it.take(4000) },
                Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.cr_what_matters)) },
                minLines = 3,
            )
            Text(stringResource(R.string.cr_min_base), style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    amount,
                    { amount = it },
                    Modifier.weight(1f),
                    label = { Text(stringResource(R.string.cr_amount)) },
                    isError = parsed?.isNaN() == true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                )
                OutlinedTextField(
                    currency,
                    { currency = it.uppercase().take(3) },
                    Modifier.width(96.dp),
                    label = { Text(stringResource(R.string.cr_currency)) },
                    singleLine = true,
                )
            }
            val periods =
                listOf(
                    "hour" to R.string.cr_per_hour,
                    "month" to R.string.cr_per_month,
                    "year" to R.string.cr_per_year,
                )
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                periods.forEachIndexed { index, (value, label) ->
                    SegmentedButton(
                        selected = period == value,
                        onClick = { period = value },
                        shape = SegmentedButtonDefaults.itemShape(index, periods.size),
                    ) {
                        Text(stringResource(label))
                    }
                }
            }
            Text(
                stringResource(R.string.cr_office_days),
                style = MaterialTheme.typography.labelLarge,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = office == null,
                    onClick = { office = null },
                    label = { Text(stringResource(R.string.cr_any)) },
                )
                (0..5).forEach { days ->
                    FilterChip(
                        selected = office == days,
                        onClick = { office = days },
                        label = {
                            Text(
                                if (days == 0) stringResource(R.string.cr_remote)
                                else days.toString()
                            )
                        },
                    )
                }
            }
            OutlinedTextField(
                notice,
                { notice = it.filter(Char::isDigit).take(2) },
                Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.cr_notice_weeks)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
            )
            Button(
                enabled = valid && !busy,
                onClick = {
                    busy = true
                    career.run(R.string.cr_change_failed) {
                        try {
                            career.repo.call(
                                "PUT",
                                "/career/profile",
                                buildJsonObject {
                                    put("targetRoles", list(roles))
                                    put("locations", list(places))
                                    put("priorities", priorities)
                                    putJsonObject("minBase") {
                                        put("amount", parsed?.let(::JsonPrimitive) ?: JsonNull)
                                        put("currency", currency)
                                        put("period", period)
                                    }
                                    put("maxOfficeDays", office?.let(::JsonPrimitive) ?: JsonNull)
                                    put(
                                        "noticeWeeks",
                                        noticeWeeks?.let(::JsonPrimitive) ?: JsonNull,
                                    )
                                    put("memoryMode", current.str("memoryMode").ifBlank { "ask" })
                                },
                            )
                            career.revision++
                            career.snackbar.showSnackbar(savedMessage)
                        } finally {
                            busy = false
                        }
                    }
                },
                modifier = Modifier.align(Alignment.End),
            ) {
                Text(stringResource(R.string.cr_save))
            }
        }
    }
}
