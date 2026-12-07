package app.unchain.protocol.nostr

import app.unchain.core.common.hexToBytes
import app.unchain.core.common.sha256
import app.unchain.core.common.toHex
import app.unchain.protocol.nostr.crypto.KeyPair
import app.unchain.protocol.nostr.crypto.Nip44
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CryptoTest {

    private val vectorBytes = javaClass.getResourceAsStream("/nip44.vectors.json")!!.readBytes()
    private val vectors = Json.parseToJsonElement(vectorBytes.decodeToString()).jsonObject["v2"]!!.jsonObject
    private val valid = vectors["valid"]!!.jsonObject
    private val invalid = vectors["invalid"]!!.jsonObject

    private fun JsonElement.text(key: String) = jsonObject[key]!!.jsonPrimitive.content
    private fun list(group: kotlinx.serialization.json.JsonObject, key: String): JsonArray = group[key]!!.jsonArray

    @Test
    fun vectorFileIsTheOneTheSpecPinsByHash() {
        assertEquals("269ed0f69e4c192512cc779e78c555090cebc7c785b609e338a62afc3ce25040", sha256(vectorBytes).toHex())
    }

    @Test
    fun conversationKeys() {
        for (v in list(valid, "get_conversation_key")) {
            val key = Nip44.conversationKey(v.text("sec1").hexToBytes(), v.text("pub2").hexToBytes())
            assertEquals(v.text("conversation_key"), key.toHex())
        }
    }

    @Test
    fun messageKeys() {
        val group = valid["get_message_keys"]!!.jsonObject
        val conversationKey = group["conversation_key"]!!.jsonPrimitive.content.hexToBytes()
        for (v in group["keys"]!!.jsonArray) {
            val keys = Nip44.messageKeys(conversationKey, v.text("nonce").hexToBytes())
            assertEquals(v.text("chacha_key") + v.text("chacha_nonce") + v.text("hmac_key"), keys.toHex())
        }
    }

    @Test
    fun paddedLengths() {
        for (v in list(valid, "calc_padded_len")) {
            val (input, expected) = v.jsonArray.map { it.jsonPrimitive.int }
            assertEquals(expected, Nip44.paddedLength(input))
        }
    }

    @Test
    fun encryptDecrypt() {
        for (v in list(valid, "encrypt_decrypt")) {
            val sender = KeyPair(v.text("sec1").hexToBytes())
            val receiver = KeyPair(v.text("sec2").hexToBytes())
            val key = Nip44.conversationKey(sender.privateKey, receiver.publicKeyHex.hexToBytes())
            assertEquals(v.text("conversation_key"), key.toHex())
            assertEquals(v.text("payload"), Nip44.encrypt(v.text("plaintext"), key, v.text("nonce").hexToBytes()))
            val reverse = Nip44.conversationKey(receiver.privateKey, sender.publicKeyHex.hexToBytes())
            assertEquals(v.text("plaintext"), Nip44.decrypt(v.text("payload"), reverse))
        }
    }

    @Test
    fun longMessages() {
        for (v in list(valid, "encrypt_decrypt_long_msg")) {
            val key = v.text("conversation_key").hexToBytes()
            val plaintext = v.text("pattern").repeat(v.jsonObject["repeat"]!!.jsonPrimitive.int)
            assertEquals(v.text("plaintext_sha256"), sha256(plaintext.toByteArray()).toHex())
            val payload = Nip44.encrypt(plaintext, key, v.text("nonce").hexToBytes())
            assertEquals(v.text("payload_sha256"), sha256(payload.toByteArray()).toHex())
        }
    }

    @Test
    fun extendedLengthPrefixVectorsFromTheSpec() {
        val key = "c41c775356fd92eadc63ff5a0dc1da211b268cbea22316767095b2871ea1412d".hexToBytes()
        val nonce = "0000000000000000000000000000000000000000000000000000000000000001".hexToBytes()
        val expected = mapOf(
            65535 to "6d8c2810d1e870fbaa1f0a0937126cca837a15f9260e27060c331d70a3c0bc84",
            65536 to "b7b4edb36ba92e267d322d56d9aebc22e7fa96ff52e3c12adc07f07a43cbc616",
            65537 to "eeb7c7c5373894ea2c1547cfd3ccb15d5a0b2d619da852e5c79df792dcc9e435",
        )
        for ((length, hash) in expected) {
            val payload = Nip44.encrypt("a".repeat(length), key, nonce)
            assertEquals(hash, sha256(payload.toByteArray()).toHex())
            assertEquals(length, Nip44.decrypt(payload, key).length)
        }
    }

    @Test
    fun invalidInputsAreRejected() {
        for (v in list(invalid, "get_conversation_key")) {
            assertThrows(v.text("note"), Exception::class.java) {
                Nip44.conversationKey(v.text("sec1").hexToBytes(), v.text("pub2").hexToBytes())
            }
        }
        for (v in list(invalid, "decrypt")) {
            assertThrows(v.text("note"), Exception::class.java) {
                Nip44.decrypt(v.text("payload"), v.text("conversation_key").hexToBytes())
            }
        }
    }

    @Test
    fun nip19ExamplesFromTheSpec() {
        val pubkey = "7e7e9c42a91bfef19fa929e5fda1b72e0ebc1a4c1141673e2794234d86addf4e"
        val npub = "npub10elfcs4fr0l0r8af98jlmgdh9c8tcxjvz9qkw038js35mp4dma8qzvjptg"
        assertEquals(npub, Nip19.npub(pubkey))
        assertEquals(Nip19Entity.Npub(pubkey), Nip19.decode(npub))

        val secret = "67dea2ed018072d675f5415ecfaed7d2597555e202d85b3d65ea4e58d2d92ffa".hexToBytes()
        val nsec = "nsec1vl029mgpspedva04g90vltkh6fvh240zqtv9k0t9af8935ke9laqsnlfe5"
        assertEquals(nsec, Nip19.nsec(secret))
        assertArrayEquals(secret, (Nip19.decode(nsec) as Nip19Entity.Nsec).privateKey)

        val profile = Nip19.decode(
            "nprofile1qqsrhuxx8l9ex335q7he0f09aej04zpazpl0ne2cgukyawd24mayt8gpp4mhxue69uhhytnc9e3k7mgpz4mhxue69uhkg6nzv9ejuumpv34kytnrdaksjlyr9p",
        ) as Nip19Entity.Profile
        assertEquals("3bf0c63fcb93463407af97a5e5ee64fa883d107ef9e558472c4eb9aaaefa459d", profile.pubkey)
        assertEquals(listOf("wss://r.x.com", "wss://djbas.sadkb.com"), profile.relays)
    }

    @Test
    fun nip19RoundTripsAndRejectsGarbage() {
        val id = "aa".repeat(32)
        val author = "bb".repeat(32)
        val event = Nip19.decode(Nip19.nevent(id, listOf("wss://a.example"), author, 22)) as Nip19Entity.Event
        assertEquals(Nip19Entity.Event(id, listOf("wss://a.example"), author, 22), event)
        val address = Nip19.decode(Nip19.naddr("video-1", author, 34235)) as Nip19Entity.Address
        assertEquals("video-1", address.identifier)
        assertEquals(null, Nip19.decode("npub1invalid"))
        assertEquals(null, Nip19.decode(Nip19.npub(id).dropLast(1) + "x"))
    }

    @Test
    fun signedEventsVerifyAndTamperingIsDetected() {
        val keys = KeyPair.generate()
        val event = keys.sign(UnsignedEvent(kind = 1, content = "ciao \"mondo\"\n\t\\ 🎬", tags = listOf(listOf("t", "x"))))
        assertTrue(event.verify())
        assertTrue(NostrEvent.fromJson(event.toJson())!!.verify())
        assertFalse(event.copy(content = "altro").verify())
        assertFalse(event.copy(sig = KeyPair.generate().sign(UnsignedEvent(1, "x")).sig).verify())
        assertFalse(event.copy(pubkey = "zz").verify())
    }

    @Test
    fun canonicalSerializationEscapesOnlyWhatTheSpecLists() {
        val canonical = EventId.canonical("ab", 5, 1, listOf(listOf("a", "b/c")), "è\u0001\n\"")
        assertEquals("[0,\"ab\",5,1,[[\"a\",\"b/c\"]],\"è\u0001\\n\\\"\"]", canonical)
    }
}
