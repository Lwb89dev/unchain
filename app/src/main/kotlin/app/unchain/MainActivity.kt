package app.unchain

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.unchain.core.designsystem.UnchainTheme
import app.unchain.core.designsystem.resolvePalette
import app.unchain.core.ui.LocalServices
import app.unchain.core.ui.LocalSnackbar
import app.unchain.feature.home.IncomingInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where a notification wants to take the user. */
sealed interface Destination {
    data object Transfers : Destination
    data class Item(val id: Long) : Destination
    data class Compose(val sha256: String) : Destination
}

class MainActivity : ComponentActivity() {

    private val container get() = (application as UnchainApp).container

    private var incoming by mutableStateOf<IncomingInput?>(null)
    private var destination by mutableStateOf<Destination?>(null)

    private val signerResults = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        container.signerBridge.deliver(result.resultCode, result.data)
    }
    private val launchSigner: (Intent) -> Unit = { signerResults.launch(it) }

    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(Locales.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // After a rotation or process restore the intent has been handled already.
        if (savedInstanceState == null) handle(intent)

        setContent {
            val settings by container.settings.settings.collectAsStateWithLifecycle()
            val dark = resolvePalette(settings.theme).dark
            LaunchedEffect(dark) {
                val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            LaunchedEffect(settings.language) { Locales.apply(this@MainActivity, settings.language) }
            val snackbar = remember { SnackbarHostState() }
            UnchainTheme(settings.theme, settings.textScale) {
                CompositionLocalProvider(LocalServices provides container, LocalSnackbar provides snackbar) {
                    AppNavigation(
                        container = container,
                        incoming = incoming,
                        onIncomingConsumed = { incoming = null },
                        destination = destination,
                        onDestinationConsumed = { destination = null },
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        container.signerBridge.attach(launchSigner)
    }

    override fun onResume() {
        super.onResume()
        // Starting the background holder is only allowed while visible.
        lifecycleScope.launch { if (container.transfers.hasPendingWork()) container.scheduleTransfers() }
    }

    override fun onStop() {
        container.signerBridge.detach(launchSigner)
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent) {
        destination = when (intent.getStringExtra(EXTRA_OPEN)) {
            OPEN_TRANSFERS -> Destination.Transfers
            OPEN_ITEM -> intent.getLongExtra(EXTRA_ID, -1).takeIf { it >= 0 }?.let(Destination::Item)
            OPEN_COMPOSE -> intent.getStringExtra(EXTRA_SHA256)?.takeIf { it.matches(HASH) }?.let(Destination::Compose)
            else -> null
        }
        if (destination != null) return
        lifecycleScope.launch {
            val input = withContext(Dispatchers.IO) { Incoming.parse(applicationContext, intent) }
            if (input != null) incoming = input
        }
    }

    companion object {
        const val EXTRA_OPEN = "open"
        const val EXTRA_ID = "id"
        const val EXTRA_SHA256 = "sha256"
        const val OPEN_TRANSFERS = "transfers"
        const val OPEN_ITEM = "item"
        const val OPEN_COMPOSE = "compose"
        private val HASH = Regex("[0-9a-f]{64}")
    }
}
