package me.rxresu.feature.applications

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rxresu.core.applications.*

internal fun shareApplications(
    context: Context,
    rows: List<Application>,
    format: String,
    model: ApplicationsModel,
) {
    model.run("Ready to share") {
        val file =
            withContext(Dispatchers.IO) {
                val directory = File(context.cacheDir, "exports").apply { mkdirs() }
                // Export files contain personal application data. Keep only recent app-owned
                // exports.
                directory
                    .listFiles()
                    ?.filter {
                        it.name.startsWith("applications-") &&
                            it.lastModified() < System.currentTimeMillis() - 3600_000
                    }
                    ?.forEach { it.delete() }
                File(directory, "applications-${System.currentTimeMillis()}.$format").apply {
                    when (format) {
                        "csv" -> writeText(ApplicationCsv.export(rows), Charsets.UTF_8)
                        "ics" -> writeText(ApplicationIcs.export(rows), Charsets.UTF_8)
                        "png" -> pipelineImage(rows, this)
                        else -> error("Unsupported export")
                    }
                }
            }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
        val mime =
            when (format) {
                "csv" -> "text/csv"
                "ics" -> "text/calendar"
                else -> "image/png"
            }
        context.startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND)
                    .setType(mime)
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                "Share applications",
            )
        )
    }
}

