package me.rxresu.feature.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rxresu.R
import me.rxresu.core.generated.model.*
import me.rxresu.core.settings.SettingsRepository

@Composable
internal fun ProfileSettings(
    profile: GetProfile200Response,
    repo: SettingsRepository,
    enabled: Boolean,
    run: (suspend () -> Unit) -> Unit,
    open: (String) -> Unit,
    origin: String,
) {
    var name by remember(profile.name) { mutableStateOf(profile.name) }
    var username by remember(profile.username) { mutableStateOf(profile.username) }
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null)
                run {
                    val (bytes, mime) =
                        withContext(Dispatchers.IO) {
                            val mime =
                                context.contentResolver.getType(uri) ?: "application/octet-stream"
                            val bytes =
                                context.contentResolver.openInputStream(uri)?.use {
                                    val output = java.io.ByteArrayOutputStream()
                                    val buffer = ByteArray(8192)
                                    while (true) {
                                        val count = it.read(buffer)
                                        if (count < 0) break
                                        require(output.size() + count <= 10 * 1024 * 1024) {
                                            resources.getString(R.string.set_photo_too_large)
                                        }
                                        output.write(buffer, 0, count)
                                    }
                                    output.toByteArray()
                                } ?: error("Cannot read image.")
                            bytes to mime
                        }
                    repo.uploadPhoto(bytes, mime)
                }
        }
    profile.image?.let {
        AsyncImage(
            model = it,
            contentDescription = stringResource(R.string.set_profile_photo),
            modifier = Modifier.size(80.dp),
        )
    }
    Text(stringResource(R.string.set_photo_hint))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { picker.launch("image/*") }, enabled = enabled) {
            Text(stringResource(R.string.set_change_photo))
        }
        if (profile.image != null)
            TextButton(onClick = { run { repo.removePhoto() } }, enabled = enabled) {
                Text(stringResource(R.string.set_remove_photo))
            }
    }
    SettingsField(stringResource(R.string.set_name), name, enabled) { name = it }
    SettingsField(stringResource(R.string.set_username), username, enabled) { username = it }
    Text(stringResource(R.string.set_username_hint))
    val valid = name.trim().length in 1..64 && Regex("[a-z0-9._-]{3,64}").matches(username.trim())
    if (!valid)
        Text(
            stringResource(R.string.set_profile_invalid),
            color = MaterialTheme.colorScheme.error,
        )
    Button(
        onClick = {
            run {
                repo.profile(
                    name = name.trim().takeIf { it != profile.name },
                    username = username.trim().takeIf { it != profile.username },
                )
            }
        },
        enabled = enabled && valid,
    ) {
        Text(stringResource(R.string.set_save_profile))
    }
    Text(stringResource(R.string.set_email_value, profile.email))
    Text(
        stringResource(
            if (profile.emailVerified) R.string.set_email_verified else R.string.set_email_not_verified
        )
    )
    TextButton(onClick = { open("$origin/dashboard/settings/account") }) {
        Text(stringResource(R.string.set_change_email_browser))
    }
}

@Composable
internal fun ApiKeysSettings(
    keys: List<ListApiKeys200ResponseApiKeysInner>?,
    repo: SettingsRepository?,
    enabled: Boolean,
    run: (suspend () -> Unit) -> Unit,
    open: (String) -> Unit,
    origin: String,
) {
    var deleting by remember { mutableStateOf<ListApiKeys200ResponseApiKeysInner?>(null) }
    Text(stringResource(R.string.set_keys_intro))
    OutlinedButton(onClick = { open("$origin/dashboard/settings/ai") }) {
        Text(stringResource(R.string.set_create_key_browser))
    }
    if (keys?.isEmpty() == true) Text(stringResource(R.string.set_no_keys), style = MaterialTheme.typography.titleLarge)
    keys?.forEach { key ->
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(key.name ?: stringResource(R.string.set_unnamed_key), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(
                        R.string.set_key_summary,
                        "${key.prefix.orEmpty()}${key.start.orEmpty()}",
                        stringResource(if (key.enabled) R.string.set_enabled else R.string.set_disabled),
                    )
                )
                val never = stringResource(R.string.set_never)
                Text(
                    stringResource(
                        R.string.set_key_dates,
                        key.createdAt.toString(),
                        key.expiresAt?.toString() ?: never,
                        key.lastRequest?.toString() ?: never,
                    )
                )
                Text(
                    stringResource(
                        R.string.set_key_permissions,
                        key.permissions?.entries?.joinToString { "${it.key}: ${it.value.joinToString()}" }
                            ?: stringResource(R.string.set_account_access),
                    )
                )
                TextButton(onClick = { deleting = key }, enabled = enabled) { Text(stringResource(R.string.set_delete_key)) }
            }
        }
    }
    deleting?.let { key ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.set_delete_key_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.set_delete_key_body,
                        key.name ?: stringResource(R.string.set_this_key),
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleting = null
                        run { repo!!.deleteKey(key.id) }
                    },
                    enabled = enabled,
                ) {
                    Text(stringResource(R.string.set_delete))
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
