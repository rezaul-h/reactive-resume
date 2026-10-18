package me.rxresu.feature.applications

import android.content.res.Resources
import androidx.annotation.StringRes
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import me.rxresu.R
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
    private val resources: Resources,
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
                    message = string(R.string.app_refresh_failed),
                )
        } finally {
            state.value = state.value.copy(loading = false)
        }
    }

    fun message(value: String?) {
        state.value = state.value.copy(message = value)
    }

    fun message(@StringRes id: Int) = message(string(id))

    fun string(@StringRes id: Int, vararg args: Any): String = resources.getString(id, *args)

    fun run(@StringRes success: Int = R.string.app_saved, done: () -> Unit = {}, action: suspend () -> Unit) {
        if (state.value.busy) return
        scope.launch {
            state.value = state.value.copy(busy = true, message = null)
            try {
                action()
                refreshNow()
                done()
                if (!state.value.offline) message(string(success))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message(
                    when (e) {
                        is IllegalArgumentException -> e.message ?: string(R.string.app_error_check_values)
                        is ApiError.Offline ->
                            string(R.string.app_error_offline)
                        is ApiError -> e.message ?: string(R.string.app_error_save)
                        else -> string(R.string.app_error_generic)
                    }
                )
            } finally {
                state.value = state.value.copy(busy = false)
            }
        }
    }
}
