package app.unchain.browser

import android.graphics.Color
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.unchain.R
import app.unchain.core.ui.Hint
import app.unchain.core.ui.R as Strings
import app.unchain.core.ui.Screen
import app.unchain.core.ui.SectionHeader
import app.unchain.core.ui.SurfaceCard
import java.io.IOException
import kotlinx.coroutines.CancellationException

@Composable
fun BrowserScreen(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var attempt by remember { mutableIntStateOf(0) }
    var port by remember { mutableStateOf<Int?>(null) }
    var message by remember { mutableIntStateOf(R.string.browser_connecting) }
    LaunchedEffect(context, attempt) {
        if (WebView.getCurrentWebViewPackage() == null) {
            message = R.string.browser_unavailable
            return@LaunchedEffect
        }
        message = R.string.browser_connecting
        try {
            torPorts(context).collect { port = it }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: LinkageError) {
            message = R.string.browser_unavailable
        } catch (_: Exception) {
            message = R.string.browser_connection_error
        } finally {
            port = null
        }
    }

    Screen(title = stringResource(R.string.browser_title), onBack = onBack) { modifier ->
        val connectedPort = port
        if (connectedPort != null) {
            BrowserSession(connectedPort, modifier)
        } else {
            Column(modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(message))
                if (message == R.string.browser_connecting) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (message == R.string.browser_connection_error) RetryButton { attempt++ }
            }
        }
    }
}

@Composable
private fun BrowserSession(port: Int, modifier: Modifier) {
    val focusManager = LocalFocusManager.current
    val client = remember(port) { browserClient(port) }
    DisposableEffect(client) {
        onDispose {
            client.dispatcher.cancelAll()
            client.connectionPool.evictAll()
        }
    }

    // Keep the address, query and history out of saved instance state.
    var address by remember { mutableStateOf("") }
    var request by remember { mutableStateOf<PageRequest?>(null) }
    var history by remember { mutableStateOf<List<ReaderPage>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf(false) }
    var invalidAddress by remember { mutableStateOf(false) }
    val page = history.lastOrNull()

    fun open(url: String) {
        focusManager.clearFocus()
        address = url
        request = PageRequest(url)
        invalidAddress = false
        loadError = false
        loading = true
    }

    fun submit() {
        val target = browserAddress(address)
        if (target == null) invalidAddress = true else open(target)
    }

    LaunchedEffect(request) {
        val target = request ?: return@LaunchedEffect
        try {
            val loaded = client.readPage(target.url)
            if (request === target) {
                history = (history + loaded).takeLast(10)
                if (address == target.url) address = loaded.url
            }
        } catch (_: IOException) {
            if (request === target) loadError = true
        } catch (_: IllegalArgumentException) {
            if (request === target) loadError = true
        } finally {
            if (request === target) loading = false
        }
    }

    BackHandler(enabled = history.isNotEmpty()) {
        if (loading || loadError) {
            request = null
            loading = false
            loadError = false
        } else {
            history = history.dropLast(1)
        }
        address = history.lastOrNull()?.url.orEmpty()
        invalidAddress = false
    }

    Column(modifier.imePadding()) {
        OutlinedTextField(
            value = address,
            onValueChange = {
                address = it
                invalidAddress = false
            },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            label = { Text(stringResource(R.string.browser_input)) },
            singleLine = true,
            isError = invalidAddress,
            supportingText = if (invalidAddress) {
                { Text(stringResource(R.string.browser_invalid_address)) }
            } else null,
            trailingIcon = {
                IconButton(onClick = ::submit, enabled = address.isNotBlank()) {
                    Icon(Icons.Outlined.Search, contentDescription = stringResource(Strings.string.search))
                }
            },
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { if (address.isNotBlank()) submit() }),
        )
        Hint(stringResource(R.string.browser_connected), Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (loadError) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.browser_page_error))
                RetryButton { request?.url?.let(::open) }
            }
        }
        if (page == null) {
            SurfaceCard(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                SectionHeader("Brave Search", icon = Icons.Outlined.Search)
                Hint(stringResource(R.string.browser_privacy))
            }
        } else if (!loading && !loadError) {
            key(page) { OfflineReader(page, ::open) }
        }
    }
}

private class PageRequest(val url: String)

@Composable
private fun OfflineReader(page: ReaderPage, onOpen: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val textColor = cssColor(colors.onBackground.toArgb())
    val linkColor = cssColor(colors.primary.toArgb())
    var rendererFailed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    if (rendererFailed) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.browser_page_error))
            RetryButton {
                retry++
                rendererFailed = false
            }
        }
        return
    }
    key(retry) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                WebView(context).apply {
                    settings.blockNetworkLoads = true
                    settings.javaScriptEnabled = false
                    settings.domStorageEnabled = false
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.safeBrowsingEnabled = false
                    setBackgroundColor(Color.TRANSPARENT)
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            if (request.isForMainFrame && request.hasGesture()) {
                                page.destination(request.url.toString())?.let(onOpen)
                            }
                            return true
                        }

                        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                            if (request.isForMainFrame) rendererFailed = true
                        }

                        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                            rendererFailed = true
                            return true
                        }
                    }
                    loadDataWithBaseURL(
                        READER_ORIGIN,
                        """
                        <!doctype html><meta name="viewport" content="width=device-width, initial-scale=1">
                        <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'">
                        <style>
                        body { color: $textColor; padding: 8px; font: 16px/1.5 system-ui, sans-serif; overflow-wrap: anywhere; }
                        a { color: $linkColor; }
                        article { margin: 0 0 1.25em; }
                        pre { white-space: pre-wrap; }
                        </style>
                        ${page.body}
                        """.trimIndent(),
                        "text/html", "UTF-8", null,
                    )
                }
            },
            onRelease = { it.destroy() },
        )
    }
}

private fun cssColor(argb: Int): String = "#${(argb and 0xffffff).toString(16).padStart(6, '0')}"

@Composable
private fun RetryButton(onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick) { Text(stringResource(Strings.string.retry)) }
}
