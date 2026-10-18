package me.rxresu.core

import android.util.Log
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Font and picture bytes on disk, keyed by URL, so documents render offline once seen. Oldest files
 * go first when the folder passes [maxBytes].
 */
class AssetCache(private val dir: File, private val maxBytes: Long = 256L shl 20) {
    private val gate = Mutex()

    private fun file(url: String) =
        File(
            dir,
            MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") {
                "%02x".format(it)
            },
        )

    suspend fun get(url: String): ByteArray? =
        withContext(Dispatchers.IO) {
            file(url)
                .takeIf { it.isFile }
                ?.let { runCatching { it.readBytes() }.getOrNull() }
                ?.also { file(url).setLastModified(System.currentTimeMillis()) }
        }

    suspend fun put(url: String, bytes: ByteArray) =
        withContext(Dispatchers.IO) {
            gate.withLock {
                dir.mkdirs()
                val target = file(url)
                val temp = File(dir, "${target.name}.part")
                temp.writeBytes(bytes)
                temp.renameTo(target)
                val files = dir.listFiles().orEmpty().sortedBy { it.lastModified() }
                var total = files.sumOf { it.length() }
                for (old in files) {
                    if (total <= maxBytes) break
                    if (old == target) continue
                    total -= old.length()
                    old.delete()
                }
            }
        }
}

/** [pageMap]: where the header, sections and entries landed, in PDF points (web `PageMap`). */
data class Rendered(
    val pdf: ByteArray,
    val lostCharacters: List<String>?,
    val millis: Long,
    val pageMap: JsonObject? = null,
)

/**
 * Renders resumes and letters with the native core in two steps: list the assets the core lacks,
 * load them (disk cache, then network), then render with their bytes.
 */
class DocumentRenderer(val engine: NativeCoreEngine, private val cache: AssetCache) {
    private val plain =
        AuthRepository.defaultHttpClient().newBuilder().callTimeout(30, TimeUnit.SECONDS).followRedirects(true).build()
    // Google serves the same files from fonts.gstatic.cn where fonts.gstatic.com is blocked or
    // slow.
    private val gstatic = listOf("fonts.gstatic.com", "fonts.gstatic.cn")
    @Volatile private var preferredHost = gstatic[0]

    // Picture bytes from the last asset listing, keyed by the URLs in the input. While they match,
    // a render skips `*.assets` (a dry run of the whole template); fonts the core lacks make the
    // render fail, and then the full two-step path runs.
    private val recent =
        object : LinkedHashMap<String, Map<String, ByteArray>>(8, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, Map<String, ByteArray>>?
            ) = size > 8
        }

    /** [kind] is `pdf` (resume data) or `letter` (`{letter, words}`). */
    suspend fun render(kind: String, input: JsonObject, owner: ImageAccess? = null): Rendered {
        val begin = System.nanoTime()
        val json = input.toString()
        val key = kind + URL_PATTERN.findAll(json).map { it.value }.toSortedSet().joinToString("\n")
        synchronized(recent) { recent[key] }
            ?.let { pictures ->
                try {
                    return finish(
                        kind,
                        engine.call("$kind.render", json, pictures),
                        begin,
                        pictures.size,
                    )
                } catch (error: CoreError) {
                    if (error.message?.contains("Fonts could not be loaded") != true) throw error
                }
            }
        val assets =
            Json.parseToJsonElement(engine.call("$kind.assets", json).json ?: "{}").jsonObject
        val fonts = assets["fonts"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
        val images = assets["images"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
        val blobs = coroutineScope {
            (fonts.map { url -> async { url to load(url) { font(url) } } } +
                    images.map { source ->
                        async { source to load(source) { image(source, owner) } }
                    })
                .awaitAll()
        }
        val supplied = blobs.mapNotNull { (name, bytes) -> bytes?.let { name to it } }.toMap()
        val result = engine.call("$kind.render", json, supplied)
        // Only a complete set: a picture that failed to load (offline) is fetched again next time.
        if (images.all { it in supplied })
            synchronized(recent) { recent[key] = supplied.filterKeys { it in images } }
        return finish(kind, result, begin, supplied.size)
    }

    private fun finish(kind: String, result: CoreResult, begin: Long, assetCount: Int): Rendered {
        val meta = result.json?.let { Json.parseToJsonElement(it).jsonObject }
        val lost = (meta?.get("lostCharacters") as? JsonArray)?.map { it.jsonPrimitive.content }
        val millis = (System.nanoTime() - begin) / 1_000_000
        Log.i(NativeCoreEngine.PERF, "render $kind ${millis} ms ($assetCount assets)")
        return Rendered(
            result.blobs["pdf"] ?: throw CoreError("No PDF returned."),
            lost,
            millis,
            meta?.get("pageMap") as? JsonObject,
        )
    }

    suspend fun export(method: String, data: JsonElement): CoreResult =
        engine.call(method, buildJsonObject { put("data", data) }.toString())

    private suspend fun load(key: String, fetch: () -> ByteArray?): ByteArray? =
        cache.get(key)
            ?: withContext(Dispatchers.IO) { runCatching(fetch).getOrNull() }
                ?.also { cache.put(key, it) }

    private fun get(client: OkHttpClient, url: String, limit: Int): ByteArray =
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) throw java.io.IOException("HTTP ${response.code}")
            val body = response.body
            if (body.contentLength() > limit) throw java.io.IOException("Too large")
            val source = body.source()
            source.request(limit + 1L) // buffers up to limit + 1 bytes, or the whole body
            if (source.buffer.size > limit) throw java.io.IOException("Too large")
            source.buffer.readByteArray()
        }

    private fun font(url: String): ByteArray {
        val parsed = url.toHttpUrl()
        if (parsed.host !in gstatic) return get(plain, url, FONT_LIMIT)
        val hosts = listOf(preferredHost) + gstatic.filter { it != preferredHost }
        var failure: Exception? = null
        for (host in hosts) {
            try {
                return get(plain, parsed.newBuilder().host(host).build().toString(), FONT_LIMIT)
                    .also { preferredHost = host }
            } catch (error: Exception) {
                failure = error
            }
        }
        throw failure!!
    }

    private fun image(source: String, owner: ImageAccess?): ByteArray {
        val absolute = owner?.origin?.toHttpUrl()?.resolve(source) ?: source.toHttpUrlOrNull()
        absolute ?: throw java.io.IOException("Unsupported picture source")
        val origin = owner?.origin?.toHttpUrl()
        // Uploaded pictures can be private: read them through the signed-in client's /api/uploads
        // alias.
        if (
            origin != null &&
                absolute.host == origin.host &&
                absolute.port == origin.port &&
                absolute.encodedPath.startsWith("/uploads/")
        )
            return get(
                owner.client,
                absolute.newBuilder().encodedPath("/api" + absolute.encodedPath).build().toString(),
                IMAGE_LIMIT,
            )
        return get(plain, absolute.toString(), IMAGE_LIMIT)
    }

    companion object {
        private const val FONT_LIMIT = 40 shl 20
        private const val IMAGE_LIMIT = 12_000_000
        private val URL_PATTERN = Regex(""""(?:https?://|/)[^"\s]{1,2048}"""")
    }
}

/** The signed-in server and its authenticated client, for uploaded pictures. */
class ImageAccess(val origin: String, val client: OkHttpClient)
