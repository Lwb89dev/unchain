package app.unchain.engine.ytdlp.update

import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UnchainException
import app.unchain.core.common.sha256
import app.unchain.core.common.toHex
import app.unchain.core.model.AppSettings
import app.unchain.core.model.EngineChannel
import app.unchain.core.network.HttpClients
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Minimal OpenPGP writer, so the test can sign its own fake releases. */
private object TestPgp {
    private fun mpi(value: BigInteger): ByteArray {
        val bytes = value.toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
        val bits = value.bitLength()
        return byteArrayOf((bits shr 8).toByte(), bits.toByte()) + bytes
    }

    private fun packet(tag: Int, body: ByteArray): ByteArray =
        byteArrayOf((0xc0 or tag).toByte(), 255.toByte()) +
            byteArrayOf((body.size ushr 24).toByte(), (body.size ushr 16).toByte(), (body.size ushr 8).toByte(), body.size.toByte()) +
            body

    fun publicKey(pair: KeyPair): ByteArray {
        val key = pair.public as RSAPublicKey
        return packet(6, byteArrayOf(4, 0, 0, 0, 0, 1) + mpi(key.modulus) + mpi(key.publicExponent))
    }

    fun sign(pair: KeyPair, data: ByteArray): ByteArray {
        val hashed = byteArrayOf(4, 0, 1, 10, 0, 0)
        val trailer = byteArrayOf(4, 0xff.toByte(), 0, 0, 0, hashed.size.toByte())
        val signature = Signature.getInstance("SHA512withRSA").run {
            initSign(pair.private)
            update(data)
            update(hashed)
            update(trailer)
            sign()
        }
        return packet(2, hashed + byteArrayOf(0, 0, 0, 0) + mpi(BigInteger(1, signature)))
    }
}

class OpenPgpTest {
    private fun resource(name: String) = javaClass.getResourceAsStream("/release/$name")!!.readBytes()

    /** Files of the real yt-dlp 2026.12.06 release, signed by the real release key. */
    @Test
    fun verifiesARealReleaseSignature() {
        val keys = OpenPgp.publicKeys(EngineUpdater.defaultSigningKey())
        assertEquals(1, keys.size)
        val sums = resource("SHA2-256SUMS")
        val signature = resource("SHA2-256SUMS.sig")
        assertTrue(OpenPgp.verify(sums, signature, keys))
        assertFalse(OpenPgp.verify(sums + 10, signature, keys))
        assertFalse(OpenPgp.verify(sums.clone().also { it[0] = (it[0] + 1).toByte() }, signature, keys))
        assertFalse(OpenPgp.verify(sums, signature.copyOf(signature.size - 1), keys))
        assertFalse(OpenPgp.verify(sums, ByteArray(10), keys))
        val stranger = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        assertFalse(OpenPgp.verify(sums, signature, OpenPgp.publicKeys(TestPgp.publicKey(stranger))))
    }
}

class EngineUpdaterTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val server = MockWebServer()
    private var version = "2027.01.10"
    private var insideVersion: String? = null
    private var tamper = false
    private var signWith = pair

    private fun archive(): ByteArray {
        val output = ByteArrayOutputStream()
        output.write("#!/usr/bin/env python3\n".toByteArray())
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("yt_dlp/version.py"))
            zip.write("__version__ = '${insideVersion ?: version}'\n".toByteArray())
            zip.closeEntry()
        }
        return output.toByteArray()
    }

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val archive = archive()
                val sums = "${sha256(archive).toHex()}  yt-dlp\n${"0".repeat(64)}  yt-dlp.exe\n".toByteArray()
                val base = server.url("/yt-dlp/yt-dlp/releases/download/$version").toString()
                val path = request.url.encodedPath
                val body: ByteArray = when {
                    path.endsWith("/releases/latest") -> (
                        """{"tag_name":"$version","assets":[""" +
                            listOf("yt-dlp", "SHA2-256SUMS", "SHA2-256SUMS.sig")
                                .joinToString(",") { """{"name":"$it","browser_download_url":"$base/$it"}""" } +
                            "]}"
                        ).toByteArray()
                    path.endsWith("/SHA2-256SUMS") -> sums
                    path.endsWith("/SHA2-256SUMS.sig") -> TestPgp.sign(signWith, sums)
                    else -> if (tamper) archive + 0 else archive
                }
                return MockResponse.Builder().body(Buffer().write(body)).build()
            }
        }
        server.start()
    }

    @After
    fun tearDown() = server.close()

    private fun updater() = EngineUpdater(
        HttpClients({ AppSettings() }, "test"),
        folder.root,
        bundledVersion = { "2026.12.6" },
        signingKey = TestPgp.publicKey(pair),
        apiBase = server.url("/").toString().trimEnd('/'),
        downloadHost = server.hostName,
    )

    @Test
    fun installsRollsBackAndKeepsThePreviousOne() = runBlocking {
        val updater = updater()
        assertNull(updater.activeArchive())
        updater.install(updater.available(EngineChannel.STABLE)!!)
        assertEquals("2027.01.10", updater.activeVersion())
        assertTrue(updater.activeArchive()!!.isFile)
        assertNull(updater.available(EngineChannel.STABLE))

        version = "2027.02.01"
        updater.install(updater.available(EngineChannel.STABLE)!!)
        assertEquals("2027.02.01", updater.activeVersion())

        updater.rollback()
        assertEquals("2027.01.10", updater.activeVersion())
        updater.rollback()
        assertNull(updater.activeVersion())
    }

    private fun expectRefusal(): UnchainException {
        val updater = updater()
        val error = assertThrows(UnchainException::class.java) {
            runBlocking { updater.install(updater.latest(EngineChannel.STABLE)) }
        }
        assertNull(updater.activeVersion())
        return error
    }

    @Test
    fun refusesABadSignature() {
        signWith = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        assertEquals(ErrorCode.HASH_MISMATCH, expectRefusal().code)
    }

    @Test
    fun refusesAModifiedArchive() {
        tamper = true
        assertEquals(ErrorCode.HASH_MISMATCH, expectRefusal().code)
    }

    @Test
    fun refusesAnOldArchiveServedUnderANewTag() {
        insideVersion = "2024.01.01"
        assertEquals(ErrorCode.HASH_MISMATCH, expectRefusal().code)
    }

    @Test
    fun neverGoesBelowTheBundledEngine() {
        version = "2025.01.01"
        assertEquals(ErrorCode.SERVER_INCOMPATIBLE, expectRefusal().code)
    }

    @Test
    fun comparesVersionsNumerically() {
        assertEquals(0, EngineUpdater.compare("2026.12.6", "2026.12.06"))
        assertTrue(EngineUpdater.compare("2026.12.06.003813", "2026.12.06") > 0)
        assertTrue(EngineUpdater.compare("2026.9.30", "2026.10.01") < 0)
    }

    /** Against GitHub itself. Run with UNCHAIN_NETWORK_TESTS=1. */
    @Test
    fun installsTheRealLatestRelease() = runBlocking {
        assumeTrue(System.getenv("UNCHAIN_NETWORK_TESTS") == "1")
        for (channel in EngineChannel.entries) {
            val updater = EngineUpdater(
                HttpClients({ AppSettings() }, "test"),
                folder.newFolder(channel.name),
                bundledVersion = { "2026.1.1" },
            )
            val release = updater.latest(channel)
            assertEquals(release.version, updater.install(release))
            assertTrue(updater.activeArchive()!!.length() > 1_000_000)
        }
    }
}
