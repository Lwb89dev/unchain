package app.unchain

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import app.unchain.browser.BrowserScreen
import app.unchain.core.common.UrlPolicy
import app.unchain.core.model.PipelineMode
import app.unchain.core.model.TaskState
import app.unchain.core.ui.ConfirmDialog
import app.unchain.core.ui.R as Strings
import app.unchain.core.ui.openWeb
import app.unchain.feature.blossom.BlossomScreen
import app.unchain.feature.blossom.ServersScreen
import app.unchain.feature.home.HomeScreen
import app.unchain.feature.home.IncomingInput
import app.unchain.feature.library.ItemScreen
import app.unchain.feature.library.LibraryScreen
import app.unchain.feature.onboarding.AccountsScreen
import app.unchain.feature.onboarding.LoginScreen
import app.unchain.feature.player.PlayerActivity
import app.unchain.feature.publish.ComposerScreen
import app.unchain.feature.settings.AboutPage
import app.unchain.feature.settings.AppearancePage
import app.unchain.feature.settings.DownloadsPage
import app.unchain.feature.settings.EnginePage
import app.unchain.feature.settings.LogsPage
import app.unchain.feature.settings.NetworkPage
import app.unchain.feature.settings.PrivacyPage
import app.unchain.feature.settings.RelaysPage
import app.unchain.feature.settings.SettingsPage
import app.unchain.feature.settings.SettingsScreen
import app.unchain.feature.settings.StoragePage
import app.unchain.feature.transfers.TransfersScreen

private enum class Tab(
    val route: String,
    val label: Int,
    val icon: ImageVector,
    val selectedIcon: ImageVector,
) {
    HOME("home", Strings.string.nav_home, Icons.Outlined.Home, Icons.Filled.Home),
    TRANSFERS("transfers", Strings.string.nav_transfers, Icons.Outlined.SwapVert, Icons.Filled.SwapVert),
    LIBRARY("library", Strings.string.nav_library, Icons.Outlined.VideoLibrary, Icons.Filled.VideoLibrary),
    BLOSSOM("blossom", Strings.string.nav_blossom, Icons.Outlined.Cloud, Icons.Filled.Cloud),
    SETTINGS("settings", Strings.string.nav_settings, Icons.Outlined.Settings, Icons.Filled.Settings),
}

