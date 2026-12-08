package app.unchain.browser

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

private const val HISTORY_LIMIT = 10

internal enum class TorProblem { CONNECTION, UNAVAILABLE }

internal data class BrowserState(
    /** Null while Tor is connecting. */
    val port: Int? = null,
    val percent: Int = 0,
    val problem: TorProblem? = null,
    val address: String = "",
    val invalidAddress: Boolean = false,
    /** The page being loaded, waiting for Tor, or that failed. */
    val target: String? = null,
    val failed: Boolean = false,
    val history: List<ReaderPage> = emptyList(),
) {
    val page: ReaderPage? get() = history.lastOrNull()
    val loading: Boolean get() = target != null && !failed
    val canGoBack: Boolean get() = target != null || history.isNotEmpty()
}

/**
 * One browsing session. It lives in memory only, survives rotation and tab switches, and ends with
 * the Tor client when the screen is closed. Nothing here goes into saved instance state.
 */
internal class BrowserViewModel(
    private val tor: () -> Flow<TorStatus>,
    private val load: suspend OkHttpClient.(String, String?) -> ReaderPage = { url, referer -> readPage(url, referer) },
) : ViewModel() {
    private val mutable = MutableStateFlow(BrowserState())
    val state = mutable.asStateFlow()

    private var connection: Job? = null
    private var loading: Job? = null
    private var client: OkHttpClient? = null

    init {
        connect()
    }

    fun connect() {
        connection?.cancel()
        mutable.update { it.copy(port = null, percent = 0, problem = null) }
        connection = viewModelScope.launch {
            try {
                tor().collect { status ->
                    val port = status.port
                    mutable.update { it.copy(port = port, percent = status.percent) }
                    if (port != null) {
                        client = browserClient(port)
                        fetch()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: LinkageError) {
                fail(TorProblem.UNAVAILABLE)
            } catch (_: Exception) {
                fail(TorProblem.CONNECTION)
            }
        }
    }

    fun setAddress(value: String) = mutable.update { it.copy(address = value, invalidAddress = false) }

    fun submit() {
        val input = state.value.address
        if (input.isBlank()) return
        val url = browserAddress(input)
        if (url == null) mutable.update { it.copy(invalidAddress = true) } else open(url)
    }

    /** Loads [url] now, or as soon as Tor is connected. */
    fun open(url: String) {
        mutable.update { it.copy(address = displayAddress(url), invalidAddress = false, target = url, failed = false) }
        fetch()
    }

    fun reload() {
        val current = state.value
        (current.target ?: current.page?.url)?.let(::open)
    }

    /** Gives up on the page being loaded, or returns to the previous one. */
    fun back() {
        loading?.cancel()
        mutable.update {
            val history = if (it.target != null) it.history else it.history.dropLast(1)
            it.copy(
                history = history,
                target = null,
                failed = false,
                invalidAddress = false,
                address = history.lastOrNull()?.url?.let(::displayAddress).orEmpty(),
            )
        }
    }

    fun newSearch() {
        loading?.cancel()
        mutable.update { it.copy(history = emptyList(), target = null, failed = false, invalidAddress = false, address = "") }
    }

    private fun fetch() {
        loading?.cancel()
        val http = client ?: return
        val url = state.value.target ?: return
        loading = viewModelScope.launch {
            try {
                val loaded = http.load(url, refererFor(url, state.value.page?.url))
                mutable.update {
                    // Reloading a page replaces it instead of adding it to the history again.
                    val older = if (it.page?.url == loaded.url) it.history.dropLast(1) else it.history
                    it.copy(
                        history = (older + loaded).takeLast(HISTORY_LIMIT),
                        target = null,
                        // Leave what the user is typing alone.
                        address = if (it.address == displayAddress(url)) displayAddress(loaded.url) else it.address,
                    )
                }
            } catch (_: IOException) {
                mutable.update { it.copy(failed = true) }
            } catch (_: IllegalArgumentException) {
                mutable.update { it.copy(failed = true) }
            }
        }
    }

    private fun fail(problem: TorProblem) {
        loading?.cancel()
        closeClient()
        mutable.update { it.copy(port = null, problem = problem) }
    }

    private fun closeClient() {
        client?.let {
            it.dispatcher.cancelAll()
            it.connectionPool.evictAll()
        }
        client = null
    }

    override fun onCleared() = closeClient()
}
