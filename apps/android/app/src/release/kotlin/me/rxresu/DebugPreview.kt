package me.rxresu

import android.content.Intent
import me.rxresu.core.Account

internal object DebugPreview {
    @androidx.compose.runtime.Composable fun LocalSignIn(auth: me.rxresu.core.AuthRepository) = Unit

    fun account(intent: Intent): Account? = null
}