@Composable
fun AppNavigation(
    container: AppContainer,
    incoming: IncomingInput?,
    onIncomingConsumed: () -> Unit,
    destination: Destination?,
    onDestinationConsumed: () -> Unit,
) {
    val navigation = rememberNavController()
    val context = LocalContext.current
    val entry by navigation.currentBackStackEntryAsState()
    var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
    LaunchedEffect(entry) {
        Tab.entries.firstOrNull { it.route == entry?.destination?.route }?.let { tab = it }
    }

    fun open(target: Tab) {
        // Tapping the current tab goes back to its first screen.
        if (target == tab) {
            navigation.popBackStack(target.route, inclusive = false)
            return
        }
        navigation.navigate(target.route) {
            popUpTo(navigation.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    // Held in memory only: a navigation argument would be written to the saved instance state.
    var webSearch by remember { mutableStateOf<String?>(null) }

    fun item(id: Long) = navigation.navigate("item/$id")
    fun compose(sha256: String) = navigation.navigate("compose/$sha256") { launchSingleTop = true }
    fun page(page: SettingsPage) = navigation.navigate("settings/${page.name}")
    val accounts = { page(SettingsPage.ACCOUNTS) }
    val servers = { page(SettingsPage.SERVERS) }
    val back: () -> Unit = { navigation.popBackStack() }

    LaunchedEffect(incoming) { if (incoming != null && entry?.destination?.route != Tab.HOME.route) open(Tab.HOME) }
    LaunchedEffect(destination) {
        when (destination) {
            null -> return@LaunchedEffect
            Destination.Transfers -> open(Tab.TRANSFERS)
            is Destination.Item -> item(destination.id)
            is Destination.Compose -> compose(destination.sha256)
        }
        onDestinationConsumed()
    }

    val tasks by container.transfers.tasks.collectAsStateWithLifecycle(initialValue = emptyList())
    val activeTransfers = remember(tasks) { tasks.count { !it.state.isFinished } }
    val failedTransfers = remember(tasks) { tasks.count { it.state == TaskState.FAILED } }

    NavigationSuiteScaffold(
        containerColor = MaterialTheme.colorScheme.background,
        navigationSuiteItems = {
            Tab.entries.forEach { target ->
                val selected = tab == target
                item(
                    selected = selected,
                    onClick = { open(target) },
                    icon = {
                        val iconVector = if (selected) target.selectedIcon else target.icon
                        if (target == Tab.TRANSFERS && (activeTransfers > 0 || failedTransfers > 0)) {
                            BadgedBox(
                                badge = {
                                    if (activeTransfers > 0) {
                                        Badge(containerColor = MaterialTheme.colorScheme.primary) {
                                            Text(if (activeTransfers > 99) "99+" else activeTransfers.toString())
                                        }
                                    } else {
                                        Badge(containerColor = MaterialTheme.colorScheme.error)
                                    }
                                },
                            ) {
                                Icon(iconVector, contentDescription = null)
                            }
                        } else {
                            Icon(iconVector, contentDescription = null)
                        }
                    },
                    // Some languages have long words: shrink them rather than cut them.
                    label = {
                        Text(
                            stringResource(target.label),
                            maxLines = 1,
                            softWrap = false,
                            autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = 12.sp, stepSize = 0.5.sp),
                        )
                    },
                )
            }
        },
    ) {
        NavHost(
            navController = navigation,
            startDestination = Tab.HOME.route,
            enterTransition = { fadeIn(animationSpec = tween(180)) },
            exitTransition = { fadeOut(animationSpec = tween(140)) },
            popEnterTransition = { fadeIn(animationSpec = tween(180)) },
            popExitTransition = { fadeOut(animationSpec = tween(140)) },
        ) {
            composable(Tab.HOME.route) {
                HomeScreen(
                    incoming = incoming,
                    onIncomingConsumed = onIncomingConsumed,
                    onOpenAccounts = accounts,
                    onOpenServers = servers,
                    onOpenTransfers = { open(Tab.TRANSFERS) },
                    onOpenItem = ::item,
                    onOpenAppearance = { page(SettingsPage.APPEARANCE) },
                    onSearchWeb = {
                        webSearch = it
                        navigation.navigate("browser") { launchSingleTop = true }
                    },
                )
            }
            composable("browser") {
                BrowserScreen(query = webSearch, onQueryTaken = { webSearch = null }, onBack = back)
            }
            composable(Tab.TRANSFERS.route) { TransfersScreen(onOpenItem = ::item, onCompose = ::compose) }
            composable(Tab.LIBRARY.route) { LibraryScreen(onOpenItem = ::item) }
            composable(Tab.BLOSSOM.route) {
                BlossomScreen(
                    onOpenServers = servers,
                    onOpenAccounts = accounts,
                    onPlay = { context.startActivity(PlayerActivity.forBlob(context, it)) },
                    onCompose = ::compose,
                )
            }
            composable(Tab.SETTINGS.route) { SettingsScreen(versionName = BuildConfig.VERSION_NAME, onOpen = ::page) }
            composable("item/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType })) { backStack ->
                ItemScreen(
                    id = backStack.arguments?.getLong("id") ?: 0,
                    onBack = back,
                    onPlay = { context.startActivity(PlayerActivity.forItem(context, it)) },
                    onCompose = ::compose,
                    onOpenAccounts = accounts,
                    onOpenServers = servers,
                )
            }
            composable("compose/{sha256}") { backStack ->
                ComposerScreen(sha256 = backStack.arguments?.getString("sha256").orEmpty(), onBack = back)
            }
            composable("login") { LoginScreen(onBack = back, onDone = back) }
            composable("settings/{page}") { backStack ->
                when (SettingsPage.entries.firstOrNull { it.name == backStack.arguments?.getString("page") }) {
                    SettingsPage.ACCOUNTS -> AccountsScreen(onBack = back, onAddAccount = { navigation.navigate("login") })
                    SettingsPage.RELAYS -> RelaysPage(back)
                    SettingsPage.SERVERS -> ServersScreen(back)
                    SettingsPage.DOWNLOADS -> DownloadsPage(back)
                    SettingsPage.STORAGE -> StoragePage(back)
                    SettingsPage.NETWORK -> NetworkPage(back)
                    SettingsPage.PRIVACY -> PrivacyPage(back)
                    SettingsPage.ENGINE -> EnginePage(back)
                    SettingsPage.APPEARANCE -> AppearancePage(back)
                    SettingsPage.LOGS -> LogsPage(back)
                    SettingsPage.ABOUT, null -> AboutPage(BuildConfig.VERSION_NAME, BuildConfig.SOURCE_URL, back)
                }
            }
        }
    }

    ComposerPrompt(container, ::compose)
    SignerApprovalDialog(container)
    Permissions(container, incoming)
}

/** "Download and publish" opens the composer when the upload is done. It never publishes by itself. */
@Composable
private fun ComposerPrompt(container: AppContainer, onCompose: (String) -> Unit) {
    val owner = LocalLifecycleOwner.current
    val waiting = remember { mutableSetOf<Long>() }
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            container.transfers.tasks.collect { tasks ->
                tasks.filter { it.mode == PipelineMode.DOWNLOAD_AND_PUBLISH }.forEach { task ->
                    val sha256 = task.sha256
                    if (task.state != TaskState.COMPLETED) {
                        waiting.add(task.id)
                    } else if (waiting.remove(task.id) && sha256 != null) {
                        onCompose(sha256)
                    }
                }
            }
        }
    }
}

