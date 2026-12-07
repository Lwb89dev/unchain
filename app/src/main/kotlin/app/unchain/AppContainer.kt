package app.unchain

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import app.unchain.background.AndroidTransferScheduler
import app.unchain.background.DeviceConditions
import app.unchain.background.TransferNotifications
import app.unchain.core.database.AndroidStorage
import app.unchain.core.database.DataStoreActiveAccount
import app.unchain.core.database.DataStoreSettingsRepository
import app.unchain.core.database.RoomAccountRepository
import app.unchain.core.database.RoomBlobRepository
import app.unchain.core.database.RoomLibraryRepository
import app.unchain.core.database.RoomPublicationStore
import app.unchain.core.database.RoomTaskStore
import app.unchain.core.database.openDatabase
import app.unchain.core.model.AppServices
import app.unchain.core.model.EngineKind
import app.unchain.core.model.TaskState
import app.unchain.core.network.HttpClients
import app.unchain.core.network.Throttle
import app.unchain.core.security.KeystoreSecretStore
import app.unchain.engine.AppEngineManager
import app.unchain.engine.PythonYtDlpBridge
import app.unchain.engine.downloader.BlossomDownloadEngine
import app.unchain.engine.downloader.DefaultBlossomManager
import app.unchain.engine.downloader.DefaultPublicationManager
import app.unchain.engine.downloader.DirectHttpDownloadEngine
import app.unchain.engine.downloader.ExtractorRouter
import app.unchain.engine.downloader.ImportedFile
import app.unchain.engine.downloader.LocalFileImportEngine
import app.unchain.engine.downloader.NostrSourceResolver
import app.unchain.engine.downloader.PipelineTransferManager
import app.unchain.engine.downloader.UploadCoordinator
import app.unchain.engine.ffmpeg.FfmpegTranscoder
import app.unchain.engine.ffmpeg.NativeTools
import app.unchain.engine.prepareEnvironment
import app.unchain.engine.ytdlp.ManifestDownloadEngine
import app.unchain.engine.ytdlp.YtDlpDownloadEngine
import app.unchain.engine.ytdlp.YtDlpOptions
import app.unchain.engine.ytdlp.YtDlpRunner
import app.unchain.engine.ytdlp.update.EngineUpdater
import app.unchain.protocol.blossom.DefaultBlossomServers
import app.unchain.protocol.blossom.HttpBlossomClient
import app.unchain.protocol.nostr.DefaultRelays
import app.unchain.protocol.nostr.relay.OkHttpRelayClient
import app.unchain.protocol.signer.DefaultLoginService
import app.unchain.protocol.signer.DefaultSignerProvider
import app.unchain.protocol.signer.SignerActivityBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File

/** The whole object graph, wired by hand. Screens only see [AppServices]. */
class AppContainer(private val application: Application) : AppServices {

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val appName = application.getString(R.string.app_name)

    private val database = openDatabase(application)
    override val settings = DataStoreSettingsRepository(application)
    private val secrets = KeystoreSecretStore(application, "${application.packageName}.secrets")
    override val accounts = RoomAccountRepository(database, DataStoreActiveAccount(application)) { account -> login.forget(account) }
    override val library = RoomLibraryRepository(database)
    override val blobs = RoomBlobRepository(database)
    override val publications = RoomPublicationStore(database)
    private val tasks = RoomTaskStore(database)

    val clients = HttpClients({ settings.settings.value }, "$appName/${BuildConfig.VERSION_NAME}")
    private val relays = OkHttpRelayClient { clients.trusted() }
    private val blossomClient = HttpBlossomClient { clients.trusted() }
    private val throttle = Throttle({ settings.settings.value.bandwidthLimitKbps * 1024L })

    val signerBridge = SignerActivityBridge()
    val signers = DefaultSignerProvider(application, accounts, secrets, relays, signerBridge)
    override val login: DefaultLoginService = DefaultLoginService(
        application, accounts, secrets, relays, signers, signerBridge,
        { clients.guarded() }, appName, BuildConfig.SOURCE_URL, scope,
    )

    override val storage = AndroidStorage(application, appName) { settings.settings.value }
    private val tools = NativeTools.from(application.applicationInfo.nativeLibraryDir)
    private val transcoder = FfmpegTranscoder(application, tools)

