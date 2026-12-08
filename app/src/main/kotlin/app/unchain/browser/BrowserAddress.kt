package app.unchain.browser

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private val braveSearch = "https://search.brave4u7jddbv7cyviptqjc7jusxh72uik7zt6adtckl5f4nwy2v72qd.onion/search".toHttpUrl()
private val schemePrefix = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://")

internal fun isBraveSearch(url: String): Boolean = url.toHttpUrlOrNull()?.host == braveSearch.host

internal fun browserAddress(input: String): String? {
    val text = input.trim()
    if (text.isEmpty()) return null
    if (schemePrefix.containsMatchIn(text)) return webAddress(text)
    if (text.none(Char::isWhitespace)) {
        val address = "https://$text".toHttpUrlOrNull()
        if (address != null && ('.' in address.host || ':' in address.host) &&
            address.username.isEmpty() && address.password.isEmpty()
        ) return address.toString()
    }
    return braveSearch.newBuilder().addQueryParameter("q", text).build().toString()
}

internal fun webAddress(input: String): String? = input.toHttpUrlOrNull()
    ?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
    ?.toString()
