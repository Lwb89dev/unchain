package app.unchain.feature.publish

import app.unchain.core.model.BlobCopy
import app.unchain.core.model.MediaItem
import app.unchain.core.model.MediaKind
import app.unchain.protocol.nostr.PublicationType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DraftsTest {
    private val hash = "a".repeat(64)
    private fun copy(server: String) = BlobCopy(hash, server, "$server/$hash.mp4", 5, "video/mp4", 0, "me")

    @Test
    fun verticalVideosDefaultToShortAndAudioHasNoVideoKinds() {
        assertEquals(PublicationType.SHORT_VIDEO, defaultType("video/mp4", 720, 1280))
        assertEquals(PublicationType.NOTE, defaultType("video/mp4", 1280, 720))
        assertEquals(listOf(PublicationType.NOTE, PublicationType.FILE_METADATA), publicationTypes("audio/mpeg"))
    }

    @Test
    fun otherServersBecomeFallbacksAndLocalPathsNeverLeak() {
        val copies = listOf(copy("https://one"), copy("https://two"))
        val item = MediaItem(
            kind = MediaKind.VIDEO, title = "t", originalTitle = "t", sourceUrl = "content://media/external/42",
            acquiredAt = 1, size = 5, mime = "video/mp4", sha256 = hash, location = "/data/x", fileName = "x.mp4",
        )
        val media = attachment(item, copies, copies[1], null)
        assertEquals("https://two/$hash.mp4", media.url)
        assertEquals(listOf("https://one/$hash.mp4"), media.fallbacks)
        // A file imported from the device has no public origin to cite.
        assertNull(provenance(item).originalUrl)
    }
}