    private val updater = EngineUpdater(clients, File(application.noBackupFilesDir, "engine"), { BuildConfig.YTDLP_VERSION })
    private val bridge = PythonYtDlpBridge(
        application,
        activeArchive = { updater.activeArchive() },
        discardBrokenUpdate = { updater.rollback() },
    )
    private val environment = prepareEnvironment(application)

    private val ytDlp = YtDlpDownloadEngine(YtDlpRunner(bridge), YtDlpOptions({ settings.settings.value }, environment))

    private val uploader = UploadCoordinator(blossomClient, signers, throttle)

    private val blossomDownloads = BlossomDownloadEngine(clients, throttle) { uri ->
        // The author's published servers first, then our own.
        uri.authors.take(3).flatMap { runCatching { blossom.publishedServers(it) }.getOrNull().orEmpty() } +
            accounts.servers(accounts.active.value?.pubkey.orEmpty())
    }

    override val extractor = ExtractorRouter(
        mapOf(
            EngineKind.YTDLP to ytDlp,
            EngineKind.DIRECT_HTTP to DirectHttpDownloadEngine(clients, throttle),
            EngineKind.HLS to ManifestDownloadEngine(EngineKind.HLS, clients, ytDlp),
            EngineKind.DASH to ManifestDownloadEngine(EngineKind.DASH, clients, ytDlp),
            EngineKind.BLOSSOM to blossomDownloads,
            EngineKind.LOCAL_FILE to LocalFileImportEngine(::openImport),
        ),
        NostrSourceResolver(relays) {
            accounts.relays(accounts.active.value?.pubkey.orEmpty()).filter { it.read }.map { it.url }
                .ifEmpty { DefaultRelays.BOOTSTRAP }
        },
    )

    private val scheduler = AndroidTransferScheduler(application) { settings.settings.value }
    val conditions = DeviceConditions(application, settings.settings, scope)
    val notifications = TransferNotifications(application)

    override val transfers: PipelineTransferManager = PipelineTransferManager(
        tasks, extractor, transcoder, uploader, storage, library, blobs, accounts, settings,
        conditions, scope,
        onWorkAvailable = { scheduler.schedule() },
    )

    override val publisher = DefaultPublicationManager(signers, relays, publications)

    override val blossom: DefaultBlossomManager = DefaultBlossomManager(
        blossomClient, signers, blobs, accounts, library, storage, uploader, blossomDownloads, relays,
    ) { File(application.cacheDir, "mirror") }

    override val engine = AppEngineManager(
        updater, bridge, settings, tools, environment.jsRuntime,
        bundled = BuildConfig.YTDLP_VERSION,
        busy = { transfers.active.value > 0 },
    )

    private fun openImport(location: String): ImportedFile? {
        val uri = Uri.parse(location)
        // Only other apps' content: never our own providers or anything on the file system.
        if (uri.scheme != "content" || uri.authority.orEmpty().startsWith(application.packageName)) return null
        val source = storage.source(location) ?: return null
        val name = runCatching {
            application.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull()
        return ImportedFile(name ?: "file", source)
    }

    /**
     * Settings and accounts are read before anything else can run: no request may leave the
     * device before the user's proxy is known. Both are a few kilobytes.
     */
    fun start() {
        runBlocking(Dispatchers.IO) {
            settings.load()
            accounts.load()
            // Ensure every identity starts with verified free public Blossom servers ready to use.
            (listOf("") + accounts.accounts.value.map { it.pubkey }).forEach { owner ->
                if (accounts.servers(owner).isEmpty()) {
                    accounts.setServers(owner, DefaultBlossomServers.FREE)
                }
            }
        }
        notifications.createChannels()
        notifications.watch(scope, transfers.tasks, signerBridge)
        scope.launch { transfers.recover() }
    }

    fun scheduleTransfers() = scheduler.schedule()

    suspend fun pauseAll() {
        transfers.tasks.first()
            .filter { it.state.isRunning || it.state == TaskState.PENDING }
            // Queued ones first, so pausing a running task does not start the next.
            .sortedBy { it.state.isRunning }
            .forEach { transfers.pause(it.id) }
    }
}
