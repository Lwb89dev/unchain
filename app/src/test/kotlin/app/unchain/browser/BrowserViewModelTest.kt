package app.unchain.browser

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BrowserViewModelTest {
    private val tor = MutableSharedFlow<TorStatus>()
    private val requested = mutableListOf<String>()
    private var offline = false

    private val model by lazy {
        BrowserViewModel(
            tor = { tor },
            load = { url, _ ->
                requested += url
                if (offline) throw IOException("offline")
                ReaderPage(url, "", emptyList())
            },
        )
    }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun connect() = runBlocking { tor.emit(TorStatus(100, 9050)) }

    @Test
    fun aSearchTypedWhileConnectingStartsOnceTorIsReady() {
        model.setAddress("tor video")
        model.submit()
        assertTrue(model.state.value.loading)
        assertTrue(requested.isEmpty())

        connect()

        assertEquals(1, requested.size)
        assertFalse(model.state.value.loading)
        assertEquals("tor video", model.state.value.address)
    }

    @Test
    fun backReturnsThroughThePagesAndReloadDoesNotRepeatThem() {
        model.connect()
        connect()
        model.open("https://example.org/1")
        model.open("https://example.org/2")
        model.reload()
        assertEquals(2, model.state.value.history.size)

        model.back()
        assertEquals("https://example.org/1", model.state.value.page?.url)
        assertEquals("https://example.org/1", model.state.value.address)
        model.back()
        assertNull(model.state.value.page)
        assertFalse(model.state.value.canGoBack)
    }

    @Test
    fun aFailedPageCanBeRetriedOrLeft() {
        model.connect()
        connect()
        model.open("https://example.org/1")
        offline = true
        model.open("https://example.org/2")
        assertTrue(model.state.value.failed)

        model.back()
        assertFalse(model.state.value.failed)
        assertEquals("https://example.org/1", model.state.value.page?.url)

        model.open("https://example.org/2")
        offline = false
        model.reload()
        assertEquals("https://example.org/2", model.state.value.page?.url)
    }

    @Test
    fun aTorFailureIsReported() {
        val broken = BrowserViewModel(tor = { flow { throw IOException("no network") } })
        assertEquals(TorProblem.CONNECTION, broken.state.value.problem)
    }
}
