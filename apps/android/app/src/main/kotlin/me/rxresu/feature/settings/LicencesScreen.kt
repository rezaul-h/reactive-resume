package me.rxresu.feature.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.mikepenz.aboutlibraries.Libs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rxresu.R
import me.rxresu.core.ThirdPartyNotice
import me.rxresu.core.richtext.CssNamedColors

private class Notices(val app: List<ThirdPartyNotice>, val engine: List<ThirdPartyNotice>)

/**
 * Open-source licences: the app's Gradle dependencies (AboutLibraries, `R.raw.aboutlibraries`) and
 * what the native core bundles (packages/native-core/THIRD_PARTY_NOTICES.md, an asset of :core):
 * its Rust crates and the npm packages in core.js.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun LicencesPage(back: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    var notices by remember { mutableStateOf<Notices?>(null) }
    var open by remember { mutableStateOf<ThirdPartyNotice?>(null) }
    LaunchedEffect(Unit) {
        notices =
            withContext(Dispatchers.IO) {
                val libs =
                    Libs.Builder()
                        .withJson(
                            resources.openRawResource(R.raw.aboutlibraries).bufferedReader().use {
                                it.readText()
                            }
                        )
                        .build()
                val app =
                    libs.libraries.map { library ->
                        ThirdPartyNotice(
                            listOfNotNull(library.name, library.artifactVersion).joinToString(" "),
                            library.licenses.joinToString(" OR ") { it.spdxId ?: it.name },
                            listOfNotNull(
                                    library.website,
                                    *library.licenses
                                        .map { it.licenseContent ?: it.url ?: it.name }
                                        .toTypedArray(),
                                )
                                .joinToString("\n\n"),
                        )
                    }
                val engine =
                    context.assets.open("THIRD_PARTY_NOTICES.md").bufferedReader().use {
                        ThirdPartyNotice.parse(it.readText())
                    }
                Notices((app + ThirdPartyNotice.parse(CssNamedColors.notice)).sortedBy { it.title.lowercase() }, engine)
            }
    }
    val shown = open
    BackHandler(shown != null) { open = null }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(shown?.title ?: stringResource(R.string.licences)) },
                navigationIcon = {
                    IconButton(onClick = { if (shown != null) open = null else back() }) {
                        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
                    }
                },
            )
        }
    ) { padding ->
        val loaded = notices
        when {
            shown != null ->
                SelectionContainer {
                    Text(
                        shown.text,
                        Modifier.padding(padding)
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            loaded == null ->
                Box(Modifier.padding(padding).fillMaxSize(), Alignment.Center) {
                    LoadingIndicator()
                }
            else ->
                LazyColumn(Modifier.padding(padding).fillMaxSize()) {
                    for ((title, list) in
                        listOf(
                            R.string.licences_app to loaded.app,
                            R.string.licences_engine to loaded.engine,
                        )) {
                        item {
                            Text(
                                stringResource(title),
                                Modifier.padding(16.dp),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        items(list) { notice ->
                            ListItem(
                                content = { Text(notice.title) },
                                supportingContent = { Text(notice.licence) },
                                modifier = Modifier.clickable { open = notice },
                            )
                        }
                    }
                }
        }
    }
}
