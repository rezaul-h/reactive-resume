package me.rxresu.feature.career

import android.content.ClipData
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.text.NumberFormat
import java.util.Currency
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import me.rxresu.R

/** Money is compared only in the same currency and pay period (web `offer-compare.ts`). */
internal fun sameTerms(a: JsonObject, b: JsonObject) =
    a.str("currency") == b.str("currency") && a.str("period") == b.str("period")

/** How much more `a` pays than `b`, or null when it can't be told honestly. */
internal fun moneyDifference(a: JsonObject, b: JsonObject, key: String): Double? {
    val x = a.num(key) ?: return null
    val y = b.num(key) ?: return null
    return if (sameTerms(a, b)) x - y else null
}

/** Whether the base clears the Preferences minimum; null when unknown or in other terms. */
internal fun meetsMinimum(offer: JsonObject, minBase: JsonObject?): Boolean? {
    val base = offer.num("base") ?: return null
    val minimum = minBase?.num("amount") ?: return null
    return if (sameTerms(offer, minBase)) base >= minimum else null
}

/** Preferred location containment, matching web offer-compare.ts. */
internal fun matchingPlace(location: String, places: List<String>): String? {
    val where = location.lowercase(java.util.Locale.getDefault())
    return places.firstOrNull {
        val wanted = it.lowercase(java.util.Locale.getDefault())
        where.contains(wanted) || wanted.contains(where)
    }
}

/** The newest offer, and the newest one from a different application. */
internal fun defaultPair(offers: List<JsonObject>): List<String> {
    val first = offers.firstOrNull() ?: return emptyList()
    val second = offers.firstOrNull { it.str("applicationId") != first.str("applicationId") }
    return listOfNotNull(first.str("id"), second?.str("id"))
}

private fun money(currency: String, amount: Double): String = runCatching {
    NumberFormat.getCurrencyInstance()
        .apply {
            this.currency = Currency.getInstance(currency)
            maximumFractionDigits = 0
        }
        .format(amount)
}
    .getOrDefault("$currency ${amount.toLong()}")

@Composable
private fun perPeriod(terms: JsonObject, amount: Double): String {
    val value = money(terms.str("currency"), amount)
    return when (terms.str("period")) {
        "hour" -> stringResource(R.string.cr_an_hour, value)
        "month" -> stringResource(R.string.cr_a_month, value)
        else -> stringResource(R.string.cr_a_year, value)
    }
}

/** Offers saved from applications' Messages tab, compared side by side with what to ask next. */
@Composable
internal fun OffersPage(career: CareerScope, planQuestions: (List<String>) -> Unit) {
    val offers =
        rememberLoaded(career.revision) {
            career.repo.call("GET", "/career/saved?kind=offer").objects()
        }
    val profile = rememberLoaded(career.revision) { career.profile() }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val copied = stringResource(R.string.cr_questions_copied)
    LoadBox(offers) { rows ->
        var pair by remember(rows) { mutableStateOf(defaultPair(rows)) }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (rows.isEmpty()) {
                Text(
                    stringResource(R.string.cr_no_offers),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    stringResource(R.string.cr_no_offers_body),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                return@Column
            }
            val chosen = pair.mapNotNull { id -> rows.firstOrNull { it.str("id") == id } }
            Text(
                stringResource(R.string.cr_choose_offers),
                style = MaterialTheme.typography.labelLarge,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                rows.forEach { offer ->
                    val id = offer.str("id")
                    FilterChip(
                        selected = id in pair,
                        onClick = {
                            pair = if (id in pair) pair - id else (pair + id).takeLast(2)
                        },
                        label = { Text(offerName(offer)) },
                    )
                }
            }
            if (chosen.size == 2)
                TextButton(onClick = { pair = pair.reversed() }) {
                    Text(stringResource(R.string.cr_swap))
                }
            if (chosen.size < 2)
                Text(
                    stringResource(R.string.cr_save_another),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            chosen.forEachIndexed { index, offer ->
                val terms = offer.obj("data") ?: JsonObject(emptyMap())
                val other = chosen.getOrNull(1 - index)?.obj("data")
                OfferCard(offer, terms, other, profile.data)
            }
            if (chosen.isNotEmpty()) {
                val questions = missingQuestions(chosen)
                SectionTitle(stringResource(R.string.cr_not_in_offers))
                if (questions.isEmpty()) Text(stringResource(R.string.cr_offers_complete))
                questions.forEach { Text("• $it") }
                profile.data
                    ?.str("priorities")
                    ?.takeIf { it.isNotBlank() }
                    ?.let {
                        Text(
                            stringResource(R.string.cr_you_said, it),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (questions.isNotEmpty())
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    clipboard.setClipEntry(
                                        ClipEntry(
                                            ClipData.newPlainText(
                                                copied,
                                                questions.joinToString("\n"),
                                            )
                                        )
                                    )
                                    career.snackbar.showSnackbar(copied)
                                }
                            }
                        ) {
                            Text(stringResource(R.string.cr_copy_questions))
                        }
                    Button(onClick = { planQuestions(pair) }) {
                        Text(stringResource(R.string.cr_plan_ask))
                    }
                }
            }
        }
    }
}

