package app.unchain.protocol.signer

import android.content.Context
import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UnchainException
import app.unchain.core.common.UrlPolicy
import app.unchain.core.model.Account
import app.unchain.core.model.AccountRepository
import app.unchain.core.model.InstalledSigner
import app.unchain.core.model.LoginProgress
import app.unchain.core.model.LoginService
import app.unchain.core.model.PublicationResult
import app.unchain.core.model.SignerProvider
import app.unchain.core.model.SignerType
import app.unchain.core.security.SecretStore
import app.unchain.protocol.blossom.DefaultBlossomServers
import app.unchain.protocol.nostr.DefaultRelays
import app.unchain.protocol.nostr.Kinds
import app.unchain.protocol.nostr.Nip05
import app.unchain.protocol.nostr.Nip19
import app.unchain.protocol.nostr.Nip19Entity
import app.unchain.protocol.nostr.Nip65
import app.unchain.protocol.nostr.Profile
import app.unchain.protocol.nostr.crypto.KeyPair
import app.unchain.protocol.nostr.relay.Filter
import app.unchain.protocol.nostr.relay.NostrRelayClient
import app.unchain.protocol.nostr.signer.BunkerUri
import app.unchain.protocol.nostr.signer.LocalKeySigner
import app.unchain.protocol.nostr.signer.Nip46Login
import app.unchain.protocol.nostr.signer.Nip46Session
import app.unchain.protocol.nostr.signer.Nip46Signer
import app.unchain.protocol.nostr.signer.Nip46Transport
import app.unchain.protocol.nostr.signer.NostrSigner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

private fun nsecName(pubkey: String) = "nsec:$pubkey"
private fun bunkerName(pubkey: String) = "bunker:$pubkey"

/** Builds the signer of one identity from what is stored for it, and from nothing else. */
class DefaultSignerProvider(
    private val context: Context,
    private val accounts: AccountRepository,
    private val secrets: SecretStore,
    private val relays: NostrRelayClient,
    private val bridge: SignerActivityBridge,
) : SignerProvider {
    private val authorizations = MutableSharedFlow<String>(extraBufferCapacity = 4)

    /** Pages a remote signer asks the user to open to approve a request. */
    val authorizationUrls = authorizations.asSharedFlow()

    override suspend fun signer(pubkey: String): NostrSigner {
        val account = accounts.accounts.value.firstOrNull { it.pubkey == pubkey }
            ?: throw UnchainException(ErrorCode.NOT_LOGGED_IN)
        return when (account.signerType) {
            SignerType.EXTERNAL -> ExternalSigner(context, bridge, pubkey, account.signerPackage!!)
            SignerType.NSEC -> withContext(Dispatchers.IO) {
                val secret = secrets.get(nsecName(pubkey))
                    ?: throw UnchainException(ErrorCode.SIGNER_UNAVAILABLE, "the key must be imported again")
                LocalKeySigner(KeyPair(secret)).also { secret.fill(0) }
            }
            SignerType.BUNKER -> withContext(Dispatchers.IO) { bunker(account) }
        }
    }

    internal fun bunker(account: Account): Nip46Signer {
        val secret = secrets.get(bunkerName(account.pubkey))
            ?: throw UnchainException(ErrorCode.SIGNER_UNAVAILABLE, "the remote signer must be connected again")
        val clientKey = KeyPair(secret).also { secret.fill(0) }
        val transport = Nip46Transport(
            relays, clientKey, account.bunkerPubkey!!, account.bunkerRelays,
            onAuthUrl = { url -> if (url.startsWith("https://")) authorizations.tryEmit(url) },
        )
        return Nip46Signer(transport, account.pubkey, clientKey)
    }
}

