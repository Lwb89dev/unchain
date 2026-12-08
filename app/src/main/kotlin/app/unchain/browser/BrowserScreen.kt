package app.unchain.browser

import android.graphics.Color
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.HistoryToggleOff
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material.icons.outlined.VpnLock
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.unchain.core.designsystem.extras
import app.unchain.core.ui.EmptyState
import app.unchain.core.ui.HeroCard
import app.unchain.core.ui.Hint
import app.unchain.core.ui.IconBadge
import app.unchain.core.ui.InfoRow
import app.unchain.core.ui.R
import app.unchain.core.ui.Screen
import app.unchain.core.ui.ScrollColumn
import app.unchain.core.ui.SearchField
import app.unchain.core.ui.SurfaceCard
import app.unchain.core.ui.TorPill
import app.unchain.core.ui.copyToClipboard
import app.unchain.core.ui.rememberActions

/** [query] is what was typed in the search bar on Home; it is run once. */
@Composable
fun BrowserScreen(query: String?, onQueryTaken: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val model: BrowserViewModel = viewModel(
        factory = viewModelFactory { initializer { BrowserViewModel(tor = { torSession(context) }) } },
    )
    val state by model.state.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    val hasRenderer = remember { WebView.getCurrentWebViewPackage() != null }
    val problem = if (hasRenderer) state.problem else TorProblem.UNAVAILABLE

    LaunchedEffect(query) {
        if (query != null) {
            model.setAddress(query)
            model.submit()
            onQueryTaken()
        }
    }

    BackHandler(enabled = problem == null && state.canGoBack, onBack = model::back)

    Screen(
        title = stringResource(R.string.browser_title),
        onBack = onBack,
        actions = {
            val status = stringResource(if (state.port != null) R.string.browser_connected else R.string.browser_connecting)
            TorPill(
                Modifier.padding(end = 12.dp).semantics { contentDescription = status },
                connected = state.port != null,
            )
        },
        bottomBar = { if (problem == null && state.canGoBack) BrowserBar(state, model) },
    ) { modifier ->
        Column(modifier) {
            if (problem != null) {
                TorFailed(problem, model::connect)
                return@Column
            }
            SearchField(
                value = state.address,
                onValueChange = model::setAddress,
                placeholder = stringResource(R.string.browser_input),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                onSearch = {
                    focusManager.clearFocus()
                    model.submit()
                },
                isError = state.invalidAddress,
            )
            if (state.invalidAddress) {
                Text(
                    stringResource(R.string.browser_invalid_address),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 32.dp),
                )
            }
            if (state.port == null) Connecting(state)
            if (state.port != null && state.loading) {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
            }
            val page = state.page
            when {
                state.failed -> EmptyState(Icons.Outlined.ErrorOutline, stringResource(R.string.browser_page_error)) {
                    RetryButton(model::reload)
                }
                page != null -> key(page) { OfflineReader(page, model::open) }
                state.target == null -> Introduction()
            }
        }
    }
}

@Composable
private fun Connecting(state: BrowserState) {
    SurfaceCard(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            IconBadge(Icons.Outlined.VpnLock)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.browser_connecting), style = MaterialTheme.typography.titleSmall)
                if (state.target != null) Hint(stringResource(R.string.browser_queued))
            }
            Text("${state.percent}%", style = MaterialTheme.typography.labelLarge)
        }
        LinearProgressIndicator(progress = { state.percent / 100f }, modifier = Modifier.fillMaxWidth().height(6.dp))
    }
}

@Composable
private fun TorFailed(problem: TorProblem, onRetry: () -> Unit) {
    if (problem == TorProblem.UNAVAILABLE) {
        EmptyState(Icons.Outlined.CloudOff, stringResource(R.string.browser_unavailable))
    } else {
        EmptyState(Icons.Outlined.CloudOff, stringResource(R.string.browser_connection_error)) { RetryButton(onRetry) }
    }
}

