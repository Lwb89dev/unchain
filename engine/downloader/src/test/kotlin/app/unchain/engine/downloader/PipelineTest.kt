package app.unchain.engine.downloader

import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UnchainException
import app.unchain.core.common.sha256
import app.unchain.core.common.toHex
import app.unchain.core.model.Account
import app.unchain.core.model.AppSettings
import app.unchain.core.model.DownloadOptions
import app.unchain.core.model.EngineKind
import app.unchain.core.model.PipelineMode
import app.unchain.core.model.QualityPreset
import app.unchain.core.model.SignerProvider
import app.unchain.core.model.SignerType
import app.unchain.core.model.TaskState
import app.unchain.core.model.TransferRequest
import app.unchain.core.model.TransferTask
import app.unchain.core.model.UploadPolicy
import app.unchain.core.network.HttpClients
import app.unchain.core.network.Throttle
import app.unchain.protocol.blossom.FakeBlossomServer
import app.unchain.protocol.blossom.HttpBlossomClient
import app.unchain.protocol.nostr.NostrEvent
import app.unchain.protocol.nostr.UnsignedEvent
import app.unchain.protocol.nostr.crypto.KeyPair
import app.unchain.protocol.nostr.relay.OkHttpRelayClient
import app.unchain.protocol.nostr.signer.LocalKeySigner
import app.unchain.protocol.nostr.signer.NostrSigner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** The whole chain: HTTP source → file → hash → library → signature → Blossom → verification. */
class PipelineTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val video = byteArrayOf(0, 0, 0, 32) + "ftypisom".toByteArray() + ByteArray(700_000) { (it % 97).toByte() }
    private val hash = sha256(video).toHex()
    private val origin = MockWebServer()
    private val gets = AtomicInteger()
    private var slow = false

    private val keys = KeyPair.generate()
    private var signer: NostrSigner = LocalKeySigner(keys)
    private val store = MemoryTaskStore()
    private val library = MemoryLibrary()
    private val blobs = MemoryBlobs()
    private val accounts = MemoryAccounts()
    private val settings = MemorySettings(AppSettings(autoRetry = false))
    private val transcoder = PassThroughTranscoder()
    private val allowed = MutableStateFlow(true)
    private val scope = CoroutineScope(SupervisorJob())
    private lateinit var storage: TempStorage
    private lateinit var manager: PipelineTransferManager

    @Before
    fun setUp() {
        origin.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val from = request.headers["Range"]?.removePrefix("bytes=")?.substringBefore('-')?.toInt() ?: 0
                val builder = MockResponse.Builder()
                    .code(if (from > 0) 206 else 200)
                    .addHeader("Content-Type", "video/mp4")
                    .addHeader("ETag", "\"v1\"")
                if (from > 0) builder.addHeader("Content-Range", "bytes $from-${video.size - 1}/${video.size}")
                if (request.method == "HEAD") return builder.addHeader("Content-Length", video.size.toString()).build()
                gets.incrementAndGet()
                builder.body(Buffer().write(video, from, video.size - from))
                if (slow) builder.throttleBody(40_000, 100, TimeUnit.MILLISECONDS)
                return builder.build()
            }
        }
        origin.start()
        storage = TempStorage(folder.root)
        manager = newManager()
    }

    @After
    fun tearDown() {
        scope.cancel()
        origin.close()
    }

    private fun newManager(): PipelineTransferManager {
        val clients = HttpClients(settings.settings::value, "test")
        val throttle = Throttle({ 0 })
        val engines = mapOf(EngineKind.DIRECT_HTTP to DirectHttpDownloadEngine(clients, throttle))
        val relayClient = OkHttpRelayClient { clients.trusted() }
        val router = ExtractorRouter(engines, NostrSourceResolver(relayClient) { emptyList() })
        val provider = object : SignerProvider {
            override suspend fun signer(pubkey: String): NostrSigner = signer
        }
        val uploader = UploadCoordinator(HttpBlossomClient { clients.trusted() }, provider)
        return PipelineTransferManager(
            store, router, transcoder, uploader, storage, library, blobs, accounts, settings,
            object : TransferConditions {
                override val allowed = this@PipelineTest.allowed
            },
            scope,
        )
    }

    private val url get() = origin.url("/media/clip.mp4").toString()

    private suspend fun login(vararg servers: FakeBlossomServer) {
        val account = Account(keys.publicKeyHex, SignerType.NSEC)
        accounts.save(account)
        accounts.setActive(account.pubkey)
        accounts.serverList = servers.map { it.url }
    }

    private fun request(mode: PipelineMode, policy: UploadPolicy? = null) =
        TransferRequest(url, mode, DownloadOptions(preset = QualityPreset.ORIGINAL, embedMetadata = false), uploadPolicy = policy)

    private suspend fun await(id: Long, vararg states: TaskState = arrayOf(TaskState.COMPLETED, TaskState.FAILED)): TransferTask =
        withTimeout(30_000) {
            while (true) {
                val task = store.get(id)!!
                if (task.state in states) return@withTimeout task
                delay(20)
            }
            error("unreachable")
        }

    @Test
    fun downloadOnlyStoresTheFileWithItsHash() = runBlocking {
        val task = await(manager.enqueue(listOf(request(PipelineMode.DOWNLOAD_ONLY))).single())
        assertEquals(task.errorDetail, TaskState.COMPLETED, task.state)
        val item = library.items.single()
        assertEquals(hash, item.sha256)
        assertEquals("video/mp4", item.mime)
        assertEquals("clip", item.title)
        assertEquals("clip.mp4", item.fileName)
        assertFalse(storage.workDir(task.id).list()!!.isNotEmpty())
        assertNull(task.ownerPubkey)
    }

    @Test
    fun downloadAndBlossomUploadsWithAScopedSignature() = runBlocking {
        FakeBlossomServer().use { server ->
            login(server)
            val task = await(manager.enqueue(listOf(request(PipelineMode.DOWNLOAD_AND_BLOSSOM))).single())
            assertEquals(task.errorDetail, TaskState.COMPLETED, task.state)
            assertTrue(video.contentEquals(server.blobs[hash]))
            assertTrue(task.resultUrl!!.contains(hash))
            assertEquals(listOf(server.url), task.uploadedServers)
            assertEquals(hash, blobs.copies.single().sha256)
            assertEquals(keys.publicKeyHex, server.lastToken!!.pubkey)
            assertEquals(listOf(hash), server.lastToken!!.tagValues("x"))
            assertEquals(1, library.items.size)
        }
    }

    @Test
    fun aFailedUploadIsRetriedWithoutDownloadingAgain() = runBlocking {
        FakeBlossomServer().use { server ->
            login(server)
            server.rejectUploadWith = 413
            val id = manager.enqueue(listOf(request(PipelineMode.DOWNLOAD_AND_BLOSSOM))).single()
            var task = await(id)
            assertEquals(TaskState.FAILED, task.state)
            assertEquals(ErrorCode.TOO_LARGE, task.errorCode)
            assertEquals(1, library.items.size)

            server.rejectUploadWith = null
            manager.retry(id)
            task = await(id)
            assertEquals(task.errorDetail, TaskState.COMPLETED, task.state)
            assertEquals(1, gets.get())
        }
    }

    @Test
    fun blossomOnlyKeepsTheTemporaryCopyUntilTheServerIsVerified() = runBlocking {
        FakeBlossomServer().use { server ->
            login(server)
            server.lieAboutHash = true
            val id = manager.enqueue(listOf(request(PipelineMode.BLOSSOM_ONLY))).single()
            var task = await(id)
            assertEquals(ErrorCode.HASH_MISMATCH, task.errorCode)
            assertTrue(java.io.File(task.outputPath!!).isFile)

            server.lieAboutHash = false
            server.blobs.clear()
            manager.retry(id)
            task = await(id)
            assertEquals(task.errorDetail, TaskState.COMPLETED, task.state)
            assertFalse(java.io.File(task.outputPath!!).exists())
            assertTrue(library.items.isEmpty())
        }
    }

    @Test
    fun aRejectedSignatureFailsWithoutRetrying() = runBlocking {
        FakeBlossomServer().use { server ->
            login(server)
            settings.update { it.copy(autoRetry = true) }
            signer = object : NostrSigner by LocalKeySigner(keys) {
                override suspend fun sign(event: UnsignedEvent): NostrEvent =
                    throw UnchainException(ErrorCode.SIGNATURE_REJECTED)
            }
            val task = await(manager.enqueue(listOf(request(PipelineMode.DOWNLOAD_AND_BLOSSOM))).single())
            assertEquals(ErrorCode.SIGNATURE_REJECTED, task.errorCode)
            assertEquals(1, task.attempts)
            assertTrue(server.blobs.isEmpty())
        }
    }

    @Test
    fun aSignerForAnotherIdentityIsNotAccepted() = runBlocking {
        FakeBlossomServer().use { server ->
            login(server)
            signer = LocalKeySigner(KeyPair.generate())
            val task = await(manager.enqueue(listOf(request(PipelineMode.DOWNLOAD_AND_BLOSSOM))).single())
            assertEquals(ErrorCode.SIGNER_UNAVAILABLE, task.errorCode)
            assertTrue(server.blobs.isEmpty())
        }
    }

    @Test
    fun uploadsNeedAnAccountAndAServer() = runBlocking {
        val guest = assertThrows(UnchainException::class.java) {
            runBlocking { manager.enqueue(listOf(request(PipelineMode.DOWNLOAD_AND_BLOSSOM))) }
        }
        assertEquals(ErrorCode.NOT_LOGGED_IN, guest.code)
        login()
        val noServer = assertThrows(UnchainException::class.java) {
            runBlocking { manager.enqueue(listOf(request(PipelineMode.BLOSSOM_ONLY))) }
        }
        assertEquals(ErrorCode.NO_SERVER, noServer.code)
        assertTrue(store.all().isEmpty())
    }

    @Test
    fun maliciousUrlsNeverBecomeTasks() {
        for (bad in listOf("file:///data/data/app/databases/x", "--exec=id", "javascript:alert(1)", "content://app/secret")) {
            val error = assertThrows(UnchainException::class.java) {
                runBlocking { manager.enqueue(listOf(TransferRequest(bad, PipelineMode.DOWNLOAD_ONLY, DownloadOptions()))) }
            }
            assertEquals(bad, ErrorCode.INVALID_URL, error.code)
        }
    }

    @Test
    fun allServersMirrorAndSurviveABrokenBackup() = runBlocking {
        FakeBlossomServer().use { primary ->
            FakeBlossomServer().use { mirror ->
                FakeBlossomServer().use { broken ->
                    broken.rejectUploadWith = 402
                    login(primary, mirror, broken)
                    val task = await(
                        manager.enqueue(listOf(request(PipelineMode.DOWNLOAD_AND_BLOSSOM, UploadPolicy.ALL_SERVERS))).single(),
                    )
                    assertEquals(task.errorDetail, TaskState.COMPLETED, task.state)
                    assertEquals(listOf(primary.url, mirror.url), task.uploadedServers)
                    assertTrue(video.contentEquals(mirror.blobs[hash]))
                    assertTrue("POST /$hash" in mirror.requests)
                    assertTrue(task.errorDetail!!.contains("PAYMENT_REQUIRED"))
                    assertTrue(task.resultUrl!!.startsWith(primary.url))
                }
            }
        }
    }

    @Test
    fun failoverUsesTheNextServerWhenThePrimaryIsDown() = runBlocking {
        FakeBlossomServer().use { backup ->
            login(backup)
            accounts.serverList = listOf("http://127.0.0.1:1", backup.url)
            val task = await(manager.enqueue(listOf(request(PipelineMode.DOWNLOAD_AND_BLOSSOM, UploadPolicy.FAILOVER))).single())
            assertEquals(task.errorDetail, TaskState.COMPLETED, task.state)
            assertEquals(listOf(backup.url), task.uploadedServers)
        }
    }

    @Test
    fun unreachableServerIsRetriedLater() = runBlocking {
        login()
        accounts.serverList = listOf("http://127.0.0.1:1")
        settings.update { it.copy(autoRetry = true) }
        val id = manager.enqueue(listOf(request(PipelineMode.DOWNLOAD_AND_BLOSSOM))).single()
        withTimeout(20_000) { while (store.get(id)!!.attempts == 0) delay(20) }
        val task = store.get(id)!!
        assertEquals(TaskState.PENDING, task.state)
        assertEquals(ErrorCode.SERVER_UNAVAILABLE, task.errorCode)
        assertNotNull(task.nextAttemptAt)
    }

    @Test
    fun pauseResumesFromThePartialFileAndCancelCleansUp() = runBlocking {
        slow = true
        val id = manager.enqueue(listOf(request(PipelineMode.DOWNLOAD_ONLY))).single()
        withTimeout(10_000) { while ((manager.progress.value[id]?.bytesDone ?: 0) < 50_000) delay(20) }
        manager.pause(id)
        assertEquals(TaskState.PAUSED, store.get(id)!!.state)
        val partial = java.io.File(storage.workDir(id), "direct.part").length()
        assertTrue(partial in 1 until video.size)

        slow = false
        manager.resume(id)
        assertEquals(TaskState.COMPLETED, await(id).state)
        assertEquals(hash, library.items.single().sha256)

        slow = true
        library.items.clear()
        val second = manager.enqueue(listOf(request(PipelineMode.DOWNLOAD_ONLY))).single()
        withTimeout(10_000) { while (manager.progress.value[second] == null) delay(20) }
        manager.cancel(second)
        assertEquals(TaskState.CANCELLED, store.get(second)!!.state)
        assertFalse(java.io.File(folder.root, "work/$second").exists())
    }

    @Test
    fun anInterruptedTaskResumesAfterProcessDeath() = runBlocking {
        FakeBlossomServer().use { server ->
            login(server)
            server.rejectUploadWith = 503
            val id = manager.enqueue(listOf(request(PipelineMode.DOWNLOAD_AND_BLOSSOM))).single()
            await(id)
            // As the database would look if the process had been killed mid-upload.
            store.update(id) { it.copy(state = TaskState.UPLOADING) }
            server.rejectUploadWith = null
            val revived = newManager()
            revived.recover()
            assertEquals(TaskState.COMPLETED, await(id, TaskState.COMPLETED).state)
            assertEquals(1, gets.get())
        }
    }

    @Test
    fun theSameBytesAreNotStoredTwice() = runBlocking {
        await(manager.enqueue(listOf(request(PipelineMode.DOWNLOAD_ONLY))).single())
        val second = await(manager.enqueue(listOf(request(PipelineMode.DOWNLOAD_ONLY))).single())
        assertEquals(1, library.items.size)
        assertEquals(library.items.single().id, second.mediaId)
    }

    @Test
    fun subtitlesThatAreNotEmbeddedAreKept() = runBlocking {
        allowed.value = false
        val id = manager.enqueue(listOf(request(PipelineMode.DOWNLOAD_ONLY))).single()
        // An engine would write this next to the media file.
        java.io.File(storage.workDir(id), "media.en.vtt").writeText("WEBVTT")
        allowed.value = true
        manager.pump()
        assertEquals(TaskState.COMPLETED, await(id).state)
        assertTrue(java.io.File(storage.subtitleDir(hash), "media.en.vtt").isFile)
    }

    @Test
    fun noSpaceNoDownload() = runBlocking {
        storage.free = 1_000
        val task = await(manager.enqueue(listOf(request(PipelineMode.DOWNLOAD_ONLY))).single())
        assertEquals(ErrorCode.STORAGE_FULL, task.errorCode)
        assertEquals(0, gets.get())
    }

    @Test
    fun waitsForTheUsersNetworkRules() = runBlocking {
        manager.recover()
        allowed.value = false
        val id = manager.enqueue(listOf(request(PipelineMode.DOWNLOAD_ONLY))).single()
        delay(300)
        assertEquals(TaskState.PENDING, store.get(id)!!.state)
        allowed.value = true
        assertEquals(TaskState.COMPLETED, await(id).state)
    }
}
