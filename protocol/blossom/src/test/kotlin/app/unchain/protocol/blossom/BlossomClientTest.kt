package app.unchain.protocol.blossom

import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UnchainException
import app.unchain.core.common.sha256
import app.unchain.core.common.toHex
import app.unchain.protocol.nostr.NostrEvent
import app.unchain.protocol.nostr.UnsignedEvent
import app.unchain.protocol.nostr.crypto.KeyPair
import app.unchain.protocol.nostr.nowSeconds
import java.io.File
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BlossomClientTest {

    private val keys = KeyPair.generate()
    private val client = HttpBlossomClient { OkHttpClient() }
    private val content = ByteArray(300_000) { (it % 251).toByte() }
    private val hash = sha256(content).toHex()
    private val file = File.createTempFile("blob", ".mp4").apply {
        writeBytes(content)
        deleteOnExit()
    }
    private val source = FileBlobSource(file)

    private fun token(verb: BlossomAuth.Verb, server: String, blob: String? = hash, lifetime: Long = 600, now: Long = nowSeconds()): NostrEvent =
        keys.sign(BlossomAuth.token(verb, server, blob, "test", lifetime, now))

    private fun failsWith(code: ErrorCode, block: suspend () -> Unit) {
        val error = assertThrows(UnchainException::class.java) { runBlocking { block() } }
        assertEquals(error.message, code, error.code)
    }

    @Test
    fun readsAnswersAwayFromTheCallersThread() {
        // Screens call this client from the main thread, where Android forbids reading a body.
        val readers = ConcurrentHashMap.newKeySet<Thread>()
        val recording = Interceptor { chain ->
            val response = chain.proceed(chain.request())
            val body = response.body
            val source = object : ForwardingSource(body.source()) {
                override fun read(sink: Buffer, byteCount: Long): Long {
                    readers.add(Thread.currentThread())
                    return super.read(sink, byteCount)
                }
            }.buffer()
            response.newBuilder().body(source.asResponseBody(body.contentType(), body.contentLength())).build()
        }
        val watched = HttpBlossomClient { OkHttpClient.Builder().addInterceptor(recording).build() }
        FakeBlossomServer().use { server ->
            // runBlocking runs the caller on this very thread, standing in for the main one.
            runBlocking {
                watched.upload(server.url, source, hash, "video/mp4", token(BlossomAuth.Verb.UPLOAD, server.url))
            }
        }
        assertTrue(readers.isNotEmpty())
        assertTrue(readers.toString(), Thread.currentThread() !in readers)
    }

    @Test
    fun uploadsWithThePathEndpointWhenAdvertised() = runBlocking {
        FakeBlossomServer().use { server ->
            var sent = 0L
            client.preflight(server.url, hash, source.length, "video/mp4", token(BlossomAuth.Verb.UPLOAD, server.url))
            val blob = client.upload(server.url, source, hash, "video/mp4", token(BlossomAuth.Verb.UPLOAD, server.url)) { sent = it }
            assertEquals(hash, blob.sha256)
            assertEquals(content.size.toLong(), blob.size)
            assertEquals(content.size.toLong(), sent)
            assertTrue("PUT /$hash" in server.requests)
            assertEquals(content.size.toLong(), client.head(server.url, hash)!!.size)
        }
    }

    @Test
    fun fallsBackToTheLegacyEndpointOnOlderServers() = runBlocking {
        FakeBlossomServer(pathEndpoints = false).use { server ->
            val blob = client.upload(server.url, source, hash, "video/mp4", token(BlossomAuth.Verb.UPLOAD, server.url))
            assertEquals(hash, blob.sha256)
            assertTrue("PUT /upload" in server.requests)
        }
    }

    @Test
    fun fallsBackToStandardBase64WhenServerRejectsBase64UrlWith400() = runBlocking {
        FakeBlossomServer(pathEndpoints = false, requireLegacyBase64With400 = true).use { server ->
            val auth = token(BlossomAuth.Verb.UPLOAD, server.url)
            client.preflight(server.url, hash, source.length, "video/mp4", auth)
            val blob = client.upload(server.url, source, hash, "video/mp4", auth)
            assertEquals(hash, blob.sha256)
            assertEquals(content.size.toLong(), blob.size)
            // Preflight cached the legacy preference so PUT /upload was only sent once.
            assertEquals(1, server.requests.count { it == "PUT /upload" })
        }
    }

    @Test
    fun aMissingBlobIsNotAnError() = runBlocking {
        FakeBlossomServer().use { server -> assertNull(client.head(server.url, hash)) }
    }

    @Test
    fun refusesAServerThatReportsADifferentHash() {
        FakeBlossomServer().use { server ->
            server.lieAboutHash = true
            failsWith(ErrorCode.HASH_MISMATCH) {
                client.upload(server.url, source, hash, "video/mp4", token(BlossomAuth.Verb.UPLOAD, server.url))
            }
        }
    }

    @Test
    fun mapsServerRefusals() {
        val expected = mapOf(
            402 to ErrorCode.PAYMENT_REQUIRED,
            403 to ErrorCode.FORBIDDEN,
            413 to ErrorCode.TOO_LARGE,
            415 to ErrorCode.MIME_UNSUPPORTED,
            429 to ErrorCode.RATE_LIMITED,
            507 to ErrorCode.QUOTA_EXCEEDED,
            503 to ErrorCode.SERVER_UNAVAILABLE,
        )
        for ((status, code) in expected) {
            FakeBlossomServer().use { server ->
                server.rejectUploadWith = status
                failsWith(code) {
                    client.preflight(server.url, hash, source.length, "video/mp4", token(BlossomAuth.Verb.UPLOAD, server.url))
                }
                failsWith(code) {
                    client.upload(server.url, source, hash, "video/mp4", token(BlossomAuth.Verb.UPLOAD, server.url))
                }
            }
        }
    }

    @Test
    fun expiredOrMisScopedTokensAreRejected() {
        FakeBlossomServer().use { server ->
            failsWith(ErrorCode.UNAUTHORIZED) {
                client.upload(server.url, source, hash, "video/mp4", token(BlossomAuth.Verb.UPLOAD, server.url, lifetime = 10, now = nowSeconds() - 3_600))
            }
            failsWith(ErrorCode.UNAUTHORIZED) {
                client.upload(server.url, source, hash, "video/mp4", token(BlossomAuth.Verb.UPLOAD, "https://other.example"))
            }
            failsWith(ErrorCode.UNAUTHORIZED) {
                client.delete(server.url, hash, token(BlossomAuth.Verb.UPLOAD, server.url))
            }
            assertTrue(server.blobs.isEmpty())
        }
    }

    @Test
    fun offlineServer() {
        failsWith(ErrorCode.SERVER_UNAVAILABLE) { client.head("http://127.0.0.1:1", hash) }
    }

    @Test
    fun mirrorsServerToServer() = runBlocking {
        FakeBlossomServer().use { origin ->
            for (pathEndpoints in listOf(true, false)) {
                FakeBlossomServer(pathEndpoints).use { target ->
                    val first = client.upload(origin.url, source, hash, "video/mp4", token(BlossomAuth.Verb.UPLOAD, origin.url))
                    val copy = client.mirror(target.url, hash, listOf(first.url), token(BlossomAuth.Verb.UPLOAD, target.url))
                    assertNotNull(copy)
                    assertEquals(hash, copy!!.sha256)
                    assertTrue(content.contentEquals(target.blobs[hash]))
                }
            }
        }
    }

    @Test
    fun listsAndDeletes() = runBlocking {
        FakeBlossomServer().use { server ->
            client.upload(server.url, source, hash, "video/mp4", token(BlossomAuth.Verb.UPLOAD, server.url))
            val blobs = client.list(server.url, keys.publicKeyHex, token(BlossomAuth.Verb.LIST, server.url, null))
            assertEquals(listOf(hash), blobs.map { it.sha256 })
            client.delete(server.url, hash, token(BlossomAuth.Verb.DELETE, server.url))
            assertTrue(server.blobs.isEmpty())
        }
    }

    @Test
    fun tokensCarryTheScopeTheSpecAsksFor() {
        val token = BlossomAuth.token(BlossomAuth.Verb.DELETE, "https://CDN.Example.com:8443", hash, "Delete blob", 600, now = 1_000_000)
        assertEquals(24242, token.kind)
        assertTrue(token.createdAt < 1_000_000)
        assertEquals(
            listOf(listOf("t", "delete"), listOf("expiration", "1000600"), listOf("x", hash), listOf("server", "cdn.example.com")),
            token.tags,
        )
        val header = BlossomAuth.header(keys.sign(token))
        assertTrue(header.startsWith("Nostr "))
        val encoded = header.removePrefix("Nostr ")
        assertTrue(encoded.none { it == '=' || it == '+' || it == '/' })
        assertTrue(NostrEvent.fromJson(Base64.getUrlDecoder().decode(encoded).decodeToString())!!.verify())
        assertEquals(7_200, BlossomAuth.lifetimeFor(50L shl 30))
    }

    @Test
    fun blossomUrisAndHashes() {
        val uri = BlossomUri.parse("blossom:$hash.mp4?xs=cdn.example.com&xs=http%3A%2F%2F10.0.0.2%3A3000&as=${keys.publicKeyHex}&sz=10")!!
        assertEquals(listOf("https://cdn.example.com", "http://10.0.0.2:3000"), uri.servers)
        assertEquals(10L, uri.size)
        assertEquals(uri, BlossomUri.parse(uri.toString()))
        assertNull(BlossomUri.parse("blossom:zz.mp4"))
        val other = "a".repeat(64)
        assertEquals(other, BlossomUri.hashInUrl("https://x.example/$hash/files/$other.mp4?x=${"b".repeat(64)}"))
        assertNull(BlossomUri.hashInUrl("https://x.example/${"a".repeat(65)}"))
    }

    @Test
    fun serverListKeepsForeignTags() {
        val existing = keys.sign(
            UnsignedEvent(10063, "", listOf(listOf("server", "https://a.example"), listOf("alt", "kept"), listOf("server", "file:///x"))),
        )
        assertEquals(listOf("https://a.example"), UserServerList.parse(existing))
        val updated = UserServerList.build(listOf("https://b.example", "https://a.example"), existing)
        assertEquals(
            listOf(listOf("server", "https://b.example"), listOf("server", "https://a.example"), listOf("alt", "kept")),
            updated.tags,
        )
    }
}
