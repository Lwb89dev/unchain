package app.unchain.engine.downloader

import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UnchainException
import app.unchain.core.common.sha256
import app.unchain.core.common.toHex
import app.unchain.core.model.AppSettings
import app.unchain.core.model.AudioAction
import app.unchain.core.model.AudioFormat
import app.unchain.core.model.AudioStream
import app.unchain.core.model.Container
import app.unchain.core.model.DownloadOptions
import app.unchain.core.model.EngineKind
import app.unchain.core.model.EngineRequest
import app.unchain.core.model.MediaInfo
import app.unchain.core.model.ProbeResult
import app.unchain.core.model.QualityPreset
import app.unchain.core.model.VideoAction
import app.unchain.core.model.VideoStream
import app.unchain.core.network.HttpClients
import app.unchain.core.network.Throttle
import app.unchain.protocol.nostr.NostrEvent
import app.unchain.protocol.nostr.relay.OkHttpRelayClient
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ProcessingPlannerTest {

    private fun probe(
        codec: String? = "h264",
        width: Int = 1920,
        height: Int = 1080,
        audio: String? = "aac",
        size: Long = 20_000_000,
        pixels: String = "yuv420p",
        hdr: Boolean = false,
        format: String = "mov,mp4,m4a,3gp,3g2,mj2",
        rotation: Int = 0,
    ) = ProbeResult(
        format = format,
        durationSeconds = 60.0,
        size = size,
        video = codec?.let { VideoStream(it, width, height, pixels, rotation = rotation, hdr = hdr) },
        audio = audio?.let { AudioStream(it) },
    )

    private val nostr = DownloadOptions(preset = QualityPreset.NOSTR_COMPATIBLE, embedMetadata = false)

    @Test
    fun aCompatibleFileIsLeftAlone() {
        assertNull(ProcessingPlanner.plan(File("a.mp4"), probe(), nostr, null))
    }

    @Test
    fun compatibleStreamsInAnotherContainerAreRemuxedWithoutLoss() {
        val plan = ProcessingPlanner.plan(File("a.mkv"), probe(format = "matroska,webm"), nostr, null)!!
        assertEquals(VideoAction.Copy, plan.video)
        assertEquals(AudioAction.Copy, plan.audio)
        assertEquals("mp4", plan.extension)
        assertTrue(plan.fastStart)
        assertTrue(!plan.lossy)
    }

    @Test
    fun onlyTheIncompatibleStreamIsReencoded() {
        val plan = ProcessingPlanner.plan(File("a.mp4"), probe(audio = "opus"), nostr, null)!!
        assertEquals(VideoAction.Copy, plan.video)
        assertTrue(plan.audio is AudioAction.Encode)
    }

    @Test
    fun foreignCodecsTenBitHdrAndOversizeAreTranscoded() {
        for (input in listOf(probe(codec = "vp9"), probe(codec = "av1"), probe(pixels = "yuv420p10le"), probe(hdr = true))) {
            assertTrue(ProcessingPlanner.plan(File("a.mp4"), input, nostr, null)!!.video is VideoAction.Transcode)
        }
        val big = ProcessingPlanner.plan(File("a.mp4"), probe(width = 3840, height = 2160), nostr, null)!!
        assertEquals(1080, (big.video as VideoAction.Transcode).maxShortSide)
    }

    @Test
    fun verticalVideoIsLimitedOnItsShortSide() {
        assertNull(ProcessingPlanner.plan(File("a.mp4"), probe(width = 1080, height = 1920), nostr, null))
        // Same thing stored landscape with a rotation flag.
        assertNull(ProcessingPlanner.plan(File("a.mp4"), probe(width = 1920, height = 1080, rotation = 90), nostr, null))
    }

    @Test
    fun aSizeLimitLowersBitrateAndIfNeededResolution() {
        val options = nostr.copy(maxSizeBytes = 5_000_000)
        val plan = ProcessingPlanner.plan(File("a.mp4"), probe(size = 200_000_000), options, null)!!
        val video = plan.video as VideoAction.Transcode
        // 60 s at this bitrate plus audio has to fit.
        assertTrue((video.bitrate + 128_000) * 60L / 8 <= 5_000_000)
        assertTrue(video.maxShortSide < 1080)
    }

    @Test
    fun originalQualityNeverReencodes() {
        val options = DownloadOptions(preset = QualityPreset.ORIGINAL, embedMetadata = false)
        assertNull(ProcessingPlanner.plan(File("a.webm"), probe(codec = "vp9", audio = "opus"), options, null))
        val mkv = ProcessingPlanner.plan(File("a.webm"), probe(codec = "vp9"), options.copy(container = Container.MKV), null)!!
        assertTrue(!mkv.lossy)
        // H.264 cannot go into WebM: keep the file instead of re-encoding.
        assertNull(ProcessingPlanner.plan(File("a.mp4"), probe(), options.copy(container = Container.WEBM), null))
    }

    @Test
    fun audioExtractionCopiesWhenTheCodecAlreadyMatches() {
        val options = DownloadOptions(preset = QualityPreset.AUDIO_ONLY, audioFormat = AudioFormat.M4A, embedMetadata = false)
        val copy = ProcessingPlanner.plan(File("a.mp4"), probe(), options, null)!!
        assertEquals(VideoAction.Drop, copy.video)
        assertEquals(AudioAction.Copy, copy.audio)
        assertEquals("m4a", copy.extension)

        val mp3 = ProcessingPlanner.plan(File("a.mp4"), probe(), options.copy(audioFormat = AudioFormat.MP3), null)!!
        assertEquals("mp3", mp3.extension)
        assertTrue(mp3.lossy)

        val original = ProcessingPlanner.plan(File("a.webm"), probe(audio = "opus"), options.copy(audioFormat = AudioFormat.ORIGINAL), null)!!
        assertEquals("opus", original.extension)
        assertEquals(AudioAction.Copy, original.audio)
    }

    @Test
    fun trimmingAndMetadataKeepStreamsUntouched() {
        val options = nostr.copy(startSeconds = 5.0, endSeconds = 10.0, embedMetadata = true)
        val info = MediaInfo("https://example.org/v", EngineKind.YTDLP, "Title", author = "Someone", publishedAt = 0)
        val plan = ProcessingPlanner.plan(File("a.mp4"), probe(), options, info)!!
        assertEquals(5.0, plan.trimStart!!, 0.0)
        assertEquals("Title", plan.metadata["title"])
        assertEquals("1970-01-01", plan.metadata["date"])
        assertTrue(!plan.lossy)
    }
}

class RoutingTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val clients = HttpClients({ AppSettings() }, "test")
    private val resolver = NostrSourceResolver(OkHttpRelayClient { clients.trusted() }) { emptyList() }
    private val router = ExtractorRouter(emptyMap(), resolver)

    @Test
    fun picksTheEngineFromTheShapeOfTheUrl() {
        val hash = "a".repeat(64)
        assertEquals(EngineKind.BLOSSOM, router.classify("blossom:$hash.mp4?xs=cdn.example.org"))
        assertEquals(EngineKind.BLOSSOM, router.classify("https://cdn.example.org/$hash.mp4"))
        assertEquals(EngineKind.HLS, router.classify("https://example.org/live/index.m3u8?token=1"))
        assertEquals(EngineKind.DASH, router.classify("https://example.org/manifest.mpd"))
        assertEquals(EngineKind.DIRECT_HTTP, router.classify("https://example.org/a/b.MP4"))
        // No list of allowed sites: everything else is yt-dlp's business.
        assertEquals(EngineKind.YTDLP, router.classify("https://youtu.be/dQw4w9WgXcQ"))
        assertEquals(EngineKind.YTDLP, router.classify("https://some-unknown-site.example/watch/1"))
        assertEquals(EngineKind.YTDLP, router.classify("https://example.org/files/$hash.mp4/page"))
    }

    @Test
    fun refusesNonWebSchemes() {
        for (url in listOf("file:///etc/passwd", "intent://x#Intent;end", "ftp://example.org/a.mp4", "--exec")) {
            val error = assertThrows(UnchainException::class.java) { runBlocking { router.analyze(url) } }
            assertEquals(ErrorCode.INVALID_URL, error.code)
        }
    }

    @Test
    fun readsMediaFromNostrEventsButNotLocalAddresses() {
        val event = NostrEvent(
            id = "", pubkey = "", createdAt = 0, kind = 22, sig = "",
            tags = listOf(
                listOf("imeta", "url https://cdn.example.org/v.mp4", "m video/mp4"),
                listOf("imeta", "url https://cdn.example.org/poster.jpg", "m image/jpeg"),
                listOf("imeta", "url http://192.168.1.1/v.mp4", "m video/mp4"),
                listOf("imeta", "url file:///sdcard/v.mp4", "m video/mp4"),
            ),
            content = "look https://other.example.org/clip.webm and https://example.org/page",
        )
        assertEquals(
            listOf("https://cdn.example.org/v.mp4", "https://other.example.org/clip.webm"),
            resolver.mediaUrls(event),
        )
    }

    @Test
    fun blossomDownloadsFallBackAndRejectWrongContent() = runBlocking {
        val blob = ByteArray(10_000) { it.toByte() }
        val hash = sha256(blob).toHex()
        MockWebServer().use { liar ->
            MockWebServer().use { honest ->
                liar.start()
                honest.start()
                fun answer(body: ByteArray) =
                    MockResponse.Builder().addHeader("Content-Type", "video/mp4").body(Buffer().write(body)).build()
                liar.enqueue(answer(ByteArray(10_000)))
                honest.enqueue(answer(blob))
                val servers = listOf(liar, honest).map { it.url("/").toString().trimEnd('/') }
                val engine = BlossomDownloadEngine(clients, Throttle({ 0 })) { servers }
                val info = MediaInfo("blossom:$hash.mp4", EngineKind.BLOSSOM, "blob")
                // The mock servers are on loopback, so go through "user chosen" server hints.
                val result = engine.download(
                    EngineRequest("blossom:$hash.mp4", DownloadOptions(), folder.newFolder(), info),
                ) {}
                assertTrue(blob.contentEquals(result.file.readBytes()))
                assertEquals(1, liar.requestCount)
            }
        }
    }
}
