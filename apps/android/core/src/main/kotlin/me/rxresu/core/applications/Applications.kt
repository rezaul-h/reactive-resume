package me.rxresu.core.applications

import androidx.room.*
import java.time.*
import kotlinx.serialization.json.*

@Entity(tableName = "applications_snapshot")
data class ApplicationSnapshot(
    @PrimaryKey val id: Int = 1,
    val payload: String,
    val refreshedAt: Long,
)

@Entity(tableName = "application_note_drafts")
data class ApplicationNoteDraft(@PrimaryKey val id: String, val value: String, val baseline: String)

@Dao
interface ApplicationsDao {
    @Query("SELECT * FROM applications_snapshot WHERE id = 1")
    suspend fun get(): ApplicationSnapshot?

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(snapshot: ApplicationSnapshot)

    @Query("SELECT * FROM application_note_drafts WHERE id = :id")
    suspend fun noteDraft(id: String): ApplicationNoteDraft?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun noteDraft(draft: ApplicationNoteDraft)

    @Query("DELETE FROM application_note_drafts WHERE id = :id")
    suspend fun clearNoteDraft(id: String)
}

fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()

fun JsonObject.objects(key: String): List<JsonObject> =
    (get(key) as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()

fun JsonObject.strings(key: String): List<String> =
    (get(key) as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()

fun instant(value: String): Instant? = runCatching { Instant.parse(value) }.getOrNull()

fun dateLabel(value: String): String =
    instant(value)
        ?.atZone(ZoneId.systemDefault())
        ?.format(
            java.time.format.DateTimeFormatter.ofLocalizedDateTime(
                java.time.format.FormatStyle.MEDIUM,
                java.time.format.FormatStyle.SHORT,
            )
        ) ?: value

/**
 * Lossless snapshot of the generated application response, including arbitrary timeline branches.
 */
data class Application(val data: JsonObject) {
    val id
        get() = data.text("id")

    val company
        get() = data.text("company")

    val role
        get() = data.text("role")

    val status
        get() = data.text("status")

    val tags
        get() = data.strings("tags")

    val activity
        get() = data.objects("activity")

    val contacts
        get() = data.objects("contacts")

    fun text(key: String) = data.text(key)

    fun matches(query: String) =
        (listOf(company, role, text("location")) + tags + contacts.map { it.text("name") })
            .joinToString(" ")
            .contains(query.trim(), ignoreCase = true)
}

object Stages {
    val pipeline = listOf("saved", "applied", "screening", "interview", "offer")
    val all = pipeline + "closed"
    val listOrder = listOf("interview", "offer", "screening", "applied", "saved", "closed")
    val reasons = listOf("accepted", "not-selected", "withdrew", "accepted-other", "no-response")

    fun next(status: String) =
        pipeline.indexOf(status).takeIf { it >= 0 }?.let { pipeline.getOrNull(it + 1) }
}

data class NextStep(
    val kind: String,
    val at: Instant? = null,
    val days: Long = 0,
    val note: String = "",
)

fun nextStep(application: Application, now: Instant = Instant.now()): NextStep {
    if (application.status == "closed") return NextStep("closed")
    val interview =
        application.activity
            .filter { it.text("type") == "interview" }
            .mapNotNull { entry ->
                instant(entry.text("at"))?.let { at ->
                    val duration = entry.text("durationMinutes").toLongOrNull() ?: 60
                    if (!at.plusSeconds(duration * 60).isBefore(now)) at to entry else null
                }
            }
            .minByOrNull { it.first }
    if (interview != null)
        return NextStep("interview", interview.first, note = interview.second.text("kind"))
    instant(application.text("followUpAt"))?.let {
        return NextStep("follow-up", it, note = application.text("followUpNote"))
    }
    if (application.status == "saved") return NextStep("not-applied")
    val since =
        application.activity
            .filter { it.text("type") == "stage" && it.text("stage") == application.status }
            .mapNotNull { instant(it.text("at")) }
            .maxOrNull() ?: instant(application.text("appliedAt")) ?: now
    val days = Duration.between(since, now).toDays().coerceAtLeast(0)
    return NextStep(
        if (application.status == "applied" && days >= 10) "no-reply" else "waiting",
        days = days,
    )
}

fun Application.events(): List<JsonObject> = activity.filter { it.text("type") == "interview" }

fun Application.stageEntries() =
    activity.filter { it.text("type") == "stage" }.sortedBy { it.text("at") }

fun Application.furthest() =
    (stageEntries().map { it.text("stage") } + status).maxOf { Stages.pipeline.indexOf(it) }

fun Application.sentAt() =
    stageEntries().firstOrNull { Stages.pipeline.indexOf(it.text("stage")) >= 1 }?.text("at")
        ?: text("appliedAt")

fun Application.replyAt() =
    stageEntries()
        .firstOrNull {
            it.text("at") >= sentAt() &&
                (it.text("stage") in listOf("screening", "interview", "offer") ||
                    (it.text("stage") == "closed" && text("closedReason") == "not-selected"))
        }
        ?.text("at")

data class ApplicationInsights(val rows: List<Application>) {
    val sent = rows.filter { it.furthest() >= 1 }
    val replied = sent.filter { it.replyAt() != null }
    val responseRate =
        if (sent.isEmpty()) 0 else kotlin.math.round(100.0 * replied.size / sent.size).toInt()
    val medianDays: Double?
        get() {
            val days =
                replied
                    .mapNotNull { row ->
                        val from = instant(row.sentAt()) ?: return@mapNotNull null
                        val to = instant(row.replyAt().orEmpty()) ?: return@mapNotNull null
                        kotlin.math.round(Duration.between(from, to).toMillis() / 86_400_000.0)
                    }
                    .sorted()
            return if (days.isEmpty()) null
            else if (days.size % 2 == 1) days[days.size / 2]
            else (days[days.size / 2 - 1] + days[days.size / 2]) / 2
        }

    val reached =
        Stages.pipeline.drop(1).map { stage ->
            stage to sent.count { it.furthest() >= Stages.pipeline.indexOf(stage) }
        }
    val sources =
        rows
            .groupingBy { it.text("source").ifBlank { "Unknown" } }
            .eachCount()
            .toList()
            .sortedByDescending { it.second }

    fun weeks(today: LocalDate = LocalDate.now()): List<Pair<String, Int>> {
        val sunday = today.minusDays((today.dayOfWeek.value % 7).toLong())
        return (7 downTo 0).map { i ->
            val start = sunday.minusWeeks(i.toLong())
            start.toString() to
                sent.count { row ->
                    instant(row.sentAt())?.atZone(ZoneId.systemDefault())?.toLocalDate()?.let {
                        it >= start && it < start.plusWeeks(1)
                    } == true
                }
        }
    }
}
