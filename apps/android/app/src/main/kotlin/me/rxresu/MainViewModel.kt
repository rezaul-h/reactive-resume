package me.rxresu

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import me.rxresu.core.*

data class AuthUi(
    val busy: Boolean = false,
    val restoring: Boolean = true,
    val origin: String = DEFAULT_SERVER,
    val server: Server? = null,
    val waiting: Boolean = false,
    val error: String? = null,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    val documentCache = DocumentCache(application)
    val auth = AuthRepository(SecureStorage(application), onForget = documentCache::delete)
    private val mutableUi = MutableStateFlow(AuthUi())
    val ui = mutableUi.asStateFlow()
    val browser = MutableStateFlow<String?>(null)
    val publicLink = MutableStateFlow<PublicResume?>(null)
    val previewAccount = MutableStateFlow<Account?>(null)

    private val shortcutEvents = Channel<Int>(Channel.BUFFERED)
    val shortcuts = shortcutEvents.receiveAsFlow()

    fun shortcut(action: Int): Boolean {
        if (auth.session.value == null && previewAccount.value == null) return false
        return shortcutEvents.trySend(action).isSuccess
    }

    init {
        run {
            auth.restore()
            mutableUi.value = ui.value.copy(restoring = false, origin = auth.lastServer())
        }
    }

    private fun run(block: suspend () -> Unit) = viewModelScope.launch {
        mutableUi.value = ui.value.copy(busy = true, error = null)
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Never display a raw response, authorization code or token.
            mutableUi.value =
                ui.value.copy(
                    error =
                        if (e is OAuthFailure) {
                            val known =
                                setOf(
                                    "access_denied",
                                    "invalid_client",
                                    "invalid_grant",
                                    "interaction_required",
                                    "temporarily_unavailable",
                                    "server_error",
                                )
                            getApplication<Application>()
                                .getString(
                                    R.string.oauth_error,
                                    e.error.takeIf { it in known } ?: "server_error",
                                )
                        } else getApplication<Application>().getString(R.string.network_error),
                    waiting = false,
                    restoring = false,
                )
        } finally {
            mutableUi.value = ui.value.copy(busy = false)
        }
    }

    fun choose(input: String) = run {
        val server = auth.server(input)
        mutableUi.value = ui.value.copy(server = server, origin = server.discovery.origin)
    }

    fun changeServer() = run {
        auth.cancel()
        mutableUi.value = ui.value.copy(server = null, waiting = false)
    }

    fun signIn() = run {
        val server = ui.value.server ?: return@run
        browser.value = auth.begin(server)
        mutableUi.value = ui.value.copy(waiting = true)
    }

    fun cancel() = run {
        auth.cancel()
        mutableUi.value = ui.value.copy(waiting = false)
    }

    fun signOut() = run {
        previewAccount.value = null
        auth.signOut()
        mutableUi.value = ui.value.copy(waiting = false)
    }

    fun openLink(url: String) {
        if (runCatching { java.net.URI(url).path == "/auth/native-callback" }.getOrDefault(false))
            run {
                auth.complete(url)
                mutableUi.value = ui.value.copy(waiting = false)
            }
        else publicResume(url)?.let { publicLink.value = it }
    }

    fun preview(account: Account) {
        previewAccount.value = account
    }
}
