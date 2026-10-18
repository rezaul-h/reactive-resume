package me.rxresu.feature.templates

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.rxresu.R
import me.rxresu.core.CreatedDocument
import me.rxresu.core.DiscoverApi
import me.rxresu.feature.builder.*

/**
 * Standalone template gallery (web `/templates/$` previews): the server's sample-resume JPGs, tap
 * for the sample PDF, then "Use this template" creates a new resume with it. Applying to an open
 * resume stays in the builder's Design → Template.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TemplateGalleryScreen(
    api: DiscoverApi,
    back: () -> Unit,
    openDocument: (CreatedDocument) -> Unit,
) {
    var filter by rememberSaveable { mutableStateOf("all") }
    var previewing by rememberSaveable { mutableStateOf<String?>(null) }
    val shown = TEMPLATES.filter { (_, layout) ->
        when (filter) {
            "one" -> layout.columns == 1
            "two" -> layout.columns == 2
            "ats" -> layout.atsSafe
            else -> true
        }
    }
    previewing?.let {
        Preview(api, it, { previewing = null }, openDocument)
        return
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.templates_title)) },
                navigationIcon = {
                    IconButton(onClick = back) {
                        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
                    }
                },
            )
        }
    ) { padding ->
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            TemplateFilters(filter, { filter = it }, shown.size)
            TemplateGrid(api.origin, shown.keys.toList(), null, true) { previewing = it }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Preview(
    api: DiscoverApi,
    id: String,
    back: () -> Unit,
    openDocument: (CreatedDocument) -> Unit,
) {
    val context = LocalContext.current
    val width = LocalWindowInfo.current.containerSize.width
    var pages by remember { mutableStateOf<PdfPages?>(null) }
    var creating by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val failed = stringResource(R.string.templates_create_failed)
    val name = stringResource(R.string.templates_new_name)
    androidx.activity.compose.BackHandler(onBack = back)
    LaunchedEffect(id) {
        pages =
            runCatching {
                val file =
                    api.asset("/templates/pdf/$id.pdf", File(context.cacheDir, "template-$id.pdf"))
                rasterize(context.cacheDir, file.readBytes(), width.coerceAtMost(1600)).also {
                    file.delete()
                }
            }
                .getOrNull()
    }
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(templateName(id)) },
                navigationIcon = {
                    IconButton(onClick = back) {
                        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
                    }
                },
            )
        },
        bottomBar = {
            BottomAppBar {
                Button(
                    onClick = {
                        creating = true
                        scope.launch {
                            try {
                                openDocument(api.createWithTemplate(name, id))
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                snackbar.showSnackbar(failed)
                            } finally {
                                creating = false
                            }
                        }
                    },
                    enabled = !creating,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                ) {
                    Text(stringResource(R.string.templates_use))
                }
            }
        },
    ) { padding ->
        val current = pages
        LazyColumn(
            Modifier.padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (current == null)
                item {
                    // The first page's JPG stands in until the PDF arrives (or if it can't).
                    AsyncImage(
                        model = "${api.origin}/templates/jpg/$id.jpg",
                        contentDescription = stringResource(R.string.builder_page_number, 1),
                        contentScale = ContentScale.FillWidth,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            else
                itemsIndexed(current.bitmaps) { index, page ->
                    Image(
                        page,
                        stringResource(R.string.builder_page_number, index + 1),
                        contentScale = ContentScale.FillWidth,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
        }
    }
}
