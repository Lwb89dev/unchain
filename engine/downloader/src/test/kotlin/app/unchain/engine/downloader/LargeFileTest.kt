package app.unchain.engine.downloader

import app.unchain.core.common.Sha256
import app.unchain.core.common.toHex
import app.unchain.core.model.AppSettings
import app.unchain.core.model.DownloadOptions
import app.unchain.core.model.EngineKind
import app.unchain.core.model.EngineProgress
import app.unchain.core.model.EngineRequest
import app.unchain.core.model.MediaInfo
import app.unchain.core.network.HttpClients
import app.unchain.core.network.Throttle
import app.unchain.protocol.blossom.FileBlobSource
import app.unchain.protocol.blossom.HttpBlossomClient
import app.unchain.protocol.nostr.crypto.KeyPair
import app.unchain.protocol.nostr.signer.LocalKeySigner
import app.unchain.protocol.blossom.BlossomAuth
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.MessageDigest

/**
 * More than 2 GiB through download, hashing and upload, to catch 32-bit counters and anything
 * that buffers a whole file. Writes several gigabytes: run with UNCHAIN_LARGE_TESTS=1.
 */
class LargeFileTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val size = (1L shl 31) + 100_000_000L
    private val chunk = ByteArray(1 shl 20) { (it * 31 % 251).toByte() }

    private fun expectedHash(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        var left = size
        while (left > 0) {
            val n = minOf(left, chunk.size.toLong()).toInt()
            digest.update(chunk, 0, n)
            left -= n
        }
        return digest.digest().toHex()
    }

    @Test
    fun filesLargerThanTwoGigabytes() {
        assumeTrue(System.getenv("UNCHAIN_LARGE_TESTS") == "1")
        val hash = expectedHash()
        var uploadedHash = ""
        val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        server.createContext("/video.mp4") { exchange ->
            exchange.responseHeaders.add("Content-Type", "video/mp4")
            exchange.sendResponseHeaders(200, size)
            exchange.responseBody.use { out ->
                var left = size
                while (left > 0) {
                    val n = minOf(left, chunk.size.toLong()).toInt()
                    out.write(chunk, 0, n)
                    left -= n
                }
            }
        }
        // A server that hashes what it receives without keeping it.
        server.createContext("/") { exchange ->
            val digest = MessageDigest.getInstance("SHA-256")
            var received = 0L
            val buffer = ByteArray(1 shl 18)
            exchange.requestBody.use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                    received += read
                }
            }
            uploadedHash = digest.digest().toHex()
            val body = """{"url":"http://127.0.0.1/$uploadedHash.mp4","sha256":"$uploadedHash","size":$received,"type":"video/mp4","uploaded":1}"""
                .toByteArray()
            exchange.sendResponseHeaders(201, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            runBlocking {
                val base = "http://127.0.0.1:${server.address.port}"
                val clients = HttpClients({ AppSettings() }, "test")
                var last: EngineProgress? = null
                val engine = DirectHttpDownloadEngine(clients, Throttle({ 0 }))
                val result = engine.download(
                    EngineRequest(
                        "$base/video.mp4", DownloadOptions(), folder.newFolder(),
                        MediaInfo("$base/video.mp4", EngineKind.DIRECT_HTTP, "big"),
                    ),
                ) { last = it }
                assertEquals(size, result.file.length())
                assertEquals(size, last!!.bytesDone)
                assertEquals(size, last!!.bytesTotal)
                assertEquals(hash, Sha256.of(result.file).hex)

                val token = LocalKeySigner(KeyPair.generate())
                    .sign(BlossomAuth.token(BlossomAuth.Verb.UPLOAD, base, hash, "large", 600))
                var sent = 0L
                val blob = HttpBlossomClient { clients.trusted() }
                    .upload(base, FileBlobSource(result.file), hash, "video/mp4", token) { sent = it }
                assertEquals(size, blob.size)
                assertEquals(size, sent)
                assertEquals(hash, uploadedHash)
            }
        } finally {
            server.stop(0)
        }
    }
}
