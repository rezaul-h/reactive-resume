package me.rxresu.feature.builder

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import coil3.compose.AsyncImage
import com.canhub.cropper.CropImageView
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import me.rxresu.R
import me.rxresu.core.*
import me.rxresu.ui.accessibilityLabel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WritePicture(model: BuilderModel, data: JsonElement, locked: Boolean) {
    val picture = data.jsonObject.getValue("picture").jsonObject
    val context = LocalContext.current.applicationContext
    var crop by remember { mutableStateOf<Uri?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var remove by remember { mutableStateOf(false) }
    val tooLarge = stringResource(R.string.bw_picture_too_large)
    val openFailed = stringResource(R.string.bw_picture_open_failed)
    val unknownType = stringResource(R.string.bw_picture_unknown_type)
    val uploadFailed = stringResource(R.string.bw_picture_upload_failed)
    val removeFailed = stringResource(R.string.bw_picture_remove_failed)
    val loadFailed = stringResource(R.string.bw_picture_load_failed)
    val cropFailed = stringResource(R.string.bw_picture_crop_failed)
    fun set(key: String, value: JsonElement) {
        model.store.update("picture.$key") { WriteData.set(it, listOf("picture", key), value) }
    }
    fun upload(uri: Uri, generated: Boolean = false) {
        busy = true
        model.launchWriteTask {
            try {
                val (bytes, mime) =
                    withContext(Dispatchers.IO) {
                        val bytes =
                            context.contentResolver.openInputStream(uri)?.use { stream ->
                                val sink = java.io.ByteArrayOutputStream()
                                val buffer = ByteArray(8192)
                                while (true) {
                                    val count = stream.read(buffer)
                                    if (count < 0) break
                                    require(sink.size() + count <= 10 * 1024 * 1024) {
                                        tooLarge
                                    }
                                    sink.write(buffer, 0, count)
                                }
                                sink.toByteArray()
                            } ?: error(openFailed)
                        bytes to
                            (context.contentResolver.getType(uri)
                                ?: if (generated) "image/png" else error(unknownType))
                    }
                val url = model.writeServices.upload(bytes, mime)
                set("url", JsonPrimitive(url))
                crop = null
                failure = null
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                failure = error.message ?: uploadFailed
            } finally {
                busy = false
                if (generated)
                    withContext(Dispatchers.IO) {
                        runCatching {
                            if (uri.scheme == "file")
                                java.io.File(requireNotNull(uri.path)).delete()
                            else context.contentResolver.delete(uri, null, null)
                        }
                    }
            }
        }
    }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) {
                if (picture.writeText("fit") == "contain") upload(uri) else crop = uri
            }
        }
    Text(stringResource(R.string.write_61852524b8), style = MaterialTheme.typography.headlineSmall)
    val url = picture.writeText("url")
    val image by
        produceState<ByteArray?>(null, url) {
            value =
                if (url.isBlank()) null
                else
                    try {
                        model.writeServices.picture(url)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
        }
    if (image != null)
        AsyncImage(
            image,
            stringResource(R.string.bw_picture_current),
            Modifier.fillMaxWidth().heightIn(min = 96.dp, max = 200.dp),
        )
    FilledTonalButton(enabled = !locked && !busy, onClick = { picker.launch("image/*") }) {
        Text(stringResource(R.string.write_0a024e54cb))
    }
    DraftText(model, listOf("picture", "url"), url, locked || busy, stringResource(R.string.bw_picture_address))
    WriteSwitch(stringResource(R.string.bw_picture_show), !picture.flag("hidden"), !locked && !busy) {
        set("hidden", JsonPrimitive(!it))
    }
    WriteChoice(
        stringResource(R.string.bw_picture_fit),
        picture.writeText("fit"),
        listOf("cover", "contain"),
        !locked && !busy,
    ) {
        set("fit", JsonPrimitive(it))
    }
    listOf(
            Triple("size", 32f..512f, R.string.bw_picture_size),
            Triple("rotation", 0f..360f, R.string.bw_picture_rotation),
            Triple("aspectRatio", 0.5f..2.5f, R.string.bw_picture_aspect_ratio),
            Triple("borderRadius", 0f..100f, R.string.bw_picture_border_radius),
            Triple("borderWidth", 0f..40f, R.string.bw_picture_border_width),
            Triple("shadowWidth", 0f..40f, R.string.bw_picture_shadow_width),
        )
        .forEach { (key, range, labelId) ->
            val label = stringResource(labelId)
            val value = picture[key]?.jsonPrimitive?.floatOrNull ?: range.start
            Text(stringResource(R.string.bw_picture_value, label, value))
            Slider(
                value.coerceIn(range),
                { set(key, JsonPrimitive(it)) },
                valueRange = range,
                modifier = Modifier.accessibilityLabel(label),
                enabled = !locked && !busy,
            )
            // Widths have no schema maximum; typed values retain the complete range.
            if (key == "borderWidth" || key == "shadowWidth") {
                var typed by remember(value) { mutableStateOf(value.toString()) }
                WriteText(
                    label,
                    typed,
                    locked || busy,
                    {
                        typed = it
                        it.toFloatOrNull()
                            ?.takeIf { it >= 0 && it.isFinite() }
                            ?.let { set(key, JsonPrimitive(it)) }
                    },
                )
            }
        }
    listOf("borderColor", "shadowColor").forEach { key ->
        DraftText(
            model,
            listOf("picture", key),
            picture.writeText(key),
            locked || busy,
            stringResource(R.string.bw_picture_rgba, writeLabel(key)),
        )
    }
    TextButton(enabled = !locked && !busy && url.isNotBlank(), onClick = { remove = true }) {
        Text(stringResource(R.string.write_2ebb22b3bc))
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (remove)
        AlertDialog(
            onDismissRequest = { remove = false },
            title = { Text(stringResource(R.string.write_41c79292db)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        remove = false
                        busy = true
                        model.launchWriteTask {
                            try {
                                model.writeServices.deletePicture(url)
                                set("url", JsonPrimitive(""))
                            } catch (error: CancellationException) {
                                throw error
                            } catch (error: Exception) {
                                failure = removeFailed
                            } finally {
                                busy = false
                            }
                        }
                    }
                ) {
                    Text(stringResource(R.string.write_e963907dac))
                }
            },
            dismissButton = {
                TextButton(onClick = { remove = false }) {
                    Text(stringResource(R.string.write_77dfd2135f))
                }
            },
        )
    crop?.let { source ->
        var view by remember { mutableStateOf<CropImageView?>(null) }
        var loaded by remember { mutableStateOf(false) }
        ModalBottomSheet(
            onDismissRequest = { if (!busy) crop = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                Modifier.padding(16.dp).navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(R.string.bw_picture_crop), style = MaterialTheme.typography.headlineSmall)
                Text(stringResource(R.string.write_8ae95d8612))
                AndroidView(
                    factory = { ctx ->
                        CropImageView(ctx).apply {
                            view = this
                            setAspectRatio(
                                ((picture["aspectRatio"]?.jsonPrimitive?.floatOrNull ?: 1f) * 100)
                                    .toInt(),
                                100,
                            )
                            setFixedAspectRatio(true)
                            setMultiTouchEnabled(true)
                            setOnSetImageUriCompleteListener { _, _, error ->
                                loaded = error == null
                                if (error != null) failure = loadFailed
                            }
                            setOnCropImageCompleteListener { _, result ->
                                if (result.isSuccessful && result.uriContent != null)
                                    upload(result.uriContent!!, true)
                                else {
                                    busy = false
                                    failure = cropFailed
                                }
                            }
                            setImageUriAsync(source)
                        }
                    },
                    onRelease = {
                        it.setOnCropImageCompleteListener(null)
                        it.setOnSetImageUriCompleteListener(null)
                        it.clearImage()
                    },
                    modifier = Modifier.fillMaxWidth().height(280.dp),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled = !busy, onClick = { crop = null }) {
                        Text(stringResource(R.string.write_77dfd2135f))
                    }
                    TextButton(enabled = !busy, onClick = { upload(source) }) {
                        Text(stringResource(R.string.write_06fb1a259b))
                    }
                    Button(
                        enabled = loaded && !busy,
                        onClick = {
                            busy = true
                            view?.croppedImageAsync(
                                saveCompressFormat = Bitmap.CompressFormat.PNG,
                                reqWidth = 1600,
                                reqHeight = 1600,
                            )
                        },
                    ) {
                        Text(stringResource(R.string.write_f9b58557fc))
                    }
                }
            }
        }
    }
}