@Composable
private fun offerName(offer: JsonObject): String =
    offer.obj("application")?.let { "${it.str("company")} · ${it.str("role")}" }
        ?: stringResource(R.string.cr_deleted_application)

@Composable
private fun missingQuestions(offers: List<JsonObject>): List<String> {
    val checks =
        listOf<Pair<Int, (JsonObject) -> Boolean>>(
            R.string.cr_q_base to { it.num("base") == null },
            R.string.cr_q_bonus to { it.num("variable") == null },
            R.string.cr_q_bonus_how to
                {
                    it.num("variable") != null && it.str("variableConditions").isBlank()
                },
            R.string.cr_q_equity to { it.str("equity").isBlank() },
            R.string.cr_q_office to { it.num("officeDays") == null },
            R.string.cr_q_leave to { it.str("leave").isBlank() },
            R.string.cr_q_learning to { it.num("learning") == null },
            R.string.cr_q_other to { it.str("other").isBlank() },
            R.string.cr_q_respond to { it.str("respondBy").isBlank() },
        )
    return checks.mapNotNull { (question, missing) ->
        val who = offers.filter { missing(it.obj("data") ?: JsonObject(emptyMap())) }
        if (who.isEmpty()) null
        else {
            val ask =
                if (who.size == offers.size && offers.size > 1) stringResource(R.string.cr_ask_both)
                else
                    stringResource(
                        R.string.cr_ask_company,
                        who.joinToString(", ") { it.obj("application")?.str("company") ?: "?" },
                    )
            "${stringResource(question)} ($ask)"
        }
    }
}

@Composable
private fun OfferCard(
    offer: JsonObject,
    terms: JsonObject,
    other: JsonObject?,
    profile: JsonObject?,
) {
    val unknown = stringResource(R.string.cr_unknown)
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(offerName(offer), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(
                    if (terms.str("version") == "verbal") R.string.cr_verbal
                    else R.string.cr_written
                ) + " · " + stringResource(R.string.cr_saved_on, date(offer.str("createdAt"))),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            @Composable
            fun row(label: Int, value: String, note: String? = null) {
                Column {
                    Text(
                        stringResource(label),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(value.ifBlank { unknown })
                    note?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
            @Composable
            fun moneyNote(key: String): String? {
                val against = other ?: return null
                val difference = moneyDifference(terms, against, key)
                return when {
                    difference == null && terms.num(key) != null && against.num(key) != null ->
                        stringResource(
                            if (terms.str("currency") == against.str("currency"))
                                R.string.cr_other_period
                            else R.string.cr_other_currency
                        )
                    difference != null && difference > 0 ->
                        stringResource(
                            R.string.cr_more_by,
                            money(terms.str("currency"), difference),
                        )
                    else -> null
                }
            }
            val base = terms.num("base")
            val minimum = meetsMinimum(terms, profile?.obj("minBase"))
            row(
                R.string.cr_base,
                base?.let { perPeriod(terms, it) }.orEmpty(),
                listOfNotNull(
                        moneyNote("base"),
                        minimum?.let {
                            stringResource(
                                if (it) R.string.cr_meets_minimum else R.string.cr_below_minimum
                            )
                        },
                    )
                    .joinToString(" · ")
                    .ifBlank { null },
            )
            row(
                R.string.cr_bonus,
                listOfNotNull(
                        terms.num("variable")?.let { perPeriod(terms, it) },
                        terms.str("variableConditions").ifBlank { null },
                    )
                    .joinToString(" · "),
                moneyNote("variable"),
            )
            row(R.string.cr_equity, terms.str("equity"))
            val office = terms.num("officeDays")?.toInt()
            row(
                R.string.cr_where,
                listOfNotNull(
                        terms.str("location").ifBlank { null },
                        office?.let {
                            if (it == 0) stringResource(R.string.cr_remote)
                            else stringResource(R.string.cr_office_count, it)
                        },
                    )
                    .joinToString(" · "),
                profile?.num("maxOfficeDays")?.toInt()?.let { max ->
                    office
                        ?.takeIf { it > max }
                        ?.let { stringResource(R.string.cr_more_office, max) }
                },
            )
            val places = profile?.strings("locations").orEmpty()
            val location = terms.str("location")
            if (places.isNotEmpty() && location.isNotBlank()) {
                Text(
                    if (matchingPlace(location, places) != null)
                        stringResource(R.string.cr_preferred_location_value, location)
                    else stringResource(R.string.cr_not_preferred_location_value, location),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            row(R.string.cr_leave, terms.str("leave"))
            row(
                R.string.cr_learning,
                terms.num("learning")?.let { money(terms.str("currency"), it) }.orEmpty(),
                moneyNote("learning"),
            )
            row(R.string.cr_other_benefits, terms.str("other"))
            row(
                R.string.cr_respond_by,
                terms.str("respondBy").takeIf { it.isNotBlank() }?.let(::date).orEmpty(),
            )
        }
    }
}
