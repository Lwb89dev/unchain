package app.unchain.engine

import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UnchainException
import app.unchain.core.model.EngineDiagnostics
import app.unchain.core.model.EngineManager
import app.unchain.core.model.EngineVersion
import app.unchain.core.model.SettingsRepository
import app.unchain.engine.ffmpeg.NativeTools
import app.unchain.engine.ffmpeg.runNative
import app.unchain.engine.ytdlp.update.EngineUpdater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

class AppEngineManager(
    private val updater: EngineUpdater,
    private val bridge: PythonYtDlpBridge,
    private val settings: SettingsRepository,
    private val tools: NativeTools,
    private val jsRuntime: File,
    private val bundled: String,
    private val updatesSupported: Boolean,
    /** Transfers using the engine right now. */
    private val busy: () -> Boolean,
) : EngineManager {

    private val working = MutableStateFlow(false)
    override val updating: StateFlow<Boolean> = working.asStateFlow()
    private val lock = Mutex()

    override suspend fun version(): EngineVersion = withContext(Dispatchers.IO) {
        EngineVersion(bridge.version(), bundled, updatesSupported && updater.canRollback(), updatesSupported)
    }

    override suspend fun diagnostics(): EngineDiagnostics = withContext(Dispatchers.IO) {
        suspend fun firstLine(executable: File, vararg arguments: String): String = runCatching {
            val result = runNative(executable, arguments.toList(), tools.libraryDir)
            result.stdout.ifBlank { result.stderr }.lineSequence().first().trim()
        }.getOrElse { "error: ${it.message}" }

        EngineDiagnostics(
            python = runCatching { bridge.environment() }.getOrElse { "error: ${it.message}" },
            ytDlp = runCatching { bridge.version() }.getOrElse { "error: ${it.message}" },
            javaScript = firstLine(jsRuntime, "--help"),
            ffmpeg = firstLine(tools.ffmpeg, "-version"),
        )
    }

    private suspend fun <T> change(block: suspend () -> T): T {
        if (!updatesSupported) throw UnchainException(ErrorCode.SERVER_INCOMPATIBLE, "updates are disabled in this build")
        // Swapping modules under a running download would mix two versions.
        if (busy()) throw UnchainException(ErrorCode.BUSY)
        return lock.withLock {
            working.value = true
            try {
                withContext(Dispatchers.IO) { block() }
            } finally {
                working.value = false
            }
        }
    }

    override suspend fun checkForUpdate(): String? {
        if (!updatesSupported) return null
        return updater.available(settings.settings.value.engineChannel)?.version
    }

    override suspend fun installUpdate(): String = change {
        val release = updater.available(settings.settings.value.engineChannel)
            ?: return@change bridge.version()
        updater.install(release)
        try {
            bridge.use(updater.activeArchive())
        } catch (error: Exception) {
            updater.rollback()
            bridge.use(updater.activeArchive())
            throw UnchainException(ErrorCode.PROCESSING_FAILED, "the new engine did not start; the previous one is kept", error)
        }
    }

    override suspend fun rollback(): String = change {
        updater.rollback()
        bridge.use(updater.activeArchive())
    }
}
