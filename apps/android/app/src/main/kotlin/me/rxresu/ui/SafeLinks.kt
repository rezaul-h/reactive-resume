package me.rxresu.ui

import androidx.compose.ui.platform.UriHandler

/** Link schemes the app may open from server or AI content; anything else could launch another app. */
private val SafeLink = Regex("^(https?:|mailto:|tel:)", RegexOption.IGNORE_CASE)

fun isSafeLink(uri: String): Boolean = SafeLink.containsMatchIn(uri)

/** Drops unsafe schemes and swallows "no app can open this" so content links never crash the app. */
class SafeUriHandler(private val inner: UriHandler) : UriHandler {
    override fun openUri(uri: String) {
        if (isSafeLink(uri)) runCatching { inner.openUri(uri) }
    }
}
