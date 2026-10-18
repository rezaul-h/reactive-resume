package me.rxresu

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.work.*
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import me.rxresu.core.*

/** Process-wide services: one auth store, one documents cache and one native core. */
class App : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val documentCache by lazy { DocumentCache(this) }
    val auth by lazy { AuthRepository(SecureStorage(this), onForget = documentCache::delete) }
    val engine = NativeCoreEngine()
    val renderer by lazy {
        DocumentRenderer(engine, AssetCache(File(noBackupFilesDir, "asset-cache")))
    }

    /**
     * `kind:id` of the document open in the builder; replay leaves it to the builder's own store.
     */
    @Volatile var openDraft: String? = null

    override fun onCreate() {
        super.onCreate()
        engine.start(scope)
    }

    fun online(): Boolean {
        val manager = getSystemService(ConnectivityManager::class.java)
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /** Sends queued drafts once a network is available, also after the app has closed. */
    fun scheduleReplay() {
        WorkManager.getInstance(this)
            .enqueueUniqueWork(
                "draft-replay",
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<DraftReplayWorker>()
                    .setConstraints(
                        Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
                    )
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .build(),
            )
    }
}

val Context.app
    get() = applicationContext as App

class DraftReplayWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext.app
        if (app.auth.session.value == null) app.auth.restore()
        val session = app.auth.session.value ?: return Result.success()
        return try {
            if (Drafts(app.auth, session, app.documentCache).replay(app.openDraft)) Result.success()
            else Result.retry()
        } catch (_: ApiError.SessionExpired) {
            Result.success()
        } catch (_: ApiError) {
            Result.retry()
        }
    }
}