/** Some remote signers ask for approval on a web page. */
@Composable
private fun SignerApprovalDialog(container: AppContainer) {
    val context = LocalContext.current
    var url by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { container.signers.authorizationUrls.collect { url = it } }
    url?.let { address ->
        ConfirmDialog(
            title = stringResource(Strings.string.approval_required),
            text = address,
            confirm = stringResource(Strings.string.open_approval_page),
            onConfirm = { context.openWeb(address) },
            onDismiss = { url = null },
        )
    }
}

private const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

private fun isOnLocalNetwork(address: String): Boolean {
    val host = UrlPolicy.hostOf(address)?.removeSurrounding("[", "]") ?: return false
    // The device itself (Orbot, for example) is not covered by the permission.
    if (host == "localhost" || host == "::1" || host.startsWith("127.")) return false
    return UrlPolicy.isLocalHost(host)
}

/** Asked only when they start to matter. */
@Composable
private fun Permissions(container: AppContainer, incoming: IncomingInput?) {
    val context = LocalContext.current
    fun missing(permission: String) = ContextCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    val tasks by container.transfers.tasks.collectAsStateWithLifecycle(initialValue = emptyList())
    val busy = tasks.any { !it.state.isFinished }
    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(busy) {
        if (busy && !asked && Build.VERSION.SDK_INT >= 33 && missing(Manifest.permission.POST_NOTIFICATIONS)) {
            asked = true
            request.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val account by container.accounts.active.collectAsStateWithLifecycle()
    val owner = account?.pubkey.orEmpty()
    val servers by remember(owner) { container.accounts.observeServers(owner) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val relays by remember(owner) { container.accounts.observeRelays(owner) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val proxy = settings.proxy.url
    val local = (servers + relays.map { it.url } + listOfNotNull(proxy) + UrlPolicy.extract(incoming?.text.orEmpty()))
        .any(::isOnLocalNetwork)
    LaunchedEffect(local) {
        if (local && Build.VERSION.SDK_INT >= 37 && missing(LOCAL_NETWORK)) request.launch(LOCAL_NETWORK)
    }
}
