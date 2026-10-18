package me.rxresu.feature.assistant

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.rxresu.R
import me.rxresu.core.ApiError

/** Opens Settings → AI providers (provided by the app shell). */
val LocalOpenAiProviders = staticCompositionLocalOf<() -> Unit> { {} }

/**
 * User-facing text for an AI call's failure. Provider text is shown only from the server envelope.
 */
@Composable
fun aiErrorText(error: Throwable): String {
    val context = LocalContext.current
    return aiErrorText(context, error)
}

fun aiErrorText(context: android.content.Context, error: Throwable): String =
    when (error) {
        is ApiError.ConsentDeclined -> context.getString(R.string.consent_declined)
        is ApiError.NoAiProvider -> context.getString(R.string.provider_needed)
        is ApiError.Server -> error.message
        is ApiError -> error.message.orEmpty()
        is ReplyError -> error.message.orEmpty()
        else -> context.getString(R.string.network_error)
    }

/** No usable provider: the web's provider-setup prompt, pointing at Settings → AI providers. */
@Composable
fun ProviderSetup(modifier: Modifier = Modifier) {
    val open = LocalOpenAiProviders.current
    Column(
        modifier.fillMaxWidth().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            painterResource(R.drawable.ic_auto_awesome),
            null,
            Modifier.size(40.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Text(
            stringResource(R.string.provider_setup_title),
            style = MaterialTheme.typography.titleLarge,
        )
        Text(
            stringResource(R.string.provider_setup_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FilledTonalButton(onClick = open) { Text(stringResource(R.string.provider_setup_action)) }
    }
}
