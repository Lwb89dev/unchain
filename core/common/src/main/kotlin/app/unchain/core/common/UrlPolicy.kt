package app.unchain.core.common

import java.net.IDN
import java.net.InetAddress
import java.net.URI

/**
 * Rules for URLs that arrive from outside the app (share sheet, links, text files, playlists,
 * relay events). Only network schemes are ever accepted: a shared string can never name a
 * local file, a content provider or a command line option.
 */
object UrlPolicy {
    const val MAX_URL_LENGTH = 4_096
    const val MAX_BATCH = 500

    private val URL_PATTERN = Regex(
        "(?:https?://|blossom:|nostr:)[^\\s<>\"'`{}|\\\\^]+",
        RegexOption.IGNORE_CASE,
    )

    /** Returns the normalised URL, or null when it must not be handed to a download engine. */
    fun accept(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty() || text.length > MAX_URL_LENGTH) return null
        if (text.any { it.isISOControl() || it.isWhitespace() }) return null
        val lower = text.lowercase()
        if (lower.startsWith("blossom:")) {
            return if (Regex("^blossom:[0-9a-f]{64}(\\.[a-z0-9]{1,8})?(\\?.*)?$").matches(lower)) text else null
        }
        if (lower.startsWith("nostr:")) {
            return if (Regex("^nostr:(nevent|note|naddr)1[02-9ac-hj-np-z]+$").matches(lower)) lower else null
        }
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
        val host = hostOf(text) ?: return null
        if (host.isEmpty()) return null
        return text
    }

    /** Pulls every acceptable URL out of free text, in order and without duplicates. */
    fun extract(text: String, limit: Int = MAX_BATCH): List<String> {
        val found = LinkedHashSet<String>()
        for (match in URL_PATTERN.findAll(text.take(2_000_000))) {
            val candidate = trimPunctuation(match.value)
            accept(candidate)?.let(found::add)
            if (found.size >= limit) break
        }
        // A bare nostr identifier pasted without the scheme.
        if (found.isEmpty()) {
            val bare = text.trim().lowercase()
            if (Regex("^(nevent|note|naddr)1[02-9ac-hj-np-z]{20,}$").matches(bare)) found.add("nostr:$bare")
        }
        return found.toList()
    }

    private fun trimPunctuation(url: String): String {
        var result = url.trimEnd('.', ',', ';', ':', '!', '?', '…')
        while (result.endsWith(')') && result.count { it == '(' } < result.count { it == ')' }) {
            result = result.dropLast(1)
        }
        return result.trimEnd(']')
    }

    /** Lowercase ASCII host of an http(s)/ws(s) URL, without brackets or port. */
    fun hostOf(url: String): String? {
        val authority = url.substringAfter("://", "").takeWhile { it != '/' && it != '?' && it != '#' }
        if (authority.isEmpty()) return null
        val hostPort = authority.substringAfterLast('@')
        val host = if (hostPort.startsWith('[')) {
            hostPort.substringAfter('[').substringBefore(']')
        } else {
            hostPort.substringBefore(':')
        }
        if (host.isEmpty()) return null
        return runCatching { IDN.toASCII(host, IDN.ALLOW_UNASSIGNED).lowercase() }.getOrNull()
    }

    /**
     * True for hosts on this device or the local network. Decided from the name or the address
     * literal only, so that asking the question never performs a DNS lookup (which would bypass
     * a configured proxy).
     */
    fun isLocalHost(host: String): Boolean {
        val name = host.lowercase().trim('[', ']').trimEnd('.')
        if (name == "localhost" || name.endsWith(".localhost") || name.endsWith(".local") ||
            name.endsWith(".lan") || name.endsWith(".home.arpa") || name.endsWith(".internal")
        ) {
            return true
        }
        val literal = parseIpLiteral(name) ?: return false
        return isPrivateAddress(literal)
    }

    fun isPrivateAddress(address: InetAddress): Boolean {
        if (address.isLoopbackAddress || address.isAnyLocalAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress
        ) {
            return true
        }
        val bytes = address.address
        if (bytes.size == 4) {
            val first = bytes[0].toInt() and 0xFF
            val second = bytes[1].toInt() and 0xFF
            // 100.64/10 is carrier-grade NAT, also used by Tailscale and friends.
            return first == 0 || (first == 100 && second in 64..127)
        }
        // IPv6 unique local addresses, fc00::/7.
        return (bytes[0].toInt() and 0xFE) == 0xFC
    }

    private fun parseIpLiteral(name: String): InetAddress? {
        val ipv4 = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")
        val looksNumeric = ipv4.matches(name) || name.contains(':')
        if (!looksNumeric) return null
        // For literals InetAddress parses without resolving anything.
        return runCatching { InetAddress.getByName(name) }.getOrNull()
    }

    /** `https://Example.com:443/a/` -> `https://example.com`. Used as the identity of a server. */
    fun normalizeServer(input: String): String? {
        var text = input.trim()
        if (text.isEmpty() || text.any { it.isWhitespace() || it.isISOControl() }) return null
        if (!text.contains("://")) text = "https://$text"
        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        if (scheme != "https" && scheme != "http") return null
        if (uri.rawUserInfo != null) return null
        val host = uri.host?.lowercase() ?: return null
        val port = uri.port.takeUnless { it == -1 || (scheme == "https" && it == 443) || (scheme == "http" && it == 80) }
        return buildString {
            append(scheme).append("://")
            if (host.contains(':') && !host.startsWith('[')) append('[').append(host).append(']') else append(host)
            port?.let { append(':').append(it) }
        }
    }

    /** Same rule for relays, with ws/wss. */
    fun normalizeRelay(input: String): String? {
        var text = input.trim()
        if (text.isEmpty() || text.any { it.isWhitespace() || it.isISOControl() }) return null
        if (!text.contains("://")) text = "wss://$text"
        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        if (scheme != "wss" && scheme != "ws") return null
        if (uri.rawUserInfo != null) return null
        val host = uri.host?.lowercase() ?: return null
        val port = uri.port.takeUnless { it == -1 || (scheme == "wss" && it == 443) || (scheme == "ws" && it == 80) }
        val path = uri.rawPath.orEmpty().trimEnd('/')
        return "$scheme://$host${port?.let { ":$it" }.orEmpty()}$path"
    }
}
