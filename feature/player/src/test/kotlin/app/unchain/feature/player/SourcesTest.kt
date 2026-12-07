package app.unchain.feature.player

import app.unchain.core.model.BlobCopy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SourcesTest {
    private fun copy(url: String, verified: Long?) =
        BlobCopy("0".repeat(64), "s", url, 1, "video/mp4", 0, "owner", verified)

    @Test
    fun localFirstThenServersByFreshness() {
        val copies = listOf(
            copy("https://a.example/x.mp4", 10),
            copy("https://b.example/x.mp4", 20),
            copy("ftp://ignored.example/x.mp4", 30),
        )
        assertEquals(
            listOf("content://media/1", "https://b.example/x.mp4", "https://a.example/x.mp4"),
            playbackSources("content://media/1", copies),
        )
        assertEquals(listOf("file:///data/a%20b%23.mp4"), playbackSources("/data/a b#.mp4", emptyList()))
    }

    @Test
    fun readsTheLanguageFromASubtitleName() {
        assertEquals("en", subtitleLanguage("media.en.vtt"))
        assertEquals("zh-Hans", subtitleLanguage("media.zh-Hans.srt"))
        assertNull(subtitleLanguage("captions.vtt"))
    }
}
