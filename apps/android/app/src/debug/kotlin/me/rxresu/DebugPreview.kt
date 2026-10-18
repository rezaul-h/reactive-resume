package me.rxresu

import android.content.Intent
import me.rxresu.core.Account

internal object DebugPreview {
    fun account(intent: Intent): Account? =
        if (intent.getBooleanExtra("preview_account", false))
            Account("preview", "Alex Morgan", "alex@example.com")
        else null
}
