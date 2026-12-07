package app.unchain.core.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import app.unchain.core.common.AppLog
import app.unchain.core.common.asUnchain
import app.unchain.core.model.AppServices
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** How screens reach the rest of the app. */
val LocalServices = staticCompositionLocalOf<AppServices> { error("AppServices not provided") }

val LocalSnackbar = staticCompositionLocalOf { SnackbarHostState() }

/** Runs user actions and turns failures into a message, in one place. */
class Actions(
    private val context: Context,
    private val snackbar: SnackbarHostState,
    private val scope: CoroutineScope,
) {
    fun run(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val failure = error.asUnchain()
                AppLog.w("UI", "action failed: ${failure.code} ${failure.message}")
                show(context.getString(errorLabel(failure.code)))
            }
        }
    }

    fun message(text: String) {
        scope.launch { show(text) }
    }

    fun message(text: String, action: String, onAction: () -> Unit) {
        scope.launch {
            val result = snackbar.showSnackbar(text, action, withDismissAction = true, duration = SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) onAction()
        }
    }

    private suspend fun show(text: String) {
        snackbar.currentSnackbarData?.dismiss()
        snackbar.showSnackbar(text)
    }
}

@Composable
fun rememberActions(): Actions {
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    return remember(context, snackbar, scope) { Actions(context, snackbar, scope) }
}

fun Context.copyToClipboard(text: String, sensitive: Boolean = false) {
    val clip = ClipData.newPlainText("Unchain", text)
    if (sensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
        clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    }
    getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}

fun Context.clipboardText(): String? =
    getSystemService(ClipboardManager::class.java).primaryClip
        ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()

fun Context.shareText(text: String) {
    val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    startActivity(Intent.createChooser(intent, null))
}

/** Shares a stored file; app-private paths are not handed out. */
fun Context.shareFile(location: String, mime: String) {
    if (!location.startsWith("content:")) {
        val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", java.io.File(location))
        return shareUri(uri, mime)
    }
    shareUri(Uri.parse(location), mime)
}

private fun Context.shareUri(uri: Uri, mime: String) {
    val intent = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    intent.clipData = ClipData.newRawUri(null, uri)
    startActivity(Intent.createChooser(intent, null))
}

/** Opens a web page in the user's browser; anything else is refused. */
fun Context.openWeb(url: String) {
    if (!url.startsWith("https://") && !url.startsWith("http://")) return
    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}
