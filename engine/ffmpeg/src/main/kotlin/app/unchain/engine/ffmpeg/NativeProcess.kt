package app.unchain.engine.ffmpeg

import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UnchainException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Where the executables are. Android only lets an app run binaries from its native library folder. */
data class NativeTools(val ffmpeg: File, val ffprobe: File, val libraryDir: File) {
    companion object {
        fun from(nativeLibraryDir: String): NativeTools {
            val dir = File(nativeLibraryDir)
            return NativeTools(File(dir, "libffmpeg.so"), File(dir, "libffprobe.so"), dir)
        }
    }
}

class ProcessOutput(val exitCode: Int, val stdout: String, val stderr: String)

/** Runs one executable with an argument vector, and kills it if the coroutine is cancelled. */
suspend fun runNative(
    executable: File,
    arguments: List<String>,
    libraryDir: File,
    onLine: ((String) -> Unit)? = null,
): ProcessOutput = withContext(Dispatchers.IO) {
    val process = try {
        ProcessBuilder(listOf(executable.absolutePath) + arguments)
            .apply { environment()["LD_LIBRARY_PATH"] = libraryDir.absolutePath }
            .start()
    } catch (error: IOException) {
        throw UnchainException(ErrorCode.PROCESSING_FAILED, "cannot start ${executable.name}: ${error.message}", error)
    }
    coroutineScope {
        val watcher = launch(Dispatchers.Unconfined) {
            try {
                awaitCancellation()
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
        }
        // Both pipes must be drained or the process blocks on a full one.
        val errors = async(Dispatchers.IO) {
            val tail = ArrayDeque<String>()
            runCatching {
                process.errorStream.bufferedReader().forEachLine {
                    tail.addLast(it.take(300))
                    if (tail.size > 20) tail.removeFirst()
                }
            }
            tail.joinToString("\n")
        }
        val output = StringBuilder()
        try {
            process.inputStream.bufferedReader().forEachLine { line ->
                if (onLine != null) onLine(line) else if (output.length < MAX_OUTPUT) output.appendLine(line)
            }
        } catch (error: IOException) {
            currentCoroutineContext().ensureActive()
            throw UnchainException(ErrorCode.PROCESSING_FAILED, error.message, error)
        }
        val code = process.waitFor()
        val stderr = errors.await()
        watcher.cancel()
        currentCoroutineContext().ensureActive()
        ProcessOutput(code, output.toString(), stderr)
    }
}

private const val MAX_OUTPUT = 2_000_000
