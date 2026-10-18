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
    val documentCache = (application as App).documentCache
    val auth = (application as App).auth
    private val mutableUi = MutableStateFlow(AuthUi())
    val ui = mutableUi.asStateFlow()
    val browser = MutableStateFlow<String?>(null)
    val publicLink = MutableStateFlow<PublicResume?>(null)

    /** `/agent/{threadId}` links (web assistant conversations); the shell opens their document. */
    val agentLink = MutableStateFlow<String?>(null)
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

    fun gateChangeServer() = run {
        previewAccount.value = null
        auth.signOut(keepDrafts = true)
        mutableUi.value = ui.value.copy(server = null, waiting = false)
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
        else
            agentThread(url)?.let { agentLink.value = it }
                ?: publicResume(url, listOfNotNull(auth.session.value?.origin, ui.value.origin))?.let {
                    publicLink.value = it
                }
    }

    private val builders = mutableMapOf<String, me.rxresu.feature.builder.BuilderModel>()

    /** Builders survive configuration changes; leaving the back stack closes them. */
    fun builder(
        owner: Session,
        id: String,
        kind: String,
        resources: android.content.res.Resources,
        pageWidthPx: Int,
    ) =
        builders.getOrPut("${owner.sessionId}:$kind:$id") {
            me.rxresu.feature.builder.BuilderModel(
                getApplication(),
                owner,
                id,
                kind,
                resources,
                pageWidthPx,
            )
        }

    fun closeBuilder(builder: me.rxresu.feature.builder.BuilderModel) {
        if (builders.values.remove(builder)) builder.close()
    }

    override fun onCleared() {
        builders.values.forEach { it.close() }
        builders.clear()
    }

    fun preview(account: Account) {
        previewAccount.value = account
    }
}

/** The thread id of an `https://rxresu.me/agent/{id}` link, or null. */
internal fun agentThread(url: String): String? =
    runCatching {
            val uri = java.net.URI(url)
            val segments = uri.path.trim('/').split('/')
            if (uri.scheme == "https" && uri.rawAuthority == "rxresu.me" && segments.size == 2 && segments[0] == "agent")
                segments[1].takeIf { it.isNotBlank() && it != "new" }
            else null
        }
        .getOrNull()
