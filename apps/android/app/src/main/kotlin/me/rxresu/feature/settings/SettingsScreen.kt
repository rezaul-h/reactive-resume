package me.rxresu.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import me.rxresu.R
import me.rxresu.core.Account

@Composable
internal fun SettingsRoot(
    account: Account,
    origin: String,
    open: (String) -> Unit,
    placeholder: (String) -> Unit,
    signOut: () -> Unit,
) {
    val profile = stringResource(R.string.profile)
    val preferences = stringResource(R.string.preferences)
    val apiKeys = stringResource(R.string.api_keys)
    val licences = stringResource(R.string.licences)
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            ListItem(
                content = { Text(account.name.ifEmpty { account.email }) },
                supportingContent = { Text("${account.email}\n$origin") },
                leadingContent = {
                    if (account.picture != null)
                        AsyncImage(
                            model = account.picture,
                            contentDescription = null,
                            modifier = Modifier.size(56.dp).clip(MaterialTheme.shapes.extraLarge),
                        )
                    else
                        FilledTonalIconButton(onClick = { placeholder(profile) }) {
                            Icon(
                                painterResource(R.drawable.ic_person),
                                stringResource(R.string.profile),
                            )
                        }
                },
            )
        }
        item { HorizontalDivider() }
        item {
            ListItem(
                content = { Text(profile) },
                modifier = Modifier.clickable { placeholder(profile) },
            )
        }
        item {
            ListItem(
                content = { Text(preferences) },
                modifier = Modifier.clickable { placeholder(preferences) },
            )
        }
        for (page in
            listOf(
                "Account data",
                "AI providers",
                apiKeys,
                "Connected applications",
                "MCP server",
                "Web access",
                "Report AI content",
                "Blocked authors",
            )) {
            item {
                ListItem(
                    content = { Text(page) },
                    modifier = Modifier.clickable { placeholder(page) },
                )
            }
        }
        item { SectionTitle(stringResource(R.string.security)) }
        for (label in
            listOf(
                R.string.password,
                R.string.two_factor,
                R.string.passkeys,
                R.string.linked_accounts,
                R.string.email,
                R.string.delete_account,
            )) {
            item {
                BrowserRow(stringResource(label)) { open("$origin/dashboard/settings/account") }
            }
        }
        item { SectionTitle(stringResource(R.string.about)) }
        item {
            ListItem(
                content = { Text(stringResource(R.string.version)) },
                supportingContent = { Text("1.1.0 (10)") },
            )
        }
        item {
            ListItem(
                content = { Text(licences) },
                modifier = Modifier.clickable { placeholder(licences) },
            )
        }
        item {
            BrowserRow(stringResource(R.string.donate)) {
                open("https://opencollective.com/reactive-resume/donate")
            }
        }
        item {
            TextButton(onClick = signOut, modifier = Modifier.padding(horizontal = 16.dp)) {
                Text(stringResource(R.string.sign_out))
            }
        }
    }
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        title,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun BrowserRow(label: String, action: () -> Unit) {
    ListItem(
        content = { Text(label) },
        trailingContent = {
            Icon(painterResource(R.drawable.ic_open), stringResource(R.string.opens_browser))
        },
        modifier = Modifier.clickable(onClick = action),
    )
}