/** What this screen does and does not do, before the first search. */
@Composable
private fun Introduction() {
    ScrollColumn {
        HeroCard {
            InfoRow(
                Icons.Outlined.TravelExplore,
                "Brave Search",
                stringResource(R.string.browser_entry_hint),
            )
        }
        SurfaceCard {
            InfoRow(
                Icons.Outlined.VpnLock,
                stringResource(R.string.browser_private_title),
                stringResource(R.string.browser_private_text),
            )
            HorizontalDivider(color = MaterialTheme.extras.cardBorder)
            InfoRow(
                Icons.Outlined.HistoryToggleOff,
                stringResource(R.string.browser_history_title),
                stringResource(R.string.browser_history_text),
            )
            HorizontalDivider(color = MaterialTheme.extras.cardBorder)
            InfoRow(
                Icons.AutoMirrored.Outlined.MenuBook,
                stringResource(R.string.browser_reader_title),
                stringResource(R.string.browser_reader_text),
            )
        }
    }
}

@Composable
private fun BrowserBar(state: BrowserState, model: BrowserViewModel) {
    val context = LocalContext.current
    val actions = rememberActions()
    val copied = stringResource(R.string.copied)
    val link = state.target ?: state.page?.url
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.extras.cardBorder),
    ) {
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            IconButton(onClick = model::back) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.back))
            }
            IconButton(onClick = model::reload) {
                Icon(Icons.Outlined.Refresh, contentDescription = stringResource(R.string.browser_reload))
            }
            IconButton(
                onClick = {
                    link?.let(context::copyToClipboard)
                    actions.message(copied)
                },
                enabled = link != null,
            ) {
                Icon(Icons.Outlined.ContentCopy, contentDescription = stringResource(R.string.copy))
            }
            IconButton(onClick = model::newSearch) {
                Icon(Icons.Outlined.Search, contentDescription = stringResource(R.string.browser_new_search))
            }
        }
    }
}

@Composable
private fun OfflineReader(page: ReaderPage, onOpen: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val textColor = cssColor(colors.onBackground.toArgb())
    val mutedColor = cssColor(colors.onSurfaceVariant.toArgb())
    val linkColor = cssColor(colors.primary.toArgb())
    val cardColor = cssColor(colors.surfaceContainerLow.toArgb())
    val borderColor = cssColor(colors.outlineVariant.toArgb())
    var rendererFailed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    if (rendererFailed) {
        EmptyState(Icons.Outlined.ErrorOutline, stringResource(R.string.browser_page_error)) {
            RetryButton {
                retry++
                rendererFailed = false
            }
        }
        return
    }
    key(retry) {
        AndroidView(
            modifier = Modifier.fillMaxSize().clipToBounds(),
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
                                page.destination(request.url.toString())?.let {
                                    page.scrollY = view.scrollY
                                    onOpen(it)
                                }
                            }
                            return true
                        }

                        override fun onPageFinished(view: WebView, url: String?) {
                            // The height is known only once the content has been laid out.
                            if (page.scrollY > 0) view.postDelayed({ view.scrollTo(0, page.scrollY) }, 100)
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
                        body { color: $textColor; margin: 0; padding: 8px 16px 24px; font: 16px/1.5 system-ui, sans-serif; overflow-wrap: anywhere; }
                        a { color: $linkColor; text-decoration: none; }
                        a + a { margin-inline-start: 12px; }
                        h1 { font-size: 1.2em; } h2 { font-size: 1.1em; } h3 { font-size: 1.05em; margin: 0 0 2px; }
                        article { margin: 0 0 12px; padding: 12px 14px; border: 1px solid $borderColor; border-radius: 16px; background: $cardColor; }
                        cite { display: block; margin-bottom: 6px; font-size: .8em; font-style: normal; color: $mutedColor; }
                        pre { white-space: pre-wrap; }
                        table { display: block; overflow-x: auto; }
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
    FilledTonalButton(onClick = onClick) { Text(stringResource(R.string.retry)) }
}
