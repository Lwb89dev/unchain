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
import kotlinx.coroutines.withTimeoutOrNull

private val sessionLock = Mutex()

/** Keeps the Outkast-derived client and its loopback SOCKS port alive for the browsing session. */
internal fun torPorts(context: Context): Flow<Int> = flow {
    sessionLock.withLock {
        val stateDir = context.noBackupFilesDir.resolve("arti")
        if (ArtiNative.nativeInitialize(stateDir.absolutePath) != 0) {
            throw IOException("Could not initialize embedded Tor")
        }
        try {
            val port = ArtiNative.nativeStartSocks(0)
            if (port !in 1..65535) throw IOException("Could not start embedded Tor's SOCKS listener")
            val ready = withTimeoutOrNull(120_000L) {
                var status = ArtiNative.nativeIsBootstrapped()
                while (status == 0) {
                    delay(400)
                    status = ArtiNative.nativeIsBootstrapped()
                }
                status == 1
            }
            if (ready != true) throw IOException("Embedded Tor did not bootstrap")
            emit(port)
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
    @JvmStatic external fun nativeDestroy(): Int
}