class DefaultLoginService(
    private val context: Context,
    private val accounts: AccountRepository,
    private val secrets: SecretStore,
    private val relays: NostrRelayClient,
    private val signers: DefaultSignerProvider,
    private val bridge: SignerActivityBridge,
    private val httpClient: () -> OkHttpClient,
    private val appName: String,
    private val appUrl: String,
    private val scope: CoroutineScope,
) : LoginService {

    override fun installedSigners(): List<InstalledSigner> = ExternalSigners.installed(context)

    private suspend fun finish(account: Account): Account {
        val existing = accounts.accounts.value.firstOrNull { it.pubkey == account.pubkey }
        val saved = account.copy(
            name = existing?.name,
            picture = existing?.picture,
            nip05 = existing?.nip05,
            nip05Verified = existing?.nip05Verified ?: false,
            addedAt = existing?.addedAt ?: account.addedAt,
        )
        accounts.save(saved)
        if (accounts.servers(saved.pubkey).isEmpty()) {
            accounts.setServers(saved.pubkey, DefaultBlossomServers.FREE)
        }
        accounts.setActive(saved.pubkey)
        scope.launch { runCatching { refreshProfile(saved.pubkey) } }
        return saved
    }

    override suspend fun loginWithSignerApp(packageName: String): Account {
        val login = ExternalSigners.login(bridge, packageName)
        // Switching how an identity signs leaves no old secret behind.
        forgetSecrets(login.pubkey)
        return finish(Account(login.pubkey, SignerType.EXTERNAL, signerPackage = login.packageName))
    }

    override suspend fun loginWithBunker(uri: String, onProgress: (LoginProgress) -> Unit): Account {
        val bunker = BunkerUri.parse(uri) ?: throw UnchainException(ErrorCode.INVALID_URL, "not a bunker:// address")
        val session = Nip46Login(relays).connectBunker(bunker, appName) { url ->
            if (url.startsWith("https://")) onProgress(LoginProgress.ApprovalRequired(url))
        }
        return store(session)
    }

    override suspend fun loginWithNostrConnect(relays: List<String>, onProgress: (LoginProgress) -> Unit): Account {
        val chosen = relays.mapNotNull(UrlPolicy::normalizeRelay).ifEmpty { DefaultRelays.NOSTR_CONNECT }
        val offer = Nip46Login(this.relays).Offer(chosen, appName, appUrl)
        onProgress(LoginProgress.WaitingForSigner(offer.uri))
        return store(offer.await())
    }

    private suspend fun store(session: Nip46Session): Account {
        withContext(Dispatchers.IO) {
            forgetSecrets(session.userPubkey)
            secrets.put(bunkerName(session.userPubkey), session.clientKey)
            session.clientKey.fill(0)
        }
        return finish(
            Account(
                session.userPubkey, SignerType.BUNKER,
                bunkerPubkey = session.remoteSignerPubkey, bunkerRelays = session.relays,
            ),
        )
    }

    override suspend fun loginWithSecretKey(secret: String): Account {
        val entity = Nip19.decode(secret.trim()) as? Nip19Entity.Nsec
            ?: throw UnchainException(ErrorCode.INVALID_URL, "not a valid nsec")
        val pubkey = withContext(Dispatchers.IO) {
            val keys = KeyPair(entity.privateKey)
            val pubkey = keys.publicKeyHex
            forgetSecrets(pubkey)
            secrets.put(nsecName(pubkey), keys.privateKey)
            keys.destroy()
            entity.privateKey.fill(0)
            pubkey
        }
        return finish(Account(pubkey, SignerType.NSEC))
    }

    private fun forgetSecrets(pubkey: String) {
        secrets.delete(nsecName(pubkey))
        secrets.delete(bunkerName(pubkey))
    }

    /** Called by the account repository before it deletes an account. */
    suspend fun forget(account: Account) = withContext(Dispatchers.IO) {
        forgetSecrets(account.pubkey)
    }

    override suspend fun logout(pubkey: String) {
        val account = accounts.accounts.value.firstOrNull { it.pubkey == pubkey } ?: return
        if (account.signerType == SignerType.BUNKER) {
            // Best effort: tell the remote signer the session is over.
            runCatching { signers.bunker(account).logout() }
        }
        accounts.remove(pubkey)
    }

    override suspend fun refreshProfile(pubkey: String) {
        val bootstrap = (accounts.relays(pubkey).map { it.url } + DefaultRelays.BOOTSTRAP).distinct()
        val events = relays.query(
            listOf(Filter(authors = listOf(pubkey), kinds = listOf(Kinds.METADATA, Kinds.RELAY_LIST))),
            bootstrap,
        ).filter { it.pubkey == pubkey }
        val relayList = events.filter { it.kind == Kinds.RELAY_LIST }.maxByOrNull { it.createdAt }?.let(Nip65::parse)
        // The user's own edits win: only fill in a list we do not have yet.
        if (!relayList.isNullOrEmpty() && accounts.relays(pubkey).isEmpty()) accounts.setRelays(pubkey, relayList)

        val profile = events.filter { it.kind == Kinds.METADATA }.maxByOrNull { it.createdAt }?.let(Profile::parse) ?: return
        val verified = profile.nip05?.let { withContext(Dispatchers.IO) { Nip05.verify(httpClient(), it, pubkey) } } ?: false
        val account = accounts.accounts.value.firstOrNull { it.pubkey == pubkey } ?: return
        accounts.save(account.copy(name = profile.label, picture = profile.picture, nip05 = profile.nip05, nip05Verified = verified))
    }

    override suspend fun publishRelayList(pubkey: String): PublicationResult {
        val list = accounts.relays(pubkey)
        if (list.isEmpty()) throw UnchainException(ErrorCode.NO_SERVER, "there are no relays to publish")
        val event = signers.signer(pubkey).sign(Nip65.build(list))
        val targets = (list.filter { it.write }.map { it.url } + DefaultRelays.BOOTSTRAP).distinct()
        return PublicationResult(event, relays.publish(event, targets))
    }
}
