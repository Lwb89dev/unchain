package app.unchain.engine.ytdlp

import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UnchainException
import app.unchain.core.model.Analysis
import app.unchain.core.model.AppSettings
import app.unchain.core.model.AudioFormat
import app.unchain.core.model.DownloadOptions
import app.unchain.core.model.EngineKind
import app.unchain.core.model.EnginePhase
import app.unchain.core.model.EngineRequest
import app.unchain.core.model.ProxySettings
import app.unchain.core.model.ProxyType
import app.unchain.core.model.QualityPreset
import app.unchain.core.network.HttpClients
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class YtDlpEngineTest {

    @get:Rule
    val folder = TemporaryFolder()

    private var settings = AppSettings()
    private val environment = YtDlpEnvironment(File("/bin-dir"), File("/lib/libqjs.so"), File("/cache"))
    private val options = YtDlpOptions({ settings }, environment)

    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test
    fun everyOptionIsAllowedByThePythonSide() {
        val bridge = File("../../app/src/main/python/unchain_ytdlp.py").readText()
        val allowed = Regex("'([a-z_]+)'").findAll(
            bridge.substringAfter("ALLOWED_OPTIONS = frozenset({").substringBefore("})"),
        ).map { it.groupValues[1] }.toSet()
        settings = AppSettings(bandwidthLimitKbps = 100, proxy = ProxySettings(ProxyType.SOCKS5))
        val everything = DownloadOptions(subtitleLanguages = listOf("en"), saveThumbnail = true, preset = QualityPreset.CUSTOM)
        val produced = options.forDownload(everything, folder.root).keys + options.forExtraction().keys
        assertEquals(emptySet<String>(), produced - allowed)
        assertFalse("exec" in allowed)
        assertFalse("cookiefile" in allowed)
        assertFalse("external_downloader" in allowed)
    }

    @Test
    fun proxyIsAppliedAndDnsStaysRemote() {
        settings = AppSettings(proxy = ProxySettings(ProxyType.SOCKS5, "127.0.0.1", 9050))
        assertEquals("socks5h://127.0.0.1:9050", options.forExtraction()["proxy"]!!.jsonPrimitive.content)
    }

    @Test
    fun presetsChooseFormats() {
        val nostr = options.selection(DownloadOptions())
        assertEquals(listOf("res:1080", "vcodec:h264", "acodec:aac"), nostr.sort)
        assertEquals("mp4/mkv", nostr.mergeInto)
        assertEquals("res:480", options.selection(DownloadOptions(preset = QualityPreset.DATA_SAVER, maxHeight = 2160)).sort.first())
        assertEquals(emptyList<String>(), options.selection(DownloadOptions(preset = QualityPreset.ORIGINAL)).sort)
        assertEquals("ba/b", options.selection(DownloadOptions(preset = QualityPreset.AUDIO_ONLY)).format)
        val italian = options.selection(DownloadOptions(audioOnly = true, audioLanguage = "it", audioFormat = AudioFormat.M4A))
        assertEquals("ba[language^=it]/ba/b", italian.format)
        assertEquals("137+140", options.selection(DownloadOptions(videoFormatId = "137", audioFormatId = "140")).format)
    }

    @Test
    fun hostileFormatIdsAndLanguagesNeverReachTheSelector() {
        val hostile = DownloadOptions(
            videoFormatId = "137/best[height>0]",
            audioFormatId = "140+(bv,ba)",
            audioLanguage = "it]/b[x",
            subtitleLanguages = listOf(".*", "en --exec id", "de"),
        )
        assertEquals("bv*+ba/b", options.selection(hostile).format)
        val built = options.forDownload(hostile, folder.root).toString()
        assertTrue("\"subtitleslangs\":[\"de\"]" in built)
        assertFalse("exec" in built)
    }

    @Test
    fun parsesAVideo() {
        val info = json(
            """{"_type":"video","id":"abc","title":"A title","extractor_key":"Youtube","uploader":"Someone",
            "duration":61.5,"upload_date":"20260102","webpage_url":"https://www.youtube.com/watch?v=abc",
            "thumbnail":"https://i.ytimg.com/vi/abc/hq.jpg","license":"CC","is_live":false,
            "formats":[{"format_id":"sb0","ext":"mhtml"},
              {"format_id":"137","ext":"mp4","height":1080,"width":1920,"vcodec":"avc1.640028","acodec":"none","filesize":1000},
              {"format_id":"140","ext":"m4a","vcodec":"none","acodec":"mp4a.40.2","filesize_approx":200,"language":"en"}],
            "subtitles":{"it":[{"name":"Italiano"}],"live_chat":[{}]},
            "automatic_captions":{"fr":[{}],"en-orig":[{"name":"English"}]}}""",
        )
        val parsed = (InfoParser.parse(info, "https://youtu.be/abc") as Analysis.Single).info
        assertEquals("A title", parsed.title)
        assertEquals("Youtube", parsed.platform)
        assertEquals(1767312000L, parsed.publishedAt)
        assertEquals(listOf("137", "140"), parsed.formats.map { it.id })
        assertEquals(null, parsed.formats[0].audioCodec)
        assertEquals(1000L, parsed.formats[0].size)
        assertEquals(200L, parsed.formats[1].approximateSize)
        assertEquals(null, parsed.formats[1].size)
        assertTrue(parsed.subtitles.any { it.language == "it" && !it.automatic })
        assertFalse(parsed.subtitles.any { it.language == "live_chat" })
    }

    @Test
    fun parsesPlaylistsAndDropsEntriesThatAreNotWebLinks() {
        val playlist = json(
            """{"_type":"playlist","title":"List","extractor_key":"YoutubeTab","entries":[
            {"url":"https://www.youtube.com/watch?v=1","title":"one"},
            {"url":"file:///etc/passwd","title":"nope"},
            {"url":"https://www.youtube.com/watch?v=2","duration":3}]}""",
        )
        val parsed = InfoParser.parse(playlist, "https://www.youtube.com/playlist?list=x") as Analysis.Playlist
        assertEquals(2, parsed.entries.size)
    }

    @Test
    fun drmOnlyContentIsRefused() {
        val protected = json("""{"id":"x","title":"t","formats":[{"format_id":"1","ext":"mp4","has_drm":true}]}""")
        val error = assertThrows(UnchainException::class.java) { InfoParser.parse(protected, "https://example.org/x") }
        assertEquals(ErrorCode.DRM_PROTECTED, error.code)
    }

    @Test
    fun detectsProtectedManifests() {
        assertTrue(DrmDetector.isProtectedHls("#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://x\""))
        assertTrue(DrmDetector.isProtectedHls("#EXT-X-SESSION-KEY:METHOD=AES-128,KEYFORMAT=\"com.apple.streamingkeydelivery\""))
        // Plain AES-128 with the key served next to the segments is ordinary HLS, not DRM.
        assertFalse(DrmDetector.isProtectedHls("#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\""))
        assertTrue(DrmDetector.isProtectedDash("<MPD><AdaptationSet><ContentProtection schemeIdUri=\"urn:uuid:x\"/>"))
        assertFalse(DrmDetector.isProtectedDash("<MPD><AdaptationSet mimeType=\"video/mp4\">"))
        assertEquals("low/index.m3u8", DrmDetector.firstVariant("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nlow/index.m3u8\n"))
    }

    @Test
    fun manifestEngineChecksTheVariantBeforeDownloading() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nv.m3u8\n").build())
            server.enqueue(MockResponse.Builder().body("#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://k\"\n").build())
            val engine = ManifestDownloadEngine(
                EngineKind.HLS,
                HttpClients({ settings }, "test"),
                YtDlpDownloadEngine(YtDlpRunner(FakeBridge()), options),
            )
            val error = assertThrows(UnchainException::class.java) {
                runBlocking { engine.analyze(server.url("/master.m3u8").toString()) }
            }
            assertEquals(ErrorCode.DRM_PROTECTED, error.code)
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun classifiesRealErrorMessages() {
        val cases = mapOf(
            "ERROR: [vimeo] 1: This request has been blocked due to its TLS fingerprint." to ErrorCode.ACCESS_RESTRICTED,
            "ERROR: [Reddit] 6: Account authentication is required. Use --cookies" to ErrorCode.ACCESS_RESTRICTED,
            "ERROR: [TikTok] 6: Your IP address is blocked from accessing this post" to ErrorCode.ACCESS_RESTRICTED,
            "ERROR: [youtube] x: Sign in to confirm you're not a bot" to ErrorCode.ACCESS_RESTRICTED,
            "ERROR: [youtube] x: Video unavailable" to ErrorCode.NOT_FOUND,
            "ERROR: [dailymotion] x2: Not found." to ErrorCode.EXTRACTOR_FAILED,
            "ERROR: Unsupported URL: https://example.org/" to ErrorCode.UNSUPPORTED_URL,
            "ERROR: [x] This video is DRM protected" to ErrorCode.DRM_PROTECTED,
            "ERROR: unable to download video data: HTTP Error 503: Service Unavailable" to ErrorCode.SERVER_UNAVAILABLE,
            "ERROR: [generic] Unable to download webpage: <urlopen error timed out>" to ErrorCode.TIMEOUT,
            "OSError: [Errno 28] No space left on device" to ErrorCode.STORAGE_FULL,
        )
        cases.forEach { (message, code) -> assertEquals(message, code, YtDlpErrors.map(message).code) }
    }

    @Test
    fun progressOfSeparateTracksAddsUp() {
        val aggregator = ProgressAggregator()
        aggregator.update(json("""{"status":"finished","file":"media.f1.mp4","downloaded_bytes":900,"total_bytes":900}"""))
        val audio = aggregator.update(json("""{"status":"downloading","file":"media.f2.m4a","downloaded_bytes":50,"total_bytes":100}"""))!!
        assertEquals(950L, audio.bytesDone)
        assertEquals(1000L, audio.bytesTotal)
        assertEquals(null, aggregator.update(json("""{"status":"downloading","file":"media.en.vtt","downloaded_bytes":1}""")))
        assertEquals(EnginePhase.MERGING, aggregator.update(json("""{"status":"processing"}"""))!!.phase)
    }

    private class FakeBridge(
        val behaviour: (String, YtDlpCall) -> String = { _, _ -> """{"ok":{"id":"1","title":"t","ext":"mp4"}}""" },
    ) : YtDlpBridge {
        val cancelled = CountDownLatch(1)
        override fun extract(url: String, options: String, call: YtDlpCall) = behaviour(options, call)
        override fun download(url: String, options: String, call: YtDlpCall) = behaviour(options, call)
        override fun cancel(callId: String) = cancelled.countDown()
        override fun version() = "test"
    }

    @Test
    fun cancellingTheCoroutineStopsTheCall() = runBlocking {
        lateinit var bridge: FakeBridge
        bridge = FakeBridge { _, call ->
            bridge.cancelled.await(5, TimeUnit.SECONDS)
            check(call.isCancelled())
            """{"error":"cancelled"}"""
        }
        val engine = YtDlpDownloadEngine(YtDlpRunner(bridge), options)
        val job = async { engine.analyze("https://example.org/v") }
        delay(100)
        job.cancel()
        assertThrows(CancellationException::class.java) { runBlocking { job.await() } }
        assertEquals(0, bridge.cancelled.count)
    }

    @Test
    fun filesOutsideTheTaskDirectoryAreRejected() {
        val outside = folder.newFile("secret.txt").apply { writeText("s") }
        val workDir = folder.newFolder("work")
        val bridge = FakeBridge { _, _ -> """{"ok":{"file":"${outside.absolutePath}","info":{"id":"1","title":"t"}}}""" }
        val engine = YtDlpDownloadEngine(YtDlpRunner(bridge), options)
        val error = assertThrows(UnchainException::class.java) {
            runBlocking { engine.download(EngineRequest("https://example.org/v", DownloadOptions(), workDir)) {} }
        }
        assertEquals(ErrorCode.EXTRACTOR_FAILED, error.code)
    }

    @Test
    fun errorsFromPythonBecomeTypedErrors() {
        val bridge = FakeBridge { _, _ -> """{"error":"ERROR: [x] Private video"}""" }
        val error = assertThrows(UnchainException::class.java) {
            runBlocking { YtDlpDownloadEngine(YtDlpRunner(bridge), options).analyze("https://example.org/v") }
        }
        assertEquals(ErrorCode.ACCESS_RESTRICTED, error.code)
    }

}
