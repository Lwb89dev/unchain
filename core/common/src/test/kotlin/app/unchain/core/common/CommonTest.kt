package app.unchain.core.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommonTest {

    @Test
    fun sha256MatchesKnownVector() {
        val digest = Sha256.of("abc".byteInputStream())
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", digest.hex)
        assertEquals(3, digest.size)
    }

    @Test
    fun sha256StreamsMoreThanTwoGigabytesWithoutOverflow() {
        val total = (2L shl 30) + 12345
        val zeros = object : java.io.InputStream() {
            var left = total
            override fun read(): Int = if (left-- > 0) 0 else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (left <= 0) return -1
                val count = minOf(len.toLong(), left).toInt()
                left -= count
                return count
            }
        }
        assertEquals(total, Sha256.of(zeros).size)
    }

    @Test
    fun fileNamesCannotEscapeTheirDirectory() {
        for (title in listOf("../../etc/passwd", "..", "/", "a/b\\c", ".hidden", "  ", "\u0000\u0001")) {
            val name = FileNames.sanitize(title, "mp4")
            assertFalse(name, name.contains('/') || name.contains('\\') || name.startsWith("."))
            assertTrue(name, name.endsWith(".mp4"))
        }
    }

    @Test
    fun fileNamesDropBidiOverridesAndStayShort() {
        assertEquals("evilgpj.mp4", FileNames.sanitize("evil‮gpj", "mp4"))
        val long = FileNames.sanitize("è".repeat(500), "mkv")
        assertTrue(long.toByteArray().size <= 180)
        assertEquals("media.bin", FileNames.sanitize(null, "../sh"+"/x y"))
    }

    @Test
    fun onlyNetworkSchemesAreAccepted() {
        for (bad in listOf(
            "file:///etc/passwd", "content://settings/system", "javascript:alert(1)", "--exec=rm -rf /",
            "ftp://example.com/a", "https://", "https://exa mple.com", "intent://scan/#Intent;end", "data:text/html,x",
        )) {
            assertNull(bad, UrlPolicy.accept(bad))
        }
        assertEquals("https://x.com/a/status/1", UrlPolicy.accept("  https://x.com/a/status/1 "))
    }

    @Test
    fun extractsUrlsFromSharedText() {
        val text = "Look (https://youtu.be/abc123). And also https://example.com/v.mp4, bye https://youtu.be/abc123"
        assertEquals(listOf("https://youtu.be/abc123", "https://example.com/v.mp4"), UrlPolicy.extract(text))
        assertEquals(
            listOf("https://en.wikipedia.org/wiki/Foo_(bar)"),
            UrlPolicy.extract("https://en.wikipedia.org/wiki/Foo_(bar)"),
        )
    }

    @Test
    fun injectionAttemptsStayInsideTheUrl() {
        val urls = UrlPolicy.extract("https://example.com/a;rm\$(reboot) `id` | sh")
        assertEquals(listOf("https://example.com/a;rm\$(reboot)"), urls)
    }

    @Test
    fun classifiesLocalHostsWithoutDns() {
        for (host in listOf("localhost", "127.0.0.1", "10.0.0.5", "192.168.1.10", "172.16.0.1", "100.100.1.1", "nas.local", "::1", "fd00::1", "169.254.1.1")) {
            assertTrue(host, UrlPolicy.isLocalHost(host))
        }
        for (host in listOf("example.com", "8.8.8.8", "172.32.0.1", "100.128.0.1", "2606:4700::1111")) {
            assertFalse(host, UrlPolicy.isLocalHost(host))
        }
    }

    @Test
    fun normalisesServersAndRelays() {
        assertEquals("https://cdn.example.com", UrlPolicy.normalizeServer("CDN.example.com/"))
        assertEquals("http://192.168.1.2:3000", UrlPolicy.normalizeServer("http://192.168.1.2:3000/upload"))
        assertNull(UrlPolicy.normalizeServer("https://user:pw@host"))
        assertNull(UrlPolicy.normalizeServer("file:///x"))
        assertEquals("wss://relay.example.com", UrlPolicy.normalizeRelay("relay.example.com/"))
    }

    @Test
    fun secretsNeverSurviveRedaction() {
        val samples = listOf(
            "key nsec1vl029mgpspedva04g90vltkh6fvh240zqtv9k0t9af8935ke9laqsnlfe5 end",
            "Authorization: Nostr eyJpZCI6IjdhMTczNWMzODUyY2YzZjM3NGVkYWU0YjJhZjJlZTE4ZTc1MGU2ZGVjNTgzZTE5YzQ3OTUifQ",
            "bunker://abc?relay=wss://r&secret=topsecret123",
            "socks5://alice:hunter2@127.0.0.1:9050",
            "https://cdn.example.com/v.mp4?token=abcdef123456&x=1",
        )
        val redacted = samples.joinToString("\n") { Redactor.redact(it) }
        for (secret in listOf("vl029mgp", "eyJpZCI6", "topsecret123", "hunter2", "abcdef123456")) {
            assertFalse(secret, redacted.contains(secret))
        }
    }

    @Test
    fun sniffsContainersFromContent() {
        val mp4 = byteArrayOf(0, 0, 0, 32) + "ftypisom".toByteArray() + ByteArray(8)
        assertEquals("video/mp4", MimeTypes.sniff(mp4, "lies.jpg"))
        assertEquals("audio/mp4", MimeTypes.sniff(mp4, "a.m4a"))
        assertEquals("audio/flac", MimeTypes.sniff("fLaC0000".toByteArray()))
        assertEquals("application/octet-stream", MimeTypes.sniff("<!DOCTYPE html>".toByteArray(), "v.mp4"))
    }
}
