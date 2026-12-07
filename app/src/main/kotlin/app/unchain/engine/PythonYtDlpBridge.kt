package app.unchain.engine

import android.content.Context
import android.system.Os
import app.unchain.core.common.AppLog
import app.unchain.engine.ytdlp.YtDlpBridge
import app.unchain.engine.ytdlp.YtDlpCall
import app.unchain.engine.ytdlp.YtDlpEnvironment
import com.chaquo.python.PyException
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.File

/**
 * Where yt-dlp finds its helpers. The executables live in the native library directory, the only
 * place Android allows running code from; the links give them the names yt-dlp looks for.
 */
fun prepareEnvironment(context: Context): YtDlpEnvironment {
    val native = context.applicationInfo.nativeLibraryDir
    val bin = File(context.noBackupFilesDir, "bin").apply { mkdirs() }
    for ((name, library) in listOf("ffmpeg" to "libffmpeg.so", "ffprobe" to "libffprobe.so")) {
        val link = File(bin, name)
        // The target moves when the app is updated.
        link.delete()
        runCatching { Os.symlink("$native/$library", link.path) }
            .onFailure { AppLog.e("Engine", "cannot link $name", it) }
    }
    return YtDlpEnvironment(bin, File(native, "libqjs.so"), File(context.cacheDir, "yt-dlp"))
}

/** yt-dlp running in the embedded CPython interpreter. Python starts on first use. */
class PythonYtDlpBridge(
    private val context: Context,
    /** An installed engine update, or null for the bundled one. */
    private val activeArchive: () -> File?,
    private val discardBrokenUpdate: () -> Unit,
) : YtDlpBridge {

    private val module: PyObject by lazy {
        if (!Python.isStarted()) Python.start(AndroidPlatform(context))
        val module = Python.getInstance().getModule("unchain_ytdlp")
        val libraries = context.applicationInfo.nativeLibraryDir
        try {
            module.callAttr("configure", activeArchive()?.absolutePath, libraries)
        } catch (error: PyException) {
            AppLog.e("Engine", "the installed update does not load, using the bundled engine", error)
            discardBrokenUpdate()
            module.callAttr("configure", null, libraries)
        }
        module
    }

    override fun extract(url: String, options: String, call: YtDlpCall): String =
        module.callAttr("extract", url, options, call).toString()

    override fun download(url: String, options: String, call: YtDlpCall): String =
        module.callAttr("download", url, options, call).toString()

    override fun cancel(callId: String) {
        module.callAttr("cancel", callId)
    }

    override fun version(): String = module.callAttr("version").toString()

    fun environment(): String = module.callAttr("environment").toString()

    /** Throws when the archive cannot be imported. */
    fun use(archive: File?): String = module.callAttr("use_archive", archive?.absolutePath).toString()
}
