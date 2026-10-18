package me.rxresu

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import me.rxresu.core.*

internal object DebugPreview {
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    fun LocalSignIn(auth: AuthRepository) {
        var open by remember { mutableStateOf(false) }
        var origin by remember { mutableStateOf("http://10.0.2.2:3000") }
        var key by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        TextButton(onClick = { open = true }) { Text("Local test sign-in (debug)") }
        if (open)
            ModalBottomSheet(onDismissRequest = { if (!busy) open = false }) {
                Column(
                    Modifier.imePadding().padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("Disposable local account", style = MaterialTheme.typography.titleLarge)
                    OutlinedTextField(
                        origin,
                        onValueChange = { origin = it },
                        label = { Text("Server URL") },
                    )
                    OutlinedTextField(
                        key,
                        onValueChange = { key = it },
                        label = { Text("API key") },
                        visualTransformation = PasswordVisualTransformation(),
                    )
                    if (error) Text("Local sign-in failed. Check server and key.")
                    Button(
                        enabled = !busy && key.isNotBlank(),
                        onClick = {
                            busy = true
                            scope.launch {
                                try {
                                    auth.signInForLocalTest(origin, key)
                                    key = ""
                                    open = false
                                } catch (e: Exception) {
                                    if (e is CancellationException) throw e
                                    error = true
                                } finally {
                                    busy = false
                                }
                            }
                        },
                    ) {
                        Text("Sign in to local server")
                    }
                }
            }
    }

    fun account(intent: Intent): Account? =
        if (intent.getBooleanExtra("preview_account", false))
            Account("preview", "Alex Morgan", "alex@example.com")
        else null
}
