package me.rxresu.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

/** Label a stock control without replacing its role, range, checked state or actions. */
fun Modifier.accessibilityLabel(label: String): Modifier = semantics { contentDescription = label }
