package app.unchain.engine.ytdlp

import java.util.UUID

/** One invocation of the Python side: lets it report progress and notice cancellation. */
class YtDlpCall(private val listener: (String) -> Unit = {}) {
    val id: String = UUID.randomUUID().toString()

    @Volatile
    private var cancelled = false

    fun isCancelled(): Boolean = cancelled

    /** One progress or post-processing event, as JSON. */
    fun onEvent(json: String) = listener(json)

    fun markCancelled() {
        cancelled = true
    }
}

/**
 * The boundary to the embedded Python interpreter. Everything crosses it as data — a URL and a
 * JSON object of options — never as a command line.
 *
 * Both [extract] and [download] block, and answer `{"ok": …}` or `{"error": "message"}`.
 */
interface YtDlpBridge {
    fun extract(url: String, options: String, call: YtDlpCall): String
    fun download(url: String, options: String, call: YtDlpCall): String

    /** Kills the helper processes (ffmpeg, JavaScript runtime) started by a call. */
    fun cancel(callId: String)

    fun version(): String
}
