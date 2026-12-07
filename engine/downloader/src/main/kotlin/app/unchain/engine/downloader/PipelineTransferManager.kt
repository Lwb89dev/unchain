package app.unchain.engine.downloader

import app.unchain.core.common.AppLog
import app.unchain.core.common.ErrorCode
import app.unchain.core.common.FileNames
import app.unchain.core.common.MimeTypes
import app.unchain.core.common.Sha256
import app.unchain.core.common.UnchainException
import app.unchain.core.common.UrlPolicy
import app.unchain.core.common.asUnchain
import app.unchain.core.model.AccountRepository
import app.unchain.core.model.Analysis
import app.unchain.core.model.AudioAction
import app.unchain.core.model.BlobCopy
import app.unchain.core.model.BlobRepository
import app.unchain.core.model.EngineKind
import app.unchain.core.model.EnginePhase
import app.unchain.core.model.EngineProgress
import app.unchain.core.model.EngineRequest
import app.unchain.core.model.LibraryRepository
import app.unchain.core.model.MediaInfo
import app.unchain.core.model.MediaItem
import app.unchain.core.model.MediaKind
import app.unchain.core.model.PipelineMode
import app.unchain.core.model.SettingsRepository
import app.unchain.core.model.StorageRepository
import app.unchain.core.model.TaskState
import app.unchain.core.model.TaskStore
import app.unchain.core.model.TranscodingEngine
import app.unchain.core.model.TransferManager
import app.unchain.core.model.TransferProgress
import app.unchain.core.model.TransferRequest
import app.unchain.core.model.TransferTask
import app.unchain.core.model.VideoAction
import app.unchain.protocol.blossom.BlobSource
import app.unchain.protocol.blossom.FileBlobSource
import app.unchain.protocol.nostr.NostrJson
import app.unchain.protocol.nostr.nowSeconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Whether the user's network and battery rules currently allow transfers. */
interface TransferConditions {
    val allowed: StateFlow<Boolean>
}

/**
 * Runs the queue: download, process, hash, store, sign, upload, verify. Each step records its
 * result in the task, so a retry, a pause or a killed process resumes after the last finished
 * step — a failed upload never means downloading again.
 */
