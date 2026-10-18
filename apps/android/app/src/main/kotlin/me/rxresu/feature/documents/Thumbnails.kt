package me.rxresu.feature.documents

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import me.rxresu.App
import me.rxresu.core.Document
import me.rxresu.core.Drafts
import me.rxresu.core.ImageAccess
import me.rxresu.core.Session
import me.rxresu.feature.builder.rasterize
import me.rxresu.feature.builder.renderInput

/** Page 1 of each document, rendered by the native core and kept per document version. */
class Thumbnails(private val app: App, session: Session, private val resources: Resources) {
    private val dir = File(app.cacheDir, "thumbnails/${session.storageKey}")
    private val drafts = Drafts(app.auth, session, app.documentCache)
    private val images = ImageAccess(session.origin, drafts.http)
    private val gate = Semaphore(1)

    suspend fun get(doc: Document): ImageBitmap? {
        val prefix = "${doc.type}-${doc.id}-"
        val file = File(dir, "$prefix${doc.updatedAt}.png")
        read(file)?.let {
            return it
        }
        if (doc.trashedAt != null) return null
        return gate.withPermit {
            read(file)
                ?: try {
                    val document = drafts.remote(doc.type).read(doc.id)
                    val rendered =
                        app.renderer.render(
                            if (doc.type == "resume") "pdf" else "letter",
                            renderInput(doc.type, document, resources),
                            images,
                        )
                    val page =
                        rasterize(app.cacheDir, rendered.pdf, WIDTH, maxPages = 1).bitmaps.first()
                    withContext(Dispatchers.IO) {
                        dir.mkdirs()
                        dir.listFiles { old -> old.name.startsWith(prefix) }
                            ?.forEach { it.delete() }
                        file.outputStream().use {
                            page.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
                        }
                    }
                    page
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    null // Offline or not renderable: the template picture stays.
                }
        }
    }

    private suspend fun read(file: File): ImageBitmap? =
        withContext(Dispatchers.IO) {
            if (file.isFile) BitmapFactory.decodeFile(file.path)?.asImageBitmap() else null
        }

    companion object {
        private const val WIDTH = 480
    }
}

val LocalThumbnails = staticCompositionLocalOf<Thumbnails?> { null }
