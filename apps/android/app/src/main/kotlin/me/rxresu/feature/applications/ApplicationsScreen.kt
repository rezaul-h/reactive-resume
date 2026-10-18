package me.rxresu.feature.applications

import androidx.compose.runtime.Composable
import me.rxresu.R
import me.rxresu.feature.documents.EmptyState

@Composable
fun ApplicationsScreen(action: () -> Unit) =
    EmptyState(
        R.drawable.ic_work,
        R.string.applications_empty,
        R.string.applications_description,
        action,
    )
