package app.unchain.core.database

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.documentfile.provider.DocumentFile
import app.unchain.core.common.AppLog
import app.unchain.core.common.ErrorCode
import app.unchain.core.common.FileNames
import app.unchain.core.common.UnchainException
import app.unchain.core.common.asUnchain
import app.unchain.core.model.AppSettings
import app.unchain.core.model.StorageRepository
import app.unchain.core.model.StoredFile
import app.unchain.protocol.blossom.BlobSource
import app.unchain.protocol.blossom.FileBlobSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * Working files stay private to the app. Finished files go where other apps can see them —
 * MediaStore, or a folder the user picked — without any broad storage permission.
 */
class AndroidStorage(
    context: Context,
    private val folderName: String,
    private val settings: () -> AppSettings,
) : StorageRepository {
    private val context = context.applicationContext
    private val work = File(context.filesDir, "work")
    private val thumbnails = File(context.filesDir, "thumbnails")
    private val subtitles = File(context.filesDir, "subtitles")

    override fun workDir(taskId: Long): File = File(work, taskId.toString()).apply { mkdirs() }

    override fun clearWorkDir(taskId: Long) {
        File(work, taskId.toString()).deleteRecursively()
    }

    private fun requireHash(sha256: String) = require(sha256.length == 64 && sha256.all { it in '0'..'9' || it in 'a'..'f' })

    override fun thumbnailFile(sha256: String): File {
        requireHash(sha256)
        thumbnails.mkdirs()
        return File(thumbnails, "$sha256.jpg")
    }

    override fun subtitleDir(sha256: String): File {
        requireHash(sha256)
        return File(subtitles, sha256)
    }

    override fun freeSpace(): Long = runCatching { StatFs(context.filesDir.path).availableBytes }.getOrDefault(Long.MAX_VALUE)

    override fun workSize(): Long = work.walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    override suspend fun export(file: File, fileName: String, mime: String): StoredFile = withContext(Dispatchers.IO) {
        val safe = FileNames.sanitize(fileName.substringBeforeLast('.'), file.extension.ifEmpty { fileName.substringAfterLast('.', "bin") })
        try {
            val tree = settings().saveTreeUri
            when {
                tree != null -> toTree(file, safe, mime, Uri.parse(tree))
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> toMediaStore(file, safe, mime)
                else -> toAppFolder(file, safe, mime)
            }
        } catch (error: UnchainException) {
            throw error
        } catch (error: java.io.IOException) {
            throw error.asUnchain()
        } catch (error: SecurityException) {
            throw UnchainException(ErrorCode.FILE_MISSING, "the chosen folder is no longer accessible", error)
        }
    }

    private suspend fun copy(source: File, output: OutputStream) = withContext(Dispatchers.IO) {
        source.inputStream().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                output.write(buffer, 0, read)
            }
        }
    }

    private suspend fun toTree(file: File, fileName: String, mime: String, tree: Uri): StoredFile {
        val folder = DocumentFile.fromTreeUri(context, tree)?.takeIf { it.canWrite() }
            ?: throw UnchainException(ErrorCode.FILE_MISSING, "the chosen folder is no longer accessible")
        val document = folder.createFile(mime, fileName)
            ?: throw UnchainException(ErrorCode.FILE_MISSING, "could not create the file in the chosen folder")
        try {
            context.contentResolver.openOutputStream(document.uri, "w")!!.use { copy(file, it) }
        } catch (error: Throwable) {
            document.delete()
            throw error
        }
        return StoredFile(document.uri.toString(), document.name ?: fileName)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private suspend fun toMediaStore(file: File, fileName: String, mime: String): StoredFile {
        val resolver = context.contentResolver
        val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
        val primary = when {
            mime.startsWith("video/") -> MediaStore.Video.Media.getContentUri(volume) to Environment.DIRECTORY_MOVIES
            mime.startsWith("audio/") -> MediaStore.Audio.Media.getContentUri(volume) to Environment.DIRECTORY_MUSIC
            else -> MediaStore.Downloads.getContentUri(volume) to Environment.DIRECTORY_DOWNLOADS
        }
        val fallback = MediaStore.Downloads.getContentUri(volume) to Environment.DIRECTORY_DOWNLOADS

        fun insert(target: Pair<Uri, String>): Uri? = runCatching {
            resolver.insert(
                target.first,
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "${target.second}/$folderName")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                },
            )
        }.onFailure { AppLog.w("Storage", "MediaStore refused $mime: ${it.message}") }.getOrNull()

        // Some formats are not accepted by the audio or video collections.
        val uri = insert(primary) ?: insert(fallback)
            ?: throw UnchainException(ErrorCode.PROCESSING_FAILED, "the system media store refused the file")
        try {
            resolver.openOutputStream(uri, "w")!!.use { copy(file, it) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (error: Throwable) {
            resolver.delete(uri, null, null)
            throw error
        }
        val name = resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
        return StoredFile(uri.toString(), name ?: fileName)
    }

    /** Before Android 10 there is no permission-free shared collection to write to. */
    private suspend fun toAppFolder(file: File, fileName: String, mime: String): StoredFile {
        val type = if (mime.startsWith("audio/")) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES
        val folder = (context.getExternalFilesDir(type) ?: File(context.filesDir, "media")).apply { mkdirs() }
        var target = File(folder, fileName)
        var index = 1
        while (target.exists()) {
            target = File(folder, "${fileName.substringBeforeLast('.')} (${index++}).${fileName.substringAfterLast('.')}")
        }
        try {
            target.outputStream().use { copy(file, it) }
        } catch (error: Throwable) {
            target.delete()
            throw error
        }
        return StoredFile(target.absolutePath, target.name)
    }

    override fun source(location: String): BlobSource? {
        if (!location.startsWith("content:")) return File(location).takeIf { it.isFile }?.let(::FileBlobSource)
        val uri = Uri.parse(location)
        // Never let a content URI lead back into this app's own providers.
        if (uri.authority.orEmpty().startsWith(context.packageName)) return null
        val size = runCatching { context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } }.getOrNull()
        if (size == null || size < 0) return null
        val resolver = context.contentResolver
        return object : BlobSource {
            override val length: Long = size
            override fun open(): InputStream = resolver.openInputStream(uri) ?: throw java.io.IOException("file is gone")
        }
    }

    override suspend fun delete(location: String): Boolean = withContext(Dispatchers.IO) {
        if (!location.startsWith("content:")) {
            val file = File(location)
            return@withContext !file.exists() || file.delete()
        }
        val uri = Uri.parse(location)
        runCatching {
            if (DocumentsContract.isDocumentUri(context, uri)) {
                DocumentsContract.deleteDocument(context.contentResolver, uri)
            } else {
                context.contentResolver.delete(uri, null, null) > 0
            }
        }.onFailure { AppLog.w("Storage", "could not delete: ${it.message}") }.getOrDefault(false)
    }
}
