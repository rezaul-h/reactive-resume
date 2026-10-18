package me.rxresu.feature.documents

import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rxresu.R

@OptIn(ExperimentalMaterial3Api::class, ExperimentalSharedTransitionApi::class)
@Composable
fun BuilderPlaceholder(
    model: DocumentsModel,
    id: String,
    type: String,
    shared: SharedTransitionScope,
    animated: AnimatedVisibilityScope,
    onBack: () -> Unit,
) {
    val resources = androidx.compose.ui.platform.LocalResources.current
    val state by model.state.collectAsStateWithLifecycle()
    val doc = state.documents.find { it.id == id && it.type == type }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        doc?.name
                            ?: if (type == "resume") resources.getString(R.string.doc_resume_b3bd0)
                            else resources.getString(R.string.doc_cover_letter_80c40),
                        Modifier.documentBounds("title:$type:$id", shared, animated),
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            painterResource(R.drawable.ic_back),
                            resources.getString(R.string.doc_back_b52b3),
                        )
                    }
                },
            )
        }
    ) { padding ->
        Column(
            Modifier.fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (doc != null)
                Paper(
                    doc,
                    model.repository.owner.origin,
                    Modifier.documentBounds("paper:${doc.key}", shared, animated)
                        .widthIn(max = 440.dp)
                        .fillMaxWidth(),
                )
            Text(
                stringResource(R.string.doc_builder_4759b),
                style = MaterialTheme.typography.headlineSmall,
            )
            Text(
                stringResource(R.string.doc_your_document_is_saved_editing_and_preview_arriv_51e68)
            )
        }
    }
}
