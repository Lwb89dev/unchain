package app.unchain

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.unchain.core.common.Sha256
import app.unchain.core.model.Analysis
import app.unchain.core.model.AppSettings
import app.unchain.core.model.AudioFormat
import app.unchain.core.model.DownloadOptions
import app.unchain.core.model.EngineKind
import app.unchain.core.model.PipelineMode
import app.unchain.core.model.QualityPreset
import app.unchain.core.model.TaskState
import app.unchain.core.model.TransferRequest
import app.unchain.core.model.TransferTask
import app.unchain.engine.downloader.ProcessingPlanner
import app.unchain.engine.ffmpeg.FfmpegTranscoder
import app.unchain.engine.ffmpeg.NativeTools
import app.unchain.engine.ffmpeg.runNative
import app.unchain.protocol.blossom.FakeBlossomServer
import app.unchain.protocol.nostr.FakeRelay
import app.unchain.protocol.nostr.Kinds
import app.unchain.protocol.nostr.MediaAttachment
import app.unchain.protocol.nostr.Nip19
import app.unchain.protocol.nostr.PublicationDraft
import app.unchain.protocol.nostr.PublicationType
import app.unchain.protocol.nostr.crypto.KeyPair
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs on a device with the real engines: embedded Python and yt-dlp, QuickJS, FFmpeg, the
 * hardware encoder, MediaStore, the database and the Keystore. Servers are local to the device.
 * Tests that reach the internet run only with `-e network true`.
 */
