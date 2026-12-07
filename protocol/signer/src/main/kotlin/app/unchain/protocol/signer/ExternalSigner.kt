package app.unchain.protocol.signer

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import app.unchain.core.common.AppLog
import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UnchainException
import app.unchain.core.common.isHex64
import app.unchain.core.model.InstalledSigner
import app.unchain.protocol.nostr.EventId
import app.unchain.protocol.nostr.Nip19
import app.unchain.protocol.nostr.NostrEvent
import app.unchain.protocol.nostr.UnsignedEvent
import app.unchain.protocol.nostr.matches
import app.unchain.protocol.nostr.signer.Nip46Permissions
import app.unchain.protocol.nostr.signer.NostrSigner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.util.UUID

class SignerResult(val ok: Boolean, val data: Intent?)

/**
 * Turns the signer app's intent round trip into a suspending call. The visible activity attaches
 * its launcher; while no activity is visible, requests wait, because Android does not let a
 * background app open another one.
 */
class SignerActivityBridge {
    private val launcher = MutableStateFlow<((Intent) -> Unit)?>(null)
    private val mutex = Mutex()

    @Volatile
    private var pending: Pair<String, CompletableDeferred<SignerResult>>? = null

    private val waiting = MutableStateFlow(false)

    /** True while a request is waiting for the app to be brought to the front. */
    val needsForeground = waiting

    fun attach(launch: (Intent) -> Unit) {
        launcher.value = launch
    }

    fun detach(launch: (Intent) -> Unit) {
        launcher.compareAndSet(launch, null)
    }

    fun deliver(resultCode: Int, data: Intent?) {
        val current = pending ?: return
        // A late answer to a request that was given up carries a different id.
        val id = data?.getStringExtra("id")
        if (id != null && id != current.first) return
        current.second.complete(SignerResult(resultCode == Activity.RESULT_OK, data))
    }

    suspend fun request(id: String, intent: Intent, timeoutMillis: Long = TIMEOUT): SignerResult = mutex.withLock {
        val answer = CompletableDeferred<SignerResult>()
        try {
            withTimeoutOrNull(timeoutMillis) {
                if (launcher.value == null) waiting.value = true
                val launch = launcher.filterNotNull().first()
                waiting.value = false
                pending = id to answer
                withContext(Dispatchers.Main) {
                    try {
                        launch(intent)
                    } catch (error: ActivityNotFoundException) {
                        throw UnchainException(ErrorCode.SIGNER_UNAVAILABLE, "the signer app is not installed", error)
                    }
                }
                answer.await()
            } ?: throw UnchainException(ErrorCode.SIGNATURE_TIMEOUT, "the signature was not approved in time")
        } finally {
            pending = null
            waiting.value = false
        }
    }

    private companion object {
        const val TIMEOUT = 5 * 60_000L
    }
}

private val URL_ENCODED = Regex("%[0-9a-fA-F]{2}")

/**
 * NIP-55 passes the payload as the data of a `nostrsigner:` URI. Signers such as Amber percent-
 * decode it only when it contains escapes, so it is encoded exactly when it would otherwise be
 * misread. The signed result is checked against the request in any case.
 */
internal fun signerUri(payload: String): Uri =
    Uri.parse("nostrsigner:" + if (URL_ENCODED.containsMatchIn(payload)) Uri.encode(payload) else payload)

