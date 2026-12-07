package app.unchain.core.common

/**
 * Strips secrets from anything that may reach a log, an error message or a diagnostics export.
 * Applied on the way in, so an unredacted copy is never stored.
 */
object Redactor {
    private val rules: List<Pair<Regex, String>> = listOf(
        // Nostr secret keys, plain or ncryptsec.
        Regex("nsec1[02-9ac-hj-np-z]{20,}", RegexOption.IGNORE_CASE) to "nsec1[redacted]",
        Regex("ncryptsec1[02-9ac-hj-np-z]{20,}", RegexOption.IGNORE_CASE) to "ncryptsec1[redacted]",
        // Blossom / NIP-98 authorization tokens and any other Authorization header value.
        Regex("(Authorization\\s*[:=]\\s*)(\\S+)(\\s+\\S+)?", RegexOption.IGNORE_CASE) to "$1[redacted]",
        Regex("Nostr\\s+[A-Za-z0-9_\\-+/=]{40,}") to "Nostr [redacted]",
        Regex("(Cookie\\s*[:=]\\s*)([^\\r\\n]+)", RegexOption.IGNORE_CASE) to "$1[redacted]",
        // NIP-46 connection strings carry a one-time secret.
        Regex("((?:bunker|nostrconnect)://)\\S+", RegexOption.IGNORE_CASE) to "$1[redacted]",
        // Credentials embedded in URLs (proxy settings, private servers).
        Regex("([a-z][a-z0-9+.-]*://)[^/\\s:@]+:[^/\\s@]+@", RegexOption.IGNORE_CASE) to "$1[redacted]@",
        // Signed/expiring media URLs often carry access tokens in the query string.
        Regex(
            "([?&](?:token|sig|signature|key|apikey|api_key|auth|secret|password|access_token|session)=)[^&\\s]+",
            RegexOption.IGNORE_CASE,
        ) to "$1[redacted]",
    )

    fun redact(text: String): String =
        rules.fold(text) { current, (pattern, replacement) -> pattern.replace(current, replacement) }
}
