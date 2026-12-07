package app.unchain.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UrlPolicy
import app.unchain.core.common.asUnchain
import app.unchain.core.model.Analysis
import app.unchain.core.model.AppServices
import app.unchain.core.model.AppSettings
import app.unchain.core.model.DownloadOptions
import app.unchain.core.model.LibraryQuery
import app.unchain.core.model.MediaInfo
import app.unchain.core.model.PipelineMode
import app.unchain.core.model.QualityPreset
import app.unchain.core.model.TransferRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface HomeStage {
    data object Idle : HomeStage
    data object Analyzing : HomeStage
    data class Ready(val info: MediaInfo) : HomeStage
    data class Playlist(val playlist: Analysis.Playlist, val selected: Set<Int>) : HomeStage

    /** Several links at once: they are analysed one by one when their turn comes. */
    data class Batch(val urls: List<String>) : HomeStage
    data class Failed(val code: ErrorCode, val detail: String?) : HomeStage
}

data class HomeState(
    val input: String = "",
    val stage: HomeStage = HomeStage.Idle,
    val options: DownloadOptions = DownloadOptions(),
)

fun AppSettings.defaultOptions() = DownloadOptions(
    preset = defaultPreset,
    maxHeight = compatibleMaxHeight.takeIf { defaultPreset == QualityPreset.NOSTR_COMPATIBLE },
    maxSizeBytes = compatibleMaxSizeMb.takeIf { it > 0 }?.times(1024L * 1024),
    container = defaultContainer,
    audioFormat = defaultAudioFormat,
    embedMetadata = embedMetadata,
    saveThumbnail = saveThumbnail,
)

class HomeViewModel(private val services: AppServices) : ViewModel() {
    private val mutable = MutableStateFlow(HomeState(options = services.settings.settings.value.defaultOptions()))
    val state = mutable.asStateFlow()

    val recent = services.library.observe(LibraryQuery())
        .map { it.take(8) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private var analysis: Job? = null

    fun setInput(value: String) = mutable.update { it.copy(input = value) }

    fun setOptions(options: DownloadOptions) = mutable.update { it.copy(options = options) }

    fun clear() {
        analysis?.cancel()
        mutable.value = HomeState(options = services.settings.settings.value.defaultOptions())
    }

    /** Text from the clipboard, the share sheet, a link or a list file. */
    fun submit(text: String) {
        val urls = UrlPolicy.extract(text)
        mutable.update { it.copy(input = urls.joinToString("\n").ifEmpty { text.trim().take(2_000) }) }
        analyze()
    }

    fun submitFiles(uris: List<String>) {
        if (uris.size == 1) {
            run(uris.single())
        } else if (uris.isNotEmpty()) {
            mutable.update { it.copy(input = "", stage = HomeStage.Batch(uris)) }
        }
    }

    fun analyze() {
        val input = mutable.value.input
        val urls = UrlPolicy.extract(input)
        when {
            urls.size > 1 -> {
                analysis?.cancel()
                mutable.update { it.copy(stage = HomeStage.Batch(urls)) }
            }
            urls.size == 1 -> run(urls.single())
            input.isNotBlank() -> mutable.update { it.copy(stage = HomeStage.Failed(ErrorCode.INVALID_URL, null)) }
        }
    }

    private fun run(url: String) {
        analysis?.cancel()
        mutable.update {
            it.copy(stage = HomeStage.Analyzing, options = services.settings.settings.value.defaultOptions())
        }
        analysis = viewModelScope.launch {
            val stage = try {
                when (val result = services.extractor.analyze(url)) {
                    is Analysis.Single -> HomeStage.Ready(result.info)
                    is Analysis.Playlist -> HomeStage.Playlist(result, result.entries.indices.toSet())
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val failure = error.asUnchain()
                HomeStage.Failed(failure.code, failure.message)
            }
            mutable.update { it.copy(stage = stage) }
        }
    }

    fun select(indices: Set<Int>) = mutable.update { current ->
        val stage = current.stage as? HomeStage.Playlist ?: return@update current
        current.copy(stage = stage.copy(selected = indices))
    }

    /** Queues what is on screen; returns how many transfers were added. */
    suspend fun enqueue(mode: PipelineMode, servers: List<String> = emptyList()): Int {
        val current = mutable.value
        val options = current.options
        val requests = when (val stage = current.stage) {
            is HomeStage.Ready -> listOf(TransferRequest(stage.info.sourceUrl, mode, options, stage.info))
            is HomeStage.Playlist -> stage.playlist.entries
                .filterIndexed { index, _ -> index in stage.selected }
                // Track ids are specific to one video.
                .map { TransferRequest(it.url, mode, options.copy(videoFormatId = null, audioFormatId = null)) }
            is HomeStage.Batch -> stage.urls.map { url ->
                val info = if (url.startsWith("content:")) (services.extractor.analyze(url) as Analysis.Single).info else null
                TransferRequest(url, mode, options, info)
            }
            else -> emptyList()
        }
        val ids = services.transfers.enqueue(requests.map { it.copy(servers = servers) })
        if (ids.isNotEmpty()) clear()
        return ids.size
    }
}
