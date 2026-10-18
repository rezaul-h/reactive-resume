package me.rxresu

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalUriHandler
import me.rxresu.navigation.AppRoot
import me.rxresu.ui.SafeUriHandler
import me.rxresu.ui.theme.ReactiveResumeTheme

class MainActivity : ComponentActivity() {
    private val model: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        DebugPreview.account(intent)?.let { model.preview(it) }
        if (savedInstanceState == null) intent.dataString?.let { model.openLink(it) }
        setContent {
            val links = LocalUriHandler.current
            val safe = remember(links) { SafeUriHandler(links) }
            CompositionLocalProvider(LocalUriHandler provides safe) { ReactiveResumeTheme { AppRoot(model) } }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        DebugPreview.account(intent)?.let { model.preview(it) }
        intent.dataString?.let { model.openLink(it) }
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_ESCAPE && model.shortcut(6)) return true
        return super.onKeyUp(keyCode, event)
    }

    override fun onKeyShortcut(keyCode: Int, event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.isCtrlPressed) {
            val action =
                when (keyCode) {
                    KeyEvent.KEYCODE_1 -> 0
                    KeyEvent.KEYCODE_2 -> 1
                    KeyEvent.KEYCODE_3 -> 2
                    KeyEvent.KEYCODE_4 -> 3
                    KeyEvent.KEYCODE_F,
                    KeyEvent.KEYCODE_K -> 4
                    KeyEvent.KEYCODE_N -> 5
                    else -> null
                }
            if (action != null && model.shortcut(action)) return true
        }
        return super.onKeyShortcut(keyCode, event)
    }
}
