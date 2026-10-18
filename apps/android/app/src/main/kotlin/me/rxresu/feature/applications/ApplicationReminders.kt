package me.rxresu.feature.applications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.*
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rxresu.R
import me.rxresu.app
import me.rxresu.core.applications.*

/** Local-only, approximate reminders; WorkManager respects system battery scheduling. */
internal class ApplicationReminders(private val context: Context, private val account: String) {
    private val work = WorkManager.getInstance(context)
    private val preferences =
        context.getSharedPreferences("application-reminders", Context.MODE_PRIVATE)

    private fun key(id: String) = "$account:$id"

    suspend fun enabled(id: String) =
        withContext(Dispatchers.IO) { preferences.getBoolean(key(id), false) }

    suspend fun enable(application: Application, enabled: Boolean) {
        withContext(Dispatchers.IO) {
            preferences.edit().putBoolean(key(application.id), enabled).commit()
        }
        schedule(application)
    }

    suspend fun sync(rows: List<Application>) {
        val ids = rows.map { it.id }.toSet()
        val removed =
            withContext(Dispatchers.IO) {
                preferences.all.keys.filter {
                    it.startsWith("$account:") && it.removePrefix("$account:") !in ids
                }
            }
        removed.forEach {
            work.cancelAllWorkByTag(it)
            withContext(Dispatchers.IO) { preferences.edit().remove(it).commit() }
        }
        rows.forEach { schedule(it) }
    }

    /** Sign-out: cancels this account's reminders and removes the ones already delivered. */
    suspend fun forget() =
        withContext(Dispatchers.IO) {
            val keys = preferences.all.keys.filter { it.startsWith("$account:") }
            keys.forEach { work.cancelAllWorkByTag(it) }
            preferences.edit().apply { keys.forEach(::remove) }.commit()
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.activeNotifications
                .filter { it.tag == account }
                .forEach { manager.cancel(it.tag, it.id) }
        }

    private suspend fun schedule(application: Application) =
        withContext(Dispatchers.IO) {
            val tag = key(application.id)
            work.cancelAllWorkByTag(tag).result.get()
            if (!enabled(application.id) || application.status == "closed") return@withContext
            val events =
                application.events().map { it.text("id") to it.text("at") } +
                    listOf("follow-up" to application.text("followUpAt"))
            events.forEach { (id, value) ->
                val at = instant(value) ?: return@forEach
                if (at.isBefore(Instant.now())) return@forEach
                val delay =
                    (at.toEpochMilli() - System.currentTimeMillis() - 15 * 60_000).coerceAtLeast(0)
                work.enqueueUniqueWork(
                    "$tag:$id",
                    ExistingWorkPolicy.REPLACE,
                    OneTimeWorkRequestBuilder<ApplicationReminderWorker>()
                        .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                        .setInputData(
                            workDataOf(
                                "account" to account,
                                "application" to application.id,
                                "entry" to id,
                                "at" to value,
                            )
                        )
                        .addTag(tag)
                        .build(),
                )
            }
        }
}

class ApplicationReminderWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext.app
        if (app.auth.session.value == null) app.auth.restore()
        val session = app.auth.session.value ?: return Result.success()
        if (session.storageKey != inputData.getString("account")) return Result.success()
        val id = inputData.getString("application") ?: return Result.success()
        val reminders = ApplicationReminders(app, session.storageKey)
        if (!reminders.enabled(id)) return Result.success()
        val row =
            ApplicationsRepository(app.auth, session, app.documentCache).cached()?.find {
                it.id == id
            } ?: return Result.success()
        if (row.status == "closed") return Result.success()
        val event = row.events().find { it.text("id") == inputData.getString("entry") }
        val at =
            if (inputData.getString("entry") == "follow-up") row.text("followUpAt")
            else event?.text("at")
        if (at != inputData.getString("at")) return Result.success()
        // Do not deliver a stale reminder after a device has been asleep/off for hours.
        if (
            (instant(at.orEmpty()) ?: return Result.success()).isBefore(
                Instant.now().minusSeconds(3600)
            )
        )
            return Result.success()
        if (
            Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
        )
            return Result.success()
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                "applications",
                app.getString(R.string.app_reminder_channel),
                NotificationManager.IMPORTANCE_DEFAULT,
            )
        )
        val intent = app.packageManager.getLaunchIntentForPackage(app.packageName)
        val pending =
            android.app.PendingIntent.getActivity(
                app,
                0,
                intent,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or
                    android.app.PendingIntent.FLAG_IMMUTABLE,
            )
        manager.notify(
            // Tagged with the account, so sign-out can remove it from the shade.
            session.storageKey,
            (session.storageKey + id + inputData.getString("entry")).hashCode(),
            NotificationCompat.Builder(app, "applications")
                .setSmallIcon(R.drawable.ic_work)
                .setContentTitle("${row.company} · ${row.role}")
                .setContentText(
                    "${if (event == null) app.getString(R.string.app_follow_up) else app.getString(R.string.app_interview_kind, event.text("kind"))} · ${dateLabel(at.orEmpty())}"
                )
                .setContentIntent(pending)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .build(),
        )
        return Result.success()
    }
}
