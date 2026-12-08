package app.unchain.browser

import android.content.Context
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource

private val sessionLock = Mutex()
private val BOOTSTRAP_TIMEOUT = 2.minutes

/** Where the session stands: [port] is set once Tor can carry traffic. */
internal data class TorStatus(val percent: Int, val port: Int? = null)

/** Keeps the Outkast-derived client and its loopback SOCKS port alive for the browsing session. */
internal fun torSession(context: Context): Flow<TorStatus> = flow {
    sessionLock.withLock {
        val stateDir = context.noBackupFilesDir.resolve("arti")
        if (ArtiNative.nativeInitialize(stateDir.absolutePath) != 0) {
            throw IOException("Could not initialize embedded Tor")
        }
        try {
            val port = ArtiNative.nativeStartSocks(0)
            if (port !in 1..65535) throw IOException("Could not start embedded Tor's SOCKS listener")
            val deadline = TimeSource.Monotonic.markNow() + BOOTSTRAP_TIMEOUT
            var status = ArtiNative.nativeIsBootstrapped()
            while (status == 0 && deadline.hasNotPassedNow()) {
                emit(TorStatus(ArtiNative.nativeBootstrapProgress().coerceIn(0, 1000) / 10))
                delay(400)
                status = ArtiNative.nativeIsBootstrapped()
            }
            if (status != 1) throw IOException("Embedded Tor did not bootstrap")
            emit(TorStatus(100, port))
            awaitCancellation()
        } finally {
            withContext(NonCancellable) { ArtiNative.nativeDestroy() }
        }
    }
}.flowOn(Dispatchers.IO)

internal object ArtiNative {
    init {
        System.loadLibrary("nostr_arti")
    }

    @JvmStatic external fun nativeInitialize(dataDir: String): Int
    @JvmStatic external fun nativeStartSocks(port: Int): Int
    @JvmStatic external fun nativeIsBootstrapped(): Int
    @JvmStatic external fun nativeBootstrapProgress(): Int
    @JvmStatic external fun nativeDestroy(): Int
}
