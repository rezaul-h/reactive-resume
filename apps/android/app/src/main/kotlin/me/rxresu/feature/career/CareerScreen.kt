package me.rxresu.feature.career

import androidx.compose.runtime.Composable
import me.rxresu.R
import me.rxresu.feature.documents.EmptyState

@Composable
fun CareerScreen(action: () -> Unit) =
    EmptyState(R.drawable.ic_explore, R.string.career_empty, R.string.career_description, action)
