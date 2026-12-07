package app.unchain.engine.downloader

import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UnchainException
import app.unchain.core.common.await
import app.unchain.core.model.EnginePhase
import app.unchain.core.model.EngineProgress
import app.unchain.core.network.SpeedMeter
import app.unchain.core.network.Throttle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/** Streams one HTTP resource to disk, resuming a partial file when the server allows it. */
internal class HttpFileDownloader(private val throttle: Throttle) {

    suspend fun download(client: OkHttpClient, url: String, part: File, onProgress: (EngineProgress) -> Unit) {
        val validator = File(part.path + ".validator")
        val existing = part.length()
        val request = Request.Builder().url(url).apply {
            // Compressed transfer would make byte ranges meaningless.
            header("Accept-Encoding", "identity")
            if (existing > 0) {
                header("Range", "bytes=$existing-")
                // Resume only if the resource is still the same one.
                validator.takeIf { it.exists() }?.let { header("If-Range", it.readText()) }
            }
        }.build()
        val call = client.newBuilder().callTimeout(0, TimeUnit.SECONDS).build().newCall(request)
        val response = call.await()
        response.use {
            if (response.code == 416 && existing > 0) {
                if (totalFromContentRange(response) == existing) return
                part.delete()
                validator.delete()
                return download(client, url, part, onProgress)
            }
            if (!response.isSuccessful) throw httpError(response)
            val contentType = response.header("Content-Type").orEmpty().lowercase()
            if (contentType.startsWith("text/html")) {
                throw UnchainException(ErrorCode.UNSUPPORTED_URL, "the server returned a web page instead of a file")
            }
            val resumed = response.code == 206 && existing > 0 &&
                response.header("Content-Range")?.startsWith("bytes $existing-") == true
            val start = if (resumed) existing else 0
            val total = if (resumed) {
                totalFromContentRange(response)
            } else {
                response.body.contentLength().takeIf { it >= 0 }
            }
            (response.header("ETag")?.takeUnless { it.startsWith("W/") } ?: response.header("Last-Modified"))
                ?.let(validator::writeText) ?: validator.delete()

            if (total != null && total - start > part.parentFile!!.usableSpace - SPACE_MARGIN) {
                throw UnchainException(ErrorCode.STORAGE_FULL, "not enough free space for this file")
            }
            // Blocking reads do not notice coroutine cancellation by themselves: a watcher closes
            // the socket as soon as this coroutine is cancelled.
            coroutineScope {
                var finished = false
                val watcher = launch(Dispatchers.Unconfined) {
                    try {
                        awaitCancellation()
                    } finally {
                        if (!finished) call.cancel()
                    }
                }
                copy(response, part, resumed, start, total, onProgress)
                finished = true
                watcher.cancel()
            }
            if (total != null && part.length() != total) {
                throw UnchainException(ErrorCode.NETWORK, "the transfer ended early (${part.length()} of $total bytes)")
            }
        }
    }

    private suspend fun copy(
        response: Response,
        part: File,
        append: Boolean,
        start: Long,
        total: Long?,
        onProgress: (EngineProgress) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val meter = SpeedMeter()
        var done = start
        var lastReport = 0L
        val buffer = ByteArray(64 * 1024)
        FileOutputStream(part, append).use { output ->
            val input = response.body.byteStream()
            while (true) {
                ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                output.write(buffer, 0, read)
                done += read
                throttle.consume(read)
                val now = System.currentTimeMillis()
                if (now - lastReport >= 300) {
                    lastReport = now
                    onProgress(progress(done, total, meter.update(done)))
                }
            }
        }
        onProgress(progress(done, total, null))
    }

    private fun progress(done: Long, total: Long?, speed: Long?) = EngineProgress(
        phase = EnginePhase.DOWNLOADING,
        bytesDone = done,
        bytesTotal = total,
        bytesPerSecond = speed,
        etaSeconds = if (speed != null && speed > 0 && total != null) (total - done) / speed else null,
        fraction = if (total != null && total > 0) (done.toDouble() / total).toFloat() else null,
    )

    private fun totalFromContentRange(response: Response): Long? =
        response.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()

    companion object {
        private const val SPACE_MARGIN = 50L * 1024 * 1024

        fun httpError(response: Response): UnchainException {
            val code = when (response.code) {
                401, 403, 451 -> ErrorCode.ACCESS_RESTRICTED
                404, 410 -> ErrorCode.NOT_FOUND
                429 -> ErrorCode.RATE_LIMITED
                in 500..599 -> ErrorCode.SERVER_UNAVAILABLE
                else -> ErrorCode.NETWORK
            }
            return UnchainException(code, "HTTP ${response.code}", retryAfterSeconds = response.header("Retry-After")?.toLongOrNull())
        }
    }
}
