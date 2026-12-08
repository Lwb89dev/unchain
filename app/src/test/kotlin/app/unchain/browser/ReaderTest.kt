package app.unchain.browser

import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderTest {
    @Test
    fun searchUsesBraveOnionAndPreservesTheQuery() {
        val url = checkNotNull(browserAddress("caffè & Tor")).toHttpUrl()
        assertTrue(isBraveSearch(url.toString()))
        assertTrue(url.host.endsWith(".onion"))
        assertEquals("/search", url.encodedPath)
        assertEquals("caffè & Tor", url.queryParameter("q"))
        assertEquals("https://example.org/a", browserAddress("example.org/a"))
        assertEquals("http://example.onion/", browserAddress("http://example.onion"))
        assertNull(browserAddress("file:///etc/hosts"))
        assertNull(browserAddress("https://user:password@example.org"))
    }

    @Test
    fun rendererGetsOnlyOfflineMarkupAndVirtualLinks() {
        val page = renderPage(
            """
            <title>Example &amp; test</title>
            <link rel="dns-prefetch" href="//dns.example.org">
            <img src="https://images.example.org/pixel" onerror="alert(1)">
            <iframe src="https://frames.example.org/"></iframe>
            <script>fetch('https://scripts.example.org/')</script>
            <meta http-equiv="refresh" content="0;url=https://redirect.example.org/">
            <a href="javascript:alert(1)" ping="https://ping.example.org/">Script link</a>
            <a href="/result">Read result</a>
            """.trimIndent(),
            "https://example.org/search",
        )
        assertTrue(page.body.contains("<h1>Example &amp; test</h1>"))
        assertTrue(page.body.contains("href=\"${READER_ORIGIN}link/0\""))
        assertFalse(page.body.contains("example.org"))
        assertFalse(page.body.contains("javascript:"))
        assertEquals("https://example.org/result", page.destination("${READER_ORIGIN}link/0"))
        assertNull(page.destination("${READER_ORIGIN}link/1"))
        assertNull(page.destination("https://example.org/result"))
    }

    @Test
    fun searchResultsBecomeATitleAnAddressAndASnippet() {
        val search = checkNotNull(browserAddress("tor video"))
        val page = renderPage(
            """
            <title>tor video - Brave Search</title>
            <main id="search-page"><div id="infobox-snippet">Side panel</div><div data-type="web">
              <a href="https://example.org/a"><div>Example site</div><cite>example.org</cite><div class="title">A title</div></a>
              <div>A snippet</div>
              <div class="deep-links"><a href="https://example.org/b">Shortcut</a></div>
            </div></main>
            """.trimIndent(),
            search,
        )
        val html = page.body.replace(Regex(">\\s+<"), "><")
        assertTrue(html, html.contains(Regex("<h3><a href=\"[^\"]+link/0\"[^>]*>A title</a></h3><cite>example.org</cite>")))
        assertTrue(html.contains("A snippet"))
        assertFalse(html.contains("Example site"))
        assertFalse(html.contains("Shortcut"))
        assertFalse(html.contains("Side panel"))
        assertFalse(html.contains("<h1>"))
        assertEquals("https://example.org/a", page.destination("${READER_ORIGIN}link/0"))
    }

    @Test
    fun siteMenusAreFoldedAway() {
        val page = renderPage("<nav><a href='/docs'>Docs</a></nav><p>Text</p>", "https://example.org/")
        assertTrue(page.body.contains(Regex("<details>\\s*<summary>\\s*≡\\s*</summary>")))
        assertEquals("https://example.org/docs", page.destination("${READER_ORIGIN}link/0"))
    }

    @Test
    fun onlyBraveResultLinksCarryAReferer() {
        val results = checkNotNull(browserAddress("tor"))
        val outbound = results.substringBefore("/search?") + "/go/v1/token"
        assertEquals(results, refererFor(outbound, results))
        assertNull(refererFor("https://example.org/go/v1/token", results))
        assertNull(refererFor(outbound, "https://example.org/"))
        assertNull(refererFor(outbound, null))
    }

    @Test
    fun theAddressFieldShowsTheSearchedWords() {
        assertEquals("caffè & Tor", displayAddress(checkNotNull(browserAddress("caffè & Tor"))))
        assertEquals("https://example.org/?q=x", displayAddress("https://example.org/?q=x"))
    }

    @Test
    fun socksReceivesTheUnresolvedHostname() {
        val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        ServerSocket(0, 1, loopback).use { server ->
            server.soTimeout = 5_000
            val exchange = FutureTask {
                server.accept().use { socket ->
                    socket.soTimeout = 5_000
                    val input = DataInputStream(socket.getInputStream())
                    val output = socket.getOutputStream()
                    assertEquals(5, input.readUnsignedByte())
                    assertTrue(0.toByte() in input.readNBytes(input.readUnsignedByte()))
                    output.write(byteArrayOf(5, 0))
                    output.flush()
                    assertEquals(listOf(5, 1, 0, 3), input.readNBytes(4).map(Byte::toInt))
                    val hostname = input.readNBytes(input.readUnsignedByte()).decodeToString()
                    assertEquals(80, input.readUnsignedShort())
                    output.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
                    output.flush()
                    val request = input.bufferedReader()
                    assertEquals("GET / HTTP/1.1", request.readLine())
                    val headers = generateSequence { request.readLine()?.takeIf { it.isNotEmpty() } }.toList()
                    assertFalse(headers.any { it.startsWith("Referer:", ignoreCase = true) })
                    val html = "<h1>via SOCKS</h1>"
                    output.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n" +
                        "Content-Length: ${html.length}\r\nConnection: close\r\n\r\n$html").encodeToByteArray())
                    output.flush()
                    hostname
                }
            }
            thread(isDaemon = true) { exchange.run() }
            val search = checkNotNull(browserAddress("private words"))
            val page = runBlocking { browserClient(server.localPort).readPage("http://reader-test.invalid/", search) }
            assertEquals("reader-test.invalid", exchange.get(5, TimeUnit.SECONDS))
            assertTrue(page.body.contains("via SOCKS"))
        }
    }

    @Test
    fun unavailableSocksDoesNotConnectDirectly() {
        val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        ServerSocket(0, 1, loopback).use { target ->
            // A bound, non-listening proxy address makes the failure deterministic.
            java.net.Socket().use { proxy ->
                proxy.bind(java.net.InetSocketAddress(loopback, 0))
                assertThrows(IOException::class.java) {
                    runBlocking { browserClient(proxy.localPort).readPage("http://127.0.0.1:${target.localPort}/") }
                }
            }
            target.soTimeout = 100
            assertThrows(SocketTimeoutException::class.java) { target.accept().close() }
        }
    }
}