class PipelineTransferManager(
    private val store: TaskStore,
    private val router: ExtractorRouter,
    private val transcoder: TranscodingEngine,
    private val uploader: UploadCoordinator,
    private val storage: StorageRepository,
    private val library: LibraryRepository,
    private val blobs: BlobRepository,
    private val accounts: AccountRepository,
    private val settings: SettingsRepository,
    private val conditions: TransferConditions,
    private val scope: CoroutineScope,
    /** Asks the system to keep the process alive while there is work. */
    private val onWorkAvailable: () -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
) : TransferManager {

    private class Running(val job: Job) {
        @Volatile
        var stopAs: TaskState? = null
    }

    private val running = ConcurrentHashMap<Long, Running>()
    private val pumpLock = Mutex()
    private var wakeUp: Job? = null

    private val liveProgress = MutableStateFlow<Map<Long, TransferProgress>>(emptyMap())
    override val progress: StateFlow<Map<Long, TransferProgress>> = liveProgress.asStateFlow()
    override val tasks: Flow<List<TransferTask>> get() = store.observe()

    private val activeCount = MutableStateFlow(0)

    /** Number of tasks being executed right now. */
    val active: StateFlow<Int> = activeCount.asStateFlow()

    /** Call once at process start. Interrupted tasks go back to the queue with their checkpoints. */
    suspend fun recover() {
        store.all().filter { it.state.isRunning && !running.containsKey(it.id) }.forEach { task ->
            store.update(task.id) { it.copy(state = TaskState.PENDING) }
        }
        scope.launch {
            conditions.allowed.drop(1).collectLatest { allowed ->
                if (allowed) {
                    pump()
                } else {
                    running.values.forEach { it.stopAs = TaskState.PENDING; it.job.cancel() }
                }
            }
        }
        if (hasPendingWork()) onWorkAvailable()
        pump()
    }

    /** True while something is running or waiting for its turn (including a scheduled retry). */
    suspend fun hasPendingWork(): Boolean = running.isNotEmpty() || store.all().any { it.state == TaskState.PENDING }

    override suspend fun enqueue(requests: List<TransferRequest>): List<Long> {
        val prepared = requests.take(UrlPolicy.MAX_BATCH).map { prepare(it) }
        val ids = prepared.map { store.insert(it) }
        if (ids.isNotEmpty()) {
            onWorkAvailable()
            pump()
        }
        return ids
    }

    private suspend fun prepare(request: TransferRequest): TransferTask {
        val current = settings.settings.value
        val item = request.mediaId?.let { library.get(it) ?: throw UnchainException(ErrorCode.FILE_MISSING) }
        val engine = request.info?.engine
            ?: if (item != null) EngineKind.LOCAL_FILE else router.classify(request.url)
        val url = when {
            item != null -> request.url
            // Local files only come from the system picker or the share sheet, which analyze
            // them first. A "content:" string that merely looks like a link is refused.
            request.info?.engine == EngineKind.LOCAL_FILE && request.info?.sourceUrl == request.url &&
                request.url.startsWith("content:") -> request.url
            else -> UrlPolicy.accept(request.url) ?: throw UnchainException(ErrorCode.INVALID_URL)
        }
        var owner: String? = null
        var servers = emptyList<String>()
        if (request.mode.uploads) {
            owner = accounts.active.value?.pubkey ?: throw UnchainException(ErrorCode.NOT_LOGGED_IN)
            servers = request.servers.ifEmpty { accounts.servers(owner) }.mapNotNull(UrlPolicy::normalizeServer).distinct()
            if (servers.isEmpty()) throw UnchainException(ErrorCode.NO_SERVER)
        }
        return TransferTask(
            url = url,
            engine = engine,
            mode = request.mode,
            options = request.options,
            title = item?.title ?: request.info?.title,
            thumbnailUrl = request.info?.thumbnailUrl,
            info = request.info,
            ownerPubkey = owner,
            servers = servers,
            uploadPolicy = request.uploadPolicy ?: current.uploadPolicy,
            mediaId = item?.id,
            sha256 = item?.sha256,
            mime = item?.mime,
            createdAt = clock(),
            updatedAt = clock(),
        )
    }

    override suspend fun pause(id: Long) = stop(id, TaskState.PAUSED)

    override suspend fun cancel(id: Long) = stop(id, TaskState.CANCELLED)

    private suspend fun stop(id: Long, state: TaskState) {
        val current = running[id]
        if (current != null) {
            current.stopAs = state
            current.job.cancelAndJoin()
        } else {
            val task = store.update(id) {
                if (it.state == TaskState.COMPLETED || it.state == TaskState.CANCELLED) it else it.copy(state = state, nextAttemptAt = null)
            }
            if (task?.state == TaskState.CANCELLED) storage.clearWorkDir(id)
        }
        pump()
    }

    override suspend fun resume(id: Long) {
        store.update(id) { if (it.state == TaskState.PAUSED) it.copy(state = TaskState.PENDING, errorCode = null, errorDetail = null) else it }
        onWorkAvailable()
        pump()
    }

    override suspend fun retry(id: Long) {
        if (running.containsKey(id)) return
        store.update(id) { task ->
            if (task.state != TaskState.FAILED && task.state != TaskState.CANCELLED && task.state != TaskState.PENDING) return@update task
            // A file that could not be processed may be a bad download: fetch it again.
            val redo = task.errorCode == ErrorCode.PROCESSING_FAILED || task.state == TaskState.CANCELLED
            task.copy(
                state = TaskState.PENDING,
                attempts = 0,
                nextAttemptAt = null,
                errorCode = null,
                errorDetail = null,
                downloadedPath = if (redo) null else task.downloadedPath,
                outputPath = if (redo) null else task.outputPath,
            )
        }
        onWorkAvailable()
        pump()
    }

    override suspend fun setPriority(id: Long, priority: Int) {
        store.update(id) { it.copy(priority = priority) }
        pump()
    }

    override suspend fun remove(id: Long) {
        running[id]?.let {
            it.stopAs = TaskState.CANCELLED
            it.job.cancelAndJoin()
        }
        store.delete(id)
        storage.clearWorkDir(id)
        pump()
    }

    override suspend fun clearFinished() {
        store.all().filter { it.state.isFinished }.forEach {
            store.delete(it.id)
            storage.clearWorkDir(it.id)
        }
    }

    /** Starts as many queued tasks as the rules allow, highest priority first. */
    suspend fun pump(): Unit = pumpLock.withLock {
        if (!conditions.allowed.value) return@withLock
        val now = clock()
        val free = settings.settings.value.concurrentTransfers.coerceIn(1, 6) - running.size
        val pending = store.all().filter { it.state == TaskState.PENDING && !running.containsKey(it.id) }
        if (free > 0) {
            pending.filter { (it.nextAttemptAt ?: 0) <= now }
                .sortedWith(compareByDescending<TransferTask> { it.priority }.thenBy { it.createdAt }.thenBy { it.id })
                .take(free)
                .forEach { start(it.id) }
        }
        val next = pending.mapNotNull { it.nextAttemptAt }.filter { it > now }.minOrNull()
        wakeUp?.cancel()
        if (next != null) {
            wakeUp = scope.launch {
                delay(next - now)
                scope.launch { pump() }
            }
        }
    }

    @OptIn(DelicateCoroutinesApi::class)
    private fun start(id: Long) {
        // Registered before the body runs, so pause and cancel can always find it. ATOMIC makes
        // sure the body (and so its cleanup) runs even if cancelled before being dispatched.
        val registered = CompletableDeferred<Running>()
        val job = scope.launch(Dispatchers.IO, start = CoroutineStart.ATOMIC) {
            val entry = withContext(NonCancellable) { registered.await() }
            try {
                run(id, entry)
            } finally {
                running.remove(id)
                activeCount.value = running.size
                liveProgress.update { it - id }
                scope.launch { pump() }
            }
        }
        val entry = Running(job)
        running[id] = entry
        activeCount.value = running.size
        registered.complete(entry)
    }

    private suspend fun run(id: Long, entry: Running) {
        try {
            currentCoroutineContext().ensureActive()
            execute(store.get(id) ?: return)
        } catch (error: Throwable) {
            // Cancelling closes sockets and kills processes, which surfaces as all sorts of
            // errors: what matters is whether this job was cancelled, not what was thrown.
            val cancelled = !currentCoroutineContext().isActive
            withContext(NonCancellable) {
                if (cancelled) interrupted(id, entry.stopAs ?: TaskState.PENDING) else fail(id, error.asUnchain())
            }
            if (error is CancellationException) throw error
        }
    }

    private suspend fun interrupted(id: Long, state: TaskState) {
        val task = store.update(id) {
            // Too late to stop something that already finished.
            if (it.state == TaskState.COMPLETED) it else it.copy(state = state, updatedAt = clock())
        }
        if (task?.state == TaskState.CANCELLED) storage.clearWorkDir(id)
    }

    private suspend fun fail(id: Long, error: UnchainException) {
        AppLog.w("Pipeline", "task $id failed with ${error.code}: ${error.message}")
        val current = settings.settings.value
        store.update(id) { task ->
            val attempts = task.attempts + 1
            val retry = current.autoRetry && error.code.retryable && attempts < current.maxAttempts
            task.copy(
                state = if (retry) TaskState.PENDING else TaskState.FAILED,
                attempts = attempts,
                nextAttemptAt = if (retry) {
                    clock() + (error.retryAfterSeconds?.coerceIn(1, 3_600)?.times(1_000) ?: backoff(attempts))
                } else {
                    null
                },
                errorCode = error.code,
                errorDetail = error.message,
                updatedAt = clock(),
            )
        }
    }

    private fun backoff(attempt: Int): Long = longArrayOf(15_000, 60_000, 300_000, 900_000)[(attempt - 1).coerceIn(0, 3)]

    private suspend fun execute(initial: TransferTask) {
        var task = initial
        val workDir = storage.workDir(task.id)

        suspend fun save(change: (TransferTask) -> TransferTask) {
            task = store.update(task.id) { change(it).copy(updatedAt = clock()) }
                ?: throw CancellationException("task removed")
        }

        suspend fun enter(state: TaskState) {
            liveProgress.update { it - task.id }
            if (task.state != state) save { it.copy(state = state, errorCode = null, errorDetail = null, nextAttemptAt = null) }
        }

        // A task that uploads an existing library file starts at the upload step.
        if (task.mediaId == null && !isUploadOnlyCheckpoint(task)) {
            if (task.downloadedPath?.let { File(it).isFile } != true && task.outputPath?.let { File(it).isFile } != true) {
                enter(TaskState.EXTRACTING)
                val info = task.info ?: single(router.analyze(task.url))
                save { it.copy(info = info, engine = info.engine, title = it.title ?: info.title, thumbnailUrl = info.thumbnailUrl, outputPath = null, sha256 = null) }
                download(task, info, workDir) { change -> save(change) }
            }
            if (task.outputPath?.let { File(it).isFile } != true) {
                process(task, workDir, { enter(it) }, { change -> save(change) })
            }
            val output = File(task.outputPath!!)
            if (task.sha256 == null) {
                enter(TaskState.HASHING)
                val total = output.length()
                val context = currentCoroutineContext()
                var last = 0L
                val digest = Sha256.of(output) { done ->
                    context.ensureActive()
                    if (done - last > 8L shl 20 || done == total) {
                        last = done
                        publishProgress(task.id, TransferProgress(done, total, fraction = fraction(done, total)))
                    }
                }
                save { it.copy(sha256 = digest.hex, mime = MimeTypes.sniff(output), bytesDone = digest.size, bytesTotal = digest.size) }
            }
            val blurhash = ensureThumbnail(task, output)
            if (task.mode != PipelineMode.BLOSSOM_ONLY) {
                keepSubtitles(task)
                val mediaId = addToLibrary(task, output, blurhash)
                save { it.copy(mediaId = mediaId) }
            }
        }

        if (task.mode.uploads) upload(task, { enter(it) }, { change -> save(change) })

        liveProgress.update { it - task.id }
        save { it.copy(state = TaskState.COMPLETED, nextAttemptAt = null, errorCode = null, attempts = 0) }
        storage.clearWorkDir(task.id)
        if (!settings.settings.value.keepHistory && task.mode != PipelineMode.DOWNLOAD_AND_PUBLISH) store.delete(task.id)
    }

    private fun isUploadOnlyCheckpoint(task: TransferTask): Boolean =
        task.sha256 != null && task.outputPath != null && File(task.outputPath!!).isFile

    private fun single(analysis: Analysis): MediaInfo = when (analysis) {
        is Analysis.Single -> analysis.info
        is Analysis.Playlist -> throw UnchainException(ErrorCode.UNSUPPORTED_URL, "this link is a playlist: choose its entries")
    }

    private suspend fun download(
        task: TransferTask,
        info: MediaInfo,
        workDir: File,
        save: suspend ((TransferTask) -> TransferTask) -> Unit,
    ) {
        if (info.isLive) throw UnchainException(ErrorCode.UNSUPPORTED_URL, "live streams cannot be downloaded")
        val expected = info.formats.mapNotNull { it.size ?: it.approximateSize }.maxOrNull()
        if (expected != null && info.engine == EngineKind.DIRECT_HTTP && expected + SPACE_MARGIN > storage.freeSpace()) {
            throw UnchainException(ErrorCode.STORAGE_FULL)
        }
        if (storage.freeSpace() < SPACE_MARGIN) throw UnchainException(ErrorCode.STORAGE_FULL)

        save { it.copy(state = TaskState.DOWNLOADING) }
        var merging = false
        val result = router.engine(info.engine).download(
            EngineRequest(info.sourceUrl, task.options, workDir, info),
        ) { progress: EngineProgress ->
            if (progress.phase == EnginePhase.MERGING && !merging) {
                merging = true
                runBlocking { save { it.copy(state = TaskState.MERGING) } }
            }
            publishProgress(
                task.id,
                TransferProgress(progress.bytesDone, progress.bytesTotal, progress.bytesPerSecond, progress.etaSeconds, progress.fraction),
            )
        }
        if (!result.file.isFile || result.file.length() == 0L) {
            throw UnchainException(ErrorCode.EXTRACTOR_FAILED, "the engine produced no file")
        }
        // The thumbnail the engine saved is kept for audio files, which have no frame to extract.
        result.thumbnail?.takeIf { it.isFile }?.let { it.copyTo(File(workDir, SOURCE_THUMBNAIL), overwrite = true) }
        save {
            it.copy(
                downloadedPath = result.file.absolutePath,
                info = result.info.copy(engine = info.engine),
                title = result.info.title,
                bytesDone = result.file.length(),
                bytesTotal = result.file.length(),
            )
        }
    }

    private suspend fun process(
        task: TransferTask,
        workDir: File,
        enter: suspend (TaskState) -> Unit,
        save: suspend ((TransferTask) -> TransferTask) -> Unit,
    ) {
        val input = File(task.downloadedPath!!)
        val probe = transcoder.probe(input)
        if (probe.video == null && probe.audio == null) {
            throw UnchainException(ErrorCode.PROCESSING_FAILED, "the file has no audio or video")
        }
        val subtitles = subtitleFiles(workDir)
        val cover = File(workDir, SOURCE_THUMBNAIL).takeIf { it.isFile }
        val plan = ProcessingPlanner.plan(input, probe, task.options, task.info, subtitles, cover)
        if (plan == null) {
            save { it.copy(outputPath = input.absolutePath) }
            return
        }
        if (input.length() + SPACE_MARGIN > storage.freeSpace()) throw UnchainException(ErrorCode.STORAGE_FULL)
        val encoding = plan.video is VideoAction.Transcode || plan.audio is AudioAction.Encode
        enter(if (encoding) TaskState.TRANSCODING else TaskState.MERGING)
        val output = transcoder.process(input, plan, workDir) { done ->
            publishProgress(task.id, TransferProgress(fraction = done))
        }
        save { it.copy(outputPath = output.absolutePath, sha256 = null) }
    }

    private fun subtitleFiles(directory: File): List<File> =
        directory.listFiles { file -> file.extension.lowercase() in setOf("vtt", "srt", "ass") }.orEmpty().sortedBy { it.name }

    /** Subtitles the user asked for but did not want inside the file stay next to the library entry. */
    private fun keepSubtitles(task: TransferTask) {
        if (task.options.embedSubtitles) return
        val files = subtitleFiles(storage.workDir(task.id))
        if (files.isEmpty()) return
        val target = storage.subtitleDir(task.sha256!!).apply { mkdirs() }
        files.forEach { it.copyTo(File(target, it.name), overwrite = true) }
    }

    /** Makes sure there is a picture for the file and returns its blurhash when one was computed. */
    private suspend fun ensureThumbnail(task: TransferTask, output: File): String? {
        val target = storage.thumbnailFile(task.sha256!!)
        val frame = runCatching { transcoder.thumbnail(output, target) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrNull()
        if (frame == null && !target.isFile) {
            File(storage.workDir(task.id), SOURCE_THUMBNAIL).takeIf { it.isFile }?.copyTo(target, overwrite = true)
        }
        return frame?.blurhash
    }

    private suspend fun addToLibrary(task: TransferTask, output: File, blurhash: String?): Long {
        val sha256 = task.sha256!!
        // Same bytes already in the library: do not keep two copies.
        library.findByHash(sha256)?.let { existing ->
            if (storage.source(existing.location) != null) return existing.id
            library.remove(existing.id)
        }
        val info = task.info
        val probe = transcoder.probe(output)
        val title = task.title ?: info?.title ?: output.nameWithoutExtension
        val mime = task.mime ?: MimeTypes.sniff(output)
        val size = output.length()
        val stored = storage.export(output, FileNames.sanitize(title, output.extension), mime)
        val thumbnail = storage.thumbnailFile(sha256).takeIf { it.isFile }
        return library.add(
            MediaItem(
                kind = if (probe.video != null && mime.startsWith("video/")) MediaKind.VIDEO else MediaKind.AUDIO,
                title = title,
                originalTitle = info?.title ?: title,
                description = info?.description,
                author = info?.author,
                platform = info?.platform,
                sourceUrl = info?.webpageUrl ?: info?.sourceUrl ?: task.url,
                originalId = info?.id,
                license = info?.license,
                originalMetadata = info?.let { NostrJson.encodeToString(MediaInfo.serializer(), it) },
                publishedAt = info?.publishedAt,
                acquiredAt = nowSeconds(),
                durationSeconds = probe.durationSeconds ?: info?.durationSeconds,
                width = probe.video?.displayWidth,
                height = probe.video?.displayHeight,
                size = size,
                mime = mime,
                sha256 = sha256,
                location = stored.location,
                fileName = stored.fileName,
                thumbnailPath = thumbnail?.absolutePath,
                blurhash = blurhash,
            ),
        )
    }

    private suspend fun upload(
        task: TransferTask,
        enter: suspend (TaskState) -> Unit,
        save: suspend ((TransferTask) -> TransferTask) -> Unit,
    ) {
        val owner = task.ownerPubkey ?: throw UnchainException(ErrorCode.NOT_LOGGED_IN)
        if (accounts.accounts.value.none { it.pubkey == owner }) {
            throw UnchainException(ErrorCode.NOT_LOGGED_IN, "the account that created this upload was removed")
        }
        val item = task.mediaId?.let { library.get(it) }
        val source: BlobSource = item?.let { storage.source(it.location) }
            ?: task.outputPath?.let(::File)?.takeIf { it.isFile }?.let(::FileBlobSource)
            ?: throw UnchainException(ErrorCode.FILE_MISSING)
        val mime = task.mime ?: item?.mime ?: "application/octet-stream"
        val extension = MimeTypes.extensionFor(mime) ?: "bin"
        val fileName = item?.fileName ?: FileNames.sanitize(task.title, extension)
        val speed = app.unchain.core.network.SpeedMeter()
        var lastReport = 0L

        val outcome = uploader.upload(
            UploadRequest(
                sha256 = task.sha256!!,
                source = source,
                mime = mime,
                fileName = fileName,
                ownerPubkey = owner,
                servers = task.servers,
                policy = task.uploadPolicy,
                done = task.uploadedServers.toSet(),
            ),
            object : UploadListener {
                override suspend fun onState(state: TaskState, server: String) = enter(state)

                override fun onProgress(sent: Long, total: Long) {
                    val now = clock()
                    if (now - lastReport < 300 && sent != total) return
                    lastReport = now
                    val rate = speed.update(sent)
                    publishProgress(
                        task.id,
                        TransferProgress(sent, total, rate, rate?.takeIf { it > 0 }?.let { (total - sent) / it }, fraction(sent, total)),
                    )
                }

                override suspend fun onCopy(copy: BlobCopy) {
                    blobs.save(copy)
                    save {
                        it.copy(
                            uploadedServers = (it.uploadedServers + copy.server).distinct(),
                            resultUrl = if (it.resultUrl == null || copy.server == it.servers.firstOrNull()) copy.url else it.resultUrl,
                        )
                    }
                }
            },
        )
        if (outcome.failures.isNotEmpty()) {
            val note = outcome.failures.entries.joinToString("; ") { "${UrlPolicy.hostOf(it.key)}: ${it.value.code}" }
            save { it.copy(errorDetail = note) }
        }
    }

    private fun fraction(done: Long, total: Long): Float? = if (total > 0) (done.toDouble() / total).toFloat() else null

    private fun publishProgress(id: Long, value: TransferProgress) {
        if (running.containsKey(id)) liveProgress.update { it + (id to value) }
    }

    private companion object {
        const val SPACE_MARGIN = 100L * 1024 * 1024
        const val SOURCE_THUMBNAIL = "source-thumbnail.jpg"
    }
}
