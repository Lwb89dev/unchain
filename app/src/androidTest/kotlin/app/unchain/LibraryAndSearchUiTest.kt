package app.unchain

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.unchain.core.designsystem.UnchainTheme
import app.unchain.core.model.AppServices
import app.unchain.core.model.MediaItem
import app.unchain.core.model.MediaKind
import app.unchain.core.model.StorageRepository
import app.unchain.core.model.ThemeId
import app.unchain.core.ui.LocalServices
import app.unchain.core.ui.LocalSnackbar
import app.unchain.core.ui.R
import app.unchain.feature.home.HomeScreen
import app.unchain.feature.library.LibraryScreen
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the visible controls with real database rows and disposable files. No network needed. */
@RunWith(AndroidJUnit4::class)
class LibraryAndSearchUiTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val services = (context.applicationContext as UnchainApp).container
    private val created = mutableListOf<MediaItem>()
    private val scratch = File(context.cacheDir, "library-ui-${System.nanoTime()}").apply { mkdirs() }

    private fun text(id: Int) = context.getString(id)

    private fun seed(count: Int): List<MediaItem> = runBlocking {
        (1..count).map { index ->
            val file = File(scratch, "$index.mp4").apply { writeText("test media $index") }
            val item = MediaItem(
                kind = MediaKind.VIDEO, title = "${scratch.name} media $index", originalTitle = "${scratch.name} media $index",
                acquiredAt = index.toLong(), size = file.length(), mime = "video/mp4",
                sha256 = scratch.name.hashCode().toUInt().toString(16).padStart(63, '0') + index,
                location = file.path, fileName = file.name,
            )
            item.copy(id = services.library.add(item)).also { created += it }
        }
    }

    @After fun cleanUp() = runBlocking {
        created.forEach { services.library.remove(it.id) }
        scratch.deleteRecursively()
        Unit
    }

    private fun show(appServices: AppServices = services, content: @Composable () -> Unit) {
        compose.setContent {
            UnchainTheme(ThemeId.LIGHT, 1f) {
                CompositionLocalProvider(
                    LocalServices provides appServices,
                    LocalSnackbar provides SnackbarHostState(),
                    content = content,
                )
            }
        }
    }

    private fun showLibrary(appServices: AppServices = services) {
        show(appServices) { LibraryScreen(onOpenItem = { error("Selection must not open the item") }) }
        compose.onNodeWithText(text(R.string.search)).performTextInput(scratch.name)
        compose.waitUntil(5_000) { compose.onAllNodes(isToggleable()).fetchSemanticsNodes().size >= created.size }
    }

    @Test fun homeShowsWebSearchAndSubmitsFromTheVisibleButton() {
        val query = AtomicReference<String>()
        show {
            HomeScreen(
                incoming = null, onIncomingConsumed = {}, onOpenAccounts = {}, onOpenServers = {},
                onOpenTransfers = {}, onOpenItem = {}, onSearchWeb = { query.set(it) },
            )
        }
        compose.onNodeWithText(text(R.string.browser_title)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.browser_input)).performTextInput("  PeerTube videos  ")
        compose.onNodeWithText(text(R.string.search)).performClick()
        compose.runOnIdle { assertEquals("PeerTube videos", query.get()) }
        compose.onNodeWithContentDescription(text(R.string.browser_title)).performClick()
        compose.runOnIdle { assertEquals("", query.get()) }
    }

    @Test fun gridSupportsDirectSelectionCancelAndBulkDelete() {
        val rows = seed(3)
        showLibrary()
        compose.onAllNodes(isToggleable()).assertCountEquals(3)
        compose.onAllNodes(isToggleable())[0].performClick()
        compose.onAllNodes(isToggleable())[0].assertIsOn()
        compose.onNodeWithText(rows[1].title).performClick()
        compose.onAllNodes(isToggleable())[1].assertIsOn()
        compose.onNodeWithContentDescription(text(R.string.delete)).performClick()
        compose.onNodeWithText(text(R.string.cancel)).performClick()
        assertTrue(rows.all { File(it.location).exists() })
        compose.onNodeWithContentDescription(text(R.string.delete)).performClick()
        compose.onNodeWithText(text(R.string.delete)).performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(isToggleable()).fetchSemanticsNodes().size == 1 }
        runBlocking {
            assertNotNull(services.library.get(rows[0].id))
            assertNull(services.library.get(rows[1].id))
            assertNull(services.library.get(rows[2].id))
        }
        assertTrue(File(rows[0].location).exists())
        assertTrue(rows.drop(1).none { File(it.location).exists() })
    }

    @Test fun listSupportsLongPressSelectAllAndDeselectAll() {
        val rows = seed(3)
        showLibrary()
        compose.onNodeWithContentDescription(text(R.string.view_list)).performClick()
        compose.onNodeWithText(rows[2].title).performTouchInput { longClick() }
        compose.onAllNodes(isToggleable())[0].assertIsOn()
        compose.onNodeWithContentDescription(text(R.string.select_all)).performClick()
        repeat(3) { compose.onAllNodes(isToggleable())[it].assertIsOn() }
        compose.onNodeWithContentDescription(text(R.string.select_none)).performClick()
        repeat(3) { compose.onAllNodes(isToggleable())[it].assertIsOff() }
    }

    @Test fun selectAllDeletesOnlyFilesMatchingTheCurrentSearch() {
        val rows = seed(3)
        showLibrary()
        compose.onNodeWithText(scratch.name).performTextInput(" media 2")
        compose.waitUntil(5_000) { compose.onAllNodes(isToggleable()).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText(text(R.string.select_items)).performClick()
        compose.onNodeWithContentDescription(text(R.string.select_all)).performClick()
        compose.onNodeWithContentDescription(text(R.string.delete)).performClick()
        compose.onNodeWithText(text(R.string.delete)).performClick()
        compose.waitUntil(5_000) { !File(rows[1].location).exists() }
        assertTrue(File(rows[0].location).exists())
        assertTrue(File(rows[2].location).exists())
    }

    @Test fun failedDeletionKeepsTheFileAndDoesNotStopTheRestOfTheBatch() {
        val rows = seed(2)
        val failingStorage = object : StorageRepository by services.storage {
            override suspend fun delete(location: String): Boolean =
                if (location == rows[1].location) false else services.storage.delete(location)
        }
        val appServices = object : AppServices by services { override val storage = failingStorage }
        showLibrary(appServices)
        compose.onNodeWithText(text(R.string.select_items)).performClick()
        compose.onNodeWithContentDescription(text(R.string.select_all)).performClick()
        compose.onNodeWithContentDescription(text(R.string.delete)).performClick()
        compose.onNodeWithText(text(R.string.delete)).performClick()
        compose.waitUntil(5_000) { !File(rows[0].location).exists() }
        compose.onNodeWithText(text(R.string.error_unknown)).assertIsDisplayed()
        assertTrue(File(rows[1].location).exists())
        runBlocking {
            assertNotNull(services.library.get(rows[1].id))
            assertNull(services.library.get(rows[0].id))
        }
        compose.onAllNodes(isToggleable())[0].assertIsOn()
    }
}