/** A NIP-55 signer app such as Amber. This app never sees the private key. */
class ExternalSigner(
    context: Context,
    private val bridge: SignerActivityBridge,
    override val pubkey: String,
    private val packageName: String,
) : NostrSigner {
    private val resolver = context.applicationContext.contentResolver

    private class Answer(val result: String?, val event: String?)

    override suspend fun sign(event: UnsignedEvent): NostrEvent {
        val id = EventId.compute(pubkey, event)
        val payload = buildJsonObject {
            put("id", id)
            put("pubkey", pubkey)
            put("created_at", event.createdAt)
            put("kind", event.kind)
            putJsonArray("tags") { event.tags.forEach { tag -> add(JsonArray(tag.map(::JsonPrimitive))) } }
            put("content", event.content)
        }.toString()
        val answer = call("sign_event", payload, peer = null)
        val signed = answer.event?.let(NostrEvent::fromJson)
            ?: answer.result?.takeIf { it.length == 128 }
                ?.let { NostrEvent(id, pubkey, event.createdAt, event.kind, event.tags, event.content, it) }
        if (signed == null || !signed.matches(event, pubkey) || !signed.verify()) {
            throw UnchainException(ErrorCode.SIGNER_UNAVAILABLE, "the signer returned something other than what was asked")
        }
        return signed
    }

    override suspend fun nip44Encrypt(plaintext: String, peer: String): String = text("nip44_encrypt", plaintext, peer)

    override suspend fun nip44Decrypt(ciphertext: String, peer: String): String = text("nip44_decrypt", ciphertext, peer)

    private suspend fun text(type: String, payload: String, peer: String): String =
        call(type, payload, peer).result ?: throw UnchainException(ErrorCode.SIGNER_UNAVAILABLE, "the signer returned nothing")

    private suspend fun call(type: String, payload: String, peer: String?): Answer {
        queryProvider(type, payload, peer)?.let { return it }
        val requestId = UUID.randomUUID().toString()
        val intent = Intent(Intent.ACTION_VIEW, signerUri(payload)).apply {
            if (packageName.isNotBlank()) setPackage(packageName)
            putExtra("type", type)
            putExtra("id", requestId)
            putExtra("current_user", pubkey)
            peer?.let { putExtra("pubkey", it) }
        }
        val response = bridge.request(requestId, intent)
        if (!response.ok) throw UnchainException(ErrorCode.SIGNER_UNAVAILABLE, "the signer app failed or was closed")
        val data = response.data ?: throw UnchainException(ErrorCode.SIGNER_UNAVAILABLE, "the signer returned nothing")
        if (data.getBooleanExtra("rejected", false)) throw UnchainException(ErrorCode.SIGNATURE_REJECTED)
        return Answer(data.getStringExtra("result") ?: data.getStringExtra("signature"), data.getStringExtra("event"))
    }

    /** Silent path, available once the user chose to remember an approval. Null means "ask". */
    private suspend fun queryProvider(type: String, payload: String, peer: String?): Answer? = withContext(Dispatchers.IO) {
        if (packageName.isBlank()) return@withContext null
        val uri = Uri.parse("content://$packageName.${type.uppercase()}")
        // Different NIP-55 signers (including older vs newer Amber builds) key users by hex pubkey or npub.
        val userKeys = listOf(pubkey, Nip19.npub(pubkey))
        for (user in userKeys) {
            try {
                val found = resolver.query(uri, arrayOf(payload, peer.orEmpty(), user), null, null, null)?.use { cursor ->
                    // A remembered "always reject" must not turn into a pop-up.
                    if (cursor.getColumnIndex("rejected") >= 0) throw UnchainException(ErrorCode.SIGNATURE_REJECTED)
                    if (!cursor.moveToFirst()) return@use null
                    val result = cursor.getColumnIndex("result").takeIf { it >= 0 }?.let(cursor::getString)
                        ?: cursor.getColumnIndex("signature").takeIf { it >= 0 }?.let(cursor::getString)
                    val event = cursor.getColumnIndex("event").takeIf { it >= 0 }?.let(cursor::getString)
                    if (result == null && event == null) null else Answer(result, event)
                }
                if (found != null) return@withContext found
            } catch (error: UnchainException) {
                throw error
            } catch (error: Exception) {
                AppLog.d("ExternalSigner", "background signing unavailable: ${error.javaClass.simpleName}")
                return@withContext null
            }
        }
        null
    }
}

data class SignerLogin(val pubkey: String, val packageName: String)

object ExternalSigners {
    const val AMBER_PACKAGE = "com.greenart7c3.nostrsigner"
    private val KNOWN_AMBER_PACKAGES = listOf(AMBER_PACKAGE, "$AMBER_PACKAGE.debug")

    fun installed(context: Context): List<InstalledSigner> {
        val probe = Intent(Intent.ACTION_VIEW, Uri.parse("nostrsigner:"))
        val manager = context.packageManager
        val fromIntent = (
            manager.queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY) +
                manager.queryIntentActivities(probe, 0)
            )
            .map { InstalledSigner(it.activityInfo.packageName, it.loadLabel(manager).toString()) }

        val knownAmber = KNOWN_AMBER_PACKAGES.mapNotNull { pkg ->
            runCatching {
                val appInfo = manager.getApplicationInfo(pkg, 0)
                InstalledSigner(pkg, manager.getApplicationLabel(appInfo).toString())
            }.getOrNull()
        }

        return (fromIntent + knownAmber)
            .distinctBy { it.packageName }
            .sortedBy { if (it.packageName in KNOWN_AMBER_PACKAGES) 0 else 1 }
    }

    /** Asks the signer for the public key, proposing the permissions the app will need. */
    suspend fun login(bridge: SignerActivityBridge, packageName: String): SignerLogin {
        val permissions = buildJsonArray {
            Nip46Permissions.KINDS.forEach { kind ->
                addJsonObject {
                    put("type", "sign_event")
                    put("kind", kind)
                }
            }
        }.toString()
        val requestId = UUID.randomUUID().toString()
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("nostrsigner:")).apply {
            if (packageName.isNotBlank()) setPackage(packageName)
            putExtra("type", "get_public_key")
            putExtra("permissions", permissions)
            putExtra("id", requestId)
        }
        val response = bridge.request(requestId, intent)
        if (!response.ok) throw UnchainException(ErrorCode.SIGNER_UNAVAILABLE, "the signer app failed or was closed")
        if (response.data?.getBooleanExtra("rejected", false) == true) throw UnchainException(ErrorCode.SIGNATURE_REJECTED)
        val raw = response.data?.getStringExtra("result") ?: response.data?.getStringExtra("signature")
        val pubkey = raw?.let { if (it.startsWith("npub1")) Nip19.parsePubkey(it) else it.lowercase() }
        if (pubkey == null || !pubkey.isHex64()) {
            throw UnchainException(ErrorCode.SIGNER_UNAVAILABLE, "the signer returned no public key")
        }
        val resolvedPackage = response.data?.getStringExtra("package")?.takeIf { it.isNotBlank() }
            ?: packageName.takeIf { it.isNotBlank() }
            ?: AMBER_PACKAGE
        return SignerLogin(pubkey, resolvedPackage)
    }
}
