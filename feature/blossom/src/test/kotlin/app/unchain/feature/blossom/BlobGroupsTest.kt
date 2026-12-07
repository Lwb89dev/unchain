package app.unchain.feature.blossom

import app.unchain.core.model.BlobCopy
import org.junit.Assert.assertEquals
import org.junit.Test

class BlobGroupsTest {
    private fun copy(hash: Char, server: String, owner: String = "me", mime: String = "video/mp4", size: Long = 1, name: String? = null) =
        BlobCopy(hash.toString().repeat(64), server, "$server/$hash", size, mime, size, owner, fileName = name)

    private val copies = listOf(
        copy('a', "https://one", size = 10, name = "Holiday.mp4"),
        copy('a', "https://two", size = 10),
        copy('b', "https://two", mime = "audio/ogg", size = 20),
        copy('c', "https://one", owner = "someone else"),
    )

    private fun hashes(server: String? = null, search: String = "", filter: BlobFilter = BlobFilter.ALL, sort: BlobSort = BlobSort.NEWEST) =
        groupBlobs(copies, "me", server, search, filter, sort).map { it.sha256.first() }

    @Test
    fun groupsCopiesAndNeverShowsAnotherAccount() {
        assertEquals(listOf('b', 'a'), hashes())
        assertEquals(2, groupBlobs(copies, "me", "https://one", "", BlobFilter.ALL, BlobSort.NEWEST).single().copies.size)
    }

    @Test
    fun filtersSearchesAndSorts() {
        assertEquals(listOf('b'), hashes(filter = BlobFilter.AUDIO))
        assertEquals(listOf('a'), hashes(search = "holi"))
        assertEquals(listOf('b'), hashes(search = "BBBB"))
        assertEquals(listOf('b', 'a'), hashes(sort = BlobSort.LARGEST))
        assertEquals(listOf('b', 'a'), hashes(server = "https://two"))
    }
}
