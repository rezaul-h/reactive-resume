package me.rxresu.feature.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
                                            "Choose an image up to 10 MiB."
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
            contentDescription = "Profile photo",
            modifier = Modifier.size(80.dp),
        )
    }
    Text("Account photo. Resumes keep their own picture.")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { picker.launch("image/*") }, enabled = enabled) {
            Text("Change photo")
        }
        if (profile.image != null)
            TextButton(onClick = { run { repo.removePhoto() } }, enabled = enabled) {
                Text("Remove photo")
            }
    }
    SettingsField("Name", name, enabled) { name = it }
    SettingsField("Username", username, enabled) { username = it }
    Text("Your username is part of every public resume link.")
    val valid = name.trim().length in 1..64 && Regex("[a-z0-9._-]{3,64}").matches(username.trim())
    if (!valid)
        Text(
            "Name: 1–64 characters. Username: 3–64 lowercase letters, numbers, dots, hyphens or underscores.",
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
        Text("Save profile")
    }
    Text("Email: ${profile.email}")
    Text(if (profile.emailVerified) "Email verified" else "Email not verified")
    TextButton(onClick = { open("$origin/dashboard/settings/account") }) {
        Text("Change email / verify · opens browser")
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
    Text("API keys connect outside tools to your account. Keep keys private.")
    OutlinedButton(onClick = { open("$origin/dashboard/settings/ai") }) {
        Text("Create API key · opens browser")
    }
    if (keys?.isEmpty() == true) Text("No API keys.", style = MaterialTheme.typography.titleLarge)
    keys?.forEach { key ->
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(key.name ?: "Unnamed key", style = MaterialTheme.typography.titleMedium)
                Text(
                    "${key.prefix.orEmpty()}${key.start.orEmpty()}… · ${if (key.enabled) "Enabled" else "Disabled"}"
                )
                Text(
                    "Created: ${key.createdAt}\nExpires: ${key.expiresAt?.toString() ?: "Never"}\nLast used: ${key.lastRequest?.toString() ?: "Never"}"
                )
                Text(
                    "Permissions: ${key.permissions?.entries?.joinToString { "${it.key}: ${it.value.joinToString()}" } ?: "Account access"}"
                )
                TextButton(onClick = { deleting = key }, enabled = enabled) { Text("Delete key") }
            }
        }
    }
    deleting?.let { key ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete API key?") },
            text = {
                Text(
                    "${key.name ?: "This key"} will stop working immediately. Tools using it will lose access."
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
                    Text("Delete")
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}