@RunWith(AndroidJUnit4::class)
class DeviceTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val app = context.applicationContext as UnchainApp
    private val container = app.container
    private val tools = NativeTools.from(context.applicationInfo.nativeLibraryDir)
    private val transcoder = FfmpegTranscoder(context, tools)
    private val scratch = File(context.cacheDir, "device-test")
    private val web = MockWebServer()
    private val created = mutableListOf<Long>()

    @Before
    fun setUp() = runBlocking {
        scratch.deleteRecursively()
        scratch.mkdirs()
        container.settings.update { AppSettings(autoRetry = false) }
        web.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val file = File(scratch, request.url.encodedPath.removePrefix("/"))
                if (!file.isFile) return MockResponse.Builder().code(404).build()
                val type = when (file.extension) {
                    "m3u8" -> "application/vnd.apple.mpegurl"
                    "mpd" -> "application/dash+xml"
                    "ts" -> "video/mp2t"
                    else -> "video/mp4"
                }
                val builder = MockResponse.Builder().addHeader("Content-Type", type)
                return if (request.method == "HEAD") {
                    builder.addHeader("Content-Length", file.length().toString()).build()
                } else {
                    builder.body(Buffer().write(file.readBytes())).build()
                }
            }
        }
        web.start()
    }

    @After
    fun tearDown() = runBlocking {
        created.forEach { id ->
            container.transfers.tasks.first().firstOrNull { it.id == id }?.mediaId?.let { mediaId ->
                container.library.get(mediaId)?.let { container.storage.delete(it.location) }
                container.library.remove(mediaId)
            }
            container.transfers.remove(id)
        }
        web.close()
        scratch.deleteRecursively()
        Unit
    }

    /** A two second clip with a test pattern and a tone, in the old MPEG-4 Part 2 codec. */
    private suspend fun makeClip(name: String, vararg output: String): File {
        val target = File(scratch, name)
        val result = runNative(
            tools.ffmpeg,
            listOf(
                "-hide_banner", "-y",
                "-filter_complex", "testsrc2=duration=2:size=640x360:rate=30[v];sine=frequency=440:duration=2[a]",
                "-map", "[v]", "-map", "[a]", "-c:v", "mpeg4", "-g", "30", "-b:v", "600k", "-c:a", "aac",
            ) + output + target.absolutePath,
            tools.libraryDir,
        )
        assertEquals(result.stderr.takeLast(800), 0, result.exitCode)
        return target
    }

    private suspend fun run(request: TransferRequest, timeout: Long = 120_000): TransferTask {
        val id = container.transfers.enqueue(listOf(request)).single()
        created.add(id)
        return withTimeout(timeout) {
            container.transfers.tasks.first { tasks -> tasks.first { it.id == id }.state.isFinished }.first { it.id == id }
        }
    }

    private fun assertCompleted(task: TransferTask) =
        assertEquals("${task.errorCode} ${task.errorDetail}", TaskState.COMPLETED, task.state)

    @Test
    fun enginesStartOnThisDevice() = runBlocking {
        val report = container.engine.diagnostics()
        assertTrue(report.python, report.python.startsWith("Python 3.11"))
        assertEquals(BuildConfig.YTDLP_VERSION, report.ytDlp)
        assertTrue(report.ffmpeg, report.ffmpeg.startsWith("ffmpeg version"))
        assertTrue(report.javaScript, report.javaScript.contains("QuickJS"))
    }

    @Test
    fun downloadsOverHttpAndStoresExactlyThoseBytes() = runBlocking {
        val clip = makeClip("clip.mp4")
        val task = run(
            TransferRequest(
                web.url("/clip.mp4").toString(), PipelineMode.DOWNLOAD_ONLY,
                DownloadOptions(preset = QualityPreset.ORIGINAL, embedMetadata = false),
            ),
        )
        assertCompleted(task)
        val item = container.library.get(task.mediaId!!)!!
        assertEquals(Sha256.of(clip).hex, item.sha256)
        // Read back through the system media store.
        val source = container.storage.source(item.location)!!
        assertEquals(item.sha256, source.open().use { Sha256.of(it).hex })
        assertEquals(640, item.width)
        assertNotNull(item.thumbnailPath)
        assertNotNull(item.blurhash)
    }

    @Test
    fun convertsToTheNostrCompatiblePreset() = runBlocking {
        makeClip("old-codec.mp4")
        val task = run(
            TransferRequest(
                web.url("/old-codec.mp4").toString(), PipelineMode.DOWNLOAD_ONLY,
                DownloadOptions(preset = QualityPreset.NOSTR_COMPATIBLE, maxHeight = 240),
            ),
            timeout = 240_000,
        )
        assertCompleted(task)
        val item = container.library.get(task.mediaId!!)!!
        val copy = File(scratch, "result.mp4")
        container.storage.source(item.location)!!.open().use { input -> copy.outputStream().use(input::copyTo) }
        val probe = transcoder.probe(copy)
        assertEquals("h264", probe.video!!.codec)
        assertEquals("aac", probe.audio!!.codec)
        assertEquals("yuv420p", probe.video!!.pixelFormat)
        assertEquals(240, probe.video!!.displayHeight)
        assertEquals("video/mp4", item.mime)
        // Fast start: the index comes before the media data.
        val head = copy.inputStream().use { it.readNBytesCompat(4_096) }.toString(Charsets.ISO_8859_1)
        assertTrue("moov must precede mdat", head.contains("moov"))
    }

    private fun java.io.InputStream.readNBytesCompat(count: Int): ByteArray {
        val buffer = ByteArray(count)
        var size = 0
        while (size < count) {
            val read = read(buffer, size, count - size)
            if (read < 0) break
            size += read
        }
        return buffer.copyOf(size)
    }

    /** H.264, as real streams are: the device's encoder makes it, FFmpeg here has none. */
    private suspend fun makeH264Clip(): File {
        val source = makeClip("source.mp4")
        val options = DownloadOptions(preset = QualityPreset.NOSTR_COMPATIBLE)
        val plan = ProcessingPlanner.plan(source, transcoder.probe(source), options, null)!!
        return transcoder.process(source, plan, scratch) {}
    }

    @Test
    fun downloadsHlsThroughYtDlp() = runBlocking {
        val result = runNative(
            tools.ffmpeg,
            listOf(
                "-hide_banner", "-y", "-i", makeH264Clip().absolutePath, "-c", "copy",
                "-f", "hls", "-hls_time", "1", "-hls_playlist_type", "vod", File(scratch, "stream.m3u8").absolutePath,
            ),
            tools.libraryDir,
        )
        assertEquals(result.stderr.takeLast(800), 0, result.exitCode)
        val url = web.url("/stream.m3u8").toString()
        val analysis = container.extractor.analyze(url) as Analysis.Single
        assertEquals(EngineKind.HLS, analysis.info.engine)
        val task = run(TransferRequest(url, PipelineMode.DOWNLOAD_ONLY, DownloadOptions(preset = QualityPreset.ORIGINAL), analysis.info))
        assertCompleted(task)
        val item = container.library.get(task.mediaId!!)!!
        assertEquals(2.0, item.durationSeconds!!, 0.4)
    }

    @Test
    fun downloadsDashThroughYtDlp() = runBlocking {
        makeClip("manifest.mpd", "-f", "dash", "-seg_duration", "1")
        val url = web.url("/manifest.mpd").toString()
        val analysis = container.extractor.analyze(url) as Analysis.Single
        val task = run(TransferRequest(url, PipelineMode.DOWNLOAD_ONLY, DownloadOptions(preset = QualityPreset.ORIGINAL), analysis.info))
        assertCompleted(task)
        val item = container.library.get(task.mediaId!!)!!
        assertEquals(640, item.width)
    }

    @Test
    fun extractsAudio() = runBlocking {
        makeClip("song.mp4")
        val task = run(
            TransferRequest(
                web.url("/song.mp4").toString(), PipelineMode.DOWNLOAD_ONLY,
                DownloadOptions(preset = QualityPreset.AUDIO_ONLY, audioFormat = AudioFormat.MP3),
            ),
        )
        assertCompleted(task)
        assertEquals("audio/mpeg", container.library.get(task.mediaId!!)!!.mime)
    }

    @Test
    fun uploadsThenPublishesSignedWithAKeyFromTheKeystore() = runBlocking {
        val keys = KeyPair.generate()
        FakeBlossomServer().use { blossom ->
            val account = container.login.loginWithSecretKey(Nip19.nsec(keys.privateKey))
            try {
                container.accounts.setServers(account.pubkey, listOf(blossom.url))
                val clip = makeClip("upload.mp4")
                val task = run(
                    TransferRequest(
                        web.url("/upload.mp4").toString(), PipelineMode.DOWNLOAD_AND_BLOSSOM,
                        DownloadOptions(preset = QualityPreset.ORIGINAL, embedMetadata = false),
                    ),
                )
                assertCompleted(task)
                val hash = Sha256.of(clip).hex
                assertTrue(blossom.blobs.containsKey(hash))
                assertTrue(task.resultUrl!!.startsWith(blossom.url))
                assertEquals(account.pubkey, blossom.lastToken!!.pubkey)
                assertTrue(blossom.lastToken!!.verify())

                // The screens manage blobs from the main thread: that must work too.
                val picture = File(scratch, "thumbnail.jpg")
                val drawn = runNative(
                    tools.ffmpeg,
                    listOf("-hide_banner", "-y", "-filter_complex", "color=c=blue:s=64x64[v]", "-map", "[v]", "-frames:v", "1", picture.path),
                    tools.libraryDir,
                )
                assertEquals(drawn.stderr.takeLast(800), 0, drawn.exitCode)
                withContext(Dispatchers.Main) {
                    val url = container.blossom.uploadImage(picture, account.pubkey, blossom.url)
                    assertTrue(url, url.startsWith(blossom.url))
                    assertTrue(container.blossom.list(blossom.url, account.pubkey).any { it.sha256 == hash })
                }
                publish(account.pubkey, task, clip)
            } finally {
                container.login.logout(account.pubkey)
            }
        }
    }

    private suspend fun publish(pubkey: String, task: TransferTask, clip: File) = FakeRelay().use { relay ->
        val item = container.library.get(task.mediaId!!)!!
        val draft = PublicationDraft(
            type = PublicationType.NOTE,
            text = "Device test",
            title = item.title,
            media = MediaAttachment(task.resultUrl!!, sha256 = item.sha256, mime = item.mime, size = clip.length()),
        )
        val result = container.publisher.publish(draft, pubkey, listOf(relay.url))
        assertTrue(result.acks.toString(), result.accepted)
        val received = relay.stored.single()
        assertEquals(Kinds.TEXT_NOTE, received.kind)
        assertEquals(pubkey, received.pubkey)
        assertTrue(received.verify())
        assertTrue(received.content.contains(task.resultUrl!!))
    }

    private fun requireInternet() =
        assumeTrue(InstrumentationRegistry.getArguments().getString("network") == "true")

    private fun real(url: String, options: DownloadOptions, bestHeight: Int) = runBlocking {
        requireInternet()
        val started = System.currentTimeMillis()
        val analysis = container.extractor.analyze(url) as Analysis.Single
        val analyzed = System.currentTimeMillis()
        val tallest = analysis.info.formats.maxOf { it.height ?: 0 }
        Log.i("DeviceTest", "${analysis.info.formats.size} formats, tallest $tallest")
        assertTrue("only up to ${tallest}p: ${analysis.info.formats.size} formats", tallest >= bestHeight)
        val task = run(TransferRequest(url, PipelineMode.DOWNLOAD_ONLY, options, analysis.info), timeout = 600_000)
        Log.i("DeviceTest", "analysis ${analyzed - started} ms, download ${System.currentTimeMillis() - analyzed} ms")
        assertCompleted(task)
        val item = container.library.get(task.mediaId!!)!!
        assertTrue(item.size > 100_000)
        assertNotNull(item.durationSeconds)
    }

    /** Big Buck Bunny, CC BY, by the Blender Foundation. The 4K formats need the JavaScript runtime. */
    @Test
    fun youtube() = real(
        "https://www.youtube.com/watch?v=aqz-KE-bpKQ",
        DownloadOptions(preset = QualityPreset.NOSTR_COMPATIBLE, maxHeight = 240),
        bestHeight = 2160,
    )

    @Test
    fun peertube() = real(
        "https://framatube.org/w/9c9de5e8-0a1e-484a-b099-e80766180a6d",
        DownloadOptions(preset = QualityPreset.NOSTR_COMPATIBLE, maxHeight = 360),
        bestHeight = 360,
    )
}
