package me.rxresu.core

import android.util.Log
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rxresu.core.nativecore.NativeCore

class CoreResult(val json: String?, val blobs: Map<String, ByteArray>)

class CoreError(message: String) : Exception(message)

/**
 * Owns the one native core instance. Every call runs on a dedicated thread with a 16 MB stack
 * (template rendering and Forme layout recurse deeply), so calls never overlap and never touch the
 * main thread.
 */
class NativeCoreEngine {
    private val dispatcher =
        Executors.newSingleThreadExecutor { task ->
                Thread(null, task, "native-core", 16L shl 20).apply { isDaemon = true }
            }
            .asCoroutineDispatcher()
    private val handle = CompletableDeferred<Long>()

    /** Milliseconds `nativeNew` took; null until started. */
    @Volatile
    var startMillis: Long? = null
        private set

    fun start(scope: CoroutineScope) {
        if (handle.isCompleted) return
        scope.launch(dispatcher) {
            if (handle.isCompleted) return@launch
            val begin = System.nanoTime()
            val created = runCatching { NativeCore.nativeNew() }.getOrDefault(0L)
            startMillis = (System.nanoTime() - begin) / 1_000_000
            Log.i(PERF, "core start ${startMillis} ms")
            if (created == 0L)
                handle.completeExceptionally(CoreError("The PDF engine could not start."))
            else handle.complete(created)
        }
    }

    suspend fun call(
        method: String,
        json: String,
        blobs: Map<String, ByteArray> = emptyMap(),
    ): CoreResult {
        val core = handle.await()
        return withContext(dispatcher) {
            val names = blobs.keys.toTypedArray()
            val out =
                NativeCore.nativeCall(
                    core,
                    method,
                    json.toByteArray(),
                    names,
                    Array(names.size) { blobs.getValue(names[it]) },
                )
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
    }

    companion object {
        const val PERF = "RRPerf"
    }
}
