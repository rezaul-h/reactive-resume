package me.rxresu.feature.builder

import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.annotation.RequiresApi
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

/**
 * Reads a PDF's text layer with the platform renderer (Android 15+) into the `RawExtraction` shape
 * packages/resume/src/ats-pdf builds from pdf.js, so the native core's `ats.parse` can read it as
 * the web's parser view does. Positions are PDF points with the origin at the bottom left.
 */
object PdfText {
    val supported
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM

    /** Null below Android 15, which has no text API. */
    suspend fun extract(cacheDir: File, pdf: ByteArray): JsonObject? =
        if (!supported) null else withContext(Dispatchers.IO) { read(cacheDir, pdf) }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun read(cacheDir: File, pdf: ByteArray): JsonObject {
        val file = File.createTempFile("parse", ".pdf", cacheDir)
        try {
            file.writeBytes(pdf)
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                PdfRenderer(descriptor).use { renderer ->
                    val links = mutableListOf<JsonObject>()
                    val pages =
                        (0 until renderer.pageCount).map { index ->
                            renderer.openPage(index).use { page ->
                                val height = page.height.toFloat()
                                page.linkContents.forEach { link ->
                                    link.bounds.firstOrNull()?.let { rect ->
                                        links += buildJsonObject {
                                            put("page", index + 1)
                                            put("url", link.uri.toString())
                                            put("rect", pdfRect(rect, height))
                                        }
                                    }
                                }
                                buildJsonObject {
                                    put("pageNumber", index + 1)
                                    put("width", page.width)
                                    put("height", page.height)
                                    put("rotation", 0)
                                    put("items", JsonArray(pageItems(page, height)))
                                    put("operators", JsonNull)
                                }
                            }
                        }
                    return buildJsonObject {
                        put("version", 1)
                        putJsonObject("file") {
                            put("name", "resume.pdf")
                            put("sizeBytes", pdf.size)
                            put(
                                "magicBytesOk",
                                pdf.decodeToString(0, minOf(5, pdf.size)) == "%PDF-",
                            )
                        }
                        put("pageCount", renderer.pageCount)
                        put("truncated", false)
                        put("pages", JsonArray(pages))
                        put("fonts", JsonArray(listOf(FONT)))
                        put("links", JsonArray(links))
                        putJsonObject("metadata") {}
                        put("operatorsAvailable", false)
                    }
                }
            }
        } finally {
            file.delete()
        }
    }

    private val FONT = buildJsonObject {
        put("ref", "f")
        put("name", JsonNull)
        put("isType3", false)
        put("isInvalid", false)
        put("missingFile", false)
        put("isMonospace", JsonNull)
        put("isSerif", JsonNull)
        put("vertical", JsonNull)
    }

    private fun pdfRect(rect: RectF, height: Float) =
        JsonArray(
            listOf(rect.left, height - rect.bottom, rect.right, height - rect.top)
                .map(::JsonPrimitive)
        )

    /**
     * The page's text in reading order, one item per line, stacked down the page. The platform
     * gives no positions or fonts for embedded-font text (its page objects list only paths and
     * images for these PDFs), so columns and font-size cues aren't available to the parser here.
     */
    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun pageItems(page: PdfRenderer.Page, height: Float): List<JsonObject> =
        page.textContents
            .flatMap { it.text.split('\n') }
            .map { it.trimEnd('\r') }
            .filter { it.isNotBlank() }
            .mapIndexed { index, line ->
                item(
                    line,
                    LINE_SIZE,
                    0f,
                    height - (index + 1) * LINE_SIZE * 1.4f,
                    measure(line, LINE_SIZE),
                    "f",
                )
            }

    private val paint = android.graphics.Paint()

    /** The line's width in points, measured in a stock face (the PDF's own isn't exposed). */
    private fun measure(text: String, size: Float): Float =
        synchronized(paint) {
            paint.textSize = size
            paint.measureText(text)
        }

    private const val LINE_SIZE = 10f

    private fun item(
        text: String,
        size: Float,
        x: Float,
        baseline: Float,
        width: Float,
        ref: String,
    ) = buildJsonObject {
        put("str", text)
        // pdf.js transform: [scaleX, skewY, skewX, scaleY, x, baseline y], origin bottom left.
        put("transform", JsonArray(listOf(size, 0f, 0f, size, x, baseline).map(::JsonPrimitive)))
        put("width", width)
        put("height", size)
        put("fontRef", ref)
        put("hasEol", false)
    }
}
