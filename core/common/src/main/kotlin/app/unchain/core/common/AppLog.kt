package app.unchain.core.common

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The only logger in the app. Lines are redacted and kept in a bounded in-memory buffer that
 * the user can read or export from Settings; nothing is ever sent anywhere.
 */
object AppLog {
    enum class Level { DEBUG, INFO, WARN, ERROR }

    private const val CAPACITY = 800
    private val TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())
    private val buffer = ArrayDeque<String>(CAPACITY)

    /** Installed by the Android app to mirror lines to logcat in debug builds. */
    @Volatile
    var sink: ((Level, String, String) -> Unit)? = null

    fun d(tag: String, message: String) = log(Level.DEBUG, tag, message)
    fun i(tag: String, message: String) = log(Level.INFO, tag, message)
    fun w(tag: String, message: String, error: Throwable? = null) = log(Level.WARN, tag, message.withCause(error))
    fun e(tag: String, message: String, error: Throwable? = null) = log(Level.ERROR, tag, message.withCause(error))

    private fun String.withCause(error: Throwable?): String =
        if (error == null) this else "$this: ${error.javaClass.simpleName}: ${error.message}"

    private fun log(level: Level, tag: String, message: String) {
        val safe = Redactor.redact(message).take(2_000)
        synchronized(buffer) {
            if (buffer.size >= CAPACITY) buffer.removeFirst()
            buffer.addLast("${TIME.format(Instant.now())} ${level.name.first()}/$tag: $safe")
        }
        sink?.invoke(level, tag, safe)
    }

    fun snapshot(): List<String> = synchronized(buffer) { buffer.toList() }

    fun clear() = synchronized(buffer) { buffer.clear() }
}
