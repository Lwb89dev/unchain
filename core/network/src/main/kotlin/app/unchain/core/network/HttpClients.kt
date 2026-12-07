package app.unchain.core.network

import app.unchain.core.common.UrlPolicy
import app.unchain.core.model.AppSettings
import app.unchain.core.model.ProxySettings
import app.unchain.core.model.ProxyType
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * The only source of HTTP clients in the app, so proxy and timeout settings cannot be bypassed
 * by one forgotten call site. Thumbnails, player, relays, Blossom and updates all come here.
 */
class HttpClients(private val settings: () -> AppSettings, private val userAgent: String) {

    private data class Key(val proxy: ProxySettings, val connect: Int, val read: Int)

    private class Clients(val trusted: OkHttpClient, val guarded: OkHttpClient)

    private val base = OkHttpClient()

    @Volatile
    private var cache: Pair<Key, Clients>? = null

    /** For hosts the user chose: configured servers and relays, pasted links. */
    fun trusted(): OkHttpClient = clients().trusted

    /**
     * For URLs that come from untrusted data (metadata, relay events, redirects): a request that
     * started on the public internet may never end up on the local network.
     */
    fun guarded(): OkHttpClient = clients().guarded

    private fun clients(): Clients {
        val current = settings()
        val key = Key(current.proxy, current.connectTimeoutSeconds, current.readTimeoutSeconds)
        cache?.let { (cachedKey, clients) -> if (cachedKey == key) return clients }
        return synchronized(this) {
            cache?.takeIf { it.first == key }?.second ?: build(key).also {
                // Connections opened under the old settings must not be reused.
                base.connectionPool.evictAll()
                cache = key to it
            }
        }
    }

    private fun build(key: Key): Clients {
        val trusted = base.newBuilder()
            .connectTimeout(key.connect.coerceIn(3, 120).toLong(), TimeUnit.SECONDS)
            .readTimeout(key.read.coerceIn(5, 600).toLong(), TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .pingInterval(30, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val request = chain.request()
                chain.proceed(
                    if (request.header("User-Agent") == null) request.newBuilder().header("User-Agent", userAgent).build() else request,
                )
            }
            .apply { applyProxy(key.proxy) }
            .build()
        val guarded = trusted.newBuilder()
            .addInterceptor(OriginTagger)
            .addNetworkInterceptor(PrivateNetworkGuard(proxied = key.proxy.enabled))
            .build()
        return Clients(trusted, guarded)
    }

    private fun OkHttpClient.Builder.applyProxy(proxy: ProxySettings) {
        if (!proxy.enabled) return
        val type = if (proxy.type == ProxyType.SOCKS5) Proxy.Type.SOCKS else Proxy.Type.HTTP
        // An explicit proxy means OkHttp never falls back to a direct connection.
        proxy(Proxy(type, InetSocketAddress.createUnresolved(proxy.host, proxy.port)))
        // Targets are resolved by the proxy. Any local lookup other than the proxy's own is a leak.
        dns(
            object : Dns {
                override fun lookup(hostname: String) =
                    if (hostname.equals(proxy.host, ignoreCase = true)) {
                        Dns.SYSTEM.lookup(hostname)
                    } else {
                        throw UnknownHostException("local DNS is disabled while a proxy is active")
                    }
            },
        )
    }

    private class Origin(val local: Boolean)

    private object OriginTagger : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            return chain.proceed(
                request.newBuilder().tag(Origin::class.java, Origin(UrlPolicy.isLocalHost(request.url.host))).build(),
            )
        }
    }

    private class PrivateNetworkGuard(private val proxied: Boolean) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val origin = request.tag(Origin::class.java)
            if (origin?.local != true) {
                val address = chain.connection()?.socket()?.inetAddress
                if (UrlPolicy.isLocalHost(request.url.host) ||
                    (!proxied && address != null && UrlPolicy.isPrivateAddress(address))
                ) {
                    throw IOException("refusing to follow a public link into the local network")
                }
            }
            return chain.proceed(request)
        }
    }
}

/**
 * Caps throughput. Call [consume] after moving bytes; it sleeps just long enough to stay under
 * the limit. Shared by all transfers so the limit is global.
 */
class Throttle(private val limitBytesPerSecond: () -> Long, private val clock: () -> Long = System::nanoTime) {
    private var windowStart = 0L
    private var windowBytes = 0L

    fun consume(bytes: Int) {
        val limit = limitBytesPerSecond()
        if (limit <= 0) return
        val sleepNanos = synchronized(this) {
            val now = clock()
            if (now - windowStart > 1_000_000_000L + windowBytes * 1_000_000_000L / limit) {
                windowStart = now
                windowBytes = 0
            }
            windowBytes += bytes
            windowStart + windowBytes * 1_000_000_000L / limit - now
        }
        if (sleepNanos > 1_000_000) Thread.sleep(sleepNanos / 1_000_000)
    }
}

/** Turns a byte counter into speed and ETA, smoothed over a few seconds. */
class SpeedMeter(private val clock: () -> Long = System::currentTimeMillis) {
    private val samples = ArrayDeque<Pair<Long, Long>>()

    fun update(bytes: Long): Long? {
        val now = clock()
        samples.addLast(now to bytes)
        while (samples.size > 2 && now - samples.first().first > 4_000) samples.removeFirst()
        val (time, start) = samples.first()
        return if (now - time < 500) null else ((bytes - start) * 1000 / (now - time)).coerceAtLeast(0)
    }
}
