package app.unchain

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import app.unchain.feature.home.IncomingInput

/**
 * Turns what another app sent us into input for the home screen. Everything here is untrusted:
 * only links as text and other apps' `content:` URIs get through, never paths or options.
 */
object Incoming {
    private const val MAX_TEXT = 256 * 1024
    private const val MAX_FILES = 100

    private fun Intent.stream(): Uri? =
        if (Build.VERSION.SDK_INT >= 33) {
            getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelableExtra(Intent.EXTRA_STREAM)
        }

    private fun Intent.streams(): List<Uri> =
        if (Build.VERSION.SDK_INT >= 33) {
            getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
        }.orEmpty().filterNotNull()

    private fun Context.foreign(uri: Uri): Boolean =
        uri.scheme == "content" && !uri.authority.orEmpty().substringAfterLast('@').startsWith(packageName)

    private fun Context.readList(uri: Uri): String? = runCatching {
        contentResolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(MAX_TEXT)
            var size = 0
            while (size < buffer.size) {
                val read = input.read(buffer, size, buffer.size - size)
                if (read < 0) break
                size += read
            }
            buffer.decodeToString(0, size)
        }
    }.getOrNull()

    /** May read a shared file: call off the main thread. */
    fun parse(context: Context, intent: Intent): IncomingInput? {
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
        val text = runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.take(MAX_TEXT) }.getOrNull()
        return runCatching {
            when (intent.action) {
                Intent.ACTION_SEND -> {
                    val stream = intent.stream()?.takeIf { context.foreign(it) }
                    when {
                        stream == null -> text?.let { IncomingInput(text = it) }
                        intent.type?.startsWith("text/") == true -> context.readList(stream)?.let { IncomingInput(text = it) }
                        else -> IncomingInput(files = listOf(stream.toString()))
                    }
                }
                Intent.ACTION_SEND_MULTIPLE -> {
                    val files = intent.streams().filter { context.foreign(it) }.take(MAX_FILES).map { it.toString() }
                    if (files.isNotEmpty()) IncomingInput(files = files) else text?.let { IncomingInput(text = it) }
                }
                Intent.ACTION_VIEW -> intent.dataString
                    ?.takeIf { it.substringBefore(':').lowercase() in setOf("http", "https", "blossom", "nostr") }
                    ?.let { IncomingInput(text = it.take(MAX_TEXT)) }
                else -> null
            }
        }.getOrNull()
    }
}