/** Platform bitmap renderer owns the portable pipeline image; no screenshots or personal extras. */
private fun pipelineImage(rows: List<Application>, target: File) {
    val insights = ApplicationInsights(rows)
    val image = Bitmap.createBitmap(1200, 1000, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(image)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    canvas.drawColor(android.graphics.Color.WHITE)
    paint.color = android.graphics.Color.BLACK
    paint.textSize = 48f
    canvas.drawText("Reactive Resume · Applications", 60f, 90f, paint)
    paint.textSize = 30f
    canvas.drawText(
        "${insights.sent.size} sent · ${insights.responseRate}% heard back",
        60f,
        150f,
        paint,
    )
    canvas.drawText(
        "Median to first reply: ${insights.medianDays?.let { "$it days" } ?: "—"}",
        60f,
        200f,
        paint,
    )
    insights.reached.forEachIndexed { index, (stage, count) ->
        val y = 290f + index * 140f
        paint.color = android.graphics.Color.BLACK
        canvas.drawText("${stage.replaceFirstChar { it.uppercase() }} · $count", 60f, y, paint)
        paint.color = android.graphics.Color.LTGRAY
        canvas.drawRoundRect(60f, y + 18f, 1120f, y + 68f, 18f, 18f, paint)
        paint.color = android.graphics.Color.DKGRAY
        canvas.drawRoundRect(
            60f,
            y + 18f,
            60f + 1060f * count / insights.sent.size.coerceAtLeast(1),
            y + 68f,
            18f,
            18f,
            paint,
        )
    }
    paint.color = android.graphics.Color.DKGRAY
    paint.textSize = 24f
    canvas.drawText("Includes closed applications · ${java.time.LocalDate.now()}", 60f, 940f, paint)
    target.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    image.recycle()
}

private fun shareSkippedRows(
    context: Context,
    headers: List<String>,
    rows: List<List<String>>,
    model: ApplicationsModel,
) {
    model.run("Skipped rows ready to share") {
        val file =
            withContext(Dispatchers.IO) {
                File(context.cacheDir, "exports")
                    .apply { mkdirs() }
                    .resolve("applications-skipped-${System.currentTimeMillis()}.csv")
                    .apply { writeText(ApplicationCsv.rows(headers, rows), Charsets.UTF_8) }
            }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
        context.startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND)
                    .setType("text/csv")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                "Share skipped rows",
            )
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ExportSheet(
    model: ApplicationsModel,
    all: List<Application>,
    filtered: List<Application>,
    close: () -> Unit,
) {
    val context = LocalContext.current
    var scope by rememberSaveable { mutableStateOf("Filtered") }
    var from by rememberSaveable { mutableStateOf("") }
    var to by rememberSaveable { mutableStateOf("") }
    val rows =
        (if (scope == "All") all else filtered).filter {
            val date = it.text("appliedAt").take(10)
            (from.isBlank() || date >= from) && (to.isBlank() || date <= to)
        }
    ModalBottomSheet(onDismissRequest = close) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Export applications", style = MaterialTheme.typography.headlineSmall)
            Choice("Scope", scope, listOf("Filtered", "All")) { scope = it }
            DateField("From application date", from, { from = it })
            DateField("To application date", to, { to = it })
            Text(
                "${rows.size} applications. CSV contains personal notes and contacts; choose where to share it."
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        shareApplications(context, rows, "csv", model)
                        close()
                    },
                    enabled = rows.isNotEmpty(),
                ) {
                    Text("Share CSV")
                }
                OutlinedButton(
                    onClick = {
                        shareApplications(context, rows, "ics", model)
                        close()
                    },
                    enabled = rows.isNotEmpty(),
                ) {
                    Text("Share ICS")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CsvImportSheet(model: ApplicationsModel, close: () -> Unit) {
    val context = LocalContext.current
    val state by model.state.collectAsState()
    var table by remember { mutableStateOf<List<List<String>>>(emptyList()) }
    var mapping by remember { mutableStateOf<List<String?>>(emptyList()) }
    val result = remember(table, mapping) { ApplicationCsv.map(table, mapping) }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null)
                model.run("Review columns before importing") {
                    val text =
                        withContext(Dispatchers.IO) {
                            context.contentResolver.openInputStream(uri)?.use { input ->
                                val out = java.io.ByteArrayOutputStream()
                                val buffer = ByteArray(8192)
                                var count: Int
                                while (input.read(buffer).also { count = it } != -1) {
                                    require(out.size() + count <= 5 * 1024 * 1024) {
                                        "Choose a CSV up to 5 MiB."
                                    }
                                    out.write(buffer, 0, count)
                                }
                                out.toString(Charsets.UTF_8.name())
                            } ?: throw IllegalArgumentException("Could not read the CSV.")
                        }
                    table = withContext(Dispatchers.Default) { ApplicationCsv.parse(text) }
                    mapping = ApplicationCsv.autoMap(table.firstOrNull().orEmpty())
                }
        }
    ModalBottomSheet(
        onDismissRequest = { if (!state.busy) close() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.fillMaxHeight(.92f).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Import CSV", style = MaterialTheme.typography.headlineSmall)
            Text(
                "Match columns, review skipped rows, then import. Maximum 500 applications per import."
            )
            OutlinedButton(
                onClick = {
                    picker.launch(
                        arrayOf(
                            "text/*",
                            "application/csv",
                            "application/vnd.ms-excel",
                            "application/octet-stream",
                        )
                    )
                },
                enabled = !state.busy,
            ) {
                Text("Choose CSV")
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(table.firstOrNull().orEmpty()) { index, header ->
                    Choice(
                        header,
                        mapping.getOrNull(index) ?: "Skip",
                        listOf("Skip") + ApplicationCsv.fields,
                    ) { field ->
                        mapping = mapping.mapIndexed { i, old ->
                            if (i == index) field.takeUnless { it == "Skip" } else old
                        }
                    }
                }
                item {
                    Text(
                        "${result.rows.size} ready · ${result.skipped.size} missing company/role · ${result.contactsSkipped} invalid contacts omitted"
                    )
                }
                if (result.skipped.isNotEmpty())
                    item {
                        TextButton(
                            onClick = {
                                shareSkippedRows(
                                    context,
                                    table.firstOrNull().orEmpty(),
                                    result.skipped,
                                    model,
                                )
                            }
                        ) {
                            Text("Share skipped rows to fix")
                        }
                    }
                itemsIndexed(result.errors) { _, error ->
                    Text(error, color = MaterialTheme.colorScheme.error)
                }
                itemsIndexed(result.skipped.take(10)) { index, row ->
                    Text(
                        "Skipped ${index + 1}: ${row.take(3).joinToString(" · ")}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                itemsIndexed(result.rows.take(5)) { _, row ->
                    ListItem(
                        headlineContent = { Text(row.text("company")) },
                        supportingContent = { Text(row.text("role")) },
                    )
                }
            }
            state.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = close, enabled = !state.busy) { Text("Cancel") }
                Button(
                    onClick = {
                        model.run("Applications imported", done = close) {
                            model.repository.import(result.rows)
                        }
                    },
                    enabled =
                        !state.busy &&
                            result.rows.size in 1..500 &&
                            result.errors.isEmpty() &&
                            "company" in mapping &&
                            "role" in mapping,
                ) {
                    Text("Import ${result.rows.size}")
                }
            }
        }
    }
}
