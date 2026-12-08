package app.unchain.browser

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.safety.Cleaner
import org.jsoup.safety.Safelist
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal const val READER_ORIGIN = "https://unchain.invalid/"
private const val READER_LINK = "${READER_ORIGIN}link/"
private const val MAX_PAGE_BYTES = 4L * 1024 * 1024

internal class ReaderPage(val url: String, val body: String, private val links: List<String>) {
    fun destination(url: String): String? {
        if (!url.startsWith(READER_LINK)) return null
        val index = url.removePrefix(READER_LINK).toIntOrNull() ?: return null
        return links.getOrNull(index)
    }
}

internal fun browserClient(port: Int): OkHttpClient = OkHttpClient.Builder()
    .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port)))
    // SOCKS receives unresolved destination hostnames. A direct DNS lookup must fail.
    .dns { throw UnknownHostException("Web destinations must resolve through Tor") }
    .callTimeout(50, TimeUnit.SECONDS)
    .connectTimeout(30, TimeUnit.SECONDS)
    .readTimeout(40, TimeUnit.SECONDS)
    .build()

internal suspend fun OkHttpClient.readPage(url: String): ReaderPage = suspendCancellableCoroutine { continuation ->
    val call = newCall(Request.Builder().url(url).header("Accept", "text/html, text/plain;q=0.9").build())
    continuation.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

        override fun onResponse(call: Call, response: Response) {
            val page = try {
                response.use { readPage(it) }
            } catch (error: Exception) {
                continuation.resumeWithException(error)
                return
            }
            continuation.resume(page)
        }
    })
}

private fun readPage(response: Response): ReaderPage {
    if (!response.isSuccessful) throw IOException("Web request failed with HTTP ${response.code}")
    val url = response.request.url.toString()
    val body = response.body
    val contentType = body.contentType()
    val source = body.source()
    if (source.request(MAX_PAGE_BYTES + 1)) throw IOException("Web page exceeds the reader limit")
    if (contentType?.toString()?.startsWith("text/plain") == true) {
        return ReaderPage(url, Element("pre").text(body.string()).outerHtml(), emptyList())
    }
    if (contentType != null && contentType.subtype !in setOf("html", "xhtml+xml")) {
        throw IOException("Web page is not HTML or text")
    }
    val document = Jsoup.parse(source.inputStream(), contentType?.charset()?.name(), url)
    return renderPage(document, url)
}

// Only the app's local, numbered links reach the renderer. There are no remote URLs, CSS,
// frames, resource attributes, speculation hints or scripts for Chromium to act on.
private val readerMarkup = Safelist.basic().addTags(
    "article", "aside", "details", "div", "h1", "h2", "h3", "h4", "h5", "h6", "header",
    "main", "section", "summary", "table", "caption", "tbody", "td", "th", "thead", "tr",
)

internal fun renderPage(html: String, url: String): ReaderPage = renderPage(Jsoup.parse(html, url), url)

private fun renderPage(document: org.jsoup.nodes.Document, url: String): ReaderPage {
    val title = document.title()
    if (isBraveSearch(url)) {
        document.selectFirst("main#search-page")?.let { results ->
            results.remove()
            document.body().empty().appendChild(results)
            results.select("div[data-type=web]").forEach { it.tagName("article") }
        }
    }
    val body = Cleaner(readerMarkup).clean(document).body()
    val links = mutableListOf<String>()
    for (anchor in body.select("a[href]")) {
        val target = webAddress(anchor.attr("href"))
        if (target == null) {
            anchor.removeAttr("href")
        } else {
            anchor.attr("href", "$READER_LINK${links.size}")
            links.add(target)
        }
    }
    if (title.isNotBlank() && body.selectFirst("h1") == null) body.prependElement("h1").text(title)
    return ReaderPage(url, body.html(), links)
}
