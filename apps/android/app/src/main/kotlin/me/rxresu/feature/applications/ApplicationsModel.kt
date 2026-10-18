package me.rxresu.feature.applications

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import me.rxresu.core.ApiError
import me.rxresu.core.applications.*

/**
 * Opens Applications from elsewhere (search, Career): an application on a tab ("practise", …),
 * optionally rehearsing a Knowledge story; or, with no id, the New application form.
 */
data class ApplicationRequest(val id: String?, val tab: String? = null, val story: String? = null)

internal data class ApplicationsState(
    val rows: List<Application> = emptyList(),
    val loading: Boolean = true,
    val busy: Boolean = false,
    val loaded: Boolean = false,
    val offline: Boolean = false,
    val message: String? = null,
)

internal class ApplicationsModel(
    val repository: ApplicationsRepository,
    private val scope: CoroutineScope,
) {
    val state = MutableStateFlow(ApplicationsState())

    init {
        scope.launch {
            try {
                repository.cached()?.let {
                    state.value = state.value.copy(rows = it, loaded = true, loading = false)
                }
            } catch (_: ApiError) {
                /* Network refresh can recover an empty cache. */
            }
            refreshNow()
        }
    }

    fun refresh() {
        if (!state.value.busy) scope.launch { refreshNow() }
    }

    private suspend fun refreshNow() {
        state.value = state.value.copy(loading = true)
        try {
            val rows = repository.refresh()
            state.value =
                state.value.copy(rows = rows, loaded = true, offline = false, message = null)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            state.value =
                state.value.copy(
                    offline = true,
                    message = "Could not refresh. Cached applications remain available.",
                )
        } finally {
            state.value = state.value.copy(loading = false)
        }
    }

    fun message(value: String?) {
        state.value = state.value.copy(message = value)
    }

    fun run(success: String = "Saved", done: () -> Unit = {}, action: suspend () -> Unit) {
        if (state.value.busy) return
        scope.launch {
            state.value = state.value.copy(busy = true, message = null)
            try {
                action()
                refreshNow()
                done()
                if (!state.value.offline) message(success)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message(
                    when (e) {
                        is IllegalArgumentException -> e.message ?: "Check the entered values."
                        is ApiError.Offline ->
                            "Connection lost. Refresh before retrying to check whether the change saved."
                        is ApiError -> e.message ?: "Could not save. Try again."
                        else -> "Could not complete the action. Refresh before retrying."
                    }
                )
            } finally {
                state.value = state.value.copy(busy = false)
            }
        }
    }
}
