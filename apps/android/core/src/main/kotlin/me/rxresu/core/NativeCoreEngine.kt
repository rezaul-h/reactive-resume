package me.rxresu.core

import android.util.Log
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rxresu.core.nativecore.NativeCore

class CoreResult(val json: String?, val blobs: Map<String, ByteArray>)

class CoreError(message: String) : Exception(message)

/**
 * Owns one native core instance. Every call runs on the engine's own thread with a 16 MB stack
 * (template rendering and Forme layout recurse deeply), so calls never overlap and never touch the
 * main thread. A long call delays the next call on the same engine.
 *
 * The app keeps two: one for previews, exports and quick methods, started at launch, and one for
 * PDF checks ([idleReleaseMillis] set), which take a second or more and can't be interrupted, so
 * they never hold up a preview. That one starts on first use and frees its core after
 * [idleReleaseMillis] without calls.
 */
class NativeCoreEngine(name: String = "native-core", private val idleReleaseMillis: Long? = null) {
    private val dispatcher =
        Executors.newSingleThreadExecutor { task ->
                Thread(null, task, name, 16L shl 20).apply { isDaemon = true }
            }
            .asCoroutineDispatcher()
    private val releases = CoroutineScope(SupervisorJob() + dispatcher)

    // Only touched on the engine's thread.
    private var core = 0L
    private var release: Job? = null

    /** Milliseconds `nativeNew` took; null until started. */
    @Volatile
    var startMillis: Long? = null
        private set

    /** Starts the core ahead of the first call. */
    fun start(scope: CoroutineScope) {
        scope.launch(dispatcher) { runCatching { open() } }
    }

    private fun open(): Long {
        if (core != 0L) return core
        val begin = System.nanoTime()
        val created = runCatching { NativeCore.nativeNew() }.getOrDefault(0L)
        startMillis = (System.nanoTime() - begin) / 1_000_000
        Log.i(PERF, "core start ${startMillis} ms")
        if (created == 0L) throw CoreError("The PDF engine could not start.")
        core = created
        return core
    }

    suspend fun call(
        method: String,
        json: String,
        blobs: Map<String, ByteArray> = emptyMap(),
    ): CoreResult =
        withContext(dispatcher) {
            release?.cancel()
            val names = blobs.keys.toTypedArray()
            val out =
                try {
                    NativeCore.nativeCall(
                        open(),
                        method,
                        json.toByteArray(),
                        names,
                        Array(names.size) { blobs.getValue(names[it]) },
                    )
                } finally {
                    scheduleRelease()
                }
            (out[1] as String?)?.let { throw CoreError(it.substringBefore("\n    at ")) }
            val outBlobs = buildMap {
                var index = 2
                while (index + 1 < out.size) {
                    put(out[index] as String, out[index + 1] as ByteArray)
                    index += 2
                }
            }
            CoreResult((out[0] as ByteArray?)?.decodeToString(), outBlobs)
        }

    /** Frees the core (pdf.js, cached fonts) once idle; the next call starts it again. */
    private fun scheduleRelease() {
        val idle = idleReleaseMillis ?: return
        release = releases.launch {
            delay(idle)
            if (core != 0L) NativeCore.nativeFree(core)
            core = 0L
        }
    }

    companion object {
        const val PERF = "RRPerf"
    }
}
