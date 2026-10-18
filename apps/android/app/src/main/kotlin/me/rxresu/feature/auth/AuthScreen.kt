package me.rxresu.feature.auth

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import me.rxresu.AuthUi
import me.rxresu.R

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AuthScreen(
    ui: AuthUi,
    choose: (String) -> Unit,
    signIn: () -> Unit,
    change: () -> Unit,
    cancel: () -> Unit,
) {
    var origin by rememberSaveable(ui.origin) { mutableStateOf(ui.origin) }
    Scaffold { padding ->
        Column(
            Modifier.fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.weight(1f))
            Column(
                Modifier.widthIn(max = 480.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                Text(
                    stringResource(R.string.app_name),
                    style = MaterialTheme.typography.displaySmall,
                )
                Text(
                    stringResource(
                        if (ui.server == null) R.string.choose_server else R.string.welcome
                    ),
                    style = MaterialTheme.typography.headlineMedium,
                )
                Text(
                    stringResource(
                        if (ui.server == null) R.string.server_description
                        else R.string.sign_in_description
                    ),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (ui.server == null) {
                    OutlinedTextField(
                        value = origin,
                        onValueChange = { origin = it },
                        label = { Text(stringResource(R.string.server_address)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !ui.busy,
                    )
                    Button(
                        onClick = { choose(origin) },
                        enabled = !ui.busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.continue_label))
                    }
                } else {
                    ElevatedCard(Modifier.fillMaxWidth()) {
                        ListItem(
                            content = { Text(ui.origin) },
                            supportingContent = { Text(stringResource(R.string.your_server)) },
                        )
                    }
                    if (ui.waiting) {
                        Text(
                            stringResource(R.string.finish_browser),
                            style = MaterialTheme.typography.titleLarge,
                        )
                        TextButton(onClick = cancel, enabled = !ui.busy) {
                            Text(stringResource(R.string.cancel))
                        }
                    } else {
                        Button(
                            onClick = signIn,
                            enabled = !ui.busy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.continue_browser))
                        }
                        if (ui.server.allowGuest)
                            FilledTonalButton(
                                onClick = signIn,
                                enabled = !ui.busy,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(stringResource(R.string.continue_guest))
                            }
                        TextButton(onClick = change, enabled = !ui.busy) {
                            Text(stringResource(R.string.change_server))
                        }
                    }
                }
                if (ui.busy || ui.restoring)
                    LoadingIndicator(modifier = Modifier.align(Alignment.CenterHorizontally))
                ui.error?.let {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            Text(
                stringResource(R.string.auth_privacy),
                modifier = Modifier.padding(top = 32.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
